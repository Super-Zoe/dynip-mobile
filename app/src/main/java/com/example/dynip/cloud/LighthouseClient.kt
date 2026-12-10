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
     * 拉取当前 IP + 指定协议的 /32 规则是否已存在。
     * 按「描述前缀 + CIDR + 协议」判断，不要求描述精确相等——端口配置变化或云端
     * 对描述做规范化时，精确匹配会漏判并导致重复新增（FirewallRulesExist）。
     * 加上协议维度：切换 TCP/UDP 后不会把另一协议的旧规则误当成"已存在"而跳过新增。
     * 返回云端真实 Rule，供上层回填描述，保证关闭时能精确删除。
     */
    private fun findOurRule(ip: String, protocol: String, prefix: Int = 32): Rule? {
        var offset = 0
        var total: Int
        val targetCidr = "$ip/$prefix"
        while (true) {
            val payload = """{"InstanceId":"${cfg.lhInstanceId}","Offset":$offset,"Limit":100}"""
            val resp = call("DescribeFirewallRules", payload)
            val rules = J.arr(resp, "FirewallRuleSet")
            for (i in 0 until rules.length()) {
                val o = rules.getJSONObject(i)
                val d = o.optString("FirewallRuleDescription", "")
                if (!d.startsWith(RuleState.LH_PREFIX)) continue
                val cidr = o.optString("CidrBlock", "")
                val proto = o.optString("Protocol", "TCP")
                if (cidr == targetCidr && proto.equals(protocol, ignoreCase = true)) {
                    return Rule(
                        proto,
                        o.optString("Port", ""),
                        cidr,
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

    /** 开启：确保 IPv4(/32) 与可选 IPv6(/128) 规则存在。返回两条规则供状态记录 */
    fun add(ip: String, ip6: String?): AddedRules {
        // 端口/协议取"生效值"：自定义开关打开时用主页手填值，否则用配置页的值
        val protocol = cfg.effectiveProtocol.trim().ifBlank { "TCP" }
        val ports = cfg.effectivePorts.trim().ifBlank { "22" }
        // 描述内嵌协议与协议族，使 TCP/UDP、IPv4/IPv6 规则各自可精确识别与删除
        val desc4 = "${RuleState.LH_PREFIX}${protocol}_${ports.replace(",", "_")}".take(64)
        val cidr4 = "$ip/32"

        val v4 = findOurRule(ip, protocol)?.let { existing ->
            L.n("轻量 IPv4 规则已存在，跳过新增: $cidr4 $protocol（云端描述=${existing.desc}）")
            AddedRule(cidr4, existing.desc)
        } ?: run {
            val rule = Rule(protocol, ports, cidr4, "ACCEPT", desc4)
            call("CreateFirewallRules", buildCreatePayload(rule))
            L.n("轻量 IPv4 规则已新增: $cidr4 $protocol $desc4")
            AddedRule(cidr4, desc4)
        }

        val normalized6 = ip6?.let { IpFetcher.normalizeIPv6(it) }
        val v6 = if (normalized6.isNullOrBlank()) {
            L.n("无 IPv6 出口或未获取到，跳过轻量 IPv6 规则")
            null
        } else {
            val desc6 = "${RuleState.LH_PREFIX}${protocol}_${ports.replace(",", "_")}_V6".take(64)
            val cidr6 = "$normalized6/128"
            findOurRule(normalized6, protocol, prefix = 128)?.let { existing ->
                L.n("轻量 IPv6 规则已存在，跳过新增: $cidr6 $protocol（云端描述=${existing.desc}）")
                AddedRule(cidr6, existing.desc)
            } ?: run {
                val rule = Rule(protocol, ports, cidr6, "ACCEPT", desc6)
                call("CreateFirewallRules", buildCreatePayload(rule))
                L.n("轻量 IPv6 规则已新增: $cidr6 $protocol $desc6")
                AddedRule(cidr6, desc6)
            }
        }
        return AddedRules(v4, v6)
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
