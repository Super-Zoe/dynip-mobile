package com.example.dynip.core

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * 所有密钥与配置存加密 SharedPreferences（AES256/GCM，密钥在 Android Keystore）。
 * 密钥永不写入代码或明文文件。
 */
class SecureConfig(context: Context) {
    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "dynip_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // 腾讯云
    var tcSecretId: String
        get() = prefs.getString(K_TC_ID, "") ?: ""
        set(v) = prefs.edit().putString(K_TC_ID, v).apply()

    var tcSecretKey: String
        get() = prefs.getString(K_TC_KEY, "") ?: ""
        set(v) = prefs.edit().putString(K_TC_KEY, v).apply()

    var tcRegion: String
        get() = prefs.getString(K_TC_REGION, "ap-guangzhou") ?: "ap-guangzhou"
        set(v) = prefs.edit().putString(K_TC_REGION, v).apply()

    var lhInstanceId: String
        get() = prefs.getString(K_LH_INSTANCE, "") ?: ""
        set(v) = prefs.edit().putString(K_LH_INSTANCE, v).apply()

    var lhPorts: String
        get() = prefs.getString(K_LH_PORTS, "22") ?: "22"
        set(v) = prefs.edit().putString(K_LH_PORTS, v).apply()

    /** 轻量防火墙放行规则的传输协议：TCP 或 UDP，默认 TCP */
    var lhProtocol: String
        get() = prefs.getString(K_LH_PROTOCOL, "TCP") ?: "TCP"
        set(v) = prefs.edit().putString(K_LH_PROTOCOL, v).apply()

    // ── 自定义放行参数（主页卡片填写，开关默认关闭）──
    // 开关用 "1"/"0" 字符串存，保证与备份白名单的 String 读写兼容
    var useCustomIp: Boolean
        get() = prefs.getString(K_USE_CUSTOM_IP, "0") == "1"
        set(v) = prefs.edit().putString(K_USE_CUSTOM_IP, if (v) "1" else "0").apply()

    var customIp: String
        get() = prefs.getString(K_CUSTOM_IP, "") ?: ""
        set(v) = prefs.edit().putString(K_CUSTOM_IP, v).apply()

    var customPorts: String
        get() = prefs.getString(K_CUSTOM_PORTS, "22") ?: "22"
        set(v) = prefs.edit().putString(K_CUSTOM_PORTS, v).apply()

    var customProtocol: String
        get() = prefs.getString(K_CUSTOM_PROTOCOL, "TCP") ?: "TCP"
        set(v) = prefs.edit().putString(K_CUSTOM_PROTOCOL, v).apply()

    /** 实际用于轻量规则的端口：自定义开启时用自定义值，否则用配置页的值 */
    val effectivePorts: String
        get() = if (useCustomIp) customPorts.trim().ifBlank { "22" } else lhPorts

    /** 实际用于轻量规则的协议：自定义开启时用自定义值，否则用配置页的值 */
    val effectiveProtocol: String
        get() = if (useCustomIp) customProtocol.trim().ifBlank { "TCP" } else lhProtocol

    var eoZoneId: String
        get() = prefs.getString(K_EO_ZONE, "") ?: ""
        set(v) = prefs.edit().putString(K_EO_ZONE, v).apply()

    // EO 追加规则固定为「排他拦截」（not(... in...) + Deny）写死在 EdgeOneClient，
    // 无需可配置项；旧版本残留的 eo_action / eo_priority 偏好不再读取。

    // 阿里云
    var aliAk: String
        get() = prefs.getString(K_ALI_AK, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_AK, v).apply()

    var aliSk: String
        get() = prefs.getString(K_ALI_SK, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_SK, v).apply()

    var aliSiteId: String
        get() = prefs.getString(K_ALI_SITE, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_SITE, v).apply()

