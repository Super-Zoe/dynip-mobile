package com.example.dynip.ui

import android.os.Bundle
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
            setPadding(40, 30, 40, 30)
        }
        val scroll = ScrollView(this).apply { addView(root) }

        // 密钥输入框改为明文完整显示：不再应用密码掩码。
        // 仅调整显示行为，字段签名、保存与 trim 等校验逻辑、交互均保持不变。
        @Suppress("UNUSED_PARAMETER")
        fun field(label: String, initial: String, password: Boolean = false): EditText {
            root.addView(TextView(this).apply { text = label; textSize = 15f; setPadding(0, 16, 0, 4) })
            return EditText(this).apply {
                setText(initial)
                // 统一为普通文本输入，确保已输入字符全程可见
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_NORMAL
                root.addView(this)
            }
        }

        val etTcId = field("腾讯云 SecretId", cfg.tcSecretId)
        val etTcKey = field("腾讯云 SecretKey", cfg.tcSecretKey, true)
        val etRegion = field("腾讯云 Region（默认 ap-guangzhou）", cfg.tcRegion)
        val etLhInst = field("轻量实例 ID（lhins-xxx）", cfg.lhInstanceId)
        val etLhPorts = field("轻量放行端口（如 22 或 8000,8001）", cfg.lhPorts)
        val etEoZone = field("EO Zone ID（zone-xxx）", cfg.eoZoneId)
        val etAliAk = field("阿里云 AccessKey ID", cfg.aliAk)
        val etAliSk = field("阿里云 AccessKey Secret", cfg.aliSk, true)
        val etAliSite = field("阿里云 ESA SiteId", cfg.aliSiteId)
        val etAliRegion = field("阿里云 Region（默认 cn-hangzhou）", cfg.aliRegion)
        val etEsaRule = field("ESA 规则 ID（控制台手动建的 IP 访问规则）", cfg.esaRuleId)

        root.addView(TextView(this).apply {
            text = "提示：密钥仅存本机加密存储，不会上传，输入框内明文显示便于核对。\n" +
                "EO 规则固定为排他拦截：只放行当前公网 IP，其余来源的访问会被拦截。\n" +
                "ESA 免费版不支持 API 新建规则：请先在 ESA 控制台手动建一条 IP 访问规则（动作放行、IP 任意占位），" +
                "把该规则 ID 填到上方；App 开启时只把这条规则的 IP 改成当前公网 IP，关闭时还原，绝不新建或删除规则。\n" +
                "阿里云 ESA WAF 接口不接受 RAM 子账号，AK/SK 请使用主账号。"
            textSize = 12f; setPadding(0, 16, 0, 8)
        })

        val btnSave = Button(this).apply { text = "保存" }
        val btnClear = Button(this).apply { text = "清空全部配置" }
        root.addView(btnSave)
        root.addView(btnClear)

        btnSave.setOnClickListener {
            cfg.tcSecretId = etTcId.text.toString().trim()
            cfg.tcSecretKey = etTcKey.text.toString().trim()
            cfg.tcRegion = etRegion.text.toString().trim().ifBlank { "ap-guangzhou" }
            cfg.lhInstanceId = etLhInst.text.toString().trim()
            cfg.lhPorts = etLhPorts.text.toString().trim().ifBlank { "22" }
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
