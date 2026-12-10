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
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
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
    private lateinit var btnToggle: Button
    private lateinit var tvIpLabel: TextView
    private lateinit var tvIp: TextView
    private lateinit var btnBackup: Button
    private lateinit var tvLog: TextView
    private lateinit var cbLh: CheckBox
    private lateinit var cbEo: CheckBox
    private lateinit var cbEsa: CheckBox
    private lateinit var cbFollowEgress: CheckBox
    private lateinit var etBackupPwd: EditText
    private lateinit var exportLauncher: androidx.activity.result.ActivityResultLauncher<String>
    private lateinit var importLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private var busy = false
    private var ipRefreshSeq = 0
    /** 当前展示的出口协议，仅用于 IP 标注；开启自动跟随时显示 */
    private var currentEgressProtocol: String = ""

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

    /** 表单标签：字段名称加粗深色，括号内示例提示不加粗灰色（IP 地址等字段同样规则） */
    private fun fieldLabel(full: String): SpannableString {
        val sp = SpannableString(full)
        val cut = full.indexOf('（')
        if (cut > 0) {
            sp.setSpan(StyleSpan(Typeface.BOLD), 0, cut, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#202124")), 0, cut, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#9AA0A6")), cut, full.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            sp.setSpan(StyleSpan(Typeface.BOLD), 0, full.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#202124")), 0, full.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    /** 字段变更即时落盘：无需保存按钮，保留原有 trim / 默认值规则 */
    private fun afterText(edit: EditText, action: (android.text.Editable?) -> Unit) {
        edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = action(s)
        })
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

        // 卡片内的小输入框，白底圆角 + 明文
        fun inlineField(parent: LinearLayout, label: String, initial: String, hint: String, showLabel: Boolean = true): EditText {
            if (showLabel) {
                parent.addView(TextView(this).apply {
                    text = fieldLabel(label)
                    textSize = 13f
                    setPadding(0, dp(10f), 0, dp(4f))
                }, wrapLp())
            }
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
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (!showLabel) setMargins(0, dp(10f), 0, 0) })
            }
        }

        // ① 放行参数：公网 IP + 端口/协议 + 自定义 IP，全 App 仅此一处配置
        val ruleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F8FAFF", "#D2E3FC")
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
        }
        // IP 标注随「使用自定义 IP」切换：未勾选点标注刷新公网 IP，勾选点标注/IP 刷新当前 IP
        tvIpLabel = TextView(this).apply {
            text = if (cfg.useCustomIp) "自定义IP" else "公网IP"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1A73E8"))
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            isClickable = true
            setOnClickListener { refreshPublicIp(showFeedback = true) }
        }
        ruleCard.addView(tvIpLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        tvIp = TextView(this).apply {
            text = getString(R.string.hint_ip)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1557B0"))
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { refreshPublicIp(showFeedback = true) }
        }
        ruleCard.addView(tvIp, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(6f)) })

        val etRulePorts = inlineField(ruleCard, "放行端口（如 22 或 8000,8001）", cfg.lhPorts, "22")
        // 传输协议标签与 TCP/UDP 同行：左侧标签、右侧选项，垂直居中
        val protoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        protoRow.addView(TextView(this).apply {
            text = fieldLabel("传输协议")
            textSize = 13f
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(10f), dp(12f), dp(4f)) })
        val ruleProtoGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbRuleTcp = RadioButton(this).apply { text = "TCP"; textSize = 14f }
        val rbRuleUdp = RadioButton(this).apply { text = "UDP"; textSize = 14f }
        ruleProtoGroup.addView(rbRuleTcp)
        ruleProtoGroup.addView(rbRuleUdp)
        ruleProtoGroup.check(if (cfg.lhProtocol.equals("UDP", ignoreCase = true)) rbRuleUdp.id else rbRuleTcp.id)
        protoRow.addView(ruleProtoGroup, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(10f), 0, dp(4f)) })
        ruleCard.addView(protoRow, wrapLp())

        // 自动跟随当前出口协议：默认开启，IP 显示与轻量规则共用同一判定；自定义 IP 模式下自动失效
        cbFollowEgress = CheckBox(this).apply {
            text = "自动跟随当前出口协议"
            isChecked = cfg.followEgressIp
            textSize = 14f
            setPadding(dp(8f), dp(4f), 0, dp(4f))
        }
        ruleCard.addView(cbFollowEgress, wrapLp(10f))
        cbFollowEgress.setOnCheckedChangeListener { _, checked ->
            cfg.followEgressIp = checked
            L.i("自动跟随当前出口协议已${if (checked) "开启" else "关闭"}")
            refreshPublicIp()
        }

        val cbUseCustom = CheckBox(this).apply {
            text = "使用自定义 IP"
            isChecked = cfg.useCustomIp
            textSize = 14f
            setPadding(dp(8f), dp(4f), 0, dp(4f))
        }
        ruleCard.addView(cbUseCustom, wrapLp(10f))
        // 删除「IP 地址」标签文字，仅保留输入框与 hint
        val etCustomIp = inlineField(ruleCard, "", cfg.customIp, "留空则使用自动获取的公网 IP", showLabel = false)
        root.addView(ruleCard, cardLp())

        // ② 放行范围：无标题，卡片内左右两栏；左侧三云选项纵向靠左，右侧圆形按钮垂直居中、右对齐
        val cloudCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#FFF9F2", "#F5DCC3")
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        }
        val cloudChecks = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 默认三项全勾选；已保存过则以历史勾选状态为准（监听器在初值之后挂，不触发回写）
        cbLh = CheckBox(this).apply {
            text = "腾讯云轻量防火墙"; isChecked = cfg.useLh; textSize = 15f; setPadding(dp(8f), dp(6f), 0, dp(6f))
        }
        // EO 免费版基础访问管控不支持「放行」，App 改用排他拦截（not(... in...) + Deny）
        cbEo = CheckBox(this).apply {
            text = "腾讯云EdgeOne"; isChecked = cfg.useEo; textSize = 15f; setPadding(dp(8f), dp(6f), 0, dp(6f))
        }
        cbEsa = CheckBox(this).apply {
            text = "阿里云 ESA"; isChecked = cfg.useEsa; textSize = 15f; setPadding(dp(8f), dp(6f), 0, dp(6f))
        }
        cbLh.setOnCheckedChangeListener { _, checked -> cfg.useLh = checked }
        cbEo.setOnCheckedChangeListener { _, checked -> cfg.useEo = checked }
        cbEsa.setOnCheckedChangeListener { _, checked -> cfg.useEsa = checked }
        listOf(cbLh, cbEo, cbEsa).forEach { cb ->
            cloudChecks.addView(cb, wrapLp())
        }
        cloudCard.addView(cloudChecks, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { setMargins(0, 0, dp(16f), 0) })

        // ③ 临时放行：圆形按钮移入放行范围卡右侧；样式、文字、状态与点击逻辑不变
        btnToggle = Button(this).apply {
            text = "OFF"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#9AA0A6"))
                setStroke(dp(2f), Color.parseColor("#5F6368"))
            }
        }
        cloudCard.addView(btnToggle, LinearLayout.LayoutParams(dp(88f), dp(88f)).apply {
            gravity = Gravity.END
        })
        root.addView(cloudCard, cardLp())

        // ④ 操作按钮：三色区分，整块成卡，不加标题文字
        val btnCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F1F3F4", "#E8EAED")
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
        }
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSettings = actionButton(getString(R.string.btn_settings), "#E6F4EA", "#1E8E3E", "#137333")
        btnBackup = actionButton("配置备份", "#F3E8FD", "#7B1FA2", "#7B1FA2")
        val btnClearLog = actionButton("清空日志", "#FEF7E0", "#F9AB00", "#A8660D")
        listOf(btnSettings, btnBackup, btnClearLog).forEach { b ->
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

        // ⑤ 配置备份：整卡默认隐藏，只有点按钮后才弹出；内容保留密码框与导出/导入
        val backupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F3F0FF", "#D8CEF5")
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
            visibility = View.GONE
        }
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
        // 两个按钮仅色系不同（蓝/绿），同为浅底 + 描边 + 同色系文字，视觉权重相当、均非实心主按钮
        val btnExport = dialogButton("导出配置", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnImport = dialogButton("导入配置", "#E6F4EA", "#1E8E3E", "#137333")
        backupRow.addView(btnExport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupRow.addView(btnImport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupBody.addView(backupRow)
        backupCard.addView(backupBody, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(backupCard, cardLp(bottom = 0f))

        setContentView(scroll)

        L.onRender { text -> runOnUiThread { tvLog.text = text } }

        // 放行参数即时落盘：端口 trim/默认 22，协议 TCP/UDP
        afterText(etRulePorts) { s ->
            val value = s?.toString()?.trim().orEmpty()
            cfg.lhPorts = value.ifBlank { "22" }
        }
        ruleProtoGroup.setOnCheckedChangeListener { _, id ->
            cfg.lhProtocol = if (id == rbRuleUdp.id) "UDP" else "TCP"
        }

        // 自定义 IP：开启时校验 IPv4/IPv6；输入合法即落盘并刷新显示
        cbUseCustom.setOnCheckedChangeListener { _, checked ->
            if (checked && !IpFetcher.isValidIp(etCustomIp.text.toString().trim())) {
                cbUseCustom.isChecked = false
                updateIpLabel()
                Toast.makeText(this, "请先填写合法的 IPv4 或 IPv6 地址", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            cfg.useCustomIp = checked
            updateIpLabel()
            refreshPublicIp()
        }
        afterText(etCustomIp) { s ->
            val ip = s?.toString()?.trim().orEmpty()
            if (IpFetcher.isValidIp(ip)) {
                cfg.customIp = ip
                if (cfg.useCustomIp) refreshPublicIp()
            }
        }

        btnToggle.setOnClickListener {
            if (busy) return@setOnClickListener
            val turnOn = !state.load().enabled
            lifecycleScope.launch {
                busy = true
                btnToggle.isEnabled = false
                renderToggle() // 立即进入 Running 态，后续 refreshStatus 也因 busy 保持 Running
                val r = if (turnOn) engine.enable(cbLh.isChecked, cbEo.isChecked, cbEsa.isChecked) else engine.disable()
                Toast.makeText(this@MainActivity, r.message, Toast.LENGTH_LONG).show()
                refreshPublicIp()
                // 按钮状态只跟随真实落盘状态，不用「操作是否全部成功」覆盖：
                // enable 部分云失败仍已 state.save(enabled=true)，disable 空状态早退仍为 OFF。
                refreshStatus()
                busy = false
                btnToggle.isEnabled = true
                renderToggle() // 恢复真实状态 ON/OFF
            }
        }

        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnClearLog.setOnClickListener { L.clear() }
        // 「配置备份」按钮兼作弹出/收起入口；无箭头符号，用底色深浅区分展开态
        btnBackup.setOnClickListener {
            val expand = backupCard.visibility == View.GONE
            backupCard.visibility = if (expand) View.VISIBLE else View.GONE
            renderBackupButton(expand)
            btnBackup.contentDescription = if (expand) "配置备份，点击收起" else "配置备份，点击弹出"
            if (expand) backupCard.post { scroll.smoothScrollTo(0, backupCard.top) }
        }
        renderBackupButton(false)
        btnExport.setOnClickListener { exportLauncher.launch("dynip-backup.txt") }
        btnImport.setOnClickListener { importLauncher.launch(arrayOf("text/plain", "application/octet-stream")) }

        requestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshPublicIp()
    }

    /**
     * IP 标注：自定义 IP 优先；公网模式下开启自动跟随时附带当前协议，
     * 让用户一眼看出显示的 IPv6/IPv4 与轻量写入的协议一致。
     */
    private fun updateIpLabel() {
        tvIpLabel.text = when {
            cfg.useCustomIp -> "自定义IP · ${IpFetcher.detectIpProtocol(cfg.customIp) ?: "IPv4"}"
            cfg.followEgressIp && currentEgressProtocol.isNotBlank() -> "公网IP · $currentEgressProtocol"
            else -> "公网IP"
        }
    }

    /**
     * 刷新当前 IP：自定义模式重新读取手填 IP，公网模式重新请求网络。
     * 自动跟随开启：只显示当前出口协议对应的单个地址（IPv6 优先，探测不到则 IPv4），
     * 且探测到协议/地址切换时，若正在放行则同步重建轻量规则。
     * 自动跟随关闭：恢复旧的双栈显示（v4 一行、v6 一行），轻量始终写 IPv4。
     */
    private fun refreshPublicIp(showFeedback: Boolean = false) {
        updateIpLabel()
        val seq = ++ipRefreshSeq
        if (cfg.useCustomIp) {
            val ip = cfg.customIp.trim()
            // 自定义 IP 忽略自动跟随结果，按其协议类型标注并展示单个地址
            currentEgressProtocol = IpFetcher.detectIpProtocol(ip).orEmpty()
            cfg.lastEgressProtocol = currentEgressProtocol
            updateIpLabel()
            if (IpFetcher.isValidIp(ip)) {
                tvIp.text = if (currentEgressProtocol == "IPv6") IpFetcher.normalizeIPv6(ip) ?: ip else ip
                tvIp.textSize = 26f
                if (showFeedback) Toast.makeText(this, "已刷新自定义 IP（$currentEgressProtocol）", Toast.LENGTH_SHORT).show()
            } else {
                tvIp.text = "自定义 IP 无效"
                tvIp.textSize = 26f
                if (showFeedback) Toast.makeText(this, "请先填写合法的 IPv4 或 IPv6 地址", Toast.LENGTH_SHORT).show()
            }
            return
        }

        tvIp.text = "刷新中…"
        tvIp.textSize = 26f
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try { IpFetcher.fetchForDisplay(cfg) } catch (e: Exception) { null }
            }
            if (seq != ipRefreshSeq) return@launch // 过期请求不覆盖最新一次点击的结果
            if (result == null) {
                tvIp.text = "获取失败，点击重试"
                tvIp.textSize = 26f
                if (showFeedback) Toast.makeText(this@MainActivity, "刷新失败，请重试", Toast.LENGTH_SHORT).show()
                return@launch
            }

            val egress = IpFetcher.chooseEgress(result.ipSet)
            val follow = cfg.followEgressIp
            val previousProtocol = cfg.lastEgressProtocol
            currentEgressProtocol = if (follow) egress?.protocol.orEmpty() else ""
            val protocolChanged = follow && egress != null && previousProtocol != egress.protocol
            if (follow && egress != null) cfg.lastEgressProtocol = egress.protocol
            updateIpLabel()

            val shown = if (follow && egress != null) {
                egress.ip
            } else {
                when {
                    result.ipSet.v6 != null && result.ipSet.v4 != null ->
                        "${result.ipSet.v4}\n${result.ipSet.v6}"
                    else -> result.display
                }
            }
            tvIp.text = shown
            tvIp.textSize = if (shown.contains("\n")) 19f else 26f
            L.d("界面显示公网 IP: $shown（v4=${result.ipSet.v4} v6=${result.ipSet.v6}，来源 ${result.source}，跟随=${if (follow) (egress?.protocol ?: "无结果") else "关闭"}）")
            if (showFeedback) {
                val tip = when {
                    result.fromCache -> "当前显示上次获取的 IP"
                    follow && egress != null -> "已刷新公网 IP（${egress.protocol}）"
                    else -> "已刷新公网 IP"
                }
                Toast.makeText(this@MainActivity, tip, Toast.LENGTH_SHORT).show()
            }

            // 协议切换的更新逻辑：已放行时只重建轻量规则，EO/ESA 不动；
            // busy 期间（用户正在开关）不抢跑，下一次刷新会再判定。
            if (protocolChanged && egress != null && state.load().enabled && !busy) {
                busy = true
                renderToggle()
                val r = engine.reapplyLh(result.ipSet, egress)
                // 重建失败时回退协议标记，下次刷新会再试，避免旧规则残留且不再更新
                if (!r.ok) cfg.lastEgressProtocol = previousProtocol
                Toast.makeText(this@MainActivity, r.message, Toast.LENGTH_SHORT).show()
                busy = false
                renderToggle()
            }
        }
    }

    /** 备份按钮底色随展开态变化，不使用 ▸/▾ 符号 */
    private fun renderBackupButton(expanded: Boolean) {
        (btnBackup.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (expanded) "#DDCFF3" else "#F3E8FD")
        )
    }

    /** 圆形按钮：运行中显示 Running（琥珀色）；否则按真实放行记录显示 ON/OFF */
    private fun renderToggle() {
        if (busy) {
            btnToggle.text = "Running"
            btnToggle.textSize = 13f
            (btnToggle.background as? GradientDrawable)?.apply {
                setColor(Color.parseColor("#F9AB00"))
                setStroke(dp(2f), Color.parseColor("#A8660D"))
            }
            btnToggle.setTextColor(Color.WHITE)
            btnToggle.contentDescription = "正在执行放行操作"
            return
        }
        val on = state.load().enabled
        btnToggle.text = if (on) "ON" else "OFF"
        btnToggle.textSize = 22f
        (btnToggle.background as? GradientDrawable)?.apply {
            setColor(Color.parseColor(if (on) "#1E8E3E" else "#9AA0A6"))
            setStroke(dp(2f), Color.parseColor(if (on) "#137333" else "#5F6368"))
        }
        btnToggle.setTextColor(Color.WHITE)
        btnToggle.contentDescription = if (on) "当前已放行，点击关闭" else "当前未放行，点击开启"
    }

    private fun refreshStatus() = renderToggle()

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
