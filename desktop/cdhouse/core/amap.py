"""高德 POI 实测客户端。与 Android 版 web/AMapClient.kt 一一对应。

用途：为板块分提供真实配套数据
配额：个人认证 5万次/月；QPS 限制 3
每次查询 = 1 次地理编码 + 6 次周边搜索

与 Android 版的差异：
  - 去掉 Handler / Thread / 回调，改成同步 requests
  - 去掉 380ms 节流（requests 本身串行，且保留简单限速）
"""

from __future__ import annotations

import time
from dataclasses import dataclass
from typing import Dict, Optional, Tuple
from urllib.parse import quote

import requests

# 高德 POI 分类码
TP_METRO = "150500"      # 地铁站
TP_MALL = "060100"       # 购物中心
TP_PARK = "110101"       # 公园
TP_HOSPITAL = "090100"   # 综合医院
TP_SCHOOL = "141300"     # 小学
TP_COMPANY = "170000"    # 公司企业

MIN_INTERVAL_MS = 380


@dataclass
class PoiStats:
    located: bool = False
    lng: float = 0.0
    lat: float = 0.0
    metro_count: int = 0
    nearest_metro_m: int = -1
    nearest_metro_name: str = ""
    mall_count: int = 0
    park_count: int = 0
    hospital_count: int = 0
    school_count: int = 0
    company_count: int = 0
    error: str = ""


class AMapClient:
    def __init__(self, key: str = ""):
        self.key = (key or "").strip()
        self._cache: Dict[str, PoiStats] = {}
        self._last_at = 0.0
        self._session = requests.Session()
        self._session.headers.update({"User-Agent": "CDHouse-Desktop/1.0"})

    # ────────── 基础 ──────────

    def _throttle(self) -> None:
        wait = MIN_INTERVAL_MS / 1000 - (time.time() - self._last_at)
        if wait > 0:
            time.sleep(wait)
        self._last_at = time.time()

    def _get(self, url: str) -> Optional[str]:
        self._throttle()
        try:
            r = self._session.get(url, timeout=12)
            return r.text
        except Exception:
            return None

    @staticmethod
    def _parse_loc(s: str) -> Optional[Tuple[float, float]]:
        p = s.split(",")
        if len(p) != 2:
            return None
        try:
            return float(p[0]), float(p[1])
        except ValueError:
            return None

    def _locate(self, name: str, district: str) -> Optional[Tuple[float, float]]:
        kw = quote(name, safe="")
        city = quote(district if district else "成都", safe="")

        # 1) POI 关键字搜索（更准，能直接命中住宅区）
        u1 = (f"https://restapi.amap.com/v3/place/text?keywords={kw}&city={city}"
              f"&types=120000&offset=1&page=1&key={self.key}")
        body = self._get(u1)
        if body:
            try:
                o = __import__("json").loads(body)
                if o.get("status") == "1":
                    pois = o.get("pois") or []
                    if pois:
                        loc = self._parse_loc(pois[0].get("location", ""))
                        if loc:
                            return loc
            except Exception:
                pass

        # 2) 兜底：地理编码
        u2 = (f"https://restapi.amap.com/v3/geocode/geo?address={kw}"
              f"&city={city}&key={self.key}")
        body = self._get(u2)
        if body:
            try:
                o = __import__("json").loads(body)
                if o.get("status") == "1":
                    geos = o.get("geocodes") or []
                    if geos:
                        loc = self._parse_loc(geos[0].get("location", ""))
                        if loc:
                            return loc
            except Exception:
                pass
        return None

    def _around(self, lng: float, lat: float, types: str,
                radius: int = 3000) -> Tuple[int, int, str]:
        u = (f"https://restapi.amap.com/v3/place/around?location={lng},{lat}"
             f"&radius={radius}&types={types}&offset=1&page=1&extensions=base&key={self.key}")
        body = self._get(u)
        if not body:
            return 0, -1, ""
        try:
            o = __import__("json").loads(body)
            if o.get("status") != "1":
                return 0, -1, ""
            try:
                count = int(o.get("count") or 0)
            except (TypeError, ValueError):
                count = 0
            nearest, nearest_name = -1, ""
            pois = o.get("pois") or []
            if pois:
                p0 = pois[0]
                nearest_name = p0.get("name", "")
                try:
                    nearest = int(p0.get("distance") or -1)
                except (TypeError, ValueError):
                    nearest = -1
            return count, nearest, nearest_name
        except Exception:
            return 0, -1, ""

    # ────────── 对外 ──────────

    def fetch_poi(self, name: str, district: str = "") -> PoiStats:
        if not self.key:
            return PoiStats(located=False, error="未设置高德 Key（板块分将回退到规则推算）")

        ck = f"{name}|{district}"
        if ck in self._cache:
            return self._cache[ck]

        loc = self._locate(name, district)
        if loc is None:
            r = PoiStats(located=False, error="高德未定位到该小区")
            self._cache[ck] = r
            return r

        lng, lat = loc
        metro = self._around(lng, lat, TP_METRO)
        mall = self._around(lng, lat, TP_MALL)
        park = self._around(lng, lat, TP_PARK)
        hosp = self._around(lng, lat, TP_HOSPITAL)
        school = self._around(lng, lat, TP_SCHOOL)
        company = self._around(lng, lat, TP_COMPANY)

        r = PoiStats(
            located=True, lng=lng, lat=lat,
            metro_count=metro[0], nearest_metro_m=metro[1], nearest_metro_name=metro[2],
            mall_count=mall[0], park_count=park[0], hospital_count=hosp[0],
            school_count=school[0], company_count=company[0],
        )
        self._cache[ck] = r
        return r

    def test_key(self) -> PoiStats:
        """设置页测试用：查一个已知地点。"""
        return self.fetch_poi("天府广场", "")
