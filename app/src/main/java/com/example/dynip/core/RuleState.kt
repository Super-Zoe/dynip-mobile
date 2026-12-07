package com.example.dynip.core

import android.content.Context
import org.json.JSONObject

/**
 * 记录「开启」时到底加了什么，供「关闭」时精确删除。
 * 只存规则元数据，不存密钥；普通 SharedPreferences 即可。
 */
class RuleState(context: Context) {
    private val prefs = context.getSharedPreferences("dynip_rules", Context.MODE_PRIVATE)

    data class State(
        val enabled: Boolean = false,
        val ip: String = "",
        val lhCidr: String = "",          // 轻量新增规则的 CidrBlock
        val lhDesc: String = "",          // 轻量新增规则的描述（含独立前缀）
        val eoRuleName: String = "",      // EO 追加规则的 Name（独立标记）
        val esaRuleId: String = ""        // ESA 新建规则的 Id
    )

    fun load(): State = synchronized(this) {
        val raw = prefs.getString("state", null) ?: return State()
        try {
            val j = JSONObject(raw)
            State(
                enabled = j.optBoolean("enabled", false),
                ip = j.optString("ip", ""),
                lhCidr = j.optString("lhCidr", ""),
                lhDesc = j.optString("lhDesc", ""),
                eoRuleName = j.optString("eoRuleName", ""),
                esaRuleId = j.optString("esaRuleId", "")
            )
        } catch (_: Exception) {
            State()
        }
    }

    fun save(s: State) = synchronized(this) {
        val j = JSONObject().apply {
            put("enabled", s.enabled)
            put("ip", s.ip)
            put("lhCidr", s.lhCidr)
            put("lhDesc", s.lhDesc)
            put("eoRuleName", s.eoRuleName)
            put("esaRuleId", s.esaRuleId)
        }
        prefs.edit().putString("state", j.toString()).apply()
    }

    fun clear() = synchronized(this) { prefs.edit().clear().apply() }

    companion object {
        const val LH_PREFIX = "DynIPMobile-"   // 与 fnOS 的 DynIP- 完全不同前缀，互不误删
        const val EO_PREFIX = "DynIPMobile-"   // EO 规则 Name 前缀标记
    }
}
