package com.example.dynip.cloud

import com.example.dynip.core.*
import org.json.JSONObject

/**
 * 阿里云 ESA 免费版：复用控制台手动建的 IP 访问规则（Phase=ip_access_rule）。
 *
 * 为什么不用 CreateWafRule 新建：免费版该资源类型被套餐封死，
 * CreateWafRule 会返回 %s.NotSupport（先 IpSrc，去掉 Expression 后
 * 变成 Phase.IpAccessRule.Type.IpAccessRule），官方诊断=套餐不支持。
 * fnOS 端在同一免费版上已跑通的路径是：ListWafRules 按 Id 定位 →
 * 只改 Config 里的 IP → UpdateWafRule 单条更新。这里照搬该路径。
 *
 * 开启：记录原 Config → 把 Config 内全部 IP/CIDR 换成当前公网 IP → 写回
 * 关闭：用开启前记录的原始 Config 原样还原（不删规则，规则是长期存在的专属规则）
 */
class EsaClient(private val cfg: SecureConfig) {

    /** 开启时落地的快照：目标规则 Id + 开启前的原始 Config（关闭时精确还原） */
    data class Snapshot(val ruleId: String, val originalConfig: String)

    companion object {
        private const val PHASE = "ip_access_rule"
        // IPv4 或 IPv4/CIDR，掩码纳入同一 token（先替长 token，避免残尾）
        private val IP_TOKEN = Regex("""\d{1,3}(?:\.\d{1,3}){3}(?:/\d{1,2})?""")
    }

    private fun call(action: String, params: Map<String, String>): JSONObject {
        val body = AliyunSigner.buildBody(
            cfg.aliAk, cfg.aliSk, action, cfg.aliRegion, params
        )
        val text = Net.postForm(AliyunSigner.ENDPOINT, body)
        val resp = J.obj(text)
        // 阿里云错误响应形如 {"Code":"xxx","Message":"...","RequestId":"..."}
        val code = resp.optString("Code", "")
        if (code.isNotBlank()) {
            throw RuntimeException("ESA $action 失败: $code ${resp.optString("Message", "")} (RequestId=${resp.optString("RequestId", "")})")
        }
        return resp
    }

    /** 从 ListWafRules 结果里按顶层 Id 精确找到目标规则对象 */
    private fun findRuleById(ruleId: String): JSONObject {
        val resp = call(
            "ListWafRules",
            mapOf(
                "SiteId" to cfg.aliSiteId,
                "Phase" to PHASE,
                "PageNumber" to "1",
                "PageSize" to "100"
            )
        )
        val rules = J.arr(resp, "Rules")
        for (i in 0 until rules.length()) {
            val obj = rules.optJSONObject(i) ?: continue
            if (obj.optString("Id", "").trim() == ruleId.trim()) return obj
        }
        val seen = (0 until rules.length()).mapNotNull { rules.optJSONObject(it)?.optString("Id", "") }
        throw RuntimeException("ESA 未找到 Id=$ruleId 的 IP 访问规则（返回 Id: ${seen.take(20)}），请核对规则 ID / SiteId / 规则阶段")
    }

