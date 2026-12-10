"""业务编排层：把抓取 + POI + 评分串起来（对应 ResultActivity 的流程）。

Android 版流程：
  输入小区名 → 贝壳搜索拿 beike_id + 行政区 + 商圈名
            → WebView fetch 房源页 → 解析房源
            → 高德 6 次 POI 查询 → 评分 → 出报告

这里保持完全一致的顺序和语义。
"""

from __future__ import annotations

import os
import tomllib
from dataclasses import asdict, dataclass, field
from typing import Dict, List, Optional

from .core import parser, scorer
from .core.amap import AMapClient, PoiStats
from .core.beike import Beike, BeikeError
from .core.models import Community, Listing
from .core import rules

CONFIG_PATH = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                           "config.toml")


# ══════════ 配置 ══════════

def load_config() -> dict:
    if not os.path.exists(CONFIG_PATH):
        return {}
    with open(CONFIG_PATH, "rb") as f:
        return tomllib.load(f)


def save_config(cfg: dict) -> None:
    # tomllib 只读；写用简单手写（配置结构很浅）
    lines = []
    amap_key = (cfg.get("amap") or {}).get("key", "")
    lines.append("[amap]")
    lines.append(f'key = "{amap_key}"')
    with open(CONFIG_PATH, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def amap_key() -> str:
    return ((load_config().get("amap") or {}).get("key") or "").strip()


# ══════════ 报告结构 ══════════

@dataclass
class Report:
    ok: bool = False
    stage: str = ""                 # 失败阶段
    error: str = ""                 # 失败原因
    name: str = ""
    district: str = ""
    board: str = ""
    budget: float = 0.0
    # 门禁
    rejected: bool = False
    reject_reason: str = ""
    need_data: bool = False
    # 分数
    board_score: float = 0.0
    board_grade: str = ""
    board_items: List[dict] = field(default_factory=list)
    product_score: float = 0.0
    product_items: List[dict] = field(default_factory=list)
    confidence: str = "D"
    # 匹配
    verdict: str = ""
    advice: str = ""
    safety_line: float = 0.0
    gap: float = 0.0
    house_type: str = ""
    bucket_name: str = ""
    min_price: Optional[float] = None
    min_area: Optional[float] = None
    # 房源
    listings: List[dict] = field(default_factory=list)
    listings_total: int = 0
    matched: List[dict] = field(default_factory=list)
    matched_total: int = 0
    # 元信息
    avg_price: Optional[float] = None
    metro_info: str = ""
    map_url: str = ""
    poi_ok: bool = False
    poi_error: str = ""


def _listing_dict(l: Listing) -> dict:
    return {
        "area": round(l.area, 1),
        "price": round(l.price),
        "unit_price": round(l.unit_price),
        "rooms": l.rooms or "户型未知",
        "floor": l.floor,
        "total_floors": l.total_floors,
        "elevator": l.elevator,
        "title": l.title,
        "url": l.url,
    }


def _items_dict(items: List[scorer.ScoreItem]) -> List[dict]:
    return [
        {"name": i.name, "weight": i.weight, "score": i.score, "reason": i.reason}
        for i in items
    ]


# ══════════ 主流程 ══════════

def analyze(name: str, budget: float, need_elevator: bool = False,
            beike: Optional[Beike] = None, amap: Optional[AMapClient] = None,
            progress=None) -> Report:
    """查一个小区，返回完整报告。

    beike / amap 可传入共享实例（本地网页服务会这样做，避免每次重开浏览器）。
    """
    def note(msg: str) -> None:
        if progress:
            progress(msg)

    rep = Report(name=name, budget=budget)
    own_beike = beike is None

    try:
        if beike is None:
            beike = Beike(headless=True)
            beike.start()

        # ── 1. 搜索小区 ──
        note(f"正在搜索「{name}」…")
        try:
            rows = beike.search_xiaoqu(name)
        except BeikeError as e:
            rep.stage, rep.error = "搜索", str(e)
            return rep

        district = parser.pick_district(rows, name)
        board = parser.pick_board(rows)
        beike_id = parser.pick_id(rows, name)
        rep.district, rep.board = district, board

        if not beike_id:
            rep.stage = "搜索"
            rep.error = (f"贝壳上没搜到「{name}」。建议：① 检查名称是否准确 "
                         f"② 试试只输前两个字")
            return rep

        # ── 2. 抓房源 ──
        note("已定位，正在抓取在售房源…")
        try:
            raw = beike.listings_by_id(beike_id)
        except BeikeError as e:
            rep.stage, rep.error = "抓取房源", str(e)
            return rep

        listings = parser.parse_listings(raw, name)
        if not listings:
            rep.stage = "抓取房源"
            rep.error = f"「{name}」当前无在售房源（原始 {len(raw)} 条）"
            return rep

        community = Community(
            name=name, beike_id=beike_id, listings=listings,
            board=board, district=district,
            avg_price=sum(l.unit_price for l in listings) / len(listings),
        )

        # ── 3. 高德 POI ──
        note("实测周边配套中…")
        if amap is None:
            amap = AMapClient(amap_key())
        poi: PoiStats = amap.fetch_poi(name, district)
        rep.poi_ok = poi.located
        rep.poi_error = poi.error
        if poi.located:
            rep.map_url = (f"https://uri.amap.com/marker?position={poi.lng},{poi.lat}"
                           f"&name={name}&src=cdhouse&coordinate=gaode")

        # ── 4. 评分 ──
        note("计算评分…")
        sc = scorer.score(community, poi)
        rep.board_score = sc.board_score
        rep.board_grade = sc.board_grade
        rep.board_items = _items_dict(sc.board_items)
        rep.product_score = sc.product_score
        rep.product_items = _items_dict(sc.product_items)
        rep.confidence = sc.confidence
        rep.avg_price = community.avg_price

        if poi.located and poi.nearest_metro_m >= 0:
            rep.metro_info = f"距{poi.nearest_metro_name or '地铁'} {poi.nearest_metro_m}m"

        # ── 5. 门禁 ──
        g = scorer.Gatekeeper.gate(community, need_elevator)
        if not g.passed:
            if g.level == "reject":
                rep.rejected, rep.reject_reason = True, g.reason
            else:
                rep.need_data, rep.reject_reason = True, g.reason
            rep.ok = True
            return rep

        # ── 6. 预算匹配 ──
        mr = scorer.Matcher.match(community, sc, budget, need_elevator)
        rep.verdict = mr.verdict
        rep.advice = mr.advice
        rep.safety_line = mr.safety_line
        rep.gap = mr.gap
        rep.house_type = mr.house_type
        rep.bucket_name = mr.bucket_name
        rep.min_price = mr.min_price
        rep.min_area = mr.min_area
        rep.matched = [_listing_dict(x) for x in mr.matched[:8]]
        rep.matched_total = len(mr.matched)

        # ── 7. 房源列表（按价格升序）──
        onsale = sorted(community.onsale, key=lambda x: x.price)
        rep.listings = [_listing_dict(x) for x in onsale[:20]]
        rep.listings_total = len(onsale)
        rep.ok = True
        return rep

    except Exception as e:
        rep.stage, rep.error = "未知", f"{type(e).__name__}: {e}"
        return rep
    finally:
        if own_beike and beike is not None:
            beike.close()


def analyze_board(board_name: str, beike: Optional[Beike] = None) -> Dict:
    """板块浏览：抓该板块小区列表并逐个估分（对应 BoardActivity）。"""
    slug = rules.BOARD_SLUGS.get(board_name)
    if not slug:
        return {"ok": False, "error": "该板块暂不支持联网查询", "board": board_name}

    own = beike is None
    try:
        if beike is None:
            beike = Beike(headless=True)
            beike.start()
        try:
            rows = beike.board_communities(slug)
        except BeikeError as e:
            return {"ok": False, "error": str(e), "board": board_name}

        out = []
        for o in rows:
            nm = (o.get("name") or "").strip()
            if not nm:
                continue
            price = o.get("price") or ""
            full = o.get("full") or ""

            # 从列表文本提取建成年与地铁
            year = None
            import re
            m = re.search(r"(\d{4})-(\d{4})年", full)
            if m:
                year = int(m.group(2))
            else:
                m = re.search(r"(\d{4})年", full)
                if m:
                    year = int(m.group(1))
            metro = ""
            m = re.search(r"近地铁[\d]+号线([\u4e00-\u9fa5]{2,8}站)", full)
            if m:
                metro = m.group(1)

            c = Community(
                name=nm,
                avg_price=float(price) if price.replace(".", "").isdigit() else None,
                year=year, metro_name=metro,
                dist_metro=800 if metro else 2000,
            )
            try:
                r = scorer.score(c)
                s_ = r.board_score
                grade = r.board_grade
            except Exception:
                s_, grade = None, "—"
            out.append({
                "name": nm, "price": price, "href": o.get("href") or "",
                "score": s_, "grade": grade,
            })

        out.sort(key=lambda x: (x["score"] is None, -(x["score"] or 0)))
        return {"ok": True, "board": board_name, "items": out}
    finally:
        if own and beike is not None:
            beike.close()
