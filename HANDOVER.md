# 项目交接文档

> 成都买房打分（CDHouse Score）· Android 二手房选筹工具
>
> 最后更新：2026-11-29

---

## 一、这个项目是什么

一个 Android App，输入小区名 + 预算，联网抓贝壳真实在售房源，按固定规则打分，输出三个分数和购买建议。

**为什么做**：市面上工具要么只给挂牌价，要么给「综合 8.2 分」这种看不懂的评分。这个工具只回答三个可验证的问题——板块值不值得、小区行不行、这个价合不合适。

**核心设计原则**：三个分数分开看，避免把「板块好」误读成「这套房该买」。

---

## 二、当前状态

| 项目 | 状态 |
|---|---|
| 代码 | 13 个 Kotlin 文件，2660 行 |
| 资源 | 16 个 XML 布局/样式 |
| 构建 | 通过，APK 4.87 MB |
| 签名 | v2 方案，已验证 |
| 测试 | 在 MuMu 模拟器（Android 12 x86_64）实机跑通 |
| 发布 | GitHub 公开仓库 + Release v1.0 |

**仓库地址**：https://github.com/z1148730232-max/chengdu-house-score

**已验证的功能**：
- 按板块查（华阳A学区 → 30 个小区 + 实时均价 + 评分）
- 按小区查（瑞雪港湾、凯莱丽景雅筑、和平路199号等）
- 贝壳登录态持久化
- 房源详情页内置浏览器打开（无需重登）
- 高德地图跳转
- 高德 Key 用户自填

---

## 三、技术架构

### 3.1 代码结构

```
app/src/main/java/com/cdhouse/score/
├── data/
│   ├── Repo.kt          116 行  评分规则常量（权重、11 档安全线、否决词）
│   ├── BoardConfig.kt   157 行  40 个板块的规划/产业人工配置
│   └── Settings.kt       24 行  高德 Key 存储（SharedPreferences）
├── logic/
│   └── Scorer.kt        474 行  评分引擎 + 硬校验 + 预算匹配
├── web/
│   ├── AMapClient.kt    202 行  高德 POI 客户端（限速、缓存、6 次请求/小区）
│   ├── BeikeWeb.kt      480 行  WebView fetch 抓取 + DOM 解析脚本
│   └── BeikeParser.kt   122 行  房源 JSON → Listing 对象
└── ui/
    ├── MainActivity.kt      124 行  输入页
    ├── ResultActivity.kt    456 行  评分报告页（最复杂）
    ├── BoardActivity.kt     190 行  板块浏览
    ├── LoginActivity.kt     102 行  贝壳登录
    ├── SettingsActivity.kt  104 行  高德 Key 配置
    └── WebViewActivity.kt   109 行  内置浏览器
```

### 3.2 技术栈

- Kotlin 1.9.23，AGP 8.4.0
- compileSdk 34 / minSdk 24 / targetSdk 34
- JDK 17
- 无第三方 UI 框架，仅 androidx + RecyclerView
- 依赖：`kotlinx-coroutines-android:1.7.3`

### 3.3 数据流

```
用户输入小区名
    ↓
[ResultActivity] 贝壳搜索 → 拿 beike_id + 行政区 + 商圈名
    ↓
[BeikeWeb] WebView 内 fetch 房源页 → 原始 HTML → DOMParser → 房源 JSON
    ↓
[AMapClient] 高德定位小区 → 6 次 POI 周边搜索（1 定位 + 5 类别）
    ↓
[Scorer] 板块分（10 维度）+ 产品分（10 项）
    ↓
[Matcher] 按预算取安全线 → 差值 → 结论
    ↓
[ResultActivity] 渲染报告
```

---

## 四、三个关键决策及其原因

### 4.1 为什么用 WebView fetch 而不是直接 HTTP

**问题**：贝壳对 `/ershoufang/c{id}/` 做了导航级风控。直接 `loadUrl()` 或 HTTP 请求一律 302 到 `clogin.ke.com`。

