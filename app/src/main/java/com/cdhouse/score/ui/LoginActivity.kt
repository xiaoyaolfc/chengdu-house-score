package com.cdhouse.score.ui

import android.os.Bundle
import android.view.View
import android.webkit.WebView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.web.BeikeWeb

class LoginActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        web = findViewById(R.id.web)
        tvStatus = findViewById(R.id.tvStatus)

        BeikeWeb.config(web)
        web.loadUrl(BeikeWeb.HOME)

        refreshStatus()

        findViewById<View>(R.id.btnCheck).setOnClickListener {
            // 在当前 WebView 上下文里用 fetch 请求房源页，看是否能绕过跳转
            web.evaluateJavascript("""
            (function(){
              fetch('https://cd.ke.com/ershoufang/c1611061021652/', {credentials:'include'})
                .then(r=>r.text())
                .then(t=>{
                  var n=(t.match(/sellListContent/g)||[]).length;
                  var cnt=(t.match(/totalPrice/g)||[]).length;
                  window.__diag = 'len='+t.length+' sellList='+n+' price='+cnt;
                })
                .catch(e=>{ window.__diag='ERR '+e; });
            })()
            """, null)
            web.postDelayed({
                web.evaluateJavascript("window.__diag||'pending'") { r ->
                    tvStatus.text = "fetch诊断: " + (r ?: "")
                }
            }, 6000)
        }

        findViewById<View>(R.id.btnClear).setOnClickListener {
            BeikeWeb.clearSession()
            web.loadUrl(BeikeWeb.HOME)
            refreshStatus()
            Toast.makeText(this, "已清除登录信息", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnDone).setOnClickListener {
            Toast.makeText(this, "正在验证登录状态…", Toast.LENGTH_SHORT).show()
            BeikeWeb.probeLogin(web) { ok, msg ->
                if (ok) {
                    Toast.makeText(this, "已登录，可以开始查询", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK); finish()
                } else {
                    Toast.makeText(this, msg + "，请先完成登录", Toast.LENGTH_LONG).show()
                    web.loadUrl(BeikeWeb.HOME)
                }
            }
        }
    }

    private fun refreshStatus() {
        tvStatus.text = "检测中…（cookie ${BeikeWeb.cookieCount()} 个）"
        BeikeWeb.probeLogin(web) { ok, msg ->
            tvStatus.text = (if (ok) "✓ " else "✗ ") + msg +
                    " · cookie ${BeikeWeb.cookieCount()} 个"
            tvStatus.setTextColor(if (ok) 0xFF7FE0A8.toInt() else 0xFFFFB4A9.toInt())
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // 保证 cookie 落盘
        try {
            android.webkit.CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    override fun onPause() {
        super.onPause()
        refreshStatus()
        try {
            android.webkit.CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
