package com.example.dynip.cloud

import com.example.dynip.core.*

/**
 * 腾讯云轻量防火墙：新增/删除「App 独立前缀」规则，与 fnOS 的 DynIP- 完全隔离。
 * 单值模式（自动跟随开启 / 自定义 IP）：按出口协议新增一条规则（IPv4 用 /32，IPv6 用 Ipv6CidrBlock）。
 * 双栈模式（自动跟随关闭）：v4、v6 各新增一条规则。
 * 关闭：按记录精确删除这两类规则。
 */
class LighthouseClient(private val cfg: SecureConfig) {

    private val host = "lighthouse.tencentcloudapi.com"
    private val endpoint = "https://$host/"
    private val service = "lighthouse"
    private val version = "2020-03-24"

    /**
     * @param isV6 是否为 IPv6 规则。腾讯云 FirewallRule 中 IPv4 用 CidrBlock、
     *             IPv6 用 Ipv6CidrBlock（两者互斥），必须分别读写，否则 IPv6 写入
     *             会被 API 以 "CidrBlock is not valid" 拒绝。
     */
    data class Rule(
        val protocol: String, val port: String, val cidr: String,
        val action: String, val desc: String, val isV6: Boolean = false
    )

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
    /**
     * IPv6 规则来源存在 Ipv6CidrBlock，IPv4 在 CidrBlock；查重时优先按 isV6 取对应字段，
     * 同时兼容另一字段（历史规则可能字段不同），避免漏判导致重复新增。
     */
    private fun findOurRule(targetCidr: String, protocol: String, isV6: Boolean): Rule? {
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
                val c4 = o.optString("CidrBlock", "")
                val c6 = o.optString("Ipv6CidrBlock", "")
                val cloudCidr = if (c6.isNotBlank()) c6 else c4
                val proto = o.optString("Protocol", "TCP")
                if (cloudCidr == targetCidr && proto.equals(protocol, ignoreCase = true)) {
                    return Rule(
                        proto,
                        o.optString("Port", ""),
                        cloudCidr,
                        o.optString("Action", "ACCEPT"),
                        d,
                        isV6 = c6.isNotBlank()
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
    /**
     * @param fallback 仅在"应写 IPv6 却回退到 IPv4"时非空，携带各格式被拒的错误码。
     *                 上层据此在 Result.message 如实告知用户，避免"探测到 IPv6 却只放 IPv4"却显示全成功。
     *                 正常写入 IPv6 或 IPv4 时为空。
     */
    data class AddedRules(val v4: AddedRule?, val v6: AddedRule?, val fallback: String = "")

    /** 生成 IPv6 地址的 /64 网段（手机出口 IPv6 前缀稳定，/64 命中率高且范围可控） */
    private fun ipv6Prefix64(ip: String): String? = try {
        val bytes = java.net.InetAddress.getByName(ip).address
        if (bytes.size != 16) null else {
            val net = bytes.copyOf()
            for (i in 8 until 16) net[i] = 0
            "${java.net.InetAddress.getByAddress(net).hostAddress}/64"
        }
    } catch (_: Exception) {
        null
    }

    /**
     * 开启：参考 ESA，“自动跟随当前出口协议”开启时只写当前出口协议的单个地址；
     * 关闭时沿用旧行为，始终写 IPv4 /32。
     *
     * 【v2.25 根因修复】腾讯云 FirewallRule 数据结构中 IPv4 来源字段是 CidrBlock，
     * IPv6 来源字段是 Ipv6CidrBlock（两者互斥）。此前把 IPv6 全部写进 CidrBlock，
     * 所以四种格式都返回同样的 "CidrBlock is not valid"——与实例是否开启 IPv6 无关。
     * 现在 IPv6 规则改用 Ipv6CidrBlock 字段下发，按命中率尝试四种格式：
     *   1) <IPv6>/128 —— 最小授权单主机；
     *   2) 裸 IPv6 地址 —— 文档示例 FF05::B5；
     *   3) <IPv6>/64 —— 手机号出口前缀稳定；
     *   4) <IPv6>/60 —— 文档示例 FF05:B5::/60。
     * 任一种成功即写入 IPv6 并返回；全部被拒则回退 IPv4 /32 并如实提示。
     * 未探测到 IPv6 时直接写 IPv4 /32（探测不到 IPv6 的回退处理）。
     */
    /** 轻量写入模式：SINGLE=按出口协议写单值；DUAL=v4/v6 各写一条 */
    enum class WriteMode { SINGLE, DUAL }

    /**
     * 按模式写规则：
     * - SINGLE（自动跟随开启 / 使用自定义 IP）：出口 IPv6 写 v6 单值（四格式尝试，
     *   全失败且能拿到 IPv4 时回退并如实提示）；出口 IPv4 或未探测到 v6 写 v4 /32。
     * - DUAL（自动跟随关闭）：v4 /32 与 v6（Ipv6CidrBlock）各写一条，v6 四格式尝试，
     *   v6 失败如实记录但不影响 v4。
     * IPv4 用 CidrBlock、IPv6 用 Ipv6CidrBlock（互斥），由 ruleJson 按 isV6 选择。
     */
    fun add(ip: String, ip6: String?, mode: WriteMode = WriteMode.SINGLE): AddedRules {
        val protocol = cfg.effectiveProtocol.trim().ifBlank { "TCP" }
        val ports = cfg.effectivePorts.trim().ifBlank { "22" }
        val chosen6 = ip6?.let { IpFetcher.normalizeIPv6(it) }?.takeIf { it.isNotBlank() }
        val v4 = ip.trim()

        if (mode == WriteMode.DUAL) {
            var v4Rule: AddedRule? = null
            var v6Rule: AddedRule? = null
            var fallback = ""
            if (v4.isNotBlank()) v4Rule = ensureRule("$v4/32", protocol, ports, isV6 = false)
            if (chosen6 != null) {
                val (rule, failures) = tryWriteV6(chosen6, protocol, ports)
                if (rule != null) {
                    v6Rule = rule
                } else {
                    fallback = "轻量 IPv6 所有格式均被拒绝，双栈仅保留 IPv4 /32；" + failures.joinToString("；")
                    L.e(fallback)
                }
            }
            if (v4Rule == null && v6Rule == null) throw RuntimeException("轻量双栈无可写入的公网 IP")
            L.n("轻量双栈写入完成: v4=${v4Rule?.cidr ?: "无"} v6=${v6Rule?.cidr ?: "无"}")
            return AddedRules(v4Rule, v6Rule, fallback)
        }

        // SINGLE：出口判定优先 v6，这里保持一致
        if (chosen6 != null) {
            val (rule, failures) = tryWriteV6(chosen6, protocol, ports)
            if (rule != null) return AddedRules(null, rule)
            if (v4.isNotBlank()) {
                val reason = "轻量 IPv6 所有格式均被拒绝，已回退 IPv4 /32（$v4）；" + failures.joinToString("；")
                L.e(reason)
                return AddedRules(ensureRule("$v4/32", protocol, ports, isV6 = false), null, reason)
            }
            throw RuntimeException("轻量 IPv6 所有格式均被拒绝且无 IPv4 可回退：" + failures.joinToString("；"))
        }
        if (v4.isBlank()) throw RuntimeException("轻量无可用公网 IP 可写")
        L.n("出口为 IPv4，轻量写入 IPv4 /32: $v4")
        return AddedRules(ensureRule("$v4/32", protocol, ports, isV6 = false), null)
    }

    /** 依次尝试 IPv6 四种来源格式，返回首个成功的规则与全部失败原因 */
    private fun tryWriteV6(chosen6: String, protocol: String, ports: String): Pair<AddedRule?, List<String>> {
        val candidates = linkedMapOf<String, String>()
        candidates["$chosen6/128"] = "/128"
        candidates[chosen6] = "裸地址"
        ipv6Prefix64(chosen6)?.let { candidates[it] = "/64" }
        ipv6Prefix64(chosen6)?.let { p64 -> candidates[p64.substringBefore("/") + "/60"] = "/60" }
        val failures = mutableListOf<String>()
        for ((cidr6, label) in candidates) {
            try {
                val rule = ensureRule(cidr6, protocol, ports, isV6 = true)
                L.n("轻量已写入 IPv6（$label）: $cidr6 $protocol")
                return Pair(rule, failures)
            } catch (e: Exception) {
                L.e("轻量 IPv6 写入失败（$label cidr=$cidr6）: ${e.message}")
                failures.add("$label=${e.message}")
            }
        }
        return Pair(null, failures)
    }

    /** 确保单条规则存在：已存在则复用云端描述，否则新建；描述带 v6 后缀便于精确删除 */
    private fun ensureRule(cidr: String, protocol: String, ports: String, isV6: Boolean): AddedRule {
        val suffix = if (isV6) "_v6" else ""
        val desc = ("${RuleState.LH_PREFIX}${protocol}_${ports.replace(",", "_")}$suffix").take(64)
        val family = if (isV6) "IPv6" else "IPv4"
        findOurRule(cidr, protocol, isV6)?.let { existing ->
            L.n("轻量 $family 规则已存在，跳过新增: $cidr $protocol（云端描述=${existing.desc}）")
            return AddedRule(cidr, existing.desc)
        }
        call("CreateFirewallRules", buildCreatePayload(Rule(protocol, ports, cidr, "ACCEPT", desc, isV6)))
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
                val c4 = o.optString("CidrBlock", "")
                val c6 = o.optString("Ipv6CidrBlock", "")
                // 目标的 cidr 可能是 IPv4 也可能 IPv6，两个字段都参与匹配
                val cidrMatch = c4 == cidr || c6 == cidr
                val effectiveCidr = if (c6.isNotBlank()) c6 else c4
                L.d("  候选[$i]: desc=[$d](${d.length}) cidr4=[$c4] cidr6=[$c6]")
                // 优先：保存的 desc 与云端描述精确相等；兜底：App 前缀 + CIDR 相等
                val descHit = desc.isNotBlank() && d == desc
                val cidrHit = cidr.isNotBlank() && d.startsWith(RuleState.LH_PREFIX) && cidrMatch
                if (descHit || cidrHit) {
                    found = Rule(
                        o.optString("Protocol", "TCP"),
                        o.optString("Port", ""),
                        effectiveCidr,
                        o.optString("Action", "ACCEPT"),
                        d,
                        isV6 = c6.isNotBlank()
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

    /**
     * IPv4 规则用 CidrBlock，IPv6 规则用 Ipv6CidrBlock（两者互斥，不能同时下发）。
     * 这是本次修复的核心：之前把 IPv6 写进 CidrBlock 才导致 "CidrBlock is not valid"。
     */
    private fun ruleJson(r: Rule): String {
        val cidrField = if (r.isV6) "Ipv6CidrBlock" else "CidrBlock"
        return """{"Protocol":"${r.protocol}","Port":"${r.port}","$cidrField":"${r.cidr}","Action":"${r.action}","FirewallRuleDescription":"${r.desc}"}"""
    }
}
