"""评分引擎。与 Android 版 logic/Scorer.kt 一一对应（含 Gatekeeper / Matcher）。

板块分 10 维度中，以下 5 项由高德 POI 真实数据计算：
  交通（最近地铁距离）、商业（3km 商场数）、生态（3km 公园数）、
  医疗（3km 医院数）、学区（3km 小学数）
其余 5 项依据贝壳小区档案 + 片区属性。
"""

from __future__ import annotations

import math
import re
from dataclasses import dataclass, field
from typing import List, Optional, Tuple

from . import boards, rules
from .models import Community, Listing


@dataclass
class ScoreItem:
    name: str
    weight: float
    score: float
    reason: str


@dataclass
class ScoreResult:
    board_score: float = 0.0
    board_items: List[ScoreItem] = field(default_factory=list)
    board_grade: str = ""
    product_score: float = 0.0
    product_items: List[ScoreItem] = field(default_factory=list)
    board_key: str = ""
    confidence: str = "D"
    poi_applied: bool = False


@dataclass
class MatchResult:
    budget: float = 0.0
    house_type: str = "正常房子"
    safety_line: float = 0.0
    gap: float = 0.0
    verdict: str = ""
    advice: str = ""
    matched: List[Listing] = field(default_factory=list)
    shortfall: Optional[float] = None
    min_price: Optional[float] = None
    min_area: Optional[float] = None
    bucket_name: str = ""


def _round1(x: float) -> float:
    """Kotlin 的 (x*10).roundToInt()/10.0"""
    return math.floor(x * 10 + 0.5) / 10.0


def _round_int(x: float) -> int:
    return int(math.floor(x + 0.5))


# ══════════════════ 板块分 ══════════════════

def board_score(c: Community, poi) -> Tuple[float, List[ScoreItem], str]:
    items: List[ScoreItem] = []
    has_poi = poi is not None and getattr(poi, "located", False)

    # ═══ 1. 学区（20）═══
    if has_poi:
        n = poi.school_count
        edu = 18.0 if n >= 25 else 16.0 if n >= 18 else 14.0 if n >= 12 \
            else 12.0 if n >= 8 else 10.0 if n >= 4 else 8.0
        edu_reason = f"3km 内小学 {n} 所"
    else:
        if "锦江" in c.district or "青羊" in c.district:
            edu = 15.0
        elif "高新" in c.district or "天府新区" in c.district:
            edu = 13.0
        else:
            edu = 11.0
        edu_reason = f"{c.district}（未取到 POI 数据）"
    items.append(ScoreItem("学区", 20.0, edu, edu_reason))

    # ═══ 2. 交通（20）═══
    if has_poi and poi.nearest_metro_m >= 0:
        dist = poi.nearest_metro_m
    else:
        dist = c.dist_metro if c.dist_metro is not None else 3000
    traf = 19.0 if dist <= 300 else 18.0 if dist <= 500 else 17.0 if dist <= 800 \
        else 16.0 if dist <= 1200 else 14.0 if dist <= 1600 else 12.0 if dist <= 2500 else 9.0
    if has_poi and poi.nearest_metro_name:
        metro_name = poi.nearest_metro_name
    else:
        metro_name = c.metro_name or "地铁"
    if has_poi and poi.nearest_metro_m >= 0:
        traf_reason = f"最近 {metro_name} 约 {dist}m"
    else:
        traf_reason = f"距地铁约 {dist}m（未取到 POI）"
    items.append(ScoreItem("交通", 20.0, traf, traf_reason))

    # ═══ 3. 商业（10）═══
    if has_poi:
        n = poi.mall_count
        biz = 10.0 if n >= 30 else 9.0 if n >= 20 else 8.0 if n >= 12 \
            else 6.5 if n >= 6 else 5.0 if n >= 2 else 3.5
        biz_reason = f"3km 内购物中心 {n} 个"
    else:
        biz, biz_reason = 5.0, "未取到 POI 数据"
    items.append(ScoreItem("商业", 10.0, biz, biz_reason))

    # ═══ 4. 生态（10）═══
    if has_poi:
        n = poi.park_count
        eco = 9.5 if n >= 30 else 8.5 if n >= 20 else 7.5 if n >= 12 \
            else 6.5 if n >= 6 else 5.5 if n >= 2 else 4.0
        eco_reason = f"3km 内公园 {n} 个"
    else:
        eco, eco_reason = 5.0, "未取到 POI 数据"
    items.append(ScoreItem("生态", 10.0, eco, eco_reason))

    # ═══ 5. 界面（10）═══
    y = c.year or 0
    face = 8.0 if y >= 2018 else 7.0 if y >= 2014 else 6.0 if y >= 2010 \
        else 5.0 if y >= 2005 else 4.0
    items.append(ScoreItem("界面", 10.0, face, f"{c.year if c.year is not None else '—'} 年"))

    # ═══ 6+7. 规划 + 产业 ═══
    cfg = boards.find(c.board)
    if cfg is not None:
        _, v = cfg
        items.append(ScoreItem("规划", 10.0, v.plan, v.plan_why))
        items.append(ScoreItem("产业", 10.0, v.industry, v.industry_why))
    else:
        if has_poi and poi.company_count >= 0:
            n = poi.company_count
            ind = 9.0 if n >= 800 else 7.5 if n >= 500 else 6.5 if n >= 300 \
                else 5.5 if n >= 150 else 4.5 if n >= 60 else 3.5
            items.append(ScoreItem("产业", 10.0, ind, f"3km 内企业 {n} 家"))
        else:
            items.append(ScoreItem("产业", 10.0, 4.0, "无产业数据，按中低位"))
        items.append(ScoreItem("规划", 10.0, 5.0, "该板块未收录规划配置，按中位"))

    # ═══ 8. 流通性（5）═══
    n = len(c.onsale)
    liq = 5.0 if n >= 20 else 4.0 if n >= 10 else 3.0 if n >= 4 else 2.0 if n >= 1 else 1.0
    items.append(ScoreItem("流通性", 5.0, liq, f"在售 {n} 套"))

    # ═══ 9. 医疗（5）═══
    if has_poi:
        n2 = poi.hospital_count
        med = 5.0 if n2 >= 25 else 4.5 if n2 >= 15 else 4.0 if n2 >= 8 \
            else 3.0 if n2 >= 3 else 2.0
        med_reason = f"3km 内医院 {n2} 家"
    else:
        med, med_reason = 3.0, "未取到 POI 数据"
    items.append(ScoreItem("医疗", 5.0, med, med_reason))

    # ═══ 10. 不利因素（−20）═══
    bad = -4.0
    nt = " ".join(c.notes)
    if "噪音" in nt or "临街" in nt:
        bad -= 2
    if (c.far or 0.0) >= 4.0:
        bad -= 1
    if dist > 2000:
        bad -= 2
    bad = max(-20.0, min(0.0, bad))
    items.append(ScoreItem("不利因素", -20.0, bad, f"已扣 {-bad:g} 分"))

    total = max(0.0, min(100.0, sum(i.score for i in items)))
    return _round1(total), items, c.board


