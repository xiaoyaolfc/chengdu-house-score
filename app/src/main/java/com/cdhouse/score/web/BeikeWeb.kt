package com.cdhouse.score.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * 贝壳 WebView 管理器
 *
 * 设计要点（基于实测）：
 *  - 直接 HTTP 请求会被验证码拦截（curl 返回 6418B 的 hip.ke.com/captcha）
 *  - WebView 有完整浏览器指纹，且用户手动登录后 cookie 正常
 *  - 用桌面 UA + 已验证的 DOM 选择器提取数据
 *
 * 登录态存在 WebView 的 CookieManager 里，持久化到磁盘，
 * App 重启后仍有效（除非用户清理数据或 cookie 过期）。
 */
object BeikeWeb {

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val HOME = "https://cd.ke.com/"
    const val LOGIN_CHECK = "https://cd.ke.com/xiaoqu/1611061021652/"

    /** 同步 cookie 判断（不探测），供 UI 即时显示 */
    fun cookieCount(): Int {
        val c = CookieManager.getInstance().getCookie("https://cd.ke.com") ?: return 0
        return c.split(";").count { it.isNotBlank() }
    }

    fun hasLoginMarker(): Boolean {
        val cookies = CookieManager.getInstance().getCookie("https://cd.ke.com") ?: return false
        val markers = listOf("login_ucid", "lianjia_token", "lianjia_ssid",
            "lianjia_uuid_login", "ke_token", "ucid", "lianjia_ucid")
        return markers.any { cookies.contains("$it=") }
    }

