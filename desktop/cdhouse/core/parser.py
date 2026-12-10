"""贝壳数据解析。与 Android 版 web/BeikeParser.kt 一一对应。

输入：浏览器内 fetch + DOMParser 提取出的 JSON 列表
输出：Listing 列表
"""

from __future__ import annotations

import re
from typing import Dict, List

from .models import Community, Listing

_AREA_PATTERNS = [
    re.compile(r"(\d+(?:\.\d+)?)\s*平米"),
    re.compile(r"(\d+(?:\.\d+)?)\s*㎡"),
]
_ROOMS_RE = re.compile(r"(\d室\d厅(?:\d卫)?)")
_FLOOR_RE = re.compile(r"(低楼层|中楼层|高楼层|顶层|底层|地下室)\s*\(?共?\s*(\d+)\s*层\)?")

_NON_RESIDENTIAL = [
    "车位", "车库", "储藏室", "商铺", "写字楼",
    "厂房", "仓库", "纯办公", "酒店",
]


def _is_non_residential(title: str, info: str) -> bool:
    hay = f"{title} {info}"
    if any(k in hay for k in _NON_RESIDENTIAL):
        return True
    if "1室0厅" in info:
        m = _AREA_PATTERNS[0].search(info)
        if m:
            a = float(m.group(1))
            if a < 45:
                return True
    return False


def parse_listings(rows: List[Dict], community_name: str = "") -> List[Listing]:
    """解析房源列表。

    注意：抓的是「该小区筛选页」，理论上都是本小区房源，
    因此不做严格的小区名过滤（否则会因名称差异全部丢弃）。
    但会过滤车位、储藏室等非住宅。
    """
    out: List[Listing] = []
    for o in rows or []:
        title = (o.get("title") or "").strip()
        info = (o.get("info") or "").strip()
        pos = (o.get("pos") or "").strip()
        price_str = (o.get("price") or "").replace(",", "").strip()

        if not title and not info:
            continue
        if _is_non_residential(title, info):
            continue

        # 面积
        hay = f"{info} {title}"
        area = None
        for pat in _AREA_PATTERNS:
            m = pat.search(hay)
            if m:
                area = float(m.group(1))
                break
        if area is None:
            continue

        # 总价
        try:
            price = float(price_str)
        except (TypeError, ValueError):
            continue
        if area < 20 or price < 10:
            continue

        rooms_m = _ROOMS_RE.search(info)
        rooms = rooms_m.group(1) if rooms_m else ""

        floor_m = _FLOOR_RE.search(f"{info} {pos}")
        floor = floor_m.group(1) if floor_m else ""
        tf = int(floor_m.group(2)) if floor_m else None

        if "有电梯" in info:
            elev: bool | None = True
        elif "无电梯" in info:
            elev = False
        else:
            elev = None

        out.append(Listing(
            area=area, price=price, rooms=rooms, floor=floor,
            total_floors=tf, elevator=elev,
            title=title[:60], source="贝壳", url=o.get("href") or "",
        ))

    # distinctBy { "%.1f" 面积 _ 价格 }
    seen = set()
    uniq: List[Listing] = []
    for x in out:
        key = f"{x.area:.1f}_{x.price}"
        if key in seen:
            continue
        seen.add(key)
        uniq.append(x)
    return uniq


def enrich_from_detail(c: Community, body: str) -> Community:
    """从小区详情页正文解析均价/年代/容积率等。"""
    avg, year, far = c.avg_price, c.year, c.far
    households, fee, build_type = c.households, c.property_fee, c.build_type

    m = re.search(r"(\d{4,5})\s*元/[㎡平]", body)
    if m:
        avg = float(m.group(1))
    m = re.search(r"建筑年代[^\d]{0,6}(\d{4})", body)
    if m:
        year = int(m.group(1))
    m = re.search(r"容积率[^\d]{0,6}(\d+(?:\.\d+)?)", body)
    if m:
        far = float(m.group(1))
    m = re.search(r"房屋总数[^\d]{0,6}(\d+)", body)
    if m:
        households = int(m.group(1))
    m = re.search(r"物业费[^\d]{0,8}(\d+(?:\.\d+)?)", body)
    if m:
        fee = float(m.group(1))
    for t in ("板塔结合", "塔板结合", "板楼", "塔楼", "多层", "小高层", "高层"):
        if t in body:
            build_type = t
            break

    return Community(
        **{**c.__dict__,
           "avg_price": avg, "year": year, "far": far,
           "households": households, "property_fee": fee, "build_type": build_type}
    )


# ══════════ 列表页文本提取（对应 ResultActivity.pickBoard / pickDistrict / pickId） ══════════

_BOARD_RE = re.compile(r"[\u4e00-\u9fa5]{2,6}(?:区|新区|市|县)\s+([\u4e00-\u9fa5A-Za-z0-9]{2,12})")
_ID_RE = re.compile(r"/xiaoqu/(\d+)")


def pick_board(rows: List[Dict]) -> str:
    """从贝壳列表文本提取商圈名。格式如「双流区 华阳 / 2016年 / 板楼」"""
    for o in rows or []:
        full = o.get("full") or ""
        if not full:
            continue
        m = _BOARD_RE.search(full)
        if m:
            return m.group(1).strip()
    return ""


def pick_district(rows: List[Dict], target: str = "") -> str:
    from .rules import DISTRICTS
    for o in rows or []:
        full = o.get("full") or ""
        if not full:
            continue
        for d in DISTRICTS:
            if d in full:
                return d
    return ""


def pick_id(rows: List[Dict], target: str) -> str | None:
    exact = None
    first = None
    for o in rows or []:
        m = _ID_RE.search(o.get("href") or "")
        if not m:
            continue
        cid = m.group(1)
        if first is None:
            first = cid
        name = o.get("name") or ""
        if name == target:
            exact = cid
            break
        if exact is None and target and target in name:
            exact = cid
    return exact or first
