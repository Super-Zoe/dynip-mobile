package com.example.dynip.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.example.dynip.R
import com.example.dynip.core.SecureConfig

/** 密钥配置页：所有输入存 Keystore 加密偏好 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var cfg: SecureConfig

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = SecureConfig(this)
        title = "配置密钥"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 24)
        }
        val scroll = ScrollView(this).apply { addView(root) }

        // ── 视觉：分区卡片（浅色填充 + 浅色描边，圆角 18f），风格与主页一致、对比柔和 ──
        fun card(fill: String, stroke: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f
                setColor(Color.parseColor(fill))
                setStroke(2, Color.parseColor(stroke))
            }
            setPadding(20, 14, 20, 18)
        }
        fun cardLp(bottom: Int = 16) = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, bottom) }

        // 分区小标题
        fun sectionTitle(parent: LinearLayout, text: String) {
            parent.addView(TextView(this).apply {
                this.text = text
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#3C4043"))
                setPadding(0, 0, 0, 6)
            })
        }

        // 字段：标签 + 明文输入框。required=true 时标签加粗并带 * 标记。
        // 显示行为、trim/默认值/保存逻辑均与改动前一致。
        fun field(parent: LinearLayout, label: String, initial: String, required: Boolean = false): EditText {
            parent.addView(TextView(this).apply {
                this.text = if (required) "$label *" else label
                textSize = 15f
                if (required) {
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#202124"))
                } else {
                    setTextColor(Color.parseColor("#5F6368"))
                }
                setPadding(0, 12, 0, 4)
            })
            return EditText(this).apply {
                setText(initial)
                // 统一普通文本输入，确保已输入字符全程可见（保持原有明文行为）
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
                parent.addView(this)
            }
        }

        // ── ① 腾讯云轻量 ──
        val tcCard = card("#F8FAFF", "#D2E3FC")
        sectionTitle(tcCard, "腾讯云 · 轻量防火墙")
        val etTcId = field(tcCard, "腾讯云 SecretId", cfg.tcSecretId, true)
        val etTcKey = field(tcCard, "腾讯云 SecretKey", cfg.tcSecretKey, true)
        val etRegion = field(tcCard, "腾讯云 Region（默认 ap-guangzhou）", cfg.tcRegion)
        val etLhInst = field(tcCard, "轻量实例 ID（lhins-xxx）", cfg.lhInstanceId, true)
        val etLhPorts = field(tcCard, "轻量放行端口（如 22 或 8000,8001）", cfg.lhPorts)

        // 传输协议：TCP / UDP 单选（默认 TCP）
        tcCard.addView(TextView(this).apply {
            text = "传输协议"
            textSize = 15f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, 12, 0, 4)
        })
        val isUdpInitial = cfg.lhProtocol.equals("UDP", ignoreCase = true)
        val protoGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbTcp = RadioButton(this).apply { text = "TCP"; textSize = 15f }
        val rbUdp = RadioButton(this).apply { text = "UDP"; textSize = 15f }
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

        // ── ④ 提示说明 ──
        val hintCard = card("#F1F3F4", "#E8EAED")
        hintCard.addView(TextView(this).apply {
            text = "提示：密钥仅存本机加密存储，不会上传，输入框内明文显示便于核对。\n" +
                "带 * 的为必填项（按启用的云填写）。传输协议仅作用于轻量防火墙放行规则，默认 TCP。\n" +
                "EO 规则固定为排他拦截：只放行当前公网 IP，其余来源的访问会被拦截。\n" +
                "ESA 免费版不支持 API 新建规则：请先在 ESA 控制台手动建一条 IP 访问规则（动作放行、IP 任意占位），" +
                "把该规则 ID 填到上方；App 开启时只把这条规则的 IP 改成当前公网 IP，关闭时还原，绝不新建或删除规则。\n" +
                "阿里云 ESA WAF 接口不接受 RAM 子账号，AK/SK 请使用主账号。"
            textSize = 12f
            setTextColor(Color.parseColor("#5F6368"))
        })
        root.addView(hintCard, cardLp())

        // ── ⑤ 操作按钮 ──
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnSave = Button(this).apply { text = "保存"; textSize = 14f }
        val btnClear = Button(this).apply { text = "清空全部配置"; textSize = 14f }
        btnRow.addView(btnSave, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(btnClear, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow, cardLp(bottom = 0))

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
