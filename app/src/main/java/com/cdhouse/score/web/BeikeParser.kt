package com.cdhouse.score.web

import com.cdhouse.score.data.Listing
import org.json.JSONArray

/**
 * 贝壳数据解析（纯联网版）
 * 输入：WebView 内 fetch + DOMParser 提取出的 JSON
 * 输出：Listing 列表
 */
object BeikeParser {

    /**
     * 解析房源列表。
     * 注意：抓的是「该小区筛选页」，理论上都是本小区房源，
     * 因此不再做严格的小区名过滤（否则会因名称差异全部丢弃）。
     * 但会过滤车位、储藏室等非住宅。
     */
    fun parseListings(json: String, communityName: String): List<Listing> {
        val out = mutableListOf<Listing>()
        val arr: JSONArray = try {
            JSONArray(json)
        } catch (e: Exception) {
            return out
        }

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val info = o.optString("info").trim()
            val pos = o.optString("pos").trim()
            val priceStr = o.optString("price").replace(",", "").trim()

            if (title.isEmpty() && info.isEmpty()) continue

            // 排除非住宅
            if (isNonResidential(title, info)) continue

            // 面积
            val areaM = Regex("(\\d+(?:\\.\\d+)?)\\s*平米").find("$info $title")
                ?: Regex("(\\d+(?:\\.\\d+)?)\\s*㎡").find("$info $title")
            val area = areaM?.groupValues?.get(1)?.toDoubleOrNull() ?: continue

            // 总价
            val price = priceStr.toDoubleOrNull() ?: continue
            if (area < 20 || price < 10) continue

            // 房型
            val rooms = Regex("(\\d室\\d厅(?:\\d卫)?)").find(info)?.value ?: ""

            // 楼层
            val floorM = Regex("(低楼层|中楼层|高楼层|顶层|底层|地下室)\\s*\\(?共?\\s*(\\d+)\\s*层\\)?")
                .find("$info $pos")
            val floor = floorM?.groupValues?.get(1) ?: ""
            val tf = floorM?.groupValues?.get(2)?.toIntOrNull()

            // 电梯
            val elev = when {
                info.contains("有电梯") -> true
                info.contains("无电梯") -> false
                else -> null
            }

            out.add(
                Listing(
                    area = area,
                    price = price,
                    rooms = rooms,
                    floor = floor,
                    totalFloors = tf,
                    elevator = elev,
                    title = title.take(60),
                    source = "贝壳",
                    url = o.optString("href")
                )
            )
        }
        return out.distinctBy { "${"%.1f".format(it.area)}_${it.price}" }
    }

    private fun isNonResidential(title: String, info: String): Boolean {
        val hay = "$title $info"
        val bad = listOf("车位", "车库", "储藏室", "商铺", "写字楼",
            "厂房", "仓库", "纯办公", "酒店")
        if (bad.any { hay.contains(it) }) return true
        if (info.contains("1室0厅")) {
            val a = Regex("(\\d+(?:\\.\\d+)?)\\s*平米").find(info)
                ?.groupValues?.get(1)?.toDoubleOrNull()
            if (a != null && a < 45) return true
        }
        return false
    }

    /** 从小区详情页正文解析均价/年代/容积率 */
    fun enrichFromDetail(c: com.cdhouse.score.data.Community, body: String):
            com.cdhouse.score.data.Community {
        var avg = c.avgPrice
        var year = c.year
        var far = c.far
        var households = c.households
        var fee = c.propertyFee
        var buildType = c.buildType

        Regex("(\\d{4,5})\\s*元/[㎡平]").find(body)?.groupValues?.get(1)
            ?.toDoubleOrNull()?.let { avg = it }
        Regex("建筑年代[^\\d]{0,6}(\\d{4})").find(body)?.groupValues?.get(1)
            ?.toIntOrNull()?.let { year = it }
        Regex("容积率[^\\d]{0,6}(\\d+(?:\\.\\d+)?)").find(body)?.groupValues?.get(1)
            ?.toDoubleOrNull()?.let { far = it }
        Regex("房屋总数[^\\d]{0,6}(\\d+)").find(body)?.groupValues?.get(1)
            ?.toIntOrNull()?.let { households = it }
        Regex("物业费[^\\d]{0,8}(\\d+(?:\\.\\d+)?)").find(body)?.groupValues?.get(1)
            ?.toDoubleOrNull()?.let { fee = it }
        for (t in listOf("板塔结合", "塔板结合", "板楼", "塔楼", "多层", "小高层", "高层")) {
            if (body.contains(t)) { buildType = t; break }
        }
        return c.copy(
            avgPrice = avg, year = year, far = far,
            households = households, propertyFee = fee, buildType = buildType
        )
    }
}
