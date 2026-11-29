package com.cdhouse.score.logic

import com.cdhouse.score.data.BoardConfig
import com.cdhouse.score.data.Community
import com.cdhouse.score.data.Listing
import com.cdhouse.score.data.Repo
import com.cdhouse.score.web.AMapClient
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ScoreItem(val name: String, val weight: Double, val score: Double, val reason: String)

data class ScoreResult(
    val boardScore: Double = 0.0,
    val boardItems: List<ScoreItem> = emptyList(),
    val boardGrade: String = "",
    val productScore: Double = 0.0,
    val productItems: List<ScoreItem> = emptyList(),
    val boardKey: String = "",
    val confidence: String = "D",
    val poiApplied: Boolean = false
)

data class MatchResult(
    val budget: Double = 0.0,
    val houseType: String = "正常房子",
    val safetyLine: Double = 0.0,
    val gap: Double = 0.0,
    val verdict: String = "",
    val advice: String = "",
    val matched: List<Listing> = emptyList(),
    val shortfall: Double? = null,
    val minPrice: Double? = null,
    val minArea: Double? = null,
    val bucketName: String = ""
)

/**
 * 评分引擎 v2（板块分 = 高德 POI 实测）
 *
 * 板块分 10 维度中，以下 5 项由高德 POI 真实数据计算：
 *   交通（最近地铁距离）、商业（3km 商场数）、生态（3km 公园数）、
 *   医疗（3km 医院数）、学区（3km 小学数）
 *
 * 其余 5 项依据贝壳小区档案 + 片区属性。
 */
object Scorer {

