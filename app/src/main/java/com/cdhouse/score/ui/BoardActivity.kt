package com.cdhouse.score.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.data.Community
import com.cdhouse.score.data.Repo
import com.cdhouse.score.logic.Scorer
import com.cdhouse.score.web.BeikeWeb
import org.json.JSONArray
import java.text.DecimalFormat

/**
 * 板块浏览（纯联网）
 * 选板块 → 联网抓该板块小区列表 → 逐个算分展示
 */
class BoardActivity : AppCompatActivity() {

    private lateinit var wv: WebView
    private lateinit var list: ListView
    private lateinit var tvStatus: TextView
    private lateinit var tvBoard: TextView
    private var boardName = ""
    private val items = mutableListOf<Row>()
    private val adapter = RowAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val df = DecimalFormat("#.#")

    data class Row(val name: String, val price: String, val href: String,
                   val score: String, val grade: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_board)

        boardName = intent.getStringExtra("board") ?: ""
        Repo.load(this)

        wv = findViewById(R.id.hiddenWeb)
        BeikeWeb.config(wv)
        list = findViewById(R.id.lv)
        tvStatus = findViewById(R.id.tvStatus)
        tvBoard = findViewById(R.id.tvBoard)
        list.adapter = adapter

        tvBoard.text = boardName
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        startFetch()
    }

    private fun slugOf(board: String): String? = when (board) {
        "金融城" -> "jinrongcheng"
        "大源" -> "dayuanbaolixinyu"
        "新川" -> "xinchuanbei"
        "中和" -> "zhonghefuhedong"
        "攀成钢" -> "panchenggang"
        "三圣乡" -> "sanshengxiang"
        "金沙" -> "jinsha"
        "光华" -> "guanghuapaoxiao"
        "桐梓林" -> "tongzilin"
        "红牌楼" -> "hongpailou"
        "建设路" -> "jianshelu"
        "龙潭寺" -> "longtansi"
        "驷马桥" -> "simaqiao"
        "茶店子" -> "chadianzi"
        "国宾" -> "guobin"
        "麓湖" -> "luhushengtaicheng"
        "华阳A学区" -> "huayang"
        "温江老城" -> "wenjianglaocheng"
        "郫都犀浦" -> "xipu"
        "龙泉驿城区" -> "longquanyichengqu"
        "龙泉驿大面" -> "damian"
        "新都大丰" -> "dafeng"
        "新都城区" -> "xinduchengqu"
        "青白江" -> "qingbaijiangqu"
        "新津" -> "xinjinqu"
        "都江堰" -> "doujiangyanshi"
        "双流东升" -> "shuangliuqu"
        "双流协和" -> "huayang"
        "双流空港" -> "shuangliuqu"
        "温江光华" -> "wenjiangqu"
        "郫都城区" -> "pidouqu"
        else -> null
    }

    private fun startFetch() {
        if (!BeikeWeb.hasLoginMarker()) {
            tvStatus.text = "未登录 · 请先返回主界面点「登录贝壳」"
            return
        }
        val slug = slugOf(boardName)
        if (slug == null) {
            tvStatus.text = "该板块暂不支持联网查询"
            return
        }
        val url = "https://cd.ke.com/xiaoqu/$slug/"
        tvStatus.text = "联网加载中…"
        BeikeWeb.fetchPage(wv, url, BeikeWeb.JS_XIAOQU_SEARCH, 35000) { ok, data ->
            if (!ok) {
                handler.post { tvStatus.text = "加载失败：$data" }
                return@fetchPage
            }
            handler.post { parse(data) }
        }
    }

    private fun parse(json: String) {
        val arr: JSONArray = try {
            JSONArray(json)
        } catch (e: Exception) {
            tvStatus.text = "解析失败"
            return
        }
        items.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val nm = o.optString("name")
            if (nm.isEmpty()) continue
            val price = o.optString("price")
            val full = o.optString("full")

            // 从列表文本里提取建成年与容积率
            val yr = Regex("(\\d{4})-(\\d{4})年").find(full)?.groupValues?.get(2)?.toIntOrNull()
                ?: Regex("(\\d{4})年").find(full)?.groupValues?.get(1)?.toIntOrNull()
            val metro = Regex("近地铁[\\d]+号线([\\u4e00-\\u9fa5]{2,8}站)").find(full)?.groupValues?.get(1) ?: ""

            val c = Community(
                name = nm,
                avgPrice = price.toDoubleOrNull(),
                year = yr,
                metroName = metro,
                distMetro = if (metro.isNotEmpty()) 800 else 2000
            )
            var sc = "—"; var gr = "—"
            try {
                val r = Scorer.score(c)
                sc = df.format(r.boardScore)
                gr = r.boardGrade
            } catch (_: Exception) {}
            items.add(Row(nm, price, o.optString("href"), sc, gr))
        }
        items.sortByDescending { it.score.toDoubleOrNull() ?: 0.0 }
        adapter.notifyDataSetChanged()
        tvStatus.text = if (items.isEmpty()) "未找到小区"
        else "共 ${items.size} 个小区 · 点击查看详情"
    }

    inner class RowAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
            val v = convert ?: LayoutInflater.from(this@BoardActivity)
                .inflate(R.layout.item_board_row, parent, false)
            val row = items[p]
            v.findViewById<TextView>(R.id.tvName).text = row.name
            v.findViewById<TextView>(R.id.tvPrice).text =
                if (row.price.isEmpty() || row.price == "暂无数据") "均价未知" else "${row.price} 元/㎡"
            v.findViewById<TextView>(R.id.tvScore).text = row.score
            v.findViewById<TextView>(R.id.tvGrade).text = row.grade
            v.setOnClickListener {
                startActivity(android.content.Intent(this@BoardActivity, ResultActivity::class.java)
                    .apply {
                        putExtra("name", row.name)
                        putExtra("budget", 100.0)
                        putExtra("elevator", false)
                    })
            }
            return v
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { wv.destroy() } catch (_: Exception) {}
        super.onDestroy()
    }
}
