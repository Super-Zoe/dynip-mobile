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
import android.text.Spannable
import android.text.SpannableString
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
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

    /** 卡片标题：彩色实心圆点 ● + 加粗标题，一眼可辨 */
    private fun dottedTitle(text: String, dotColor: String) = TextView(this).apply {
        val sp = SpannableString("●  $text")
        sp.setSpan(ForegroundColorSpan(Color.parseColor(dotColor)), 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        this.text = sp
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#3C4043"))
    }

    private fun titleLp() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(0, 0, 0, dp(6f)) }

    /** 折叠卡片专用文字按钮：外观保持原样，但只有文字本身可点击 */
    private fun foldText(text: String, fill: String, stroke: String, textColor: String) =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(Color.parseColor(textColor))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(fill))
                setStroke(dp(1f), Color.parseColor(stroke))
            }
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            minimumHeight = dp(48f)
            isClickable = false
            highlightColor = Color.TRANSPARENT
            movementMethod = LinkMovementMethod.getInstance()
        }

    /** 仅给文字加点击片段；表单只隐藏不销毁，输入值与校验/提交逻辑不受影响 */
    private fun bindFold(
        label: TextView,
        body: LinearLayout,
        collapsedText: String,
        expandedText: String,
        textColor: String
    ) {
        fun render(expanded: Boolean) {
            val text = if (expanded) "▾  $expandedText" else "▸  $collapsedText"
            val sp = SpannableString(text)
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    body.visibility = if (body.visibility == View.GONE) View.VISIBLE else View.GONE
                    render(body.visibility == View.VISIBLE)
                }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = Color.parseColor(textColor)
                    ds.isUnderlineText = false
                }
            }, 0, sp.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            label.text = sp
            label.contentDescription = if (expanded) "$expandedText，点击收起" else "$collapsedText，点击展开"
        }
        body.visibility = View.GONE
        render(false)
    }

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

        // 单一滚动容器：所有卡片（含配置备份）按序排列，取消吸底固定
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F3F4"))
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }

        // 卡片内的小输入框（自定义参数用），白底圆角 + 明文
        fun inlineField(parent: LinearLayout, label: String, initial: String, hint: String): EditText {
            parent.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(Color.parseColor("#5F6368"))
                setPadding(0, dp(10f), 0, dp(4f))
            }, wrapLp())
            return EditText(this).apply {
                setText(initial)
                this.hint = hint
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
                parent.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        }

        // ① 公网 IP：进入页面即可看到，单独成卡、最显眼
        val ipCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#E8F0FE", "#D2E3FC")
            setPadding(dp(24f), dp(18f), dp(24f), dp(18f))
        }
        ipCard.addView(dottedTitle("公网 IP", "#1A73E8"), titleLp())
        tvIp = TextView(this).apply {
            text = getString(R.string.hint_ip)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1557B0"))
            gravity = Gravity.CENTER
        }
        ipCard.addView(tvIp, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(ipCard, cardLp())

        // ② 放行参数：公网 IP 下方唯一参数卡；端口/协议全 App 只保留这一份
        val ruleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F8FAFF", "#D2E3FC")
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
        }
        ruleCard.addView(dottedTitle("放行参数", "#1A73E8"), titleLp())
        val etRulePorts = inlineField(ruleCard, "放行端口（如 22 或 8000,8001）", cfg.lhPorts, "22")
        ruleCard.addView(TextView(this).apply {
            text = "传输协议"
            textSize = 13f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, dp(10f), 0, dp(4f))
        }, wrapLp())
        val ruleProtoGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbRuleTcp = RadioButton(this).apply { text = "TCP"; textSize = 14f }
        val rbRuleUdp = RadioButton(this).apply { text = "UDP"; textSize = 14f }
        ruleProtoGroup.addView(rbRuleTcp)
        ruleProtoGroup.addView(rbRuleUdp)
        ruleProtoGroup.check(if (cfg.lhProtocol.equals("UDP", ignoreCase = true)) rbRuleUdp.id else rbRuleTcp.id)
        ruleCard.addView(ruleProtoGroup, wrapLp())
        val btnSaveRule = actionButton("保存放行参数", "#E8F0FE", "#1A73E8", "#1557B0")
        ruleCard.addView(btnSaveRule, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(12f), 0, 0) })

        // 自定义放行参数：并入本卡作为浅绿子区，默认收起只留文字入口；端口/协议复用上方字段
        val customSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#E6F4F1", "#BFE3D9")
            setPadding(dp(14f), dp(10f), dp(14f), dp(14f))
        }
        ruleCard.addView(customSection, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(14f), 0, 0) })
        val tvFoldCustom = foldText("", "#E6F4F1", "#BFE3D9", "#00897B")
        customSection.addView(tvFoldCustom, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val customBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cbUseCustom = CheckBox(this).apply {
            text = "使用自定义 IP（开启后按上方放行参数放行）"
            isChecked = cfg.useCustomIp
            textSize = 14f
            setPadding(dp(8f), dp(4f), 0, dp(4f))
        }
        customBody.addView(cbUseCustom, wrapLp(dp(8f)))
        val etCustomIp = inlineField(customBody, "IP 地址（如 203.0.113.10）", cfg.customIp, "留空则使用自动获取的公网 IP")
        val btnSaveCustom = actionButton("保存自定义参数", "#E6F4EA", "#1E8E3E", "#137333")
        customBody.addView(btnSaveCustom, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(12f), 0, 0) })
        customSection.addView(customBody, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bindFold(tvFoldCustom, customBody, "自定义放行参数", "自定义放行参数 · 已展开", "#00897B")
        root.addView(ruleCard, cardLp())

        // ④ 总开关：大字号 + 整卡可点 + 颜色随状态变化
        switchCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F1F3F4", "#E8EAED")
            setPadding(dp(24f), dp(18f), dp(24f), dp(18f))
            isClickable = true
        }
        switchCard.addView(dottedTitle("临时放行", "#1A73E8"), titleLp())
        val switchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        switchEnable = Switch(this).apply {
            text = getString(R.string.switch_enable)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        switchRow.addView(switchEnable, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tvSwitchHint = TextView(this).apply {
            text = "已关闭"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#5F6368"))
        }
        switchRow.addView(tvSwitchHint, wrapLp())
        switchCard.addView(switchRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(switchCard, cardLp())

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F6FBF8", "#CEE8D9")
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        statusCard.addView(dottedTitle("放行状态", "#1E8E3E"), titleLp())
        tvStatus = TextView(this).apply {
            text = "读取中…"
            textSize = 15f
            setTextColor(Color.parseColor("#202124"))
        }
        statusCard.addView(tvStatus, wrapLp())
        root.addView(statusCard, cardLp())

        // ⑤ 三云勾选：垂直排列、统一左对齐
        val cloudCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFF9F2", "#F5DCC3")
            setPadding(dp(16f), dp(8f), dp(16f), dp(12f))
        }
        cloudCard.addView(dottedTitle("要管理的云", "#F9AB00"), titleLp())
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

        // ⑥ 操作按钮：三色区分，整块成卡并带标题
        val btnCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F1F3F4", "#E8EAED")
            setPadding(dp(12f), dp(8f), dp(12f), dp(12f))
        }
        btnCard.addView(dottedTitle("快捷操作", "#5F6368"), titleLp())
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnRefreshIp = actionButton("刷新当前 IP", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnSettings = actionButton(getString(R.string.btn_settings), "#E6F4EA", "#1E8E3E", "#137333")
        val btnClearLog = actionButton("清空日志", "#FEF7E0", "#F9AB00", "#A8660D")
        listOf(btnRefreshIp, btnSettings, btnClearLog).forEach { b ->
            btnRow.addView(b, LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        btnCard.addView(btnRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(btnCard, cardLp())

        val logCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F8FAFF", "#D2E3FC")
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        logCard.addView(dottedTitle("运行日志", "#1A73E8"), titleLp())
        tvLog = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#3C4043"))
            setPadding(0, dp(4f), 0, 0)
        }
        logCard.addView(tvLog, wrapLp())
        root.addView(logCard, cardLp())

        // ⑦ 配置备份：默认收起，只留文字入口；展开后保留原有密码框与导出/导入按钮
        val backupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F3F0FF", "#D8CEF5")
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
        }
        val tvFoldBackup = foldText("", "#F3F0FF", "#D8CEF5", "#7B1FA2")
        backupCard.addView(tvFoldBackup, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val backupBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        backupBody.addView(dottedTitle("配置备份（密码加密）", "#7B1FA2"), titleLp())
        backupBody.addView(TextView(this).apply {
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
        backupBody.addView(etBackupPwd, LinearLayout.LayoutParams(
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
        backupBody.addView(backupRow)
        backupCard.addView(backupBody, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bindFold(tvFoldBackup, backupBody, "配置备份", "配置备份 · 已展开", "#7B1FA2")
        root.addView(backupCard, cardLp(bottom = 0f))

        setContentView(scroll)

        L.onRender { text -> runOnUiThread { tvLog.text = text } }

        // 放行参数：端口/协议独立保存，全 App 共用 cfg.lhPorts / cfg.lhProtocol
        btnSaveRule.setOnClickListener {
            cfg.lhPorts = etRulePorts.text.toString().trim().ifBlank { "22" }
            cfg.lhProtocol = if (rbRuleUdp.isChecked) "UDP" else "TCP"
            Toast.makeText(this, "已保存放行参数", Toast.LENGTH_SHORT).show()
        }

        // 自定义参数：只负责开关与 IP，端口/协议复用上方「放行参数」
        cbUseCustom.setOnCheckedChangeListener { _, checked ->
            if (checked && !IpFetcher.isValidIPv4(etCustomIp.text.toString().trim())) {
                cbUseCustom.isChecked = false
                Toast.makeText(this, "请先填写合法的 IPv4 地址", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            cfg.useCustomIp = checked
            refreshPublicIp()
        }
        btnSaveCustom.setOnClickListener {
            val use = cbUseCustom.isChecked
            val ip = etCustomIp.text.toString().trim()
            if (use && !IpFetcher.isValidIPv4(ip)) {
                Toast.makeText(this, "请输入合法 IPv4 地址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            cfg.useCustomIp = use
            cfg.customIp = ip
            refreshPublicIp()
            Toast.makeText(this, "已保存自定义参数", Toast.LENGTH_SHORT).show()
        }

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

    /** 自定义开启且 IP 合法时显示手填 IP，否则自动获取公网 IP */
    private fun refreshPublicIp() {
        if (cfg.useCustomIp && IpFetcher.isValidIPv4(cfg.customIp)) {
            tvIp.text = cfg.customIp.trim()
            return
        }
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
        tvStatus.text = if (s.enabled) "已放行 ${s.ip}" else "未启用"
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

    // ── 配置备份：密码加密导出/导入 ──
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
            recreate()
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