    fun boardScore(
        c: Community,
        poi: AMapClient.PoiStats?
    ): Triple<Double, List<ScoreItem>, String> {
        val items = mutableListOf<ScoreItem>()
        val hasPoi = poi != null && poi.located

        // ═══ 1. 学区（20）：按 3km 小学数量 + 片区 ═══
        val eduScore: Double
        val eduReason: String
        if (hasPoi) {
            val n = poi!!.schoolCount
            eduScore = when {
                n >= 25 -> 18.0
                n >= 18 -> 16.0
                n >= 12 -> 14.0
                n >= 8 -> 12.0
                n >= 4 -> 10.0
                else -> 8.0
            }
            eduReason = "3km 内小学 ${n} 所"
        } else {
            eduScore = when {
                c.district.contains("锦江") || c.district.contains("青羊") -> 15.0
                c.district.contains("高新") || c.district.contains("天府新区") -> 13.0
                else -> 11.0
            }
            eduReason = "${c.district}（未取到 POI 数据）"
        }
        items.add(ScoreItem("学区", 20.0, eduScore, eduReason))

        // ═══ 2. 交通（20）：按最近地铁距离 ═══
        val dist = if (hasPoi && poi!!.nearestMetroM >= 0) poi.nearestMetroM
                   else (c.distMetro ?: 3000)
        val traf = when {
            dist <= 300 -> 19.0
            dist <= 500 -> 18.0
            dist <= 800 -> 17.0
            dist <= 1200 -> 16.0
            dist <= 1600 -> 14.0
            dist <= 2500 -> 12.0
            else -> 9.0
        }
        val metroName = if (hasPoi && poi!!.nearestMetroName.isNotEmpty())
            poi.nearestMetroName else (c.metroName.ifEmpty { "地铁" })
        items.add(ScoreItem("交通", 20.0, traf,
            if (hasPoi && poi!!.nearestMetroM >= 0) "最近 $metroName 约 ${dist}m"
            else "距地铁约 ${dist}m（未取到 POI）"))

        // ═══ 3. 商业（10）：按 3km 购物中心数 ═══
        val biz: Double
        val bizReason: String
        if (hasPoi) {
            val n = poi!!.mallCount
            biz = when {
                n >= 30 -> 10.0
                n >= 20 -> 9.0
                n >= 12 -> 8.0
                n >= 6 -> 6.5
                n >= 2 -> 5.0
                else -> 3.5
            }
            bizReason = "3km 内购物中心 ${n} 个"
        } else {
            biz = 5.0
            bizReason = "未取到 POI 数据"
        }
        items.add(ScoreItem("商业", 10.0, biz, bizReason))

        // ═══ 4. 生态（10）：按 3km 公园数 ═══
        val eco: Double
        val ecoReason: String
        if (hasPoi) {
            val n = poi!!.parkCount
            eco = when {
                n >= 30 -> 9.5
                n >= 20 -> 8.5
                n >= 12 -> 7.5
                n >= 6 -> 6.5
                n >= 2 -> 5.5
                else -> 4.0
            }
            ecoReason = "3km 内公园 ${n} 个"
        } else {
            eco = 5.0
            ecoReason = "未取到 POI 数据"
        }
        items.add(ScoreItem("生态", 10.0, eco, ecoReason))

        // ═══ 5. 界面（10）：按建成年 ═══
        val face = when {
            (c.year ?: 0) >= 2018 -> 8.0
            (c.year ?: 0) >= 2014 -> 7.0
            (c.year ?: 0) >= 2010 -> 6.0
            (c.year ?: 0) >= 2005 -> 5.0
            else -> 4.0
        }
        items.add(ScoreItem("界面", 10.0, face, "${c.year ?: "—"} 年"))

        // ═══ 6+7. 规划 + 产业：人工配置优先，未收录回退 POI 实测 ═══
        val cfg = BoardConfig.find(c.board)
        if (cfg != null) {
            items.add(ScoreItem("规划", 10.0, cfg.second.plan, cfg.second.planWhy))
            items.add(ScoreItem("产业", 10.0, cfg.second.industry, cfg.second.industryWhy))
        } else {
            // A 方案：用高德企业 POI 密度实测
            if (hasPoi && poi!!.companyCount >= 0) {
                val n = poi.companyCount
                val ind = when {
                    n >= 800 -> 9.0
                    n >= 500 -> 7.5
                    n >= 300 -> 6.5
                    n >= 150 -> 5.5
                    n >= 60 -> 4.5
                    else -> 3.5
                }
                items.add(ScoreItem("产业", 10.0, ind, "3km 内企业 ${n} 家"))
            } else {
                items.add(ScoreItem("产业", 10.0, 4.0, "无产业数据，按中低位"))
            }
            items.add(ScoreItem("规划", 10.0, 5.0, "该板块未收录规划配置，按中位"))
        }

        // ═══ 8. 流通性（5）：按在售套数 ═══
        val n = c.onsale.size
        val liq = when {
            n >= 20 -> 5.0
            n >= 10 -> 4.0
            n >= 4 -> 3.0
            n >= 1 -> 2.0
            else -> 1.0
        }
        items.add(ScoreItem("流通性", 5.0, liq, "在售 $n 套"))

        // ═══ 9. 医疗（5）：按 3km 医院数 ═══
        val med: Double
        val medReason: String
        if (hasPoi) {
            val n2 = poi!!.hospitalCount
            med = when {
                n2 >= 25 -> 5.0
                n2 >= 15 -> 4.5
                n2 >= 8 -> 4.0
                n2 >= 3 -> 3.0
                else -> 2.0
            }
            medReason = "3km 内医院 ${n2} 家"
        } else {
            med = 3.0
            medReason = "未取到 POI 数据"
        }
        items.add(ScoreItem("医疗", 5.0, med, medReason))

        // ═══ 10. 不利因素（−20） ═══
        var bad = -4.0
        val nt = c.notes.joinToString(" ")
        if (nt.contains("噪音") || nt.contains("临街")) bad -= 2
        if ((c.far ?: 0.0) >= 4.0) bad -= 1
        if (dist > 2000) bad -= 2
        bad = max(-20.0, min(0.0, bad))
        items.add(ScoreItem("不利因素", -20.0, bad, "已扣 ${-bad} 分"))

        val total = max(0.0, min(100.0, items.sumOf { it.score }))
        return Triple((total * 10).roundToInt() / 10.0, items, c.board)
    }

    fun gradeBoard(s: Double): String = when {
        s >= 90 -> "顶级"
        s >= 80 -> "强"
        s >= 70 -> "良"
        s >= 60 -> "及格"
        s >= 50 -> "边缘"
        else -> "不推荐"
    }

