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

    init {
        migrateLegacyCustomRuleFields()
    }

    /** 兼容 2.4 及以前：旧「自定义端口/协议」并入主页「放行参数」，随后删除旧键 */
    private fun migrateLegacyCustomRuleFields() {
        val oldPorts = prefs.getString(K_CUSTOM_PORTS, "") ?: ""
        val oldProtocol = prefs.getString(K_CUSTOM_PROTOCOL, "") ?: ""
        if (oldPorts.isNotBlank() || oldProtocol.isNotBlank()) {
            val edit = prefs.edit()
            if (useCustomIp) {
                if (oldPorts.isNotBlank()) edit.putString(K_LH_PORTS, oldPorts)
                if (oldProtocol.isNotBlank()) edit.putString(K_LH_PROTOCOL, oldProtocol)
            }
            edit.remove(K_CUSTOM_PORTS).remove(K_CUSTOM_PROTOCOL).apply()
        }
    }

    // ── 放行范围勾选状态：主页保存/恢复，默认三项全勾选 ──
    // 与 useCustomIp 一致用 "1"/"0" 字符串，纳入备份白名单
    var useLh: Boolean
        get() = (prefs.getString(K_USE_LH, "1") ?: "1") == "1"
        set(v) = prefs.edit().putString(K_USE_LH, if (v) "1" else "0").apply()

    var useEo: Boolean
        get() = (prefs.getString(K_USE_EO, "1") ?: "1") == "1"
        set(v) = prefs.edit().putString(K_USE_EO, if (v) "1" else "0").apply()

    var useEsa: Boolean
        get() = (prefs.getString(K_USE_ESA, "1") ?: "1") == "1"
        set(v) = prefs.edit().putString(K_USE_ESA, if (v) "1" else "0").apply()

    /**
     * 自动跟随当前出口协议（默认开启）。
     * 开启：公网 IP 只显示当前出口协议对应的单个地址；轻量防火墙也只写这一种协议。
     * 关闭：恢复旧行为——公网 IP 同时显示 v4/v6，轻量防火墙始终写 IPv4。
     * 使用自定义 IP 时该开关不生效（自定义 IP 仅支持 IPv4），按 IPv4 处理。
     */
    var followEgressIp: Boolean
        get() = (prefs.getString(K_FOLLOW_EGRESS, "1") ?: "1") == "1"
        set(v) = prefs.edit().putString(K_FOLLOW_EGRESS, if (v) "1" else "0").apply()

    /** 最近一次探测到的出口协议（IPv4 / IPv6 / 空），用于识别协议切换，不进备份白名单 */
    var lastEgressProtocol: String
        get() = prefs.getString(K_LAST_EGRESS_PROTOCOL, "") ?: ""
        set(v) = prefs.edit().putString(K_LAST_EGRESS_PROTOCOL, v).apply()

    /** 最近一次成功获取的公网 IP，仅用于界面失败回退，不进备份白名单 */
    var lastPublicIp: String
        get() = prefs.getString(K_LAST_PUBLIC_IP, "") ?: ""
        set(v) = prefs.edit().putString(K_LAST_PUBLIC_IP, v).apply()

    /** 最近一次成功获取的公网 IPv6，仅用于界面回退，不进备份白名单 */
    var lastPublicIpv6: String
        get() = prefs.getString(K_LAST_PUBLIC_IP_V6, "") ?: ""
        set(v) = prefs.edit().putString(K_LAST_PUBLIC_IP_V6, v).apply()

    var lastPublicIpAt: Long
        get() = prefs.getLong(K_LAST_PUBLIC_IP_AT, 0L)
        set(v) = prefs.edit().putLong(K_LAST_PUBLIC_IP_AT, v).apply()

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

    /** 实际用于轻量规则的端口：统一来自主页「放行参数」卡 */
    val effectivePorts: String
        get() = lhPorts.trim().ifBlank { "22" }

    /** 实际用于轻量规则的协议：统一来自主页「放行参数」卡 */
    val effectiveProtocol: String
        get() = lhProtocol.trim().ifBlank { "TCP" }

    var eoZoneId: String
        get() = prefs.getString(K_EO_ZONE, "") ?: ""
        set(v) = prefs.edit().putString(K_EO_ZONE, v).apply()

    /**
     * EO 专属规则 ID：控制台手动建好的 IP 访问管控规则（基础访问管控，Deny + not in）。
     * App 只在该规则 Condition 的 IP 列表里追加 / 移除临时放行 IP，不新建、不删除规则。
     */
    var eoRuleId: String
        get() = prefs.getString(K_EO_RULE, "") ?: ""
        set(v) = prefs.edit().putString(K_EO_RULE, v).apply()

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
        if (useCustomIp && !IpFetcher.isValidIp(customIp)) return "自定义 IP 未填写或不是合法 IPv4/IPv6"
        if (lh && lhInstanceId.isBlank()) return "轻量实例 ID 未配置"
        if (eo && (eoZoneId.isBlank() || eoRuleId.isBlank())) return "EO Zone ID / 规则 ID 未配置"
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
        // 导入旧备份时也能把自定义端口/协议并入主页「放行参数」
        migrateLegacyCustomRuleFields()
        return count
    }

    companion object {
        private const val K_USE_LH = "use_lh"
        private const val K_USE_EO = "use_eo"
        private const val K_USE_ESA = "use_esa"
        private const val K_FOLLOW_EGRESS = "follow_egress_ip"
        private const val K_LAST_EGRESS_PROTOCOL = "last_egress_protocol"
        private const val K_LAST_PUBLIC_IP = "last_public_ip"
        private const val K_LAST_PUBLIC_IP_V6 = "last_public_ip_v6"
        private const val K_LAST_PUBLIC_IP_AT = "last_public_ip_at"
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
        private const val K_EO_RULE = "eo_rule_id"
        private const val K_ALI_AK = "ali_ak"
        private const val K_ALI_SK = "ali_sk"
        private const val K_ALI_SITE = "ali_site_id"
        private const val K_ALI_REGION = "ali_region"
        private const val K_ESA_RULE = "esa_rule_id"

        /** 备份白名单：保留旧自定义端口/协议键以兼容还原，导入后会立即迁移并清除 */
        private val ALL_KEYS = listOf(
            K_USE_LH, K_USE_EO, K_USE_ESA, K_FOLLOW_EGRESS,
            K_TC_ID, K_TC_KEY, K_TC_REGION, K_LH_INSTANCE, K_LH_PORTS, K_LH_PROTOCOL,
            K_USE_CUSTOM_IP, K_CUSTOM_IP, K_CUSTOM_PORTS, K_CUSTOM_PROTOCOL,
            K_EO_ZONE, K_EO_RULE, K_ALI_AK, K_ALI_SK, K_ALI_SITE, K_ALI_REGION, K_ESA_RULE
        )
    }
}