    /**
     * 真实探测：加载需要登录的页面，看是否被跳转到 clogin。
     * 这是唯一可靠的判断 —— cookie 数量会骗人（访客也可能 16 个）。
     */
    fun probeLogin(wv: WebView, cb: (Boolean, String) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var done = false
        fun fin(ok: Boolean, msg: String) {
            if (done) return
            done = true
            handler.removeCallbacksAndMessages(null)
            cb(ok, msg)
        }
        handler.postDelayed({ fin(false, "探测超时") }, 20000)

        wv.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(v: WebView?, u: String?) {
                val url = u ?: ""
                if (url.contains("clogin") || url.contains("login")) {
                    fin(false, "未登录（被跳转到登录页）")
                    return
                }
                handler.postDelayed({
                    v?.evaluateJavascript(JS_PROBE) { r ->
                        val raw = (r ?: "").replace("\"", "")
                        when {
                            raw.contains("LOGOUT") -> fin(true, "已登录")
                            raw.startsWith("LIST") -> fin(true, "已登录（${raw.removePrefix("LIST")} 条）")
                            // LOGIN/EMPTY 都不再判为未登录 —— 页面结构差异大，
                            // 以「页面上有没有退出入口」为唯一可靠信号
                            else -> fin(false, "未检测到登录标记，请先在页面中完成登录")
                        }
                    }
                }, 3000)
            }
        }
        wv.loadUrl(PROBE_URL)
    }

    /** 登录探测脚本：返回小区数 + 是否有退出链接 + 是否有登录入口 */
    /** 返回单个标记字符串：LOGIN / LOGOUT / EMPTY */
    val JS_PROBE = """
    (function(){
      var body = document.body ? (document.body.innerText||'') : '';
      if (body.indexOf('退出') >= 0) return 'LOGOUT';
      var n = document.querySelectorAll('li.xiaoquListItem').length;
      if (n > 0) return 'LIST' + n;
      if (body.indexOf('登录 / 注册') >= 0 || body.indexOf('登录/注册') >= 0) return 'LOGIN';
      return 'EMPTY';
    })()
    """.trimIndent()

    const val PROBE_URL = "https://cd.ke.com/xiaoqu/huayang/"

    fun cookieSummary(): String {
        val cm = CookieManager.getInstance()
        val c = cm.getCookie("https://cd.ke.com") ?: return "无 cookie"
        val n = c.split(";").count { it.isNotBlank() }
        return "$n 个 cookie"
    }

    fun clearSession() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun config(wv: WebView) {
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.userAgentString = DESKTOP_UA
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        s.cacheMode = WebSettings.LOAD_DEFAULT
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
    }

    /**
     * 在隐藏 WebView 中加载页面，注入 JS 提取房源/小区数据
     * 必须在主线程调用；WebView 需已 attach 到窗口（不可见但已布局）
     */
    fun fetchPage(
        wv: WebView,
        url: String,
        extractJs: String,
        timeoutMs: Long = 25000,
        onDone: (Boolean, String) -> Unit
    ) {
        val handler = Handler(Looper.getMainLooper())
        var finished = false

        fun finish(ok: Boolean, payload: String) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            onDone(ok, payload)
        }

        var lastUrl = ""
        val timer = Runnable { finish(false, "加载超时 url=$lastUrl") }
        handler.postDelayed(timer, timeoutMs)

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView?, u: String?, favicon: Bitmap?) {
                lastUrl = u ?: ""
                if (u != null && (u.contains("clogin") || u.contains("captcha"))) {
                    finish(false, "需登录/验证：${u.take(60)}")
                }
            }

            override fun onPageFinished(v: WebView?, u: String?) {
                if (v == null) return
                lastUrl = u ?: lastUrl
                // 再等一会儿让 JS 渲染完
                handler.postDelayed({
                    v.evaluateJavascript(extractJs) { result ->
                        val raw = result
                            ?.removeSurrounding("\"")
                            ?.replace("\\\"", "\"")
                            ?.replace("\\\\", "\\")
                            ?.replace("\\n", "\n")
                            ?.replace("\\u003c", "<")
                            ?.replace("\\u003e", ">")
                            ?: ""
                        if (raw.isBlank() || raw == "null" || raw == "[]") {
                            // 带诊断信息返回
                            v.evaluateJavascript(
                                "(document.body?document.body.innerText:'').slice(0,120).replace(/\\s+/g,' ')"
                            ) { txt ->
                                val t = (txt ?: "").replace("\"", "")
                                finish(false, "无数据 url=${lastUrl.take(45)} 正文=$t")
                            }
                        } else {
                            finish(true, raw)
                        }
                    }
                }, 1800)
            }

            override fun shouldOverrideUrlLoading(
                v: WebView?, r: WebResourceRequest?
            ): Boolean {
                val u = r?.url?.toString() ?: return false
                if (u.contains("clogin") || u.contains("captcha")) {
                    finish(false, "需要登录或验证")
                    return true
                }
                return false
            }
        }

        try {
            wv.loadUrl(url)
        } catch (e: Exception) {
            finish(false, "加载异常：${e.message}")
        }
    }

    // ══════════════════════════════════════════
    // JS 提取脚本（针对桌面版 DOM，已在电脑端验证）
    // ══════════════════════════════════════════


    /**
     * 关键方法：在 WebView 内用 fetch 拿原始 HTML。
     *
     * 为什么不用 loadUrl：
     *   贝壳对 /ershoufang/c{id}/ 做了导航级风控，loadUrl 会被重定向到 clogin。
     *   但同一 WebView 上下文里用 fetch(credentials:'include') 能拿到完整 HTML
     *   （实测 len=204146, 含 totalPrice 60 处）。
     */
    fun fetchPageSource(
        wv: WebView,
        url: String,
        timeoutMs: Long = 40000,
        onDone: (Boolean, String) -> Unit
    ) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var finished = false
        var seq = 0

        fun finish(ok: Boolean, payload: String) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            onDone(ok, payload)
        }

        val js = """
        (function(){
          window.__src = null;
          window.__err = null;
          fetch('$url', {credentials:'include', headers:{'Accept':'text/html'}})
            .then(function(r){
              if(!r.ok){ window.__err = 'HTTP '+r.status; return ''; }
              return r.text();
            })
            .then(function(t){ window.__src = t; })
            .catch(function(e){ window.__err = String(e); });
        })()
        """.trimIndent()

        fun poll() {
            if (finished) return
            seq++
            if (seq * 600L > timeoutMs) { finish(false, "fetch 超时"); return }
            wv.evaluateJavascript(
                "(window.__src!==null&&window.__src!==undefined)?'OK:'+window.__src.length:((window.__err)?'ERR:'+window.__err:'WAIT')"
            ) { r ->
                val raw = r ?: "WAIT"
                when {
                    raw.startsWith("\"ERR:") || raw.contains("ERR:") -> {
                        val msg = raw.replace("\"", "")
                        finish(false, msg.removePrefix("ERR:"))
                    }
                    raw.startsWith("\"OK:") || raw.contains("OK:") -> {
                        // 取回完整内容
                        wv.evaluateJavascript("window.__src") { src ->
                            val txt = unescapeJsString(src ?: "")
                            if (txt.length < 500) finish(false, "内容过短（${txt.length}）")
                            else finish(true, txt)
                        }
                    }
                    else -> handler.postDelayed({ poll() }, 600)
                }
            }
        }

        try {
            // 先确保当前页是同源页面（首页即可）
            wv.evaluateJavascript(js) { handler.postDelayed({ poll() }, 800) }
        } catch (e: Exception) {
            finish(false, "执行异常：${e.message}")
        }
    }

    /** 还原 evaluateJavascript 返回的 JSON 字符串 */
    private fun unescapeJsString(s: String): String {
        if (s.isEmpty() || s == "null") return ""
        var t = s
        if (t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
        return t.replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\u003c", "<")
            .replace("\\u003e", ">")
            .replace("\\u0026", "&")
    }


    /**
     * 一步到位：fetch 原始 HTML → DOMParser 解析 → 返回房源 JSON。
     * 避免把大段 HTML 在 Kotlin/JS 之间来回转义（之前那样会破坏内容）。
     */
    fun fetchAndParseListings(
        wv: WebView,
        url: String,
        timeoutMs: Long = 45000,
        onDone: (Boolean, String) -> Unit
    ) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var finished = false
        var seq = 0

        fun finish(ok: Boolean, payload: String) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            onDone(ok, payload)
        }

        val js = """
        (function(){
          window.__out = null;
          fetch('$url', {credentials:'include'})
            .then(function(r){ return r.text(); })
            .then(function(t){
              try {
                var doc = new DOMParser().parseFromString(t, 'text/html');
                var lis = doc.querySelectorAll('.sellListContent li');
                var out = [];
                for (var i=0;i<lis.length;i++){
                  var li = lis[i];
                  var g = function(s){ var e=li.querySelector(s); return e? (e.innerText||'').trim():''; };
                  var ael = li.querySelector('a');
                  out.push({
                    title: g('.title'),
                    price: g('.totalPrice span'),
                    info: g('.houseInfo'),
                    pos: g('.positionInfo'),
                    href: ael ? ael.href : ''
                  });
                }
                if (out.length === 0) {
                  // 探测：找出 HTML 里所有 class 名中含 list/content/house 的元素
                  var cls = {};
                  var all = doc.querySelectorAll('[class]');
                  for (var j=0;j<all.length && j<3000;j++){
                    var cn = all[j].getAttribute('class')||'';
                    cn.split(/\s+/).forEach(function(c){
                      if (c && (c.indexOf('list')>=0 || c.indexOf('ouse')>=0 || c.indexOf('content')>=0)) {
                        cls[c] = (cls[c]||0)+1;
                      }
                    });
                  }
                  var keys = Object.keys(cls).sort(function(a,b){return cls[b]-cls[a];}).slice(0,15);
                  window.__out = 'ERR:HTMLlen='+t.length+' 类名='+keys.join(',');
                  return;
                }
                window.__out = JSON.stringify(out);
              } catch(e){ window.__out = 'ERR:' + e; }
            })
            .catch(function(e){ window.__out = 'ERR:' + e; });
        })()
        """.trimIndent()

        fun poll() {
            if (finished) return
            seq++
            if (seq * 700L > timeoutMs) { finish(false, "超时（已轮询 ${seq} 次）"); return }
            wv.evaluateJavascript("window.__out === null ? 'WAIT' : window.__out") { r ->
                val raw = r ?: "WAIT"
                if (raw == "WAIT" || raw == "null") {
                    handler.postDelayed({ poll() }, 700)
                    return@evaluateJavascript
                }
                val txt = unescapeJsString(raw)
                if (txt.startsWith("ERR:")) finish(false, txt)
                else finish(true, txt)
            }
        }

        try {
            wv.evaluateJavascript(js) { handler.postDelayed({ poll() }, 900) }
        } catch (e: Exception) {
            finish(false, "执行异常：${e.message}")
        }
    }

    /** 从原始 HTML 解析二手房列表（DOM 解析，非正则） */
    val JS_PARSE_LISTINGS = """
    (function(){
      try {
        var doc = new DOMParser().parseFromString(window.__src, 'text/html');
        var out = [];
        var lis = doc.querySelectorAll('.sellListContent li');
        for (var i=0;i<lis.length;i++){
          var li = lis[i];
          var g = function(s){ var e=li.querySelector(s); return e? (e.innerText||'').trim():''; };
          out.push({
            title: g('.title'),
            price: g('.totalPrice span'),
            info: g('.houseInfo'),
            pos: g('.positionInfo')
          });
        }
        return JSON.stringify(out);
      } catch(e){ return 'ERR:'+e; }
    })()
    """.trimIndent()

    /** 二手房列表 */
    val JS_LISTINGS = """
    (function(){
      try {
        var out = [];
        var lis = document.querySelectorAll('.sellListContent li');
        for (var i=0;i<lis.length;i++){
          var li = lis[i];
          var g = function(s){ var e=li.querySelector(s); return e? (e.innerText||'').trim():''; };
          out.push({
            title: g('.title'),
            price: g('.totalPrice span'),
            unit: g('.unitPrice span'),
            info: g('.houseInfo'),
            pos: g('.positionInfo')
          });
        }
        return JSON.stringify(out);
      } catch(e) { return JSON.stringify({error: String(e)}); }
    })()
    """.trimIndent()

    /** 小区搜索列表 */
    val JS_XIAOQU_SEARCH = """
    (function(){
      try {
        var out = [];
        var lis = document.querySelectorAll('li.xiaoquListItem, .listContent li');
        for (var i=0;i<lis.length;i++){
          var li = lis[i];
          var a = li.querySelector('a');
          var t = li.querySelector('.title a, .title');
          var p = li.querySelector('.totalPrice span, .price .total');
          out.push({
            name: t? (t.innerText||'').trim():'',
            href: a? a.href:'',
            price: p? (p.innerText||'').trim():'',
            full: (li.innerText||'')
          });
        }
        return JSON.stringify(out);
      } catch(e) { return JSON.stringify({error: String(e)}); }
    })()
    """.trimIndent()

    /** 小区详情页：抓均价/年代/容积率 */
    val JS_XIAOQU_DETAIL = """
    (function(){
      try {
        var body = document.body ? (document.body.innerText||'') : '';
        var avg = '';
        var m = body.match(/(\d{4,5})\s*元\/[㎡平]/);
        if (m) avg = m[1];
        return JSON.stringify({ body: body.slice(0, 20000), avg: avg });
      } catch(e) { return JSON.stringify({error: String(e)}); }
    })()
    """.trimIndent()

    /** 板块二手房列表（按板块筛选） */
    fun boardListingsUrl(boardId: String, page: Int = 1): String =
        if (page <= 1) "https://cd.ke.com/ershoufang/$boardId/"
        else "https://cd.ke.com/ershoufang/pg$page$boardId/"
}