    // ══════════ 产品分（小区自身，不变） ══════════
    fun productScore(c: Community): Pair<Double, List<ScoreItem>> {
        val areaMin = c.minArea()
        val items = listOf(
            mk("楼龄", pYear(c.year)),
            mk("密度", pDensity(c.far)),
            mk("形态", pForm(c.buildType, c.far)),
            mk("物业", pProperty(c.propertyFee, c.manager)),
            mk("户型", pLayout(areaMin, c.buildType)),
            mk("规模", pScale(c.households)),
            mk("停车", pParking(c)),
            mk("界面", pInterface(c)),
            mk("流通", pLiquidity(c)),
            mk("硬伤", pDefect(c))
        )
        val t = (items.sumOf { it.score } * 10).roundToInt() / 10.0
        return Pair(t, items)
    }

    private fun mk(name: String, p: Pair<Double, String>) =
        ScoreItem(name, 10.0, p.first, p.second)


    private fun pYear(y: Int?): Pair<Double, String> = when {
        y == null -> Pair(5.0, "楼龄未知")
        y >= 2018 -> Pair(9.0, "${y}年，次新")
        y >= 2014 -> Pair(8.0, "${y}年，较新")
        y >= 2010 -> Pair(7.0, "$y 年")
        y >= 2005 -> Pair(5.0, "${y}年，偏老")
        else -> Pair(3.0, "${y}年，楼龄长")
    }

    private fun pDensity(f: Double?): Pair<Double, String> = when {
        f == null -> Pair(5.0, "容积率未知")
        f <= 1.6 -> Pair(9.0, "容积率$f，低密")
        f <= 2.2 -> Pair(8.0, "容积率$f")
        f <= 2.6 -> Pair(7.0, "容积率$f")
        f <= 3.0 -> Pair(5.0, "容积率$f")
        f <= 3.5 -> Pair(4.0, "容积率$f")
        f <= 4.0 -> Pair(3.0, "容积率$f，偏高")
        else -> Pair(1.0, "容积率$f，很高")
    }

    private fun pForm(t: String, f: Double?): Pair<Double, String> {
        val far = f ?: 99.0
        return when {
            t.contains("板楼") && far <= 2.4 -> Pair(9.0, "$t + 低容积率")
            t.contains("板楼") -> Pair(8.0, "$t，采光通风好")
            t.contains("板塔") || t.contains("塔板") -> Pair(6.0, "$t，混合")
            t.contains("塔楼") -> Pair(3.0, "$t，通透性差")
            t.contains("多层") -> Pair(6.0, t)
            else -> Pair(5.0, t.ifEmpty { "形态未知" })
        }
    }

    private fun pProperty(fee: Double?, mgr: String): Pair<Double, String> {
        if (mgr.contains("自管")) return Pair(4.0, "$mgr，无专业物业")
        if (fee == null) return Pair(5.0, "物业费未知")
        return when {
            fee >= 2.5 -> Pair(8.0, "物业费$fee 元")
            fee >= 1.5 -> Pair(7.0, "物业费$fee 元")
            fee >= 0.8 -> Pair(5.0, "物业费$fee 元")
            else -> Pair(3.0, "物业费$fee 元，偏低")
        }
    }

    private fun pLayout(areaMin: Double?, bt: String): Pair<Double, String> = when {
        areaMin == null -> Pair(6.0, "户型面积未知")
        bt.contains("板楼") -> Pair(8.0, "板楼，最小${areaMin.toInt()}㎡")
        areaMin >= 130 -> Pair(7.0, "最小${areaMin.toInt()}㎡，改善型")
        else -> Pair(6.0, "最小${areaMin.toInt()}㎡")
    }

    private fun pScale(h: Int?): Pair<Double, String> = when {
        h == null -> Pair(5.0, "户数未知")
        h < 100 -> Pair(4.0, "$h 户，小体量")
        h < 400 -> Pair(5.0, "$h 户")
        h < 1200 -> Pair(6.0, "$h 户，规模适中")
        else -> Pair(5.0, "$h 户，大盘")
    }

