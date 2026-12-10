package com.example.dynip.cloud

import com.example.dynip.core.*

/**
 * 腾讯云轻量防火墙：新增/删除「App 独立前缀」规则，与 fnOS 的 DynIP- 完全隔离。
 * 开启：新增一条 DynIPMobile-<ports> 规则放行当前 IP/32
 * 关闭：按记录精确删除这一条
 */
class LighthouseClient(private val cfg: SecureConfig) {

    private val host = "lighthouse.tencentcloudapi.com"
    private val endpoint = "https://$host/"
    private val service = "lighthouse"
    private val version = "2020-03-24"

    data class Rule(val protocol: String, val port: String, val cidr: String, val action: String, val desc: String)

    private fun call(action: String, payload: String): org.json.JSONObject {
        val auth = Tc3Signer.sign(
            cfg.tcSecretId, cfg.tcSecretKey, service, host, cfg.tcRegion, action, payload
        )
        val headers = mapOf(
            "Authorization" to auth.authorization,
            "Content-Type" to "application/json; charset=utf-8",
            "Host" to host,
            "X-TC-Action" to action,
            "X-TC-Version" to version,
            "X-TC-Timestamp" to auth.timestamp,
            "X-TC-Region" to cfg.tcRegion
        )
        val resp = J.response(Net.postJson(endpoint, payload, headers))
        J.error(resp)?.let { throw RuntimeException("轻量 $action 失败: $it") }
        return resp
    }

    /**
     * 查询指定 CIDR + 协议的规则是否已存在。
     * 按「描述前缀 + CIDR + 协议」判断，不要求描述精确相等——端口配置变化或云端
     * 对描述做规范化时，精确匹配会漏判并导致重复新增（FirewallRulesExist）。
     * 加上协议维度：切换 TCP/UDP 后不会把另一协议的旧规则误当成"已存在"而跳过新增。
     * 返回云端真实 Rule，供上层回填描述，保证关闭时能精确删除。
     */
    private fun findOurRule(targetCidr: String, protocol: String): Rule? {
        var offset = 0
        var total: Int
        while (true) {
            val payload = """{"InstanceId":"${cfg.lhInstanceId}","Offset":$offset,"Limit":100}"""
            val resp = call("DescribeFirewallRules", payload)
            val rules = J.arr(resp, "FirewallRuleSet")
            for (i in 0 until rules.length()) {
                val o = rules.getJSONObject(i)
                val d = o.optString("FirewallRuleDescription", "")
                if (!d.startsWith(RuleState.LH_PREFIX)) continue
                val cloudCidr = o.optString("CidrBlock", "")
                val proto = o.optString("Protocol", "TCP")
                if (cloudCidr == targetCidr && proto.equals(protocol, ignoreCase = true)) {
                    return Rule(
                        proto,
                        o.optString("Port", ""),
                        cloudCidr,
                        o.optString("Action", "ACCEPT"),
                        d
                    )
                }
            }
            total = resp.optInt("TotalCount", 0)
            offset += 100
            if (offset >= total) break
        }
        return null
    }

    data class AddedRule(val cidr: String, val desc: String)
    data class AddedRules(val v4: AddedRule?, val v6: AddedRule?)

    /**
     * 开启：参考 ESA，“自动跟随当前出口协议”开启时只写当前出口协议的单个地址；
     * 关闭时沿用旧行为，始终写 IPv4 /32。
     *
     * 【v2.23】官方文档（管理实例防火墙，2026-01-27）已说明轻量防火墙来源支持
     * “单个 IPv6 地址 / IPv6 地址范围”，协议支持 ICMPv6；历史实测 /128 被拒可能
     * 源于实例未开启 IPv6 或格式校验差异。因此这里做三级兼容：
     *   1) 先试 <IPv6>/128（最小授权，语义等同单 IP）；
     *   2) 被拒再试裸 IPv6 地址（控制台文档示例即 FF05::B5）；
     *   3) 两种方式都不通时记录错误并回退 IPv4 /32，不让轻量整体放行失败。
     * 未探测到 IPv6 时直接写 IPv4 /32（探测不到 IPv6 的回退处理）。
     */
    fun add(ip: String, ip6: String?, followEgress: Boolean = false): AddedRules {
        // 端口/协议取"生效值"：自定义开关打开时用主页手填值，否则用配置页的值
        val protocol = cfg.effectiveProtocol.trim().ifBlank { "TCP" }
        val ports = cfg.effectivePorts.trim().ifBlank { "22" }
        val chosen6 = ip6?.let { IpFetcher.normalizeIPv6(it) }?.takeIf { it.isNotBlank() }

        if (followEgress && chosen6 != null) {
            for (cidr6 in listOf("$chosen6/128", chosen6)) {
                try {
                    val v6 = ensureRule(cidr6, protocol, ports, isV6 = true)
                    L.n("轻量已按当前出口协议写入 IPv6 单值: $cidr6 $protocol")
                    return AddedRules(null, v6)
                } catch (e: Exception) {
                    L.e("轻量 IPv6 写入失败（cidr=$cidr6）: ${e.message}")
                }
            }
            L.e("轻量 IPv6 两种格式均被拒绝，回退写入 IPv4 /32: $ip")
        } else if (chosen6 == null) {
            L.n("未探测到 IPv6，轻量跟随出口协议回退写入 IPv4 /32: $ip")
        } else {
            L.n("自动跟随关闭：轻量保持 IPv4 /32；IPv6 放行由 EdgeOne / ESA 承担")
        }

        val v4 = ensureRule("$ip/32", protocol, ports, isV6 = false)
        return AddedRules(v4, null)
    }

