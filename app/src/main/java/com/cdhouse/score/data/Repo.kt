package com.cdhouse.score.data

import org.json.JSONObject

/** 小区实体（纯联网：数据全部来自贝壳） */
data class Listing(
    val area: Double,
    val price: Double,
    val rooms: String = "",
    val floor: String = "",
    val totalFloors: Int? = null,
    val elevator: Boolean? = null,
    val title: String = "",
    val source: String = "",
    val isDeal: Boolean = false,
    val url: String = ""
) {
    val unitPrice: Double get() = if (area > 0) price * 10000 / area else 0.0
}

data class Community(
    val name: String,
    val aliases: List<String> = emptyList(),
    val district: String = "",
    val board: String = "",
    val address: String = "",
    val year: Int? = null,
    val far: Double? = null,
    val green: Double? = null,
    val households: Int? = null,
    val propertyFee: Double? = null,
    val manager: String = "",
    val buildType: String = "",
    val tenure: String = "商品房",
    val elevator: Boolean? = null,
    val elevatorPartial: Boolean = false,
    val distMetro: Int? = null,
    val metroName: String = "",
    val avgPrice: Double? = null,
    val beikeId: String = "",
    val notes: List<String> = emptyList(),
    val listings: List<Listing> = emptyList()
) {
    val onsale: List<Listing> get() = listings.filter { !it.isDeal }
    fun minListing(): Listing? = onsale.minByOrNull { it.price }
    fun minArea(): Double? = onsale.minOfOrNull { it.area }
    fun affordable(budget: Double, tol: Double = 1.05): List<Listing> =
        onsale.filter { it.price <= budget * tol }.sortedBy { it.price }
}

/**
 * 纯联网数据仓库。
 * 不加载任何本地小区库；只保留评分规则常量（10 维度权重、安全线、否决清单）。
 */
object Repo {
    var loaded = false
        private set

    fun load(ctx: android.content.Context) { loaded = true }

    // ══════════ 评分规则（内置常量，非数据包） ══════════

    /** 10 维度权重 */
    val dims = listOf(
        "学区" to 20, "交通" to 20, "商业" to 10, "生态" to 10, "界面" to 10,
        "规划" to 10, "产业" to 10, "流通性" to 5, "医疗" to 5, "不利因素" to -20
    )

    /** 预算档 → 基准安全线 */
    data class Bucket(val key: String, val name: String, val lo: Double, val hi: Double, val base: Double)

    val buckets = listOf(
        Bucket("A", "刚需", 0.0, 120.0, 55.0),
        Bucket("B", "刚改", 120.0, 160.0, 60.0),
        Bucket("C", "首改", 160.0, 200.0, 65.0),
        Bucket("D", "改善", 200.0, 250.0, 70.0),
        Bucket("E", "改善+", 250.0, 300.0, 75.0),
        Bucket("F", "进阶", 300.0, 380.0, 80.0),
        Bucket("G", "高端", 380.0, 480.0, 84.0),
        Bucket("H", "高改", 480.0, 600.0, 87.0),
        Bucket("I", "豪宅", 600.0, 800.0, 89.0),
        Bucket("J", "顶豪", 800.0, 1200.0, 91.0),
        Bucket("K", "超豪", 1200.0, 999999.0, 92.0)
    )

    /** 房型调整 */
    fun adjustOf(houseType: String): Int = when (houseType) {
        "差房子" -> 5
        "好房子" -> -5
        else -> 0
    }

    /** 差值判定 */
    data class Verdict(val min: Double, val verdict: String, val advice: String)

    val verdicts = listOf(
        Verdict(5.0, "价位偏低估", "价位低于板块承载力，优先考察；但产品分仍需过关，并排查房源硬伤"),
        Verdict(2.0, "价位匹配偏优", "价位与板块相称且有余量，可正常谈价，重点比产品"),
        Verdict(-2.0, "价位匹配", "价格合理，胜负在产品与物业，别为板块多付"),
        Verdict(-5.0, "轻微溢价", "为板块多付了一点，可买但要求产品无短板"),
        Verdict(-10.0, "明显溢价", "需强理由：稀缺景观/学区确定性/独家产品力，否则换标的"),
        Verdict(-999.0, "不匹配", "价格远超板块承载力，非长期自住不建议")
    )

    /** 产权否决关键词 */
    val nonResidential = listOf(
        "安置房", "动迁", "统建", "经适房", "经济适用房",
        "商住", "商办", "40年", "50年", "小产权", "集体土地"
    )

    /** 硬否决关键词 */
    val vetoKeywords = listOf(
        "垃圾焚烧", "垃圾中转", "危废", "化工园", "化工厂",
        "烂尾", "停工", "采空区", "地质灾害", "填埋场"
    )
}