    private fun pParking(c: Community): Pair<Double, String> {
        val n = c.notes.joinToString(" ")
        return when {
            n.contains("人车分流") && !n.contains("未人车分流") -> Pair(5.0, "人车分流")
            n.contains("未人车分流") || n.contains("无人车分流") -> Pair(3.0, "未人车分流")
            else -> Pair(4.0, "停车信息未知")
        }
    }

    private fun pInterface(c: Community): Pair<Double, String> = when {
        c.year != null && c.year >= 2015 -> Pair(7.0, "楼龄新")
        c.year != null && c.year >= 2010 -> Pair(6.0, "界面中等")
        c.year != null && c.year >= 2005 -> Pair(5.0, "老城区界面")
        else -> Pair(4.0, "老城界面")
    }

    private fun pLiquidity(c: Community): Pair<Double, String> {
        val n = c.onsale.size
        return when {
            n >= 15 -> Pair(8.0, "在售 $n 套")
            n >= 6 -> Pair(7.0, "在售 $n 套")
            n >= 2 -> Pair(5.0, "在售 $n 套")
            n == 1 -> Pair(3.0, "仅 1 套在售")
            else -> Pair(2.0, "无在售房源")
        }
    }

    private fun pDefect(c: Community): Pair<Double, String> {
        var s = 8.0
        val r = mutableListOf<String>()
        val n = c.notes.joinToString(" ")
        if (n.contains("噪音")) { s -= 2; r.add("噪音") }
        if (n.contains("未人车分流") || n.contains("无人车分流")) { s -= 1; r.add("无人车分流") }
        if (n.contains("综合体")) { s -= 2; r.add("综合体上盖") }
        if ((c.far ?: 0.0) >= 4.0) { s -= 1; r.add("超高容积率") }
        if ((c.distMetro ?: 0) > 2000) { s -= 2; r.add("距站过远") }
        s = max(0.0, min(10.0, s))
        return Pair(s, if (r.isEmpty()) "无明显硬伤" else "硬伤：" + r.joinToString("、"))
    }

    fun score(c: Community, poi: AMapClient.PoiStats? = null): ScoreResult {
        val (bs, bi, key) = boardScore(c, poi)
        val (ps, pi) = productScore(c)
        val conf = when {
            c.onsale.isNotEmpty() && (poi?.located == true) -> "A"
            c.onsale.isNotEmpty() -> "B"
            c.avgPrice != null || c.far != null -> "C"
            else -> "D"
        }
        return ScoreResult(
            boardScore = bs, boardItems = bi, boardGrade = gradeBoard(bs),
            productScore = ps, productItems = pi, boardKey = key,
            confidence = conf, poiApplied = (poi?.located == true)
        )
    }
}

object Gatekeeper {
    private val RESIDENTIAL = "商品房"

    data class Verdict(val pass: Boolean, val level: String, val reason: String)

    fun checkTenure(c: Community): Pair<Boolean, String> {
        if (c.tenure != RESIDENTIAL) return Pair(false, "产权性质为「${c.tenure}」，非普通住宅")
        val hay = c.notes.joinToString(" ")
        if (listOf("矛盾", "需查证", "需核实").any { hay.contains(it) }) return Pair(true, "")
        if (hay.contains("安置房") || hay.contains("动迁") || hay.contains("统建"))
            return Pair(false, "安置房/动迁房，权属受限")
        if (hay.contains("商住") || hay.contains("商办"))
            return Pair(false, "商住公寓：非住宅产权、商水商电")
        if (hay.contains("小产权") || hay.contains("集体土地"))
            return Pair(false, "小产权/集体土地")
        return Pair(true, "")
    }

    fun checkVeto(c: Community): Pair<Boolean, String> {
        val hay = (c.notes + c.name).joinToString(" ")
        for (k in Repo.vetoKeywords) if (hay.contains(k)) return Pair(false, "触发硬否决：$k")
        return Pair(true, "")
    }

