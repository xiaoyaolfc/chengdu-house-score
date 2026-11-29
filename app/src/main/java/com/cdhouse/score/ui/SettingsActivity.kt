package com.cdhouse.score.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.data.Settings
import com.cdhouse.score.web.AMapClient

/**
 * 设置页：用户填写自己的高德 Web服务 Key
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var etKey: EditText
    private lateinit var tvState: TextView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        etKey = findViewById(R.id.etKey)
        tvState = findViewById(R.id.tvState)

        val saved = Settings.amapKey(this)
        if (saved.isNotEmpty()) {
            etKey.setText(saved)
            tvState.text = "当前已保存（尾号 ${saved.takeLast(4)}）"
            tvState.setTextColor(0xFF059669.toInt())
        } else {
            tvState.text = "尚未设置。板块分将回退到规则推算。"
        }

        findViewById<TextView>(R.id.tvGuide).text =
            "1. 打开 console.amap.com 注册\n" +
            "2. 完成个人实名认证（免费，配额 5万次/月）\n" +
            "3. 应用管理 → 创建新应用\n" +
            "4. 添加 Key → 服务平台必须选「Web服务」\n" +
            "   （不要选 Android 或 JS API）\n" +
            "5. 复制 32 位 Key，粘贴到上面\n\n" +
            "⚠ 建议在高德控制台关闭「按量付费」，\n" +
            "避免配额用完后自动扣费。\n\n" +
            "每查一个小区消耗 6 次请求，\n" +
            "5万次/月 ≈ 8333 个小区。"

        findViewById<View>(R.id.btnSave).setOnClickListener { saveAndTest() }
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
    }

    private fun saveAndTest() {
        val key = etKey.text.toString().trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "请填入 Key", Toast.LENGTH_SHORT).show()
            return
        }
        if (key.length < 20) {
            Toast.makeText(this, "Key 长度不对，应为 32 位左右", Toast.LENGTH_SHORT).show()
            return
        }

        Settings.setAmapKey(this, key)
        AMapClient.KEY = key

        tvState.text = "正在测试…"
        tvState.setTextColor(0xFF2F5597.toInt())

        // 用一个已知坐标测试
        Thread {
            val r = try {
                AMapClient.fetchPoi("天府广场", "")
            } catch (e: Exception) {
                AMapClient.PoiStats(error = "网络异常：${e.message}")
            }
            handler.post {
                when {
                    r.located -> {
                        tvState.text = "✓ 测试通过　地铁 ${r.metroCount} 站 · " +
                                "商场 ${r.mallCount} 个 · 公园 ${r.parkCount} 个"
                        tvState.setTextColor(0xFF059669.toInt())
                        Toast.makeText(this, "Key 已保存并生效", Toast.LENGTH_SHORT).show()
                    }
                    r.error.contains("INVALID", true) || r.error.contains("KEY", true) -> {
                        tvState.text = "✗ Key 无效，请检查是否选了「Web服务」平台"
                        tvState.setTextColor(0xFFB91C1C.toInt())
                    }
                    r.error.isNotEmpty() -> {
                        tvState.text = "✗ ${r.error}"
                        tvState.setTextColor(0xFFB91C1C.toInt())
                    }
                    else -> {
                        tvState.text = "✗ 测试失败，可能配额用尽或网络异常"
                        tvState.setTextColor(0xFFB91C1C.toInt())
                    }
                }
            }
        }.start()
    }
}