    /** 确保单条规则存在：已存在则复用云端描述，否则新建；描述带 v6 后缀便于精确删除 */
    private fun ensureRule(cidr: String, protocol: String, ports: String, isV6: Boolean): AddedRule {
        val suffix = if (isV6) "_v6" else ""
        val desc = ("${RuleState.LH_PREFIX}${protocol}_${ports.replace(",", "_")}$suffix").take(64)
        val family = if (isV6) "IPv6" else "IPv4"
        findOurRule(cidr, protocol)?.let { existing ->
            L.n("轻量 $family 规则已存在，跳过新增: $cidr $protocol（云端描述=${existing.desc}）")
            return AddedRule(cidr, existing.desc)
        }
        call("CreateFirewallRules", buildCreatePayload(Rule(protocol, ports, cidr, "ACCEPT", desc)))
        L.n("轻量 $family 规则已新增: $cidr $protocol $desc")
        return AddedRule(cidr, desc)
    }

    /** 关闭：删除记录中的那条规则 */
    fun remove(cidr: String, desc: String) {
        if (cidr.isBlank() && desc.isBlank()) {
            L.n("轻量无记录规则，跳过删除")
            return
        }
        // 用 [] 包裹并打印长度，便于从日志发现不可见字符/前后空格
        L.d("轻量删除开始: 目标cidr=[$cidr](${cidr.length}) 目标desc=[$desc](${desc.length})")
        var offset = 0
        var page = 0
        while (true) {
            val payload = """{"InstanceId":"${cfg.lhInstanceId}","Offset":$offset,"Limit":100}"""
            val resp = call("DescribeFirewallRules", payload)
            val rules = J.arr(resp, "FirewallRuleSet")
            val total = resp.optInt("TotalCount", 0)
            page++
            L.d("轻量查询第 $page 页: 本页 ${rules.length()} 条 / 云端总数 $total")
            var found: Rule? = null
            for (i in 0 until rules.length()) {
                val o = rules.getJSONObject(i)
                val d = o.optString("FirewallRuleDescription", "")
                val c = o.optString("CidrBlock", "")
                L.d("  候选[$i]: desc=[$d](${d.length}) cidr=[$c](${c.length})")
                // 优先：保存的 desc 与云端描述精确相等；兜底：App 前缀 + CIDR 相等
                val descHit = desc.isNotBlank() && d == desc
                val cidrHit = cidr.isNotBlank() && d.startsWith(RuleState.LH_PREFIX) && c == cidr
                if (descHit || cidrHit) {
                    found = Rule(
                        o.optString("Protocol", "TCP"),
                        o.optString("Port", ""),
                        c,
                        o.optString("Action", "ACCEPT"),
                        d
                    )
                    val hitWay = if (descHit) "desc精确" else "前缀+cidr"
                    L.d("  命中方式: $hitWay")
                    break
                }
            }
            if (found != null) {
                call("DeleteFirewallRules", buildDeletePayload(found))
                L.n("轻量规则已删除: 云端desc=[${found.desc}] cidr=[${found.cidr}]")
                return
            }
            offset += 100
            if (offset >= total) break
        }
        L.n("轻量规则未找到（可能已被删），跳过: cidr=[$cidr] desc=[$desc]")
    }

    private fun buildCreatePayload(r: Rule): String =
        """{"InstanceId":"${cfg.lhInstanceId}","FirewallRules":[${ruleJson(r)}]}"""

    private fun buildDeletePayload(r: Rule): String =
        """{"InstanceId":"${cfg.lhInstanceId}","FirewallRules":[${ruleJson(r)}]}"""

    private fun ruleJson(r: Rule): String =
        """{"Protocol":"${r.protocol}","Port":"${r.port}","CidrBlock":"${r.cidr}","Action":"${r.action}","FirewallRuleDescription":"${r.desc}"}"""
}