    var aliRegion: String
        get() = prefs.getString(K_ALI_REGION, "cn-hangzhou") ?: "cn-hangzhou"
        set(v) = prefs.edit().putString(K_ALI_REGION, v).apply()

    /**
     * ESA 专属规则 ID：控制台手动建的 IP 访问规则（Phase=ip_access_rule）。
     * 免费版不支持 API 新建该资源类型，只能 UpdateWafRule 改已有规则的 IP。
     */
    var esaRuleId: String
        get() = prefs.getString(K_ESA_RULE, "") ?: ""
        set(v) = prefs.edit().putString(K_ESA_RULE, v).apply()

    /** 是否已完成必要配置 */
    fun isReady(lh: Boolean, eo: Boolean, esa: Boolean): String? {
        if (tcSecretId.isBlank() || tcSecretKey.isBlank()) return "腾讯云 SecretId/SecretKey 未配置"
        if (useCustomIp && !IpFetcher.isValidIPv4(customIp)) return "自定义 IP 未填写或不是合法 IPv4"
        if (lh && lhInstanceId.isBlank()) return "轻量实例 ID 未配置"
        if (eo && eoZoneId.isBlank()) return "EO Zone ID 未配置"
        if (esa && (aliAk.isBlank() || aliSk.isBlank() || aliSiteId.isBlank() || esaRuleId.isBlank())) return "阿里云 AK/SK/SiteId/ESA规则ID 未配置"
        return null
    }

    fun clearAll() = prefs.edit().clear().apply()

    /** 导出全部配置为 JSON 文本（明文仅在内存，交给备份模块加密后再落盘） */
    fun exportJson(): String = JSONObject().apply {
        ALL_KEYS.forEach { put(it, prefs.getString(it, "") ?: "") }
    }.toString()

    /**
     * 从 JSON 原子导入全部配置。只认白名单字段，缺失字段保留原值。
     * @return 实际写入的字段数；格式错误返回 -1（不写入任何字段）。
     */
    fun importJson(json: String): Int {
        val obj = try { JSONObject(json) } catch (_: Exception) { return -1 }
        val edit = prefs.edit()
        var count = 0
        ALL_KEYS.forEach { key ->
            if (obj.has(key) && obj.get(key) is String) {
                edit.putString(key, obj.getString(key))
                count++
            }
        }
        if (count == 0) return -1
        edit.commit()
        return count
    }

    companion object {
        private const val K_TC_ID = "tc_secret_id"
        private const val K_TC_KEY = "tc_secret_key"
        private const val K_TC_REGION = "tc_region"
        private const val K_LH_INSTANCE = "lh_instance_id"
        private const val K_LH_PORTS = "lh_ports"
        private const val K_LH_PROTOCOL = "lh_protocol"
        private const val K_USE_CUSTOM_IP = "use_custom_ip"
        private const val K_CUSTOM_IP = "custom_ip"
        private const val K_CUSTOM_PORTS = "custom_ports"
        private const val K_CUSTOM_PROTOCOL = "custom_protocol"
        private const val K_EO_ZONE = "eo_zone_id"
        private const val K_ALI_AK = "ali_ak"
        private const val K_ALI_SK = "ali_sk"
        private const val K_ALI_SITE = "ali_site_id"
        private const val K_ALI_REGION = "ali_region"
        private const val K_ESA_RULE = "esa_rule_id"

        /** 备份白名单：与上面所有 K_* 一一对应，新增字段时同步加这里 */
        private val ALL_KEYS = listOf(
            K_TC_ID, K_TC_KEY, K_TC_REGION, K_LH_INSTANCE, K_LH_PORTS, K_LH_PROTOCOL,
            K_USE_CUSTOM_IP, K_CUSTOM_IP, K_CUSTOM_PORTS, K_CUSTOM_PROTOCOL,
            K_EO_ZONE, K_ALI_AK, K_ALI_SK, K_ALI_SITE, K_ALI_REGION, K_ESA_RULE
        )
    }
}
