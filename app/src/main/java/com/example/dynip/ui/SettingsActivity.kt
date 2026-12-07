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

        fun field(label: String, initial: String, password: Boolean = false): EditText {
            root.addView(TextView(this).apply { text = label; textSize = 15f; setPadding(0, 16, 0, 4) })
            return EditText(this).apply {
                setText(initial)
                if (password) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                root.addView(this)
            }
        }

        val etTcId = field("腾讯云 SecretId", cfg.tcSecretId)
        val etTcKey = field("腾讯云 SecretKey", cfg.tcSecretKey, true)
        val etRegion = field("腾讯云 Region（默认 ap-guangzhou）", cfg.tcRegion)
        val etLhInst = field("轻量实例 ID（lhins-xxx）", cfg.lhInstanceId)
        val etLhPorts = field("轻量放行端口（如 22 或 8000,8001）", cfg.lhPorts)
        val etEoZone = field("EO Zone ID（zone-xxx）", cfg.eoZoneId)
        val etEoAction = field("EO 追加规则动作（Allow / Monitor，默认 Allow）", cfg.eoAction)
        val etEoPriority = field("EO 追加规则优先级（数字越小越高，默认 0）", cfg.eoPriority.toString())
        val etAliAk = field("阿里云 AccessKey ID", cfg.aliAk)
        val etAliSk = field("阿里云 AccessKey Secret", cfg.aliSk, true)
        val etAliSite = field("阿里云 ESA SiteId", cfg.aliSiteId)
        val etAliRegion = field("阿里云 Region（默认 cn-hangzhou）", cfg.aliRegion)

        root.addView(TextView(this).apply {
            text = "提示：密钥仅存本机加密存储，不会上传。建议用仅含必要权限的子账号密钥。"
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
            cfg.eoAction = etEoAction.text.toString().trim().ifBlank { "Allow" }
            cfg.eoPriority = etEoPriority.text.toString().trim().toIntOrNull() ?: 0
            cfg.aliAk = etAliAk.text.toString().trim()
            cfg.aliSk = etAliSk.text.toString().trim()
            cfg.aliSiteId = etAliSite.text.toString().trim()
            cfg.aliRegion = etAliRegion.text.toString().trim().ifBlank { "cn-hangzhou" }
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