**试过但失败的方案**：
- curl 带完整 cookie → 跳登录页
- Playwright + storage_state → 跳登录页
- Playwright + stealth 补丁（抹掉 webdriver）→ 跳登录页
- 单独 HTTP 请求 → 跳登录页

**成功的方案**：在**已登录的 WebView 上下文里**用 `fetch`。

```javascript
fetch(url, {credentials: 'include'})
  .then(r => r.text())
  .then(html => {
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const lis = doc.querySelectorAll('.sellListContent li');
  })
```

走 XHR 通道，带完整 cookie，不触发导航风控。

**实测数据**：稳定拿到 204146 字节 HTML、31 个 `.sellListContent li`、30 个价格元素。

**注意**：`BeikeWeb.kt` 里有历史的 `fetchPage()`（用 loadUrl）和 `fetchAndParseListings()`（用 fetch）。**后者才是有效的**，前者保留但不要用。

### 4.2 为什么不用本地数据包

**早期版本**曾内置 49 个小区、45 个板块的 JSON。后来用户明确要求「不要离线版本，只要联网版」，全部删除。

**现在的原则**：零本地数据，装完即用，数据永不过期。

**代价**：没网不能用。用户接受这个代价。

### 4.3 为什么规划和产业是人工配置

**问题**：这两项无法用 POI 客观测量。

- 规划：控规、TOD、地铁规划分散在规划局公告，无结构化 API
- 产业：企业数量多 ≠ 产业能级高（批发市场周边能有几百家公司）

**方案**：A（POI 兜底）+ B（人工配置表）

```kotlin
val cfg = BoardConfig.find(c.board)
if (cfg != null) {
    // 人工配置命中，用配置的分数和依据
    规划 = cfg.plan; 产业 = cfg.industry
} else {
    // 未收录，产业用 POI 企业密度实测，规划按中位 5 分
}
```

---

## 五、评分体系完整规则

### 5.1 板块分（0-100）

| 维度 | 权重 | 数据来源 | 分档规则 |
|---|---|---|---|
| 学区 | 20 | 高德 3km 小学数 | 25+→18, 18+→16, 12+→14, 8+→12, 4+→10, else→8 |
| 交通 | 20 | 高德最近地铁距离 | ≤300→19, ≤500→18, ≤800→17, ≤1200→16, ≤1600→14, ≤2500→12, else→9 |
| 商业 | 10 | 高德 3km 购物中心数 | 30+→10, 20+→9, 12+→8, 6+→6.5, 2+→5, else→3.5 |
| 生态 | 10 | 高德 3km 公园数 | 30+→9.5, 20+→8.5, 12+→7.5, 6+→6.5, 2+→5.5, else→4 |
| 界面 | 10 | 贝壳建成年 | 2018+→8, 2014+→7, 2010+→6, 2005+→5, else→4 |
| 规划 | 10 | **人工配置** | 见 BoardConfig.kt |
| 产业 | 10 | **人工配置 / POI 兜底** | 800+→9, 500+→7.5, 300+→6.5, 150+→5.5, 60+→4.5, else→3.5 |
| 流通性 | 5 | 贝壳在售套数 | 20+→5, 10+→4, 4+→3, 1+→2, else→1 |
| 医疗 | 5 | 高德 3km 医院数 | 25+→5, 15+→4.5, 8+→4, 3+→3, else→2 |
| 不利因素 | −20 | 多因子 | 基准 −4，噪音/临街 −2，容积率≥4 −1，距站>2000m −2 |

**正向权重合计 = 100**（`Repo.kt` 里的 `dims` 常量，代码会校验）

**等级**：≥90 顶级 / ≥80 强 / ≥70 良 / ≥60 及格 / ≥50 边缘 / <50 不推荐

### 5.2 产品分（0-100）

10 项 × 10 分：楼龄、密度、形态、物业、户型、规模、停车、界面、流通、硬伤。

详见 `Scorer.kt` 的 `productScore()`。

### 5.3 安全线与差值

**11 档预算**（`Repo.kt` 的 `buckets`）：

