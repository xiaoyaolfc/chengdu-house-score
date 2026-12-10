# 成都买房打分 · Windows 桌面版

输入小区名和预算，联网抓贝壳真实在售房源，按 10 维度打分。

这是 [原 Android 版](../README.md) 的 Windows 移植版。**评分规则与原版完全一致**，
只把「WebView 抓取」换成「Playwright 驱动真实 Chrome」，界面从 Activity 换成浏览器页面。

---

## 快速开始

### 1. 环境准备

需要 **Python 3.11+**（已在 3.14 上验证）和 **Google Chrome**。

```bash
# 双击 start.bat 会自动做这一步，或手动执行：
python -m venv .venv
.venv\Scripts\pip install -r requirements.txt
```

### 2. 登录贝壳（只需一次）

```bash
# 双击 login.bat
.venv\Scripts\python login.py
```

会弹出一个真实 Chrome 窗口，用手机号完成登录，然后回命令行按 **Enter**。
登录态保存到 `.data\ke_state.json`，之后长期复用（约 1 个月过期，失效时重跑一次即可）。

> **为什么必须登录**：贝壳对小区/板块/房源页做了导航级风控。未登录时任何通道
> （curl、HTTP、页内 fetch、无头浏览器）都会被 302 到 `clogin.ke.com`。
> 只有浏览器登录态 + 独立请求通道才能拿到数据。

### 3. 启动网页

```bash
# 双击 start.bat
.venv\Scripts\python app.py
```

浏览器打开 <http://127.0.0.1:8848>

### 4. 填高德 Key（可选，但强烈建议）

不填也能用，但「学区/交通/商业/生态/医疗/产业」这 6 项会回退到规则推算，
板块分精度大幅下降。

在页面「高德 Key」处粘贴，或写进 `config.toml`：

```toml
[amap]
key = "你的32位Key"
```

申请步骤：<https://console.amap.com> → 个人实名认证（免费，5 万次/月）
→ 创建应用 → 添加 Key → **服务平台必须选「Web服务」**（不是 Android、不是 JS API）。

每查一个小区消耗 6 次请求。

---

## 命令行版

不想开网页时直接用 CLI：

```bash
.venv\Scripts\python cli.py 瑞雪港湾 --budget 100
.venv\Scripts\python cli.py 蓝岸丽景 --budget 100 --elevator
.venv\Scripts\python cli.py --board 华阳A学区
.venv\Scripts\python cli.py --status
```

---

## 目录结构

```
desktop/
├── app.py                本地网页服务（FastAPI）
├── login.py              贝壳登录（跑一次）
├── cli.py                命令行版
├── start.bat / login.bat Windows 启动脚本
├── config.toml           高德 Key（首次保存时生成）
├── .data/                登录态（git 忽略）
│   └── ke_state.json
├── cdhouse/
│   ├── service.py        编排：抓取 → POI → 评分 → 报告
│   ├── core/
│   │   ├── models.py     Listing / Community
│   │   ├── rules.py      权重、11 档安全线、否决词  ← 改规则看这里
│   │   ├── boards.py     40 板块规划/产业配置      ← 改板块看这里
│   │   ├── scorer.py     评分引擎 + 硬校验 + 预算匹配
│   │   ├── parser.py     房源文本解析
│   │   ├── beike.py      贝壳抓取（Playwright）    ← 贝壳改版看这里
│   │   └── amap.py       高德 POI
├── templates/index.html
└── static/               样式与脚本
```

---

## 与原 Android 版的对应关系

| 原 Kotlin | 桌面版 Python | 说明 |
|---|---|---|
| `data/Repo.kt` | `core/rules.py` | 常量表，逐条照抄 |
| `data/BoardConfig.kt` | `core/boards.py` | 40 板块，逐条照抄 |
| `data/Repo.kt` 数据类 | `core/models.py` | `Listing` / `Community` |
| `logic/Scorer.kt` | `core/scorer.py` | 分档阈值完全一致 |
| `web/BeikeParser.kt` | `core/parser.py` | 正则全部复用 |
| `web/AMapClient.kt` | `core/amap.py` | 改成同步 requests |
| `web/BeikeWeb.kt` | `core/beike.py` | **唯一重写**，见下 |
| 6 个 Activity | `templates` + `static` | 浏览器页面 |
| `ResultActivity` 流程 | `service.analyze()` | 顺序与语义一致 |

### 抓取层为什么必须重写

原版靠 **Android WebView 的页内 `fetch`** 绕过导航风控。在 Windows 上的实测结论：

| 方案 | 结果 |
|---|---|
| curl / requests 直接请求 | ❌ 302 → clogin |
| 页内 `fetch`（原生引用） | ❌ `keRiskControl.js` 劫持 `window.fetch`，直接抛 Failed to fetch |
| `page.goto()` 导航 | ❌ 302 → clogin |
| **`context.request.get()`** | ✅ 复用浏览器 cookie，走独立网络栈，不受页面 JS 钩子影响 |

所以桌面版用 `context.request`。这是唯一稳定通道，也是与原版最本质的差异。

---

## 抓不到数据怎么办

| 现象 | 原因 | 处理 |
|---|---|---|
| 「被重定向到登录页」 | 登录态过期（约 1 个月） | 重跑 `login.py` |
| 「触发验证码风控」 | 请求过于频繁 | 等几分钟；或在无头=false 的浏览器里手动过一次验证 |
| 「小区搜索无结果」 | 贝壳改了 DOM 结构 | 看错误里的「类名=[...]」诊断，更新 `beike.py` 的选择器 |
| POI 全部回退 | 高德 Key 无效/配额用尽 | 页面「高德 Key」处重新保存并测试 |

贝壳改版时通常只需改 `core/beike.py` 里的 `_parse_listings_html` / `_parse_xiaoqu_html`
的选择器，评分逻辑完全不受影响。

---

## 免责

数据来自公开页面，仅供个人研究学习。高德个人认证 Key 不可用于商业用途。
房源 1–3 个月即失效，签约前必须重新核验。板块分是同批横向比较，不是市场共识估值。