def grade_board(s: float) -> str:
    if s >= 90:
        return "顶级"
    if s >= 80:
        return "强"
    if s >= 70:
        return "良"
    if s >= 60:
        return "及格"
    if s >= 50:
        return "边缘"
    return "不推荐"


# ══════════════════ 产品分 ══════════════════

def _mk(name: str, pair: Tuple[float, str]) -> ScoreItem:
    return ScoreItem(name, 10.0, pair[0], pair[1])


def _p_year(y: Optional[int]) -> Tuple[float, str]:
    if y is None:
        return 5.0, "楼龄未知"
    if y >= 2018:
        return 9.0, f"{y}年，次新"
    if y >= 2014:
        return 8.0, f"{y}年，较新"
    if y >= 2010:
        return 7.0, f"{y} 年"
    if y >= 2005:
        return 5.0, f"{y}年，偏老"
    return 3.0, f"{y}年，楼龄长"


def _p_density(f: Optional[float]) -> Tuple[float, str]:
    if f is None:
        return 5.0, "容积率未知"
    if f <= 1.6:
        return 9.0, f"容积率{f:g}，低密"
    if f <= 2.2:
        return 8.0, f"容积率{f:g}"
    if f <= 2.6:
        return 7.0, f"容积率{f:g}"
    if f <= 3.0:
        return 5.0, f"容积率{f:g}"
    if f <= 3.5:
        return 4.0, f"容积率{f:g}"
    if f <= 4.0:
        return 3.0, f"容积率{f:g}，偏高"
    return 1.0, f"容积率{f:g}，很高"


def _p_form(t: str, f: Optional[float]) -> Tuple[float, str]:
    far = f if f is not None else 99.0
    if "板楼" in t and far <= 2.4:
        return 9.0, f"{t} + 低容积率"
    if "板楼" in t:
        return 8.0, f"{t}，采光通风好"
    if "板塔" in t or "塔板" in t:
        return 6.0, f"{t}，混合"
    if "塔楼" in t:
        return 3.0, f"{t}，通透性差"
    if "多层" in t:
        return 6.0, t
    return 5.0, t if t else "形态未知"


def _p_property(fee: Optional[float], mgr: str) -> Tuple[float, str]:
    if "自管" in mgr:
        return 4.0, f"{mgr}，无专业物业"
    if fee is None:
        return 5.0, "物业费未知"
    if fee >= 2.5:
        return 8.0, f"物业费{fee:g} 元"
    if fee >= 1.5:
        return 7.0, f"物业费{fee:g} 元"
    if fee >= 0.8:
        return 5.0, f"物业费{fee:g} 元"
    return 3.0, f"物业费{fee:g} 元，偏低"


