package com.example.dynip.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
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
    private lateinit var etBackupPwd: EditText
    private lateinit var exportLauncher: androidx.activity.result.ActivityResultLauncher<String>
    private lateinit var importLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private var busy = false
    // 程序回写 isChecked 时不能触发业务逻辑，否则 onResume 会误开关规则
    private var suppressSwitchEvent = false

    /** dp 换算：避免裸像素在高密度屏上被压缩，与配置页尺寸一致 */
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        state = RuleState(this)
        engine = Engine(cfg, state)
        title = "DynIP Mobile"

        // SAF 文件选择器：无需存储权限，由系统授予临时读写 URI 权限
        exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) doExport(uri)
        }
        importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) doImport(uri)
        }

        // 外层：上方字段/日志区可滚动，下方备份区吸底固定
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F3F4"))
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(16f))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        outer.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // ① 公网 IP：进入页面即可看到，单独成卡、最显眼
        val ipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg("#E8F0FE", "#D2E3FC")
            setPadding(dp(24f), dp(18f), dp(24f), dp(18f))
        }
        tvIp = TextView(this).apply {
            text = getString(R.string.hint_ip)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1557B0"))
            gravity = Gravity.CENTER
        }
        ipCard.addView(tvIp, wrapLp())
        root.addView(ipCard, cardLp())

        // ② 总开关：大字号 + 整卡可点 + 颜色随状态变化
        switchCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#F1F3F4", "#E8EAED")
            setPadding(dp(24f), dp(18f), dp(24f), dp(18f))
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

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F6FBF8", "#CEE8D9")
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        tvStatus = TextView(this).apply {
            text = "状态：读取中…"
            textSize = 15f
            setTextColor(Color.parseColor("#202124"))
        }
        statusCard.addView(tvStatus, wrapLp())
        root.addView(statusCard, cardLp())

        // ③ 三云勾选：垂直排列、统一左对齐
        val cloudCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFF9F2", "#F5DCC3")
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        }
        cbLh = CheckBox(this).apply {
            text = "腾讯云轻量防火墙"; isChecked = true; textSize = 17f; setPadding(dp(8f), dp(8f), 0, dp(8f))
        }
        // EO 免费版基础访问管控不支持「放行」，App 改用排他拦截（not(... in...) + Deny）
        // 实现只放行当前 IP；会拦截其他来源访问，故 EO 默认不勾选，按需开启。
        // ESA 默认勾选。
        cbEo = CheckBox(this).apply {
            text = "腾讯云EdgeOne"; isChecked = false; textSize = 17f; setPadding(dp(8f), dp(8f), 0, dp(8f))
        }
        cbEsa = CheckBox(this).apply {
            text = "阿里云 ESA"; isChecked = true; textSize = 17f; setPadding(dp(8f), dp(8f), 0, dp(8f))
        }
        listOf(cbLh, cbEo, cbEsa).forEach { cloudCard.addView(it, wrapLp()) }
        root.addView(cloudCard, cardLp())

        // ④ 操作按钮
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg("#F1F3F4", "#E8EAED")
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }
        // 三个按钮各用一种柔和色，便于快速区分
        val btnRefreshIp = actionButton("刷新当前 IP", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnSettings = actionButton(getString(R.string.btn_settings), "#E6F4EA", "#1E8E3E", "#137333")
        val btnClearLog = actionButton("清空日志", "#FEF7E0", "#F9AB00", "#A8660D")
        listOf(btnRefreshIp, btnSettings, btnClearLog).forEach { b ->
            btnRow.addView(b, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(btnRow, cardLp())

        val logCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F8FAFF", "#D2E3FC")
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        logCard.addView(TextView(this).apply {
            text = "运行日志"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }, wrapLp())
        tvLog = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#3C4043"))
            setPadding(0, dp(8f), 0, 0)
        }
        logCard.addView(tvLog, wrapLp())
        root.addView(logCard, cardLp(bottom = 0f))

        // ⑤ 配置备份（密码加密，可换机导入）：吸底固定，不随字段滚动
        val backupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F3F0FF", "#D8CEF5")
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
        }
        backupCard.addView(TextView(this).apply {
            text = "配置备份（密码加密）"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#3C4043"))
            setPadding(0, 0, 0, dp(6f))
        }, wrapLp())
        backupCard.addView(TextView(this).apply {
            text = "备份密码"
            textSize = 14f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, dp(8f), 0, dp(4f))
        }, wrapLp())
        etBackupPwd = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
            textSize = 14f
            setTextColor(Color.parseColor("#202124"))
            setSingleLine(true)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1f), Color.parseColor("#DADCE0"))
            }
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        }
        backupCard.addView(etBackupPwd, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(10f)) })

        val backupRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnExport = dialogButton("导出配置", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnImport = dialogButton("导入配置", "#F1F3F4", "#DADCE0", "#5F6368")
        backupRow.addView(btnExport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupRow.addView(btnImport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupCard.addView(backupRow)
        outer.addView(backupCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8f), 0, 0) })

        setContentView(outer)

        L.onRender { text -> runOnUiThread { tvLog.text = text } }

        switchCard.setOnClickListener { switchEnable.toggle() }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnClearLog.setOnClickListener { L.clear() }
        btnRefreshIp.setOnClickListener { refreshPublicIp() }
        btnExport.setOnClickListener { exportLauncher.launch("dynip-backup.txt") }
        btnImport.setOnClickListener { importLauncher.launch(arrayOf("text/plain", "application/octet-stream")) }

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
        cornerRadius = dp(18f).toFloat()
        setColor(Color.parseColor(fill))
        if (stroke != null) setStroke(dp(2f), Color.parseColor(stroke))
    }

    /** 主页操作按钮：柔和底色 + 描边 + 同色系文字，三按钮各一色 */
    private fun actionButton(text: String, fill: String, stroke: String, textColor: String) =
        Button(this).apply {
            this.text = text
            textSize = 13f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(fill))
                setStroke(dp(1f), Color.parseColor(stroke))
            }
            setTextColor(Color.parseColor(textColor))
        }

    /** 备份区按钮：与配置页原按钮样式一致 */
    private fun dialogButton(text: String, fill: String, stroke: String, textColor: String) =
        Button(this).apply {
            this.text = text
            textSize = 14f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(fill))
                setStroke(dp(1f), Color.parseColor(stroke))
            }
            setTextColor(Color.parseColor(textColor))
        }

    private fun wrapLp(top: Float = 0f) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, dp(top), 0, 0)
    }

    private fun cardLp(bottom: Float = 16f) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        setMargins(0, 0, 0, dp(bottom))
    }

    // ── 配置备份：密码加密导出/导入，逻辑与配置页原实现一致 ──
    private fun currentPassword(): CharArray? {
        val pwd = etBackupPwd.text.toString()
        if (pwd.isEmpty()) {
            Toast.makeText(this, "请先填写备份密码", Toast.LENGTH_SHORT).show()
            return null
        }
        return pwd.toCharArray()
    }

    private fun doExport(uri: Uri) {
        val pwd = currentPassword() ?: return
        try {
            val payload = ConfigBackup.encrypt(cfg.exportJson(), pwd)
            contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                ?: throw IllegalStateException("无法写入文件")
            Toast.makeText(this, "已导出（密码与文件分开保管）", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun doImport(uri: Uri) {
        val pwd = currentPassword() ?: return
        try {
            val text = contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
                ?: throw IllegalStateException("无法读取文件")
            val json = ConfigBackup.decrypt(text, pwd)
                ?: throw IllegalStateException("密码错误或文件损坏")
            val count = cfg.importJson(json)
            if (count <= 0) throw IllegalStateException("配置格式不兼容")
            Toast.makeText(this, "已导入 $count 项配置", Toast.LENGTH_LONG).show()
            etBackupPwd.setText("")
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
