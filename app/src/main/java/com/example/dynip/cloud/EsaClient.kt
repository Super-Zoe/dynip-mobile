package com.example.dynip.cloud

import com.example.dynip.core.*
import org.json.JSONObject

/**
 * 阿里云 ESA 免费版：IP 访问规则有单条增删接口，真正独立。
 * 开启：CreateWafRule(Phase=ip_access_rule, bypass, Value=当前IP)
 * 关闭：DeleteWafRule(SiteId, 记录的规则 Id)
 */
class EsaClient(private val cfg: SecureConfig) {

    private fun call(action: String, params: Map<String, String>): JSONObject {
        val body = AliyunSigner.buildBody(
            cfg.aliAk, cfg.aliSk, action, cfg.aliRegion, params
        )
        val text = Net.postForm(AliyunSigner.ENDPOINT, body)
        val resp = J.obj(text)
        // 阿里云错误响应形如 {"Code":"xxx","Message":"...","RequestId":"..."}
        // 成功响应不含 Code（DeleteWafRule 仅 RequestId；CreateWafRule 含 Id）
        val code = resp.optString("Code", "")
        if (code.isNotBlank()) {
            throw RuntimeException("ESA $action 失败: $code ${resp.optString("Message", "")}")
        }
        return resp
    }

    /** 查 ip_access_rule 阶段第一个规则集 ID（CreateWafRule 需要） */
    private fun getRulesetId(): String {
        val resp = call("ListWafRulesets", mapOf("SiteId" to cfg.aliSiteId, "Phase" to "ip_access_rule"))
        val sets = J.arr(resp, "Rulesets")
        if (sets.length() == 0) {
            // 极少数情况下 Rulesets 字段名不同，尝试 WafRulesets
            val alt = J.arr(resp, "WafRulesets")
            if (alt.length() > 0) return alt.getJSONObject(0).optString("Id", "")
            throw RuntimeException("ESA 未找到 ip_access_rule 规则集，请先在控制台建一条 IP 访问规则")
        }
        return sets.getJSONObject(0).optString("Id", "")
    }

    /** 开启：新建放行规则，返回新规则 Id */
    fun add(ip: String): String {
        val rulesetId = getRulesetId()
        // 免费版 ESA 不支持 ip.src 资源类型（CreateWafRule 传 Expression 会报
        // IpSrc.NotSupported: The specified resource type ipSrc is not supported，
        // 官方诊断明确为「套餐不支持该资源类型」）。故不传 Expression，
        // 只用 Value（IP 访问控制值）承载 IP，保留 Action/Name/Status。
        val config = JSONObject()
            .put("Name", "${RuleState.EO_PREFIX}$ip".take(64))
            .put("Value", ip)
            .put("Action", "bypass")
            .put("Status", "on")

        val params = mapOf(
            "SiteId" to cfg.aliSiteId,
            "Phase" to "ip_access_rule",
            "RulesetId" to rulesetId,
            "Config" to config.toString()
        )
        val resp = call("CreateWafRule", params)
        val id = resp.optString("Id", "")
        if (id.isBlank()) throw RuntimeException("ESA CreateWafRule 未返回 Id: ${resp.toString().take(300)}")
        L.d("ESA 放行规则已新建: Id=$id IP=$ip")
        return id
    }

    /** 关闭：按 Id 删除 */
    fun remove(ruleId: String) {
        if (ruleId.isBlank()) {
            L.d("ESA 无记录规则 Id，跳过删除")
            return
        }
        call("DeleteWafRule", mapOf("SiteId" to cfg.aliSiteId, "Id" to ruleId))
        L.d("ESA 放行规则已删除: Id=$ruleId")
    }
}