    /**
     * 开启：把目标规则的放行 IP 改成当前公网 IP（含可选 IPv6），返回原始 Config 供关闭还原。
     *
     * Config 内 IP 槽位数量未知：若原有 ≥2 个不同占位 IP，则第一个填 IPv4、其余填 IPv6；
     * 若只有 1 个槽位，则只填 IPv4（不擅自改变 Config 结构，IPv6 放行由 EO/轻量承担）。
     */
    fun add(ip: String, ip6: String?): Snapshot {
        val ruleId = cfg.esaRuleId.trim()
        if (ruleId.isBlank()) throw RuntimeException("ESA 规则 ID 未配置")

        val rule = findRuleById(ruleId)
        val config = rule.optJSONObject("Config")
            ?: throw RuntimeException("ESA 规则 Id=$ruleId 缺少 Config 对象，无法安全更新")
        val original = config.toString()

        // 提取 Config 内全部 IP/CIDR token
        val oldIps = IP_TOKEN.findAll(original).map { it.value }.distinct().toList()
        if (oldIps.isEmpty()) {
            throw RuntimeException("ESA 规则 Id=$ruleId 的 Config 内没有 IP/CIDR，无法替换（请确认该规则是 IP 访问规则且已填占位 IP）")
        }

        val normalized6 = ip6?.let { IpFetcher.normalizeIPv6(it) }
        val updated: String
        val written: List<String>
        if (!normalized6.isNullOrBlank() && oldIps.size >= 2) {
            updated = replaceIpsMulti(original, oldIps, listOf(ip, normalized6))
            written = listOf(ip, normalized6)
        } else {
            updated = replaceIps(original, oldIps, ip)
            written = listOf(ip)
            if (!normalized6.isNullOrBlank()) {
                L.n("ESA Config 仅 1 个 IP 槽位，只写 IPv4=$ip；IPv6=$normalized6 由 EO/轻量放行")
            }
        }

        // 骨架校验：抹掉所有 IP token 与逗号后应完全一致，证明只动了 IP
        val allIps = (oldIps + written).distinct()
        if (stripIps(original, allIps) != stripIps(updated, allIps)) {
            throw RuntimeException("ESA Config 骨架校验失败，已中止写入（防止误改其他字段）")
        }

        call(
            "UpdateWafRule",
            mapOf(
                "SiteId" to cfg.aliSiteId,
                "Id" to ruleId,
                "Config" to JSONObject(updated).toString()
            )
        )
        L.n("ESA 目标规则已放行: Id=$ruleId，原 IP=[${oldIps.joinToString(" ")}] → [${written.joinToString(" ")}]（其余字段未动）")
        return Snapshot(ruleId, original)
    }

    /**
     * 多个旧 IP 槽位 → 按顺序分配新 IP（先替长的旧 token，避免残尾）。
     * 例：oldIps=[1.1.1.1, 2.2.2.2]，newIps=[v4, v6] → 1.1.1.1→v4、2.2.2.2→v6。
     */
    private fun replaceIpsMulti(text: String, oldIps: List<String>, newIps: List<String>): String {
        var out = text
        val ordered = oldIps.sortedByDescending { it.length }
        for (i in ordered.indices) {
            val replacement = if (i < newIps.size) newIps[i] else newIps.lastOrNull() ?: ""
            out = out.replace(ordered[i], replacement)
        }
        return out
    }

    /**
     * 关闭：用开启前的原始 Config 原样还原，规则本身保留（App 专属长期规则）。
     */
    fun remove(snapshot: Snapshot) {
        if (snapshot.ruleId.isBlank()) {
            L.n("ESA 无目标规则 Id，跳过还原")
            return
        }
        if (snapshot.originalConfig.isBlank()) {
            L.n("ESA 无原始 Config 备份，跳过还原（请到控制台核对规则 IP）")
            return
        }
        call(
            "UpdateWafRule",
            mapOf(
                "SiteId" to cfg.aliSiteId,
                "Id" to snapshot.ruleId,
                "Config" to snapshot.originalConfig
            )
        )
        L.n("ESA 目标规则已还原原始 Config: Id=${snapshot.ruleId}")
    }

    /** 兼容旧调用：只有 ruleId 没有备份时，不做破坏性操作 */
    fun remove(ruleId: String) {
        L.n("ESA 检测到旧状态（无 Config 备份），跳过还原: Id=$ruleId")
    }

    /** 按 token 长度降序替换（先替长 CIDR，再替短 IP），并折叠重复项 */
    private fun replaceIps(text: String, oldIps: List<String>, newIp: String): String {
        var out = text
        for (old in oldIps.sortedByDescending { it.length }) {
            if (old == newIp) continue
            out = out.replace(old, newIp)
        }
        // 折叠连续重复：JSON 数组 ["ip","ip"] → ["ip"]；字符串值 "ip,ip" → "ip"
        val quoted = "\"$newIp\""
        repeat(5) {
            val before = out
            out = out.replace("$quoted,$quoted", quoted)
                     .replace("$newIp,$newIp", newIp)
            if (out == before) return@repeat
        }
        return out
    }

    /** 抹掉所有 IP token 与逗号，用于骨架对比 */
    private fun stripIps(text: String, ips: List<String>): String {
        var out = text
        for (ip in ips.sortedByDescending { it.length }) out = out.replace(ip, "")
        return out.replace(",", "")
    }
}
