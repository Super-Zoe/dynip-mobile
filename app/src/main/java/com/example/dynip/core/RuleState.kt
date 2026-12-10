package com.example.dynip.core

import android.content.Context
import org.json.JSONObject

/**
 * 记录「开启」时到底改了什么，供「关闭」时精确还原；旧版自建规则仍保留 Name 以便一次性清理。
 *
 * 不存任何密钥；但公网 IP / CIDR / 规则标记属于敏感字段，
 * 在应用层逐字段加密（FieldCipher, AES-256-GCM）后才写入 SharedPreferences。
 * 历史明文状态读取时按原文使用，下次 save 自动转为密文。
 */
class RuleState(context: Context) {
    private val prefs = context.getSharedPreferences("dynip_rules", Context.MODE_PRIVATE)

    data class State(
        val enabled: Boolean = false,
        val ip: String = "",
        val egressProtocol: String = "",  // 本次放行所跟随的出口协议（IPv4 / IPv6），用于识别协议切换
        val lhCidr: String = "",          // 轻量新增 IPv4 规则的 CidrBlock
        val lhDesc: String = "",          // 轻量新增 IPv4 规则的描述（含独立前缀）
        val lhCidr6: String = "",         // 轻量新增 IPv6 规则的 CidrBlock（无 IPv6 时为空）
        val lhDesc6: String = "",         // 轻量新增 IPv6 规则的描述
        val eoRuleName: String = "",      // 旧版 EO 自建规则 Name，仅用于历史状态清理
        val eoRuleId: String = "",        // EO 目标规则 Id（控制台手动建，App 只改 IP 列表）
        val eoOriginalCondition: String = "", // 开启前该规则的 Condition 原文，关闭时精确还原
        val eoAddedIps: String = "",      // 本次追加的 IP（逗号分隔），用于核对与恢复
        val esaRuleId: String = "",       // ESA 目标规则 Id（控制台手动建，App 只改 IP）
        val esaOriginalConfig: String = "" // ESA 开启前该规则的原始 Config（JSON），关闭时精确还原
    )

    /** 写盘前应用层字段级加密；空值保持空串，避免无意义密文 */
    private fun enc(v: String): String = if (v.isEmpty()) "" else FieldCipher.encrypt(v)

    /** 读盘后解密：历史明文原样返回；密文损坏返回空，避免异常扩散 */
    private fun dec(v: String): String = when {
        v.isEmpty() -> ""
        !FieldCipher.isEncrypted(v) -> v
        else -> FieldCipher.decrypt(v) ?: ""
    }

    fun load(): State = synchronized(this) {
        val raw = prefs.getString("state", null) ?: return State()
        try {
            val j = JSONObject(raw)
            State(
                enabled = j.optBoolean("enabled", false),
                ip = dec(j.optString("ip", "")),
                egressProtocol = j.optString("egressProtocol", ""),
                lhCidr = dec(j.optString("lhCidr", "")),
                lhDesc = dec(j.optString("lhDesc", "")),
                lhCidr6 = dec(j.optString("lhCidr6", "")),
                lhDesc6 = dec(j.optString("lhDesc6", "")),
                eoRuleName = dec(j.optString("eoRuleName", "")),
                eoRuleId = dec(j.optString("eoRuleId", "")),
                eoOriginalCondition = dec(j.optString("eoOriginalCondition", "")),
                eoAddedIps = dec(j.optString("eoAddedIps", "")),
                esaRuleId = dec(j.optString("esaRuleId", "")),
                esaOriginalConfig = dec(j.optString("esaOriginalConfig", ""))
            )
        } catch (_: Exception) {
            State()
        }
    }

    fun save(s: State) = synchronized(this) {
        val j = JSONObject().apply {
            put("enabled", s.enabled)
            put("ip", enc(s.ip))
            put("egressProtocol", s.egressProtocol)
            put("lhCidr", enc(s.lhCidr))
            put("lhDesc", enc(s.lhDesc))
            put("lhCidr6", enc(s.lhCidr6))
            put("lhDesc6", enc(s.lhDesc6))
            put("eoRuleName", enc(s.eoRuleName))
            put("eoRuleId", enc(s.eoRuleId))
            put("eoOriginalCondition", enc(s.eoOriginalCondition))
            put("eoAddedIps", enc(s.eoAddedIps))
            put("esaRuleId", enc(s.esaRuleId))
            put("esaOriginalConfig", enc(s.esaOriginalConfig))
        }
        prefs.edit().putString("state", j.toString()).apply()
    }

    fun clear() = synchronized(this) { prefs.edit().clear().apply() }

    companion object {
        const val LH_PREFIX = "DynIPMobile-"   // 与 fnOS 的 DynIP- 完全不同前缀，互不误删
        const val EO_PREFIX = "DynIPMobile-"   // 旧版 EO 自建规则 Name 前缀，仅用于历史清理
    }
}
