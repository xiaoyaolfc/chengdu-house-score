package com.cdhouse.score.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.data.Community
import com.cdhouse.score.data.Listing
import com.cdhouse.score.data.Repo
import com.cdhouse.score.logic.Gatekeeper
import com.cdhouse.score.logic.Matcher
import com.cdhouse.score.logic.ScoreItem
import com.cdhouse.score.logic.Scorer
import com.cdhouse.score.web.AMapClient
import com.cdhouse.score.web.BeikeParser
import com.cdhouse.score.web.BeikeWeb
import org.json.JSONArray
import kotlin.math.roundToInt

/**
 * 小区评分报告（纯联网）
 * 输入小区名 → 贝壳搜索拿 ID → 抓详情 + 在售房源 → 打分 → 出报告
 */
class ResultActivity : AppCompatActivity() {

    private var name = ""
    private var budget = 100.0
    private var needElevator = false
    private var district = ""
    private var boardName = ""
    private var poiStats: AMapClient.PoiStats? = null
    private var curLng = 0.0
    private var curLat = 0.0
    private var loadingPoi = false
    private lateinit var wv: WebView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_result)

        name = intent.getStringExtra("name").orEmpty().trim()
        budget = intent.getDoubleExtra("budget", 100.0)
        needElevator = intent.getBooleanExtra("elevator", false)

        Repo.load(this)
        wv = findViewById(R.id.hiddenWeb)
        BeikeWeb.config(wv)

        findViewById<android.widget.Button>(R.id.btnBack).setOnClickListener { finish() }

        if (!BeikeWeb.hasLoginMarker()) {
            showMessage("未登录", "请先返回主界面点「登录贝壳」，登录后即可联网查询任意成都小区。")
            return
        }
        start()
    }

    private fun start() {
        showLoading("正在搜索「$name」…")
        val url = "https://cd.ke.com/xiaoqu/rs${android.net.Uri.encode(name)}/"
        BeikeWeb.fetchPage(wv, url, BeikeWeb.JS_XIAOQU_SEARCH, 35000) { ok, data ->
            if (!ok) {
                handler.post { showMessage("搜索失败", "$data\n\n请检查网络或稍后重试。") }
                return@fetchPage
            }
            district = pickDistrict(data, name)
            boardName = pickBoard(data)
            val id = pickId(data, name)
            if (id == null) {
                handler.post {
                    showMessage("未找到该小区",
                        "贝壳上没搜到「$name」。\n\n建议：\n① 检查名称是否准确\n② 试试只输前两个字")
                }
                return@fetchPage
            }
            handler.post { showLoading("已定位，正在抓取房源…") }
            fetchListings(id)
        }
    }

    /**
     * 抓房源：一次 JS 完成 fetch + DOMParser + 提取，直接回调 JSON。
     * 诊断确认：fetch 能拿到 204146 字符、31 个 sellListContent li、30 个 priceEl。
     */
    private fun fetchListings(id: String) {
        showLoading("正在抓取在售房源…")
        val url = "https://cd.ke.com/ershoufang/c$id/"
        val js = "(function(){" +
            "window.__r=null;" +
            "fetch('" + url + "',{credentials:'include'})" +
            ".then(function(x){return x.text()})" +
            ".then(function(t){" +
            "  var doc=new DOMParser().parseFromString(t,'text/html');" +
            "  var lis=doc.querySelectorAll('.sellListContent li');" +
            "  var out=[];" +
            "  for(var i=0;i<lis.length;i++){" +
            "    var li=lis[i];" +
            "    var g=function(s){var e=li.querySelector(s);return e?(e.innerText||'').trim():''};" +
            "    var ael=li.querySelector('a');" +
            "    out.push({" +
            "      title:g('.title')," +
            "      price:g('.totalPrice span')," +
            "      info:g('.houseInfo')," +
            "      pos:g('.positionInfo')," +
            "      href:ael?ael.href:''" +
            "    });" +
            "  }" +
            "  window.__r=JSON.stringify(out);" +
            "})" +
            ".catch(function(e){window.__r='ERR:'+e});" +
            "})()"

        wv.evaluateJavascript(js, null)

        // 轮询取结果
        var tries = 0
        val poll = object : Runnable {
            override fun run() {
                tries++
                if (tries > 40) {
                    showMessage("抓取超时", "请稍后重试")
                    return
                }
                wv.evaluateJavascript("window.__r===null?'W':window.__r") { r ->
                    val raw = r ?: "W"
                    if (raw == "W" || raw == "null" || raw == "\"W\"") {
                        wv.postDelayed(this, 600)
                        return@evaluateJavascript
                    }
                    val txt = unescapeJson(raw)
                    if (txt.startsWith("ERR:")) {
                        handler.post { showMessage("抓取失败", txt.take(200)) }
                        return@evaluateJavascript
                    }
                    val listings = BeikeParser.parseListings(txt, name)
                    handler.post {
                        if (listings.isEmpty()) {
                            showMessage("暂无在售房源",
                                "「$name」当前无在售房源。\n\n原始条数："
                                + Regex("\\},|\\{\"").findAll(txt).count())
                        } else {
                            val c = Community(
                                name = name, beikeId = id, listings = listings,
                                board = boardName, district = district,
                                avgPrice = listings.map { it.unitPrice }.average())
                            // 抓 POI 实测配套（6 次高德请求）
                            loadingPoi = true
                            findViewById<TextView>(R.id.tvConf).text = "实测配套中"
                            AMapClient.fetchPoiAsync(name, district) { poi ->
                                poiStats = poi
                                curLng = poi.lng
                                curLat = poi.lat
                                loadingPoi = false
                                render(c)
                            }
                        }
                    }
                }
            }
        }
        wv.postDelayed(poll, 1200)
    }

    /** 还原 WebView evaluateJavascript 返回的 JSON 字符串 */
    private fun unescapeJson(s: String): String {
        if (s.isEmpty() || s == "null") return ""
        var t = s
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length - 1)
        }
        return t.replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "")
            .replace("\\t", " ")
            .replace("\\u003c", "<")
            .replace("\\u003e", ">")
            .replace("\\u0026", "&")
    }

    /** 从贝壳列表文本提取商圈名。格式如「双流区 华阳 / 2016年 / 板楼」 */
    private fun pickBoard(json: String): String {
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val full = arr.optJSONObject(i)?.optString("full").orEmpty()
                if (full.isEmpty()) continue
                // 匹配「XX区 XXX」或「XX新区 XXX」
                val m = Regex("[\\u4e00-\\u9fa5]{2,6}(?:区|新区|市|县)\\s+([\\u4e00-\\u9fa5A-Za-z0-9]{2,12})").find(full)
                if (m != null) return m.groupValues[1].trim()
            }
        } catch (_: Exception) {}
        return ""
    }

    /** 从搜索结果里提取行政区（贝壳列表含「双流区 华府 / 2016年」） */
    private fun pickDistrict(json: String, target: String): String {
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val full = o.optString("full")
                if (full.isEmpty()) continue
                for (d in listOf("锦江区", "青羊区", "武侯区", "成华区", "金牛区",
                        "高新区", "天府新区", "双流区", "温江区", "郫都区",
                        "龙泉驿区", "新都区", "青白江区", "新津区",
                        "都江堰市", "彭州市", "简阳市", "崇州市",
                        "大邑县", "金堂县", "邛崃市", "蒲江县")) {
                    if (full.contains(d)) return d
                }
            }
        } catch (_: Exception) {}
        return ""
    }

    private fun pickId(json: String, target: String): String? = try {
        val arr = JSONArray(json)
        var exact: String? = null
        var first: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val m = Regex("/xiaoqu/(\\d+)").find(o.optString("href")) ?: continue
            val id = m.groupValues[1]
            if (first == null) first = id
            val n = o.optString("name")
            if (n == target) { exact = id; break }
            if (exact == null && n.contains(target)) exact = id
        }
        exact ?: first
    } catch (e: Exception) {
        null
    }

    // ══════════ 渲染 ══════════
    private fun showLoading(msg: String) {
        findViewById<TextView>(R.id.tvTitle).text = name
        val c = findViewById<TextView>(R.id.tvConf)
        c.text = "联网中"
        c.setTextColor(0xFF2F5597.toInt())
        findViewById<View>(R.id.cardReject).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvReject).text = msg
        findViewById<View>(R.id.cardMatch).visibility = View.GONE
        findViewById<View>(R.id.cardBoard).visibility = View.GONE
        findViewById<View>(R.id.cardProduct).visibility = View.GONE
        findViewById<View>(R.id.cardListings).visibility = View.GONE
    }

    private fun showMessage(title: String, msg: String) {
        findViewById<TextView>(R.id.tvTitle).text = name.ifEmpty { "查询" }
        val c = findViewById<TextView>(R.id.tvConf)
        c.text = title
        c.setTextColor(0xFFB91C1C.toInt())
        findViewById<View>(R.id.cardReject).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvReject).text = msg
        findViewById<View>(R.id.cardMatch).visibility = View.GONE
        findViewById<View>(R.id.cardBoard).visibility = View.GONE
        findViewById<View>(R.id.cardProduct).visibility = View.GONE
        findViewById<View>(R.id.cardListings).visibility = View.GONE
        findViewById<TextView>(R.id.tvNote).text = "数据来源：贝壳"
    }

    private fun render(c: Community) {
        findViewById<View>(R.id.cardReject).visibility = View.GONE
        findViewById<TextView>(R.id.tvTitle).text = c.name

        val tvConf = findViewById<TextView>(R.id.tvConf)
        val sc = Scorer.score(c, poiStats)
        tvConf.text = "${sc.confidence} ${confLabel(sc.confidence)}"
        tvConf.setTextColor(confColor(sc.confidence))

        val meta = mutableListOf<String>()
        if (c.distMetro != null) meta.add("距${c.metroName.ifEmpty { "地铁" }} ${c.distMetro}m")
        if (c.avgPrice != null) meta.add("均价 ${c.avgPrice.toInt()} 元/㎡")
        meta.add("贝壳实时数据")
        findViewById<TextView>(R.id.tvMeta).text = meta.joinToString(" · ")

        // 地图按钮：跳高德 App，无 App 则跳网页
        val btnMap = findViewById<TextView>(R.id.btnMap)
        if (curLng != 0.0 && curLat != 0.0) {
            btnMap.visibility = View.VISIBLE
            btnMap.text = "地图"
            btnMap.setOnClickListener { openMap(c.name) }
        } else {
            btnMap.visibility = View.GONE
        }

        val g = Gatekeeper.gate(c, needElevator)
        if (g.level == "reject") {
            findViewById<View>(R.id.cardReject).visibility = View.VISIBLE
            findViewById<TextView>(R.id.tvReject).text = "✗ 出局：${g.reason}"
            findViewById<View>(R.id.cardMatch).visibility = View.GONE
            findViewById<View>(R.id.cardBoard).visibility = View.GONE
            findViewById<View>(R.id.cardProduct).visibility = View.GONE
            findViewById<View>(R.id.cardListings).visibility = View.GONE
            findViewById<TextView>(R.id.tvNote).text = "数据来源：贝壳"
            return
        }

        val mr = Matcher.match(c, sc, budget, needElevator)
        findViewById<View>(R.id.cardMatch).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvBudgetTitle).text = "预算匹配　${budget.roundToInt()} 万"

        val tvVerdict = findViewById<TextView>(R.id.tvVerdict)
        tvVerdict.text = mr.verdict
        tvVerdict.setTextColor(
            when {
                mr.verdict == "预算不足" || mr.verdict == "不匹配" -> 0xFFB91C1C.toInt()
                mr.verdict.startsWith("价位偏低估") -> 0xFF059669.toInt()
                mr.verdict == "数据不足" -> 0xFFD97706.toInt()
                mr.gap >= 2 -> 0xFF059669.toInt()
                mr.gap >= -5 -> 0xFFD97706.toInt()
                else -> 0xFFB91C1C.toInt()
            }
        )
        findViewById<TextView>(R.id.tvAdvice).text = mr.advice

        val gapInfo = findViewById<TextView>(R.id.tvGapInfo)
        if (mr.matched.isNotEmpty()) {
            gapInfo.visibility = View.VISIBLE
            gapInfo.text = "安全线 ${mr.safetyLine.roundToInt()}（${mr.houseType}，${mr.bucketName}）　" +
                    "差值 ${if (mr.gap >= 0) "+" else ""}${mr.gap}\n" +
                    "差值只比「板块分 − 安全线」；房子本身行不行看产品分。"
        } else gapInfo.visibility = View.GONE

        val llMatched = findViewById<LinearLayout>(R.id.llMatched)
        llMatched.removeAllViews()
        mr.matched.take(8).forEach { llMatched.addView(listingView(it)) }

        findViewById<View>(R.id.cardBoard).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvBoardScore).text = "${sc.boardScore.roundToInt()}"
        findViewById<TextView>(R.id.tvBoardGrade).text = sc.boardGrade
        findViewById<TextView>(R.id.tvBoardKey).text = ""
        fillItems(findViewById(R.id.llBoardItems), sc.boardItems, 0xFF2563EB.toInt())

        findViewById<View>(R.id.cardProduct).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvProductScore).text = "${sc.productScore.roundToInt()}"
        fillItems(findViewById(R.id.llProductItems), sc.productItems, 0xFF7C3AED.toInt())

        val onsale = c.onsale.sortedBy { it.price }
        findViewById<TextView>(R.id.tvListingTitle).text = "在售房源　共 ${onsale.size} 套"
        val ll = findViewById<LinearLayout>(R.id.llListings)
        ll.removeAllViews()
        findViewById<View>(R.id.cardListings).visibility = View.VISIBLE
        onsale.take(20).forEach { ll.addView(listingView(it)) }

        findViewById<TextView>(R.id.tvNote).text =
            "数据来源：贝壳实时抓取\n\n" +
            "板块分由地铁距离、周边配套、片区属性推算；产品分由小区参数推算。\n" +
            "本报告由固定规则计算，非市场共识估值。房源 1–3 个月即失效，签约前须重新核验。"
    }

    private fun fillItems(container: LinearLayout, items: List<ScoreItem>, color: Int) {
        container.removeAllViews()
        for (it in items) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_score, container, false)
            row.findViewById<TextView>(R.id.tvLabel).text = it.name
            val bar = row.findViewById<View>(R.id.vBar)
            val scoreTv = row.findViewById<TextView>(R.id.tvScore)
            val ratio = if (it.weight < 0) (1.0 + it.score / 20.0).coerceIn(0.0, 1.0)
            else (it.score / (if (it.weight > 0) it.weight else 10.0)).coerceIn(0.0, 1.0)
            scoreTv.text = it.score.roundToInt().toString()
            row.findViewById<TextView>(R.id.tvReason).text = it.reason
            bar.post {
                val pw = (bar.parent as View).width
                val lp = bar.layoutParams
                lp.width = (pw * ratio).toInt()
                bar.layoutParams = lp
                bar.setBackgroundColor(color)
            }
            container.addView(row)
        }
    }

    private fun listingView(l: Listing): View {
        val v = LayoutInflater.from(this).inflate(R.layout.item_listing, findViewById(R.id.llListings), false)
        val tvArea = v.findViewById(R.id.tvArea) as TextView
        val tvPrice = v.findViewById(R.id.tvPrice) as TextView
        val tvDetail = v.findViewById(R.id.tvDetail) as TextView

        val rooms = if (l.rooms.isEmpty()) "户型未知" else l.rooms
        tvArea.text = String.format("%.1f", l.area) + "㎡　" + rooms
        tvPrice.text = l.price.roundToInt().toString() + " 万"

        val d = ArrayList<String>()
        d.add(l.unitPrice.roundToInt().toString() + " 元/㎡")
        if (l.floor.isNotEmpty()) {
            val tf = l.totalFloors
            if (tf != null) d.add(l.floor + " " + tf + "层") else d.add(l.floor)
        }
        if (l.elevator == true) d.add("有电梯")
        else if (l.elevator == false) d.add("无电梯")
        else d.add("电梯未标注")
        if (l.url.isNotEmpty()) {
            d.add("贝壳详情 ›")
            val t = l.title
            v.setOnClickListener { openListing(l.url, t) }
        }
        tvDetail.text = d.joinToString(" · ")
        return v
    }

    /** 打开高德地图（优先 App，兜底网页） */
    private fun openMap(cname: String) {
        val enc = android.net.Uri.encode(cname)
        val webUrl = "https://uri.amap.com/marker?position=$curLng,$curLat&name=$enc&src=cdhouse&coordinate=gaode&callnative=1"
        try {
            val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(webUrl))
            startActivity(intent)
        } catch (e: Exception) {
            // 兜底：高德网页版
            openUrl("https://www.amap.com/search?query=" + enc)
        }
    }

    /** 在 App 内置浏览器打开房源（复用登录态） */
    private fun openListing(url: String, title: String) {
        startActivity(android.content.Intent(this, WebViewActivity::class.java).apply {
            putExtra("url", url)
            putExtra("title", title.ifEmpty { "贝壳房源" })
        })
    }

    private fun openUrl(url: String) {
        if (url.isEmpty()) return
        try {
            startActivity(android.content.Intent(
                android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "无法打开链接", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun confLabel(c: String) = when (c) {
        "A" -> "已核实"; "B" -> "部分核实"; "C" -> "推断"; else -> "数据不足"
    }

    private fun confColor(c: String) = when (c) {
        "A" -> 0xFF059669.toInt(); "B" -> 0xFFD97706.toInt()
        "C" -> 0xFF6B7280.toInt(); else -> 0xFFB91C1C.toInt()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { wv.destroy() } catch (_: Exception) {}
        super.onDestroy()
    }
}
