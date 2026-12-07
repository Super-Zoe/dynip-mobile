package com.example.dynip.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.dynip.R
import com.example.dynip.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var cfg: SecureConfig
    private lateinit var state: RuleState
    private lateinit var engine: Engine
    private lateinit var switchCard: LinearLayout
    private lateinit var switchEnable: Switch
    private lateinit var tvSwitchHint: TextView
    private lateinit var tvIp: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var cbLh: CheckBox
    private lateinit var cbEo: CheckBox
    private lateinit var cbEsa: CheckBox
    private var busy = false
    // 程序回写 isChecked 时不能触发业务逻辑，否则 onResume 会误开关规则
    private var suppressSwitchEvent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        state = RuleState(this)
        engine = Engine(cfg, state)
        title = "DynIP Mobile"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 20, 32, 24)
        }
        val scroll = ScrollView(this).apply {
            addView(root, ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT))
        }

        // ① 公网 IP：进入页面即可看到，单独成卡、最显眼
        val ipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg("#E8F0FE")
            setPadding(24, 18, 24, 18)
        }
        tvIp = TextView(this).apply {
            text = getString(R.string.hint_ip)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1557B0"))
            gravity = Gravity.CENTER
        }
        ipCard.addView(tvIp, wrapLp())
        ipCard.addView(TextView(this).apply {
            text = "本机出口公网 IP（刷新后立即更新）"
            textSize = 12f
            setTextColor(Color.parseColor("#5F6368"))
            gravity = Gravity.CENTER
        }, wrapLp(top = 4))
        root.addView(ipCard, cardLp())

        // ② 总开关：大字号 + 整卡可点 + 颜色随状态变化
        switchCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#F1F3F4")
            setPadding(24, 18, 24, 18)
            isClickable = true
        }
        switchEnable = Switch(this).apply {
            text = getString(R.string.switch_enable)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        switchCard.addView(switchEnable, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tvSwitchHint = TextView(this).apply {
            text = "已关闭"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#5F6368"))
        }
        switchCard.addView(tvSwitchHint, wrapLp())
        root.addView(switchCard, cardLp())

        tvStatus = TextView(this).apply {
            text = "状态：读取中…"
            textSize = 15f
            setTextColor(Color.parseColor("#202124"))
            setPadding(4, 0, 4, 4)
        }
        root.addView(tvStatus, cardLp(bottom = 8))

        // ③ 三云勾选：垂直排列、统一左对齐
        val cloudCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#DADCE0")
            setPadding(24, 16, 24, 12)
        }
        cloudCard.addView(TextView(this).apply {
            text = "要管理的云（各自独立规则）"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#3C4043"))
        }, wrapLp())
        cbLh = CheckBox(this).apply {
            text = "腾讯云轻量防火墙"; isChecked = true; textSize = 17f; setPadding(8, 8, 0, 8)
        }
        // EO 免费版基础访问管控不支持「放行」动作，独立放行规则能否生效需真机验证；
        // 默认不勾选，先验证确定可行的轻量 + ESA，再手动勾 EO 测试。
        cbEo = CheckBox(this).apply {
            text = "EdgeOne（实验性）"; isChecked = false; textSize = 17f; setPadding(8, 8, 0, 8)
        }
        cbEsa = CheckBox(this).apply {
            text = "阿里云 ESA"; isChecked = true; textSize = 17f; setPadding(8, 8, 0, 8)
        }
        listOf(cbLh, cbEo, cbEsa).forEach { cloudCard.addView(it, wrapLp()) }
        root.addView(cloudCard, cardLp())

        // ④ 操作按钮
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnRefreshIp = Button(this).apply { text = "刷新当前 IP"; textSize = 13f }
        val btnSettings = Button(this).apply { text = getString(R.string.btn_settings); textSize = 13f }
        val btnClearLog = Button(this).apply { text = "清空日志"; textSize = 13f }
        listOf(btnRefreshIp, btnSettings, btnClearLog).forEach { b ->
            btnRow.addView(b, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(btnRow, cardLp())

        root.addView(TextView(this).apply {
            text = "注意：手机流量多为运营商共享出口 IP，放行它等于放行同一出口的其他用户。请在可信网络下使用，或改用 WireGuard/Tailscale。"
            textSize = 12f
            setTextColor(Color.parseColor("#B3261E"))
            setPadding(4, 4, 4, 8)
        }, cardLp())

        root.addView(TextView(this).apply {
            text = "运行日志"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }, wrapLp(top = 4))
        tvLog = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#3C4043"))
            setPadding(0, 8, 0, 0)
        }
        root.addView(tvLog, wrapLp())

        setContentView(scroll)

        L.onLine { line -> runOnUiThread { tvLog.append(line + "\n") } }

        switchCard.setOnClickListener { switchEnable.toggle() }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnClearLog.setOnClickListener { tvLog.text = "" }
        btnRefreshIp.setOnClickListener { refreshPublicIp() }

        switchEnable.setOnCheckedChangeListener { _, checked ->
            if (busy || suppressSwitchEvent) return@setOnCheckedChangeListener
            if (checked) {
                lifecycleScope.launch {
                    busy = true; switchEnable.isEnabled = false
                    val r = engine.enable(cbLh.isChecked, cbEo.isChecked, cbEsa.isChecked)
                    Toast.makeText(this@MainActivity, r.message, Toast.LENGTH_LONG).show()
                    refreshPublicIp()
                    refreshStatus()
                    setSwitchSilently(r.ok)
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

        requestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshPublicIp()
    }

    /** 网络请求必须放 IO 线程，否则主线程直接抛 NetworkOnMainThreadException */
    private fun refreshPublicIp() {
        lifecycleScope.launch {
            val ip = withContext(Dispatchers.IO) {
                try { IpFetcher.fetch() } catch (e: Exception) { null }
            }
            if (ip == null) {
                tvIp.text = "获取失败，点「刷新当前 IP」重试"
            } else {
                tvIp.text = ip
                L.d("界面显示公网 IP: $ip")
            }
        }
    }

    private fun setSwitchSilently(checked: Boolean) {
        suppressSwitchEvent = true
        switchEnable.isChecked = checked
        suppressSwitchEvent = false
    }

    private fun refreshStatus() {
        val s = state.load()
        setSwitchSilently(s.enabled)
        tvSwitchHint.text = if (s.enabled) "已开启" else "已关闭"
        val onColor = if (s.enabled) "#1E8E3E" else "#5F6368"
        tvSwitchHint.setTextColor(Color.parseColor(onColor))
        (switchCard.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (s.enabled) "#E6F4EA" else "#F1F3F4"))
        tvStatus.text = if (s.enabled) "状态：已放行 ${s.ip}" else "状态：未启用"
    }

    private fun roundedBg(fill: String, stroke: String? = null) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 18f
        setColor(Color.parseColor(fill))
        if (stroke != null) setStroke(2, Color.parseColor(stroke))
    }

    private fun wrapLp(top: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, top, 0, 0)
    }

    private fun cardLp(bottom: Int = 16) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, 0, 0, bottom)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
