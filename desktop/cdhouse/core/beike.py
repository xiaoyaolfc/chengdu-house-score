"""贝壳抓取层 —— 本文件是唯一真正重写的部分（对应 Android 版 web/BeikeWeb.kt）。

为什么重写而不是平移：
  Android 版依赖 WebView 的 CookieManager + evaluateJavascript 轮询。
  Windows 上等价物是 Playwright 驱动真实 Chrome + 持久化 storage_state。

为什么仍然用「页内 fetch」而不是直接导航：
  贝壳对 /ershoufang/c{id}/ 和 /xiaoqu/xxx/ 做了导航级风控，
  即使用户已登录，直接 page.goto() 依然可能被 302 到 clogin。
  但在同源页面里 fetch(url, {credentials:'include'}) 走 XHR 通道，不触发导航风控。
  这一点在 Windows + Chrome 上与 Android WebView 行为一致。

登录态：
  用户手动登录一次 → storage_state 存盘 → 之后每次启动直接注入，无需重登。
"""

from __future__ import annotations

import json
import os
from typing import Dict, List, Optional

from playwright.sync_api import BrowserContext, Page, Playwright, sync_playwright

DESKTOP_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

HOME = "https://cd.ke.com/"
PROBE_URL = "https://cd.ke.com/xiaoqu/huayang/"

DATA_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.abspath(__file__)))), ".data")
STATE_PATH = os.path.join(DATA_DIR, "ke_state.json")

LOGIN_MARKERS = (
    "login_ucid", "lianjia_token", "lianjia_ssid",
    "lianjia_uuid_login", "ke_token", "ucid", "lianjia_ucid",
)


# ══════════ 页内提取脚本（选择器与 Android 版完全一致） ══════════

# 二手房列表：fetch → DOMParser → 提取
JS_FETCH_LISTINGS = """
async (url) => {
  const r = await fetch(url, {credentials: 'include'});
  if (!r.ok) return {error: 'HTTP ' + r.status};
  const t = await r.text();
  const doc = new DOMParser().parseFromString(t, 'text/html');
  const lis = doc.querySelectorAll('.sellListContent li');
  const out = [];
  for (const li of lis) {
    const g = s => { const e = li.querySelector(s); return e ? (e.innerText || '').trim() : ''; };
    const a = li.querySelector('a');
    out.push({
      title: g('.title'),
      price: g('.totalPrice span'),
      info: g('.houseInfo'),
      pos: g('.positionInfo'),
      href: a ? a.href : ''
    });
  }
  return {count: out.length, html_len: t.length, rows: out,
          diagnostic: out.length === 0 ? t.slice(0, 300) : ''};
}
"""

# 小区搜索列表
JS_FETCH_XIAOQU = """
async (url) => {
  const r = await fetch(url, {credentials: 'include'});
  if (!r.ok) return {error: 'HTTP ' + r.status};
  const t = await r.text();
  const doc = new DOMParser().parseFromString(t, 'text/html');
  const lis = doc.querySelectorAll('li.xiaoquListItem, .listContent li');
  const out = [];
  for (const li of lis) {
    const a = li.querySelector('a');
    const tt = li.querySelector('.title a, .title');
    const p = li.querySelector('.totalPrice span, .price .total');
    out.push({
      name: tt ? (tt.innerText || '').trim() : '',
      href: a ? a.href : '',
      price: p ? (p.innerText || '').trim() : '',
      full: (li.innerText || '')
    });
  }
  return {count: out.length, html_len: t.length, rows: out,
          diagnostic: out.length === 0 ? t.slice(0, 300) : ''};
}
"""

# 登录探测
JS_PROBE = """
() => {
  const body = document.body ? (document.body.innerText || '') : '';
  if (body.indexOf('退出') >= 0) return 'LOGOUT';
  const n = document.querySelectorAll('li.xiaoquListItem').length;
  if (n > 0) return 'LIST' + n;
  if (body.indexOf('登录 / 注册') >= 0 || body.indexOf('登录/注册') >= 0) return 'LOGIN';
  return 'EMPTY';
}
"""


class BeikeError(RuntimeError):
    pass


