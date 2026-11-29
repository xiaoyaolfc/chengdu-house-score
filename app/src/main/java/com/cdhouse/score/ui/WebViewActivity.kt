package com.cdhouse.score.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.web.BeikeWeb

/**
 * 内置浏览器：复用 App 的贝壳登录态打开房源详情页。
 *
 * 为什么要内置：
 *   外部浏览器（Chrome）没有 App WebView 的 cookie，打开贝壳房源页会被跳登录。
 *   这里用同一个 WebView 实例配置 + CookieManager 共享，登录态直接复用。
 */
class WebViewActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var tvTitle: TextView
    private var url = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_webview)

        url = intent.getStringExtra("url").orEmpty()
        val title = intent.getStringExtra("title").orEmpty()

        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        tvTitle = findViewById(R.id.tvTitle)
        tvTitle.text = title.ifEmpty { "贝壳房源" }

        BeikeWeb.config(web)

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView?, p: Int) {
                progress.progress = p
                progress.visibility = if (p >= 100) View.GONE else View.VISIBLE
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView?, u: String?, f: Bitmap?) {
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(v: WebView?, u: String?) {
                progress.visibility = View.GONE
                // 若被跳到登录页，自动回跳原地址（App 已登录，通常会直接通过）
                if (u != null && u.contains("clogin") && url.isNotEmpty()) {
                    v?.loadUrl(url)
                }
            }

            override fun shouldOverrideUrlLoading(
                v: WebView?, r: WebResourceRequest?
            ): Boolean {
                val u = r?.url?.toString() ?: return false
                // 站内链接继续在 App 内打开
                if (u.contains("ke.com")) return false
                // 外链交给系统
                return try {
                    startActivity(android.content.Intent(
                        android.content.Intent.ACTION_VIEW, r.url))
                    true
                } catch (e: Exception) {
                    true
                }
            }
        }

        findViewById<View>(R.id.btnClose).setOnClickListener { finish() }
        findViewById<View>(R.id.btnExt).setOnClickListener {
            try {
                startActivity(android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(web.url ?: url)))
            } catch (_: Exception) {}
        }

        if (url.isNotEmpty()) web.loadUrl(url)
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        try { CookieManager.getInstance().flush() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try { web.destroy() } catch (_: Exception) {}
        super.onDestroy()
    }
}
