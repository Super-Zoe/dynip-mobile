package com.example.dynip.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.dynip.core.ConfigBackup
import com.example.dynip.core.SecureConfig

/** 密钥配置页：所有输入存 Keystore 加密偏好；备份导出导入用用户密码加密 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var cfg: SecureConfig
    private lateinit var etBackupPwd: EditText
    private lateinit var exportLauncher: androidx.activity.result.ActivityResultLauncher<String>
    private lateinit var importLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        title = "配置密钥"

        // SAF 文件选择器：无需存储权限，由系统授予临时读写 URI 权限
        exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) doExport(uri)
        }
        importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) doImport(uri)
        }

        // dp 换算：避免裸像素在高密度屏上被压缩（与 README 图的 dp 尺寸对齐）
        fun dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

        // 外层：上方字段区可滚动，下方备份区吸底固定（不随字段滚动）
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F3F4"))
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(root) }
        outer.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // ── 视觉：分区卡片（浅色填充 + 浅色描边，圆角 18dp），与 README 图一致 ──
        fun card(fill: String, stroke: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18f).toFloat()
                setColor(Color.parseColor(fill))
                setStroke(dp(2f), Color.parseColor(stroke))
            }
            setPadding(dp(20f), dp(14f), dp(20f), dp(18f))
        }
        fun cardLp(bottom: Float = 16f) = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(bottom)) }

        fun sectionTitle(parent: LinearLayout, text: String) {
            parent.addView(TextView(this).apply {
                this.text = text
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#3C4043"))
                setPadding(0, 0, 0, dp(6f))
            })
        }

        // 字段：白底圆角输入框 + 标签。required=true 时标签加粗并带 * 标记。
        // 明文显示、trim/默认值/保存逻辑均与改动前一致。
        fun field(parent: LinearLayout, label: String, initial: String, required: Boolean = false): EditText {
            parent.addView(TextView(this).apply {
                this.text = if (required) "$label *" else label
                textSize = 14f
                if (required) {
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#202124"))
                } else {
                    setTextColor(Color.parseColor("#5F6368"))
                }
                setPadding(0, dp(12f), 0, dp(4f))
            })
            return EditText(this).apply {
                setText(initial)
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
                parent.addView(this)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(10f)) }
            }
        }

        fun roundedButton(text: String, fill: String, stroke: String, textColor: String) = Button(this).apply {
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

        // ── ① 腾讯云轻量 ──
        val tcCard = card("#F8FAFF", "#D2E3FC")
        sectionTitle(tcCard, "腾讯云 · 轻量防火墙")
        val etTcId = field(tcCard, "腾讯云 SecretId", cfg.tcSecretId, true)
        val etTcKey = field(tcCard, "腾讯云 SecretKey", cfg.tcSecretKey, true)
        val etRegion = field(tcCard, "腾讯云 Region（默认 ap-guangzhou）", cfg.tcRegion)
        val etLhInst = field(tcCard, "轻量实例 ID（lhins-xxx）", cfg.lhInstanceId, true)
        val etLhPorts = field(tcCard, "轻量放行端口（如 22 或 8000,8001）", cfg.lhPorts)

        tcCard.addView(TextView(this).apply {
            text = "传输协议"
            textSize = 14f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, dp(2f), 0, dp(4f))
        })
        val isUdpInitial = cfg.lhProtocol.equals("UDP", ignoreCase = true)
        val protoGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbTcp = RadioButton(this).apply { text = "TCP"; textSize = 14f }
        val rbUdp = RadioButton(this).apply { text = "UDP"; textSize = 14f }
        protoGroup.addView(rbTcp)
        protoGroup.addView(rbUdp)
        protoGroup.check(if (isUdpInitial) rbUdp.id else rbTcp.id)
        tcCard.addView(protoGroup)
        root.addView(tcCard, cardLp())

        // ── ② EdgeOne ──
        val eoCard = card("#FFF9F2", "#F5DCC3")
        sectionTitle(eoCard, "腾讯云 · EdgeOne")
        val etEoZone = field(eoCard, "EO Zone ID（zone-xxx）", cfg.eoZoneId, true)
        root.addView(eoCard, cardLp())

        // ── ③ 阿里云 ESA ──
        val esaCard = card("#F6FBF8", "#CEE8D9")
        sectionTitle(esaCard, "阿里云 · ESA")
        val etAliAk = field(esaCard, "阿里云 AccessKey ID", cfg.aliAk, true)
        val etAliSk = field(esaCard, "阿里云 AccessKey Secret", cfg.aliSk, true)
        val etAliSite = field(esaCard, "阿里云 ESA SiteId", cfg.aliSiteId, true)
        val etAliRegion = field(esaCard, "阿里云 Region（默认 cn-hangzhou）", cfg.aliRegion)
        val etEsaRule = field(esaCard, "ESA 规则 ID（控制台手动建的 IP 访问规则）", cfg.esaRuleId, true)
        root.addView(esaCard, cardLp())

        // ── ④ 配置备份（密码加密，可换机导入）──
        val backupCard = card("#F3F0FF", "#D8CEF5")
        sectionTitle(backupCard, "配置备份（密码加密）")
        backupCard.addView(TextView(this).apply {
            text = "备份密码"
            textSize = 14f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, dp(8f), 0, dp(4f))
        })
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
        val btnExport = roundedButton("导出配置", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnImport = roundedButton("导入配置", "#F1F3F4", "#DADCE0", "#5F6368")
        backupRow.addView(btnExport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupRow.addView(btnImport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backupCard.addView(backupRow)
        // 备份区吸底：脱离滚动内容，固定在字段区下方
        outer.addView(backupCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8f), 0, 0) })

        // ── ⑤ 操作按钮 ──
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnSave = roundedButton("保存", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnClear = roundedButton("清空全部配置", "#F1F3F4", "#DADCE0", "#5F6368")
        btnRow.addView(btnSave, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(btnClear, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow, cardLp(bottom = 0f))

        btnExport.setOnClickListener { exportLauncher.launch("dynip-backup.txt") }
        btnImport.setOnClickListener { importLauncher.launch(arrayOf("text/plain", "application/octet-stream")) }

        btnSave.setOnClickListener {
            cfg.tcSecretId = etTcId.text.toString().trim()
            cfg.tcSecretKey = etTcKey.text.toString().trim()
            cfg.tcRegion = etRegion.text.toString().trim().ifBlank { "ap-guangzhou" }
            cfg.lhInstanceId = etLhInst.text.toString().trim()
            cfg.lhPorts = etLhPorts.text.toString().trim().ifBlank { "22" }
            cfg.lhProtocol = if (rbUdp.isChecked) "UDP" else "TCP"
            cfg.eoZoneId = etEoZone.text.toString().trim()
            cfg.aliAk = etAliAk.text.toString().trim()
            cfg.aliSk = etAliSk.text.toString().trim()
            cfg.aliSiteId = etAliSite.text.toString().trim()
            cfg.aliRegion = etAliRegion.text.toString().trim().ifBlank { "cn-hangzhou" }
            cfg.esaRuleId = etEsaRule.text.toString().trim()
            Toast.makeText(this, "已加密保存", Toast.LENGTH_SHORT).show()
            finish()
        }
        btnClear.setOnClickListener {
            cfg.clearAll()
            Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
            finish()
        }

        setContentView(outer)
    }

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
            Toast.makeText(this, "已导入 $count 项配置", Toast.LENGTH_SHORT).show()
            recreate() // 让各字段回显导入后的值
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
