package com.cdhouse.score.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.cdhouse.score.R
import com.cdhouse.score.data.Repo
import com.cdhouse.score.data.Settings
import com.cdhouse.score.web.AMapClient
import com.cdhouse.score.web.BeikeWeb

class MainActivity : AppCompatActivity() {

    private lateinit var etName: EditText
    private lateinit var etBudget: EditText
    private lateinit var tvLoginState: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Repo.load(this)
        BeikeWeb.config(findViewById<WebView>(R.id.hiddenWeb))
        // 载入用户保存的高德 Key
        AMapClient.KEY = Settings.amapKey(this)

        etName = findViewById(R.id.etName)
        etBudget = findViewById(R.id.etBudget)
        tvLoginState = findViewById(R.id.tvLoginState)

        mapOf(
            R.id.q80 to "80", R.id.q100 to "100", R.id.q150 to "150",
            R.id.q200 to "200", R.id.q300 to "300"
        ).forEach { (id, v) ->
            findViewById<TextView>(id).setOnClickListener { etBudget.setText(v) }
        }

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        findViewById<View>(R.id.btnLogin).setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }

        findViewById<View>(R.id.cardBoardEntry).setOnClickListener {
            showBoardPicker()
        }

        findViewById<View>(R.id.btnAnalyze).setOnClickListener { go() }

        // 输入框回车直接搜索
        etName.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE) { go(); true } else false
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLogin()
    }

    private fun refreshLogin() {
        val n = BeikeWeb.cookieCount()
        val keyTxt = if (AMapClient.KEY.isNotEmpty()) "高德Key已设" else "未设高德Key"
        tvLoginState.text = if (BeikeWeb.hasLoginMarker())
            "已登录 · $keyTxt · cookie $n"
        else
            "未登录 · $keyTxt · 点「登录贝壳」后可联网查询（cookie $n）"
        tvLoginState.setTextColor(
            if (BeikeWeb.hasLoginMarker()) 0xFF059669.toInt() else 0xFFD97706.toInt()
        )
    }

    private fun showBoardPicker() {
        val boards = arrayOf(
            "华阳A学区", "金融城", "大源", "新川", "中和", "攀成钢", "三圣乡",
            "金沙", "光华", "桐梓林", "红牌楼", "建设路", "二仙桥", "龙潭寺",
            "茶店子", "国宾", "驷马桥", "麓湖", "双流协和", "双流东升", "双流空港",
            "龙泉驿城区", "龙泉驿大面", "温江光华", "温江老城", "新都城区",
            "新都大丰", "郫都犀浦", "郫都城区", "青白江", "新津", "都江堰"
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("选择板块")
            .setItems(boards) { _, which ->
                startActivity(Intent(this, BoardActivity::class.java)
                    .putExtra("board", boards[which]))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun go() {
        val name = etName.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, "请输入小区名称", Toast.LENGTH_SHORT).show()
            return
        }
        val budget = etBudget.text.toString().trim().toDoubleOrNull()
        if (budget == null || budget <= 0) {
            Toast.makeText(this, "请输入有效预算", Toast.LENGTH_SHORT).show()
            return
        }
        if (!BeikeWeb.hasLoginMarker()) {
            Toast.makeText(this, "请先登录贝壳", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, LoginActivity::class.java))
            return
        }
        val needElev = findViewById<android.widget.Switch>(R.id.swElevator).isChecked

        startActivity(Intent(this, ResultActivity::class.java).apply {
            putExtra("name", name)
            putExtra("budget", budget)
            putExtra("elevator", needElev)
        })
    }
}