| 档 | 预算区间 | 基准线 |
|---|---|---|
| A 刚需 | 0–120 万 | 55 |
| B 刚改 | 120–160 万 | 60 |
| C 首改 | 160–200 万 | 65 |
| D 改善 | 200–250 万 | 70 |
| E 改善+ | 250–300 万 | 75 |
| F 进阶 | 300–380 万 | 80 |
| G 高端 | 380–480 万 | 84 |
| H 高改 | 480–600 万 | 87 |
| I 豪宅 | 600–800 万 | 89 |
| J 顶豪 | 800–1200 万 | 91 |
| K 超豪 | 1200+ 万 | 92 |

**房型微调**：差房子 +5 / 正常 0 / 好房子 −5，结果 clamp 到 [50, 95]

**差值 = 板块分 − 安全线**

| 差值 | 结论 |
|---|---|
| ≥ +5 | 价位偏低估 |
| ≥ +2 | 价位匹配偏优 |
| ≥ −2 | 价位匹配 |
| ≥ −5 | 轻微溢价 |
| ≥ −10 | 明显溢价 |
| < −10 | 不匹配 |

**关键设计**：差值只跟板块分和预算有关，同预算档下所有小区相同。房子本身行不行，看产品分。

### 5.4 硬校验（出局条件）

`Gatekeeper.gate()` 按顺序检查，任一不通过就出局：

1. **产权**：安置房 / 商住 / 小产权 / 经适房 → reject
2. **硬否决**：垃圾焚烧、化工园、烂尾、采空区等关键词 → reject
3. **电梯**（用户开启时）：全小区无电梯 → reject
4. **房源**：无在售房源 → need_data（不出报告，但不算 reject）

---

## 六、第三方依赖与配额

### 6.1 贝壳（房源数据）

| 项目 | 说明 |
|---|---|
| 登录方式 | App 内 WebView 打开贝壳官网，用户手动手机号登录 |
| 登录态 | CookieManager 自动持久化，约 1 个月过期 |
| 数据抓取 | WebView 内 fetch + DOMParser |
| 失效风险 | 贝壳改 DOM 结构会断，需更新 `JS_LISTINGS` 选择器 |

**关键选择器**（`BeikeWeb.kt` 和 `ResultActivity.kt` 里各有一份）：
- 列表项：`.sellListContent li`
- 标题：`.title`
- 总价：`.totalPrice span`
- 信息：`.houseInfo`
- 位置：`.positionInfo`

### 6.2 高德（配套数据）

| 项目 | 说明 |
|---|---|
| 申请地址 | https://console.amap.com |
| 平台类型 | **必须选「Web服务」**（不是 Android、不是 JS API） |
| 配额 | 个人认证 5 万次/月（周边搜索） |
| QPS | 3（代码串行 380ms 限速） |
| 消耗 | 每小区 6 次（1 定位 + 5 周边） |
| 月容量 | ≈ 8333 个小区 |

**POI 类型码**（`AMapClient.kt`）：
```
150500  地铁站
060100  购物中心
110101  公园
090100  综合医院
141300  小学
170000  公司企业
```

**重要**：高德 Key 不写在代码里，用户自己填（`SettingsActivity`）。这样 APK 可以安全分享。

---

## 七、已知问题与技术债

### 7.1 高优先级

**① 高德 Key 失效无提示**

当前逻辑：Key 无效时 `PoiStats.error` 有值，但 UI 上只是回退到推算分数，用户不知道。

**建议**：检测到 `INVALID_USER_KEY` 时弹 Toast 提示去设置页。

**② 贝壳 DOM 结构变更风险**

所有选择器硬编码。贝壳改版会直接导致抓不到数据。

**建议**：加一层容错，比如匹配失败时尝试多个备选选择器。

**③ 搜索结果匹配不准**

`pickId()` 用 `Regex("/xiaoqu/(\\d+)")` 从 href 提 ID，`pickDistrict()` 从 full 文本匹配行政区。如果贝壳改 URL 格式就断。

### 7.2 中优先级

**④ 板块名提取依赖正则**

`pickBoard()` 用 `Regex("[\\u4e00-\\u9fa5]{2,6}(?:区|新区|市|县)\\s+(...)")`。贝壳列表文本格式变了就提不出来，导致所有板块都走 POI 兜底（规划固定 5 分）。