def _p_layout(area_min: Optional[float], bt: str) -> Tuple[float, str]:
    if area_min is None:
        return 6.0, "户型面积未知"
    if "板楼" in bt:
        return 8.0, f"板楼，最小{int(area_min)}㎡"
    if area_min >= 130:
        return 7.0, f"最小{int(area_min)}㎡，改善型"
    return 6.0, f"最小{int(area_min)}㎡"


def _p_scale(h: Optional[int]) -> Tuple[float, str]:
    if h is None:
        return 5.0, "户数未知"
    if h < 100:
        return 4.0, f"{h} 户，小体量"
    if h < 400:
        return 5.0, f"{h} 户"
    if h < 1200:
        return 6.0, f"{h} 户，规模适中"
    return 5.0, f"{h} 户，大盘"


def _p_parking(c: Community) -> Tuple[float, str]:
    n = " ".join(c.notes)
    if "人车分流" in n and "未人车分流" not in n:
        return 5.0, "人车分流"
    if "未人车分流" in n or "无人车分流" in n:
        return 3.0, "未人车分流"
    return 4.0, "停车信息未知"


def _p_interface(c: Community) -> Tuple[float, str]:
    if c.year is not None and c.year >= 2015:
        return 7.0, "楼龄新"
    if c.year is not None and c.year >= 2010:
        return 6.0, "界面中等"
    if c.year is not None and c.year >= 2005:
        return 5.0, "老城区界面"
    return 4.0, "老城界面"


def _p_liquidity(c: Community) -> Tuple[float, str]:
    n = len(c.onsale)
    if n >= 15:
        return 8.0, f"在售 {n} 套"
    if n >= 6:
        return 7.0, f"在售 {n} 套"
    if n >= 2:
        return 5.0, f"在售 {n} 套"
    if n == 1:
        return 3.0, "仅 1 套在售"
    return 2.0, "无在售房源"


def _p_defect(c: Community) -> Tuple[float, str]:
    s = 8.0
    r: List[str] = []
    n = " ".join(c.notes)
    if "噪音" in n:
        s -= 2
        r.append("噪音")
    if "未人车分流" in n or "无人车分流" in n:
        s -= 1
        r.append("无人车分流")
    if "综合体" in n:
        s -= 2
        r.append("综合体上盖")
    if (c.far or 0.0) >= 4.0:
        s -= 1
        r.append("超高容积率")
    if (c.dist_metro or 0) > 2000:
        s -= 2
        r.append("距站过远")
    s = max(0.0, min(10.0, s))
    return s, ("无明显硬伤" if not r else "硬伤：" + "、".join(r))


def product_score(c: Community) -> Tuple[float, List[ScoreItem]]:
    area_min = c.min_area()
    items = [
        _mk("楼龄", _p_year(c.year)),
        _mk("密度", _p_density(c.far)),
        _mk("形态", _p_form(c.build_type, c.far)),
        _mk("物业", _p_property(c.property_fee, c.manager)),
        _mk("户型", _p_layout(area_min, c.build_type)),
        _mk("规模", _p_scale(c.households)),
        _mk("停车", _p_parking(c)),
        _mk("界面", _p_interface(c)),
        _mk("流通", _p_liquidity(c)),
        _mk("硬伤", _p_defect(c)),
    ]
    return _round1(sum(i.score for i in items)), items


def score(c: Community, poi=None) -> ScoreResult:
    bs, bi, key = board_score(c, poi)
    ps, pi = product_score(c)
    if c.onsale and getattr(poi, "located", False):
        conf = "A"
    elif c.onsale:
        conf = "B"
    elif c.avg_price is not None or c.far is not None:
        conf = "C"
    else:
        conf = "D"
    return ScoreResult(
        board_score=bs, board_items=bi, board_grade=grade_board(bs),
        product_score=ps, product_items=pi, board_key=key,
        confidence=conf, poi_applied=getattr(poi, "located", False),
    )


# ══════════════════ 硬校验 ══════════════════