    fun checkElevator(c: Community, require: Boolean): Pair<Boolean, String> {
        if (!require) return Pair(true, "")
        if (c.elevator == false) return Pair(false, "全小区无电梯")
        return Pair(true, "")
    }

    fun checkListings(c: Community): Pair<Boolean, String> {
        if (c.listings.isEmpty()) return Pair(false, "未取到在售房源（不做均价倒推）")
        if (c.onsale.isEmpty()) return Pair(false, "仅有成交记录，无在售房源")
        return Pair(true, "")
    }

    fun gate(c: Community, requireElevator: Boolean): Verdict {
        checkTenure(c).let { if (!it.first) return Verdict(false, "reject", it.second) }
        checkVeto(c).let { if (!it.first) return Verdict(false, "reject", it.second) }
        checkElevator(c, requireElevator).let { if (!it.first) return Verdict(false, "reject", it.second) }
        checkListings(c).let { if (!it.first) return Verdict(false, "need_data", it.second) }
        return Verdict(true, "pass", "")
    }
}

object Matcher {
    fun bucket(budget: Double): Repo.Bucket =
        Repo.buckets.firstOrNull { budget >= it.lo && budget < it.hi } ?: Repo.buckets.last()

    fun houseTypeOf(l: Listing, c: Community): String {
        if (l.elevator == false || c.elevator == false) return "差房子"
        val far = c.far ?: 0.0
        if (far >= 4.0) return "差房子"
        if (far in 0.01..2.2 && (c.buildType.contains("板楼") || c.buildType.contains("洋房")))
            return "好房子"
        if ((c.year ?: 0) >= 2015 && far in 0.01..3.2) return "好房子"
        if ((c.year ?: 9999) <= 2005) return "差房子"
        if (far >= 3.8) return "差房子"
        return "正常房子"
    }

    fun safetyLine(budget: Double, houseType: String): Pair<Double, Repo.Bucket> {
        val b = bucket(budget)
        val adj = Repo.adjustOf(houseType)
        return Pair(max(50.0, min(95.0, b.base + adj)), b)
    }

    fun verdictOf(gap: Double): Pair<String, String> {
        val v = Repo.verdicts.firstOrNull { gap >= it.min } ?: Repo.verdicts.last()
        return Pair(v.verdict, v.advice)
    }

    fun match(c: Community, r: ScoreResult, budget: Double, requireElevator: Boolean): MatchResult {
        var onsale = c.onsale
        if (onsale.isEmpty())
            return MatchResult(budget = budget, verdict = "数据不足",
                advice = "未取到在售房源，无法判断可买面积。")

        val cheapest = onsale.minByOrNull { it.price }!!
        val minP = cheapest.price
        val minA = cheapest.area

        if (requireElevator) {
            val f = onsale.filter { it.elevator != false }
            if (f.isEmpty())
                return MatchResult(budget = budget, verdict = "无电梯房源",
                    advice = "在售房源均无电梯，与需求不符。", minPrice = minP, minArea = minA)
            onsale = f
        }

        val aff = onsale.filter { it.price <= budget * 1.05 }.sortedBy { it.price }
        if (aff.isEmpty()) {
            return MatchResult(
                budget = budget, verdict = "预算不足",
                advice = "最低在售 ${cheapest.area.toInt()}㎡ / ${cheapest.price.toInt()}万，" +
                        "超出预算 ${(cheapest.price - budget).toInt()} 万。最小户型约 ${onsale.minOf { it.area }.toInt()}㎡。",
                shortfall = ((cheapest.price - budget) * 10).roundToInt() / 10.0,
                minPrice = minP, minArea = minA)
        }

        val best = aff.first()
        val ht = houseTypeOf(best, c)
        val (line, bkt) = safetyLine(budget, ht)
        val gap = ((r.boardScore - line) * 10).roundToInt() / 10.0
        val (v, adv) = verdictOf(gap)

        return MatchResult(
            budget = budget, houseType = ht, safetyLine = line, gap = gap,
            verdict = v, advice = adv, matched = aff,
            minPrice = minP, minArea = minA, bucketName = "${bkt.key}档「${bkt.name}」")
    }
}