class Beike:
    """一个常驻的浏览器上下文，所有抓取共用同一个登录态。"""

    def __init__(self, headless: bool = True):
        self.headless = headless
        self._pw: Optional[Playwright] = None
        self._browser = None
        self._ctx: Optional[BrowserContext] = None
        self._page: Optional[Page] = None

    # ────────── 生命周期 ──────────

    def __enter__(self) -> "Beike":
        self.start()
        return self

    def __exit__(self, *exc) -> None:
        self.close()

    def start(self) -> None:
        if self._ctx is not None:
            return
        os.makedirs(DATA_DIR, exist_ok=True)
        self._pw = sync_playwright().start()
        # 注意：实测 launch_persistent_context 的 user-data-dir 存不住 cookie
        # （Chrome 退出时可能不回写），必须用 launch + new_context(storage_state)。
        self._browser = self._pw.chromium.launch(
            channel="chrome",
            headless=self.headless,
            args=["--disable-blink-features=AutomationControlled"],
        )
        ctx_kwargs = dict(
            user_agent=DESKTOP_UA,
            viewport={"width": 1440, "height": 900},
            locale="zh-CN",
        )
        if os.path.exists(STATE_PATH):
            ctx_kwargs["storage_state"] = STATE_PATH
        self._ctx = self._browser.new_context(**ctx_kwargs)
        self._ctx.set_default_timeout(45000)
        self._page = self._ctx.new_page()

    def close(self) -> None:
        try:
            if self._ctx is not None:
                self.save_state()
                self._ctx.close()
        except Exception:
            pass
        finally:
            self._ctx = None
            self._page = None
            if self._browser is not None:
                try:
                    self._browser.close()
                except Exception:
                    pass
                self._browser = None
            if self._pw is not None:
                try:
                    self._pw.stop()
                except Exception:
                    pass
                self._pw = None

    @property
    def page(self) -> Page:
        if self._page is None:
            raise BeikeError("浏览器未启动")
        return self._page

    # ────────── 登录态 ──────────

    def save_state(self) -> None:
        if self._ctx is None:
            return
        os.makedirs(DATA_DIR, exist_ok=True)
        self._ctx.storage_state(path=STATE_PATH)

    def cookie_names(self) -> List[str]:
        if self._ctx is None:
            return []
        return [c["name"] for c in self._ctx.cookies("https://cd.ke.com")]

    def has_login_marker(self) -> bool:
        names = set(self.cookie_names())
        return any(m in names for m in LOGIN_MARKERS)

    def goto_home(self) -> None:
        """确保当前页是贝壳同源页面（页内 fetch 需要）。"""
        if "ke.com" not in (self.page.url or ""):
            self.page.goto(HOME, wait_until="domcontentloaded")

    def probe_login(self) -> tuple[bool, str]:
        """真实探测：加载需登录的页面，看是否被跳到 clogin。"""
        self.page.goto(PROBE_URL, wait_until="domcontentloaded")
        if "clogin" in (self.page.url or ""):
            return False, "未登录（被跳转到登录页）"
        try:
            self.page.wait_for_timeout(2500)
            r = self.page.evaluate(JS_PROBE)
        except Exception as e:
            return False, f"探测异常：{e}"
        if isinstance(r, str):
            if r == "LOGOUT":
                return True, "已登录"
            if r.startswith("LIST"):
                return True, f"已登录（{r[4:]} 条）"
        return False, "未检测到登录标记，请先完成登录"

    def login_interactive(self) -> tuple[bool, str]:
        """打开登录页，等用户手动登录完成后保存登录态。需 headless=False。"""
        page = self.page
        # 直接访问需登录页面，会自动 302 到 clogin 登录页
        page.goto(PROBE_URL, wait_until="domcontentloaded")
        login_url = page.url
        print("\n" + "=" * 64)
        print("请在打开的 Chrome 窗口里用手机号完成贝壳登录。")
        print("登录页地址：", login_url)
        print("登录成功后回到这里按 Enter 继续。")
        print("=" * 64 + "\n")
        try:
            input()
        except EOFError:
            pass

        # 登录后通常会被重定向回原页面；再主动探测一次
        try:
            page.goto(PROBE_URL, wait_until="domcontentloaded")
            page.wait_for_timeout(3000)
            marker = page.evaluate(JS_PROBE)
        except Exception:
            marker = ""
        self.save_state()
        if marker == "LOGOUT" or (isinstance(marker, str) and marker.startswith("LIST")):
            return True, "登录成功，登录态已保存"
        return False, f"未检测到登录标记（{marker}），已保存当前 cookie 供下次尝试"

    # ────────── 抓取 ──────────

    def _fetch(self, url: str) -> str:
        """用 Playwright 的 request 通道取原始 HTML。

        为什么不用页内 fetch：
          贝壳的 keRiskControl.js 会劫持 window.fetch 并直接抛
          "TypeError: Failed to fetch"，页内 JS 通道在桌面 Chrome 上走不通
          （Android WebView 不加载这份风控脚本，所以原版可用）。
          ctx.request 复用浏览器 cookie，但走独立网络栈，不受页面 JS 钩子影响。
        """
        self.goto_home()
        try:
            r = self._ctx.request.get(url, headers={
                "Referer": HOME,
                "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language": "zh-CN,zh;q=0.9",
            })
            if r.status >= 400:
                raise BeikeError(f"HTTP {r.status}")
            return r.text()
        except BeikeError:
            raise
        except Exception as e:
            raise BeikeError(f"请求失败：{e}") from e

    @staticmethod
    def _check_login_wall(html: str, url: str) -> None:
        """识别是否被风控/登录墙拦截。"""
        if "clogin" in url or 'id="J_login"' in html or "clogin.ke.com" in html:
            raise BeikeError("被重定向到登录页（登录态已失效，请重新运行 python login.py）")
        if len(html) < 3000 and ("captcha" in html or "验证" in html):
            raise BeikeError("触发验证码风控，请稍后重试或在浏览器里手动过一次验证")

    def _parse_listings_html(self, html: str) -> List[Dict]:
        from bs4 import BeautifulSoup

        def norm(s: str) -> str:
            return " ".join((s or "").split())

        soup = BeautifulSoup(html, "lxml")
        out: List[Dict] = []
        for li in soup.select(".sellListContent li"):
            def g(sel: str) -> str:
                e = li.select_one(sel)
                # 用空格分隔子节点，避免「高楼层(共10层)|2022年|3室2厅」粘连
                return norm(e.get_text(" ")) if e else ""
            a = li.select_one("a")
            out.append({
                "title": g(".title"),
                "price": g(".totalPrice span"),
                "info": g(".houseInfo"),
                "pos": g(".positionInfo"),
                "href": a.get("href", "") if a else "",
            })
        return out

    def _parse_xiaoqu_html(self, html: str) -> List[Dict]:
        from bs4 import BeautifulSoup

        def norm(s: str) -> str:
            return " ".join((s or "").split())

        soup = BeautifulSoup(html, "lxml")
        out: List[Dict] = []
        for li in soup.select("li.xiaoquListItem, .listContent li"):
            a = li.find("a")
            t = li.select_one(".title a") or li.select_one(".title")
            p = li.select_one(".totalPrice span") or li.select_one(".price .total")
            out.append({
                "name": norm(t.get_text(" ")) if t else "",
                "href": a.get("href", "") if a else "",
                "price": norm(p.get_text(" ")) if p else "",
                "full": norm(li.get_text(" ")),
            })
        return out

    def _diagnose(self, html: str) -> str:
        """无数据时给出可诊断信息：HTML 长度 + 高频 class 名。"""
        from bs4 import BeautifulSoup
        from collections import Counter
        soup = BeautifulSoup(html, "lxml")
        c: Counter = Counter()
        for el in soup.find_all(class_=True):
            for cls in el.get("class", []):
                if any(k in cls for k in ("list", "ouse", "content", "item")):
                    c[cls] += 1
        keys = ", ".join(k for k, _ in c.most_common(10))
        body = soup.get_text(" ", strip=True)[:120]
        return f"HTML {len(html)} 字节 类名=[{keys}] 正文={body}"

    def search_xiaoqu(self, name: str) -> List[Dict]:
        """按小区名搜索。返回 [{name, href, price, full}]"""
        from urllib.parse import quote
        url = f"https://cd.ke.com/xiaoqu/rs{quote(name)}/"
        html = self._fetch(url)
        self._check_login_wall(html, url)
        rows = self._parse_xiaoqu_html(html)
        if not rows:
            raise BeikeError(f"小区搜索无结果 · {self._diagnose(html)}")
        return rows

    def listings_by_id(self, beike_id: str) -> List[Dict]:
        """按贝壳小区 ID 抓在售房源。"""
        url = f"https://cd.ke.com/ershoufang/c{beike_id}/"
        html = self._fetch(url)
        self._check_login_wall(html, url)
        rows = self._parse_listings_html(html)
        if not rows:
            raise BeikeError(f"房源页无数据 · {self._diagnose(html)}")
        return rows

    def board_communities(self, slug: str) -> List[Dict]:
        """按板块 slug 抓小区列表。"""
        url = f"https://cd.ke.com/xiaoqu/{slug}/"
        html = self._fetch(url)
        self._check_login_wall(html, url)
        rows = self._parse_xiaoqu_html(html)
        if not rows:
            raise BeikeError(f"板块页无数据 · {self._diagnose(html)}")
        return rows