class Gatekeeper:
    RESIDENTIAL = "商品房"

    @dataclass
    class Verdict:
        pass_: bool
        level: str
        reason: str
        # 兼容 Kotlin 命名
        @property
        def passed(self) -> bool:
            return self.pass_

    @staticmethod
    def check_tenure(c: Community) -> Tuple[bool, str]:
        if c.tenure != Gatekeeper.RESIDENTIAL:
            return False, f"产权性质为「{c.tenure}」，非普通住宅"
        hay = " ".join(c.notes)
        if any(k in hay for k in ("矛盾", "需查证", "需核实")):
            return True, ""
        if any(k in hay for k in ("安置房", "动迁", "统建")):
            return False, "安置房/动迁房，权属受限"
        if any(k in hay for k in ("商住", "商办")):
            return False, "商住公寓：非住宅产权、商水商电"
        if any(k in hay for k in ("小产权", "集体土地")):
            return False, "小产权/集体土地"
        return True, ""

    @staticmethod
    def check_veto(c: Community) -> Tuple[bool, str]:
        hay = " ".join(c.notes + [c.name])
        for k in rules.VETO_KEYWORDS:
            if k in hay:
                return False, f"触发硬否决：{k}"
        return True, ""

    @staticmethod
    def check_elevator(c: Community, require: bool) -> Tuple[bool, str]:
        if not require:
            return True, ""
        if c.elevator is False:
            return False, "全小区无电梯"
        return True, ""

    @staticmethod
    def check_listings(c: Community) -> Tuple[bool, str]:
        if not c.listings:
            return False, "未取到在售房源（不做均价倒推）"
        if not c.onsale:
            return False, "仅有成交记录，无在售房源"
        return True, ""

    @staticmethod
    def gate(c: Community, require_elevator: bool) -> "Gatekeeper.Verdict":
        for ok, msg in (
            Gatekeeper.check_tenure(c),
            Gatekeeper.check_veto(c),
            Gatekeeper.check_elevator(c, require_elevator),
        ):
            if not ok:
                return Gatekeeper.Verdict(False, "reject", msg)
        ok, msg = Gatekeeper.check_listings(c)
        if not ok:
            return Gatekeeper.Verdict(False, "need_data", msg)
        return Gatekeeper.Verdict(True, "pass", "")


# ══════════════════ 预算匹配 ══════════════════

class Matcher:
    @staticmethod
    def bucket(budget: float) -> rules.Bucket:
        for b in rules.BUCKETS:
            if b.lo <= budget < b.hi:
                return b
        return rules.BUCKETS[-1]

    @staticmethod
    def house_type_of(l: Listing, c: Community) -> str:
        if l.elevator is False or c.elevator is False:
            return "差房子"
        far = c.far or 0.0
        if far >= 4.0:
            return "差房子"
        if 0.01 <= far <= 2.2 and ("板楼" in c.build_type or "洋房" in c.build_type):
            return "好房子"
        if (c.year or 0) >= 2015 and 0.01 <= far <= 3.2:
            return "好房子"
        if (c.year if c.year is not None else 9999) <= 2005:
            return "差房子"
        if far >= 3.8:
            return "差房子"
        return "正常房子"

    @staticmethod
    def safety_line(budget: float, house_type: str) -> Tuple[float, rules.Bucket]:
        b = Matcher.bucket(budget)
        adj = rules.adjust_of(house_type)
        return max(50.0, min(95.0, b.base + adj)), b

    @staticmethod
    def verdict_of(gap: float) -> Tuple[str, str]:
        for v in rules.VERDICTS:
            if gap >= v.min:
                return v.verdict, v.advice
        return rules.VERDICTS[-1].verdict, rules.VERDICTS[-1].advice

    @staticmethod
    def match(c: Community, r: ScoreResult, budget: float,
              require_elevator: bool) -> MatchResult:
        onsale = c.onsale
        if not onsale:
            return MatchResult(budget=budget, verdict="数据不足",
                               advice="未取到在售房源，无法判断可买面积。")

        cheapest = min(onsale, key=lambda x: x.price)
        min_p, min_a = cheapest.price, cheapest.area

        if require_elevator:
            f = [x for x in onsale if x.elevator is not False]
            if not f:
                return MatchResult(budget=budget, verdict="无电梯房源",
                                   advice="在售房源均无电梯，与需求不符。",
                                   min_price=min_p, min_area=min_a)
            onsale = f

        aff = sorted([x for x in onsale if x.price <= budget * 1.05], key=lambda x: x.price)
        if not aff:
            return MatchResult(
                budget=budget, verdict="预算不足",
                advice=f"最低在售 {int(cheapest.area)}㎡ / {int(cheapest.price)}万，"
                       f"超出预算 {int(cheapest.price - budget)} 万。"
                       f"最小户型约 {int(min(x.area for x in onsale))}㎡。",
                shortfall=_round1(cheapest.price - budget),
                min_price=min_p, min_area=min_a)

        best = aff[0]
        ht = Matcher.house_type_of(best, c)
        line, bkt = Matcher.safety_line(budget, ht)
        gap = _round1(r.board_score - line)
        v, adv = Matcher.verdict_of(gap)

        return MatchResult(
            budget=budget, house_type=ht, safety_line=line, gap=gap,
            verdict=v, advice=adv, matched=aff,
            min_price=min_p, min_area=min_a,
            bucket_name=f"{bkt.key}档「{bkt.name}」")