**⑤ 没有错误重试机制**

网络抖动时直接失败。

**⑥ 板块分没有对比基准**

现在只有绝对分数，没有「同价位其他板块多少分」的对比。

### 7.3 低优先级

- 没有单元测试
- `BeikeWeb.kt` 里有两套抓取逻辑（`fetchPage` 用 loadUrl 的已废弃，但没删）
- UI 没有深色模式
- 不支持横屏

---

## 八、如何继续开发

### 8.1 环境搭建

```bash
# 1. 装 JDK 17
# 2. 装 Android SDK（compileSdk 34）
# 3. 配置 SDK 路径
cd houseapp
echo "sdk.dir=/path/to/android-sdk" > local.properties

# 4. 生成签名（首次）
keytool -genkeypair -v -keystore release.keystore \
  -alias cdhouse -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass cdhouse2026 -keypass cdhouse2026 \
  -dname "CN=CDHouse Score, OU=Dev, O=Local, L=Chengdu, ST=Sichuan, C=CN"

# 5. 构建
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

### 8.2 常见任务

**改板块的规划/产业评分**

编辑 `data/BoardConfig.kt`，找到对应板块，改 `plan` / `industry` 和依据文本。

```kotlin
"新川" to Cfg(8.0, "新川科技园持续供地，教育医疗配套在建",
    7.0, "科技园入驻中，产业尚在爬坡"),
//      ↑ 规划分                                    ↑ 产业分
```

**调整某个维度的分档阈值**

编辑 `logic/Scorer.kt` 的 `boardScore()`，找到对应维度。

**改安全线**

编辑 `data/Repo.kt` 的 `buckets` 列表。

**支持其他城市**

1. 改 `BeikeWeb.kt` 的 `HOME` 常量（如 `https://bj.ke.com/`）
2. 改 `ResultActivity` 里的搜索 URL（`cd` → `bj`）
3. 改 `BoardActivity` 的 `slugOf()` 映射表
4. 重做 `BoardConfig.kt` 的板块表

**加新维度到产品分**

编辑 `Scorer.kt` 的 `productScore()`，加一项 `ScoreItem`。注意总分上限会变。

### 8.3 调试技巧

**看贝壳返回的原始 HTML**

在 `ResultActivity.fetchListings()` 里，把 `txt` 打进 logcat：

```kotlin
android.util.Log.d("BEIKE", txt.take(2000))
```

**看高德返回**

`AMapClient.httpGet()` 里加日志。

**看板块匹配**

```kotlin
android.util.Log.d("BOARD", "board='${c.board}' match=${BoardConfig.find(c.board)?.first}")
```

---

## 九、测试用例

### 9.1 已验证的小区

| 小区 | 板块 | 预算 | 预期结果 |
|---|---|---|---|
| 瑞雪港湾 | 华阳 | 100万 | 预算不足（最低 133㎡/133万）|
| 凯莱丽景雅筑 | 华阳 | 100万 | 预算不足（最低 135㎡，单价 14904）|
| 和平路199号 | 华阳 | 100万 | 预算不足（最低 111㎡/110万）|
| 蓝岸丽景 | 华阳 | 100万 | 可买（78㎡/78万 起）|
| 家益庭园 | 华阳 | 100万 | 可买（6 套 85–98 万）|
| 阳光华庭 | 华阳 | 100万+电梯 | 出局（全小区无电梯）|

### 9.2 回归检查清单

改完代码后测这几项：

- [ ] 高德 Key 能保存并测试通过
- [ ] 贝壳登录后 cookie 数 > 10
- [ ] 按板块查能列出小区
- [ ] 按小区查能抓到房源（至少 5 套）
- [ ] 板块分每项都有依据文本（不是"未取到 POI"）
- [ ] 地图按钮能跳高德
- [ ] 房源行能点进贝壳详情（不跳登录页）
- [ ] 无电梯小区开启开关后显示"出局"

---

## 十、发布流程

### 10.1 构建 APK

```bash
cd /e/houseapp
export JAVA_HOME=/path/to/jdk-17
./gradlew clean assembleRelease
```

