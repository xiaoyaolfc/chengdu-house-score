"""评分规则常量。与 Android 版 data/Repo.kt 一一对应。

所有阈值、权重、安全线都从这里读，改规则只改这个文件。
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import List, Tuple

# ══════════ 10 维度权重 ══════════
DIMS: List[Tuple[str, int]] = [
    ("学区", 20), ("交通", 20), ("商业", 10), ("生态", 10), ("界面", 10),
    ("规划", 10), ("产业", 10), ("流通性", 5), ("医疗", 5), ("不利因素", -20),
]


@dataclass(frozen=True)
class Bucket:
    key: str
    name: str
    lo: float
    hi: float
    base: float


# 预算档 → 基准安全线
BUCKETS: List[Bucket] = [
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
    Bucket("K", "超豪", 1200.0, 999999.0, 92.0),
]


def adjust_of(house_type: str) -> int:
    """房型微调：差房子 +5 / 正常 0 / 好房子 −5。"""
    return {"差房子": 5, "好房子": -5}.get(house_type, 0)


@dataclass(frozen=True)
class Verdict:
    min: float
    verdict: str
    advice: str


VERDICTS: List[Verdict] = [
    Verdict(5.0, "价位偏低估", "价位低于板块承载力，优先考察；但产品分仍需过关，并排查房源硬伤"),
    Verdict(2.0, "价位匹配偏优", "价位与板块相称且有余量，可正常谈价，重点比产品"),
    Verdict(-2.0, "价位匹配", "价格合理，胜负在产品与物业，别为板块多付"),
    Verdict(-5.0, "轻微溢价", "为板块多付了一点，可买但要求产品无短板"),
    Verdict(-10.0, "明显溢价", "需强理由：稀缺景观/学区确定性/独家产品力，否则换标的"),
    Verdict(-999.0, "不匹配", "价格远超板块承载力，非长期自住不建议"),
]

# 产权否决关键词
NON_RESIDENTIAL = [
    "安置房", "动迁", "统建", "经适房", "经济适用房",
    "商住", "商办", "40年", "50年", "小产权", "集体土地",
]

# 硬否决关键词
VETO_KEYWORDS = [
    "垃圾焚烧", "垃圾中转", "危废", "化工园", "化工厂",
    "烂尾", "停工", "采空区", "地质灾害", "填埋场",
]

# 贝壳成都行政区（用于从列表文本里识别行政区）
DISTRICTS = [
    "锦江区", "青羊区", "武侯区", "成华区", "金牛区",
    "高新区", "天府新区", "双流区", "温江区", "郫都区",
    "龙泉驿区", "新都区", "青白江区", "新津区",
    "都江堰市", "彭州市", "简阳市", "崇州市",
    "大邑县", "金堂县", "邛崃市", "蒲江县",
]

# 贝壳板块 slug 映射（与 BoardActivity.slugOf 一致）
BOARD_SLUGS = {
    "金融城": "jinrongcheng",
    "大源": "dayuanbaolixinyu",
    "新川": "xinchuanbei",
    "中和": "zhonghefuhedong",
    "攀成钢": "panchenggang",
    "三圣乡": "sanshengxiang",
    "金沙": "jinsha",
    "光华": "guanghuapaoxiao",
    "桐梓林": "tongzilin",
    "红牌楼": "hongpailou",
    "建设路": "jianshelu",
    "龙潭寺": "longtansi",
    "驷马桥": "simaqiao",
    "茶店子": "chadianzi",
    "国宾": "guobin",
    "麓湖": "luhushengtaicheng",
    "华阳A学区": "huayang",
    "温江老城": "wenjianglaocheng",
    "郫都犀浦": "xipu",
    "龙泉驿城区": "longquanyichengqu",
    "龙泉驿大面": "damian",
    "新都大丰": "dafeng",
    "新都城区": "xinduchengqu",
    "青白江": "qingbaijiangqu",
    "新津": "xinjinqu",
    "都江堰": "doujiangyanshi",
    "双流东升": "shuangliuqu",
    "双流协和": "huayang",
    "双流空港": "shuangliuqu",
    "温江光华": "wenjiangqu",
    "郫都城区": "pidouqu",
}

# 主界面板块选择列表（与 MainActivity.showBoardPicker 一致）
BOARD_PICKER = [
    "华阳A学区", "金融城", "大源", "新川", "中和", "攀成钢", "三圣乡",
    "金沙", "光华", "桐梓林", "红牌楼", "建设路", "二仙桥", "龙潭寺",
    "茶店子", "国宾", "驷马桥", "麓湖", "双流协和", "双流东升", "双流空港",
    "龙泉驿城区", "龙泉驿大面", "温江光华", "温江老城", "新都城区",
    "新都大丰", "郫都犀浦", "郫都城区", "青白江", "新津", "都江堰",
]
