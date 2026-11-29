package com.cdhouse.score.web

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 高德 POI 实测客户端
 *
 * 用途：为板块分提供真实配套数据（替代之前的规则推算）
 * 配额：个人认证 5万次/月；QPS 限制 3
 *
 * 每次查询 = 1 次地理编码 + 5 次周边搜索 = 6 次请求
 */
object AMapClient {

    /** 用户在高德开放平台申请的 Web服务 Key，由 App 设置页写入 */
    @Volatile
    var KEY: String = ""

    /** QPS 上限 3，留余量用 380ms 间隔 */
    private const val MIN_INTERVAL_MS = 380L
    private var lastRequestAt = 0L

    private val cache = HashMap<String, PoiStats>()
    private val handler = Handler(Looper.getMainLooper())

    // 高德 POI 分类码
    private const val TP_METRO = "150500"      // 地铁站
    private const val TP_MALL = "060100"       // 购物中心
    private const val TP_PARK = "110101"       // 公园
    private const val TP_HOSPITAL = "090100"   // 综合医院
    private const val TP_SCHOOL = "141300"     // 小学
    private const val TP_COMPANY = "170000"    // 公司企业

    data class PoiStats(
        val located: Boolean = false,
        val lng: Double = 0.0,
        val lat: Double = 0.0,
        val metroCount: Int = 0,
        val nearestMetroM: Int = -1,
        val nearestMetroName: String = "",
        val mallCount: Int = 0,
        val parkCount: Int = 0,
        val hospitalCount: Int = 0,
        val schoolCount: Int = 0,
        val companyCount: Int = 0,
        val error: String = ""
    )

    /** 串行限速 */
    @Synchronized
    private fun throttle() {
        val now = System.currentTimeMillis()
        val wait = MIN_INTERVAL_MS - (now - lastRequestAt)
        if (wait > 0) {
            try { Thread.sleep(wait) } catch (_: InterruptedException) {}
        }
        lastRequestAt = System.currentTimeMillis()
    }

    private fun httpGet(urlStr: String): String? {
        throttle()
        return try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 12000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "CDHouse/1.0")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            txt
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 定位小区：先用关键字搜索，失败再用地理编码
     */
    private fun locate(name: String, district: String): Pair<Double, Double>? {
        // 1) POI 关键字搜索（更准，能直接命中住宅区）
        val kw = URLEncoder.encode(name, "UTF-8")
        val city = URLEncoder.encode(if (district.isNotEmpty()) district else "成都", "UTF-8")
        val u1 = "https://restapi.amap.com/v3/place/text?keywords=$kw&city=$city" +
                "&types=120000&offset=1&page=1&key=${KEY}"
        httpGet(u1)?.let { body ->
            try {
                val o = JSONObject(body)
                if (o.optString("status") == "1") {
                    val pois = o.optJSONArray("pois")
                    if (pois != null && pois.length() > 0) {
                        val loc = pois.getJSONObject(0).optString("location")
                        parseLoc(loc)?.let { return it }
                    }
                }
            } catch (_: Exception) {}
        }

        // 2) 兜底：地理编码
        val addr = URLEncoder.encode(name, "UTF-8")
        val u2 = "https://restapi.amap.com/v3/geocode/geo?address=$addr&city=$city&key=${KEY}"
        httpGet(u2)?.let { body ->
            try {
                val o = JSONObject(body)
                if (o.optString("status") == "1") {
                    val geos = o.optJSONArray("geocodes")
                    if (geos != null && geos.length() > 0) {
                        val loc = geos.getJSONObject(0).optString("location")
                        parseLoc(loc)?.let { return it }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun parseLoc(s: String): Pair<Double, Double>? {
        val p = s.split(",")
        if (p.size != 2) return null
        val lng = p[0].toDoubleOrNull() ?: return null
        val lat = p[1].toDoubleOrNull() ?: return null
        return Pair(lng, lat)
    }

    /** 周边搜索：返回 (总数, 最近距离米, 最近名称) */
    private fun around(lng: Double, lat: Double, types: String,
                       radius: Int = 3000): Triple<Int, Int, String> {
        val u = "https://restapi.amap.com/v3/place/around?location=$lng,$lat" +
                "&radius=$radius&types=$types&offset=1&page=1&extensions=base&key=${KEY}"
        val body = httpGet(u) ?: return Triple(0, -1, "")
        return try {
            val o = JSONObject(body)
            if (o.optString("status") != "1") return Triple(0, -1, "")
            val count = o.optString("count").toIntOrNull() ?: 0
            var nearest = -1
            var nearestName = ""
            val pois = o.optJSONArray("pois")
            if (pois != null && pois.length() > 0) {
                val p0 = pois.getJSONObject(0)
                nearestName = p0.optString("name")
                nearest = p0.optString("distance").toIntOrNull() ?: -1
            }
            Triple(count, nearest, nearestName)
        } catch (e: Exception) {
            Triple(0, -1, "")
        }
    }

    /**
     * 获取小区周边真实配套数据
     * 6 次请求：1 定位 + 5 周边
     */
    fun fetchPoi(name: String, district: String): PoiStats {
        val key = "$name|$district"
        cache[key]?.let { return it }

        val loc = locate(name, district)
        if (loc == null) {
            val r = PoiStats(located = false, error = "高德未定位到该小区")
            cache[key] = r
            return r
        }

        val (lng, lat) = loc
        val metro = around(lng, lat, TP_METRO)
        val mall = around(lng, lat, TP_MALL)
        val park = around(lng, lat, TP_PARK)
        val hosp = around(lng, lat, TP_HOSPITAL)
        val school = around(lng, lat, TP_SCHOOL)
        val company = around(lng, lat, TP_COMPANY)

        val r = PoiStats(
            located = true, lng = lng, lat = lat,
            metroCount = metro.first,
            nearestMetroM = metro.second,
            nearestMetroName = metro.third,
            mallCount = mall.first,
            parkCount = park.first,
            hospitalCount = hosp.first,
            schoolCount = school.first,
            companyCount = company.first
        )
        cache[key] = r
        return r
    }

    /** 异步版本，回调在主线程 */
    fun fetchPoiAsync(name: String, district: String,
                      cb: (PoiStats) -> Unit) {
        Thread {
            val r = try { fetchPoi(name, district) }
                    catch (e: Exception) { PoiStats(error = "网络异常") }
            handler.post { cb(r) }
        }.start()
    }
}
