"""数据模型：与 Android 版 data/Repo.kt 中的 Listing / Community 一一对应。"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import List, Optional


@dataclass
class Listing:
    area: float
    price: float
    rooms: str = ""
    floor: str = ""
    total_floors: Optional[int] = None
    elevator: Optional[bool] = None
    title: str = ""
    source: str = ""
    is_deal: bool = False
    url: str = ""

    @property
    def unit_price(self) -> float:
        """单价 元/㎡。对应 Kotlin 的 Listing.unitPrice。"""
        return self.price * 10000 / self.area if self.area > 0 else 0.0


@dataclass
class Community:
    name: str
    aliases: List[str] = field(default_factory=list)
    district: str = ""
    board: str = ""
    address: str = ""
    year: Optional[int] = None
    far: Optional[float] = None
    green: Optional[float] = None
    households: Optional[int] = None
    property_fee: Optional[float] = None
    manager: str = ""
    build_type: str = ""
    tenure: str = "商品房"
    elevator: Optional[bool] = None
    elevator_partial: bool = False
    dist_metro: Optional[int] = None
    metro_name: str = ""
    avg_price: Optional[float] = None
    beike_id: str = ""
    notes: List[str] = field(default_factory=list)
    listings: List[Listing] = field(default_factory=list)

    @property
    def onsale(self) -> List[Listing]:
        return [x for x in self.listings if not x.is_deal]

    def min_listing(self) -> Optional[Listing]:
        if not self.onsale:
            return None
        return min(self.onsale, key=lambda x: x.price)

    def min_area(self) -> Optional[float]:
        if not self.onsale:
            return None
        return min(x.area for x in self.onsale)

    def affordable(self, budget: float, tol: float = 1.05) -> List[Listing]:
        out = [x for x in self.onsale if x.price <= budget * tol]
        return sorted(out, key=lambda x: x.price)
