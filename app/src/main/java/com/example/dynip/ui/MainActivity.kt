package com.example.dynip.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.dynip.R
import com.example.dynip.core.*
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var cfg: SecureConfig
    private lateinit var state: RuleState
    private lateinit var engine: Engine
    private lateinit var switchEnable: Switch
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var cbLh: CheckBox
    private lateinit var cbEo: CheckBox
    private lateinit var cbEsa: CheckBox
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        state = RuleState(this)
        engine = Engine(cfg, state)
        title = "DynIP Mobile"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        val scroll = ScrollView(this).apply { addView(root) }

        tvStatus = TextView(this).apply { textSize = 20f; setPadding(0, 0, 0, 8) }
        tvLog = TextView(this).apply { textSize = 13f; setPadding(0, 16, 0, 0) }

        switchEnable = Switch(this).apply { text = getString(R.string.switch_enable); textSize = 17f; setPadding(0, 8, 0, 8) }

        cbLh = CheckBox(this).apply { text = "轻量防火墙"; isChecked = true }
        // EO 免费版基础访问管控不支持「放行」动作，独立放行规则能否生效需真机验证；
        // 默认不勾选，先验证确定可行的轻量 + ESA，再手动勾 EO 测试。
        cbEo = CheckBox(this).apply { text = "EdgeOne（实验性）"; isChecked = false }
        cbEsa = CheckBox(this).apply { text = "阿里云 ESA"; isChecked = true }

        val tvCloudLabel = TextView(this).apply { text = "要管理的云（各自独立规则）："; textSize = 14f; setPadding(0, 12, 0, 0) }
        val rowCb = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; addView(cbLh); addView(cbEo); addView(cbEsa) }

        val btnSettings = Button(this).apply { text = getString(R.string.btn_settings) }
        val btnRefreshIp = Button(this).apply { text = "刷新当前 IP" }
        val btnClearLog = Button(this).apply { text = "清空日志" }

        val tvWarning = TextView(this).apply {
            text = "注意：手机流量多为运营商共享出口 IP，放行它等于放行同一出口的其他用户。请在可信网络下使用，或改用 WireGuard/Tailscale。"
            textSize = 12f; setPadding(0, 12, 0, 0)
        }

        root.addView(tvStatus)
        root.addView(tvCloudLabel)
        root.addView(rowCb)
        root.addView(switchEnable)
        root.addView(btnRefreshIp)
        root.addView(btnSettings)
        root.addView(btnClearLog)
        root.addView(tvWarning)
        root.addView(tvLog)

        setContentView(scroll)

        L.onLine { line -> runOnUiThread { tvLog.append(line + "\n") } }

        refreshStatus()
        requestNotificationPermission()

        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnClearLog.setOnClickListener { tvLog.text = "" }
        btnRefreshIp.setOnClickListener {
            lifecycleScope.launch {
                try { tvStatus.text = "当前公网 IP：${IpFetcher.fetch()}" }
                catch (e: Exception) { Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show() }
            }
        }

        switchEnable.setOnCheckedChangeListener { _, checked ->
            if (busy) return@setOnCheckedChangeListener
            if (checked) {
                lifecycleScope.launch {
                    busy = true; switchEnable.isEnabled = false
                    val r = engine.enable(cbLh.isChecked, cbEo.isChecked, cbEsa.isChecked)
                    Toast.makeText(this@MainActivity, r.message, Toast.LENGTH_LONG).show()
                    refreshStatus()
                    switchEnable.isChecked = r.ok
                    busy = false; switchEnable.isEnabled = true
                }
            } else {
                lifecycleScope.launch {
                    busy = true; switchEnable.isEnabled = false
                    val r = engine.disable()
                    Toast.makeText(this@MainActivity, r.message, Toast.LENGTH_LONG).show()
                    refreshStatus()
                    busy = false; switchEnable.isEnabled = true
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val s = state.load()
        switchEnable.isChecked = s.enabled
        tvStatus.text = if (s.enabled) "状态：已放行 ${s.ip}" else "状态：未启用"
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
