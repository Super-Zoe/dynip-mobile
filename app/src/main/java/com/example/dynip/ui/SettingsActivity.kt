package com.example.dynip.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.example.dynip.core.SecureConfig

/** 密钥配置页：所有输入存 Keystore 加密偏好；备份导出导入已移至主页 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var cfg: SecureConfig

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        title = "配置密钥"

        // dp 换算：避免裸像素在高密度屏上被压缩（与 README 图的 dp 尺寸对齐）
        fun dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F3F4"))
            setPadding(dp(20f), dp(20f), dp(20f), dp(24f))
        }
        val scroll = ScrollView(this).apply { addView(root) }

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

        // 卡片标题：彩色实心圆点 ● + 加粗标题，与主页样式一致
        fun sectionTitle(parent: LinearLayout, text: String, dotColor: String) {
            parent.addView(TextView(this).apply {
                val sp = SpannableString("●  $text")
                sp.setSpan(ForegroundColorSpan(Color.parseColor(dotColor)), 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                this.text = sp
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
        sectionTitle(tcCard, "腾讯云 · 轻量防火墙", "#1A73E8")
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
        sectionTitle(eoCard, "腾讯云 · EdgeOne", "#F9AB00")
        val etEoZone = field(eoCard, "EO Zone ID（zone-xxx）", cfg.eoZoneId, true)
        root.addView(eoCard, cardLp())

        // ── ③ 阿里云 ESA ──
        val esaCard = card("#F6FBF8", "#CEE8D9")
        sectionTitle(esaCard, "阿里云 · ESA", "#1E8E3E")
        val etAliAk = field(esaCard, "阿里云 AccessKey ID", cfg.aliAk, true)
        val etAliSk = field(esaCard, "阿里云 AccessKey Secret", cfg.aliSk, true)
        val etAliSite = field(esaCard, "阿里云 ESA SiteId", cfg.aliSiteId, true)
        val etAliRegion = field(esaCard, "阿里云 Region（默认 cn-hangzhou）", cfg.aliRegion)
        val etEsaRule = field(esaCard, "ESA 规则 ID（控制台手动建的 IP 访问规则）", cfg.esaRuleId, true)
        root.addView(esaCard, cardLp())

        // ── ④ 操作按钮 ──
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnSave = roundedButton("保存", "#E8F0FE", "#1A73E8", "#1557B0")
        val btnClear = roundedButton("清空全部配置", "#F1F3F4", "#DADCE0", "#5F6368")
        btnRow.addView(btnSave, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(btnClear, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow, cardLp(bottom = 0f))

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

        setContentView(scroll)
    }
}