### 10.2 验证签名

```bash
$ANDROID_HOME/build-tools/34.0.0/apksigner verify --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

应输出 `Signer #1 certificate DN: CN=CDHouse Score, ...`

### 10.3 更新到 GitHub

```bash
cp app/build/outputs/apk/release/app-release.apk docs/成都买房打分-vX.Y.apk
git add -A
git commit -m "release: vX.Y"
git push origin main
```

然后在 GitHub 页面创建 Release，上传 APK。

---

## 十一、重要提醒

### 11.1 安全

- **签名文件 `release.keystore` 绝不能提交**（已在 `.gitignore`）
- **高德 Key 不能硬编码**（现在由用户填写）
- **GitHub token 用完立即删**（项目创建时用过一次）

### 11.2 合规

- 数据来自公开接口，**仅供个人研究学习**
- 不要商业化（高德个人认证不允许商业用途，商用需买 5 万/年授权）
- 不要把 App 上架应用商店

### 11.3 数据准确性

- 房源 1–3 个月就失效，**签约前必须重新核验**
- 板块分是**同批横向比较**，不是市场共识估值
- 规划和产业是**人工判断**，40 个板块的依据在 `BoardConfig.kt`

---

## 十二、联系与资源

| 资源 | 位置 |
|---|---|
| GitHub 仓库 | https://github.com/z1148730232-max/chengdu-house-score |
| Release v1.0 | https://github.com/z1148730232-max/chengdu-house-score/releases/tag/v1.0 |
| 项目介绍（发帖用） | `PROJECT_INTRO.md` |
| 小红书文案 | 本地 `小红书文案备份.md`（未提交） |
| 高德控制台 | https://console.amap.com |
| 贝壳成都站 | https://cd.ke.com |

---

## 附录 A：文件清单

```
houseapp/
├── README.md                    项目主页
├── PROJECT_INTRO.md             发帖文案
├── RELEASE_NOTES.md             Release 说明
├── LICENSE                      MIT
├── .gitignore
├── docs/
│   ├── 成都买房打分-v1.0.apk     发布用 APK
│   ├── donate/wechat-qr.png     赞赏码
│   └── screenshots/             4 张界面截图
├── app/
│   ├── build.gradle.kts         应用配置 + 签名
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/cdhouse/score/
│       │   ├── data/            3 个文件
│       │   ├── logic/           1 个文件
│       │   ├── web/             3 个文件
│       │   └── ui/              6 个文件
│       └── res/
│           ├── layout/          10 个布局
│           ├── drawable/        4 个背景
│           └── values/          strings + styles
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
└── gradle/wrapper/
```

## 附录 B：版本历史

| 版本 | 日期 | 主要变更 |
|---|---|---|
| v1.0 | 2026-11-29 | 首个版本。联网抓取、POI 实测、A+B 方案、内置浏览器、地图跳转、Key 自填 |

## 附录 C：踩过的坑（给接手的人）

1. **`Array<Any>` 展开失败** — Kotlin 的 `*arrayOf(...)` 在 `ScoreItem` 里会报 "may only be applied in a vararg position"，改用 `Pair<Double, String>` + 辅助函数 `mk()`

2. **`LayoutInflater.inflate(layout, false)`** — 这个重载不存在，必须传 `ViewGroup?`

3. **WebView 1dp 尺寸不执行 JS** — 隐藏 WebView 必须给真实尺寸（360×480dp），用负 margin 移出屏幕

4. **`evaluateJavascript` 返回值转义** — 返回的 JSON 字符串需要手工 unescape，`\\"` `\\n` `\\u003c` 等

5. **recyclerview 学习成本** — 板块列表用 `ListView` + `BaseAdapter` 更简单

6. **中文输入法在 adb 里不可用** — 测试时用 App 内列表点选代替输入

7. **模拟器端口会变** — MuMu 重启后端口可能从 16384 变到其他，用 `adb connect` 重连

8. **`.gitignore` 的 `*.png` 会挡住文档图片** — 需要显式 `!docs/xxx/*.png` 白名单
