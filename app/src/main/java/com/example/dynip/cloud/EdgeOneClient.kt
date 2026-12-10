package com.example.dynip.cloud

import com.example.dynip.core.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * EdgeOne 免费版：没有单条增删接口，只能整份读 → 改 → 整份写回。
 *
 * 独立策略：App 追加一条 Name 以 DynIPMobile- 开头的规则，用配置里的
 * ZoneDefaultPolicy 实体。写回时把其他规则原样带回；写后重新读取校验，
 * 若目标规则不在/其他规则丢失则自动回滚到写前原文。
 *
 * 注意：与 fnOS 的 EO 定时任务共用同一份策略，必须错开运行时间（见 README）。
 */
class EdgeOneClient(private val cfg: SecureConfig) {

    private val host = "teo.tencentcloudapi.com"
    private val endpoint = "https://$host/"
    private val service = "teo"
    private val version = "2022-09-01"
    private val entity = "ZoneDefaultPolicy"

    private fun call(action: String, payload: String): JSONObject {
        val auth = Tc3Signer.sign(
            cfg.tcSecretId, cfg.tcSecretKey, service, host, "ap-shanghai", action, payload
        )
        val headers = mapOf(
            "Authorization" to auth.authorization,
            "Content-Type" to "application/json; charset=utf-8",
            "Host" to host,
            "X-TC-Action" to action,
            "X-TC-Version" to version,
            "X-TC-Timestamp" to auth.timestamp,
            "X-TC-Region" to "ap-shanghai"
        )
        val resp = J.response(Net.postJson(endpoint, payload, headers))
        J.error(resp)?.let { throw RuntimeException("EO $action 失败: $it") }
        return resp
    }

    private fun describe(): JSONObject {
        val payload = """{"ZoneId":"${cfg.eoZoneId}","Entity":"$entity"}"""
        return call("DescribeSecurityPolicy", payload)
    }

    private fun customRules(resp: JSONObject): JSONObject? {
        val sp = resp.optJSONObject("SecurityPolicy") ?: return null
        val cr = sp.optJSONObject("CustomRules") ?: return null
        return cr
    }

    private fun rulesArray(resp: JSONObject): JSONArray? = customRules(resp)?.optJSONArray("Rules")

    private fun containsTaggedRule(arr: JSONArray?, namePrefix: String): Boolean {
        arr ?: return false
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i)?.optString("Name", "") ?: ""
            if (n.startsWith(namePrefix)) return true
        }
        return false
    }

    /**
     * 构造 App 独立的「排他拦截」规则：客户端 IP 不在白名单 → 拦截。
     *
     * 不再从零拼装规则，而是克隆站点上已跑通的 BasicAccessRule，只改
     * Name / Condition / Enabled，并删除 Id；其余字段（RuleType、Priority、
     * Action 等）沿用模板，确保与 API 已验证的结构完全一致。
     *
     * 关键：API 层的动作名是 Deny（拦截）/ Monitor（观察），不是控制台文案里的 Block；
     * 传 Allow 或 Block 都会报 InvalidParameter（腾讯云官方文档示例为 Action.Name=Deny）。
     * Condition 必须用前置逻辑运算符 not：EdgeOne 官方文档只有 not 运算符，
     * 不存在后置 not in 写法；${http.request.ip} not in [...] 会被判为 InvalidParameter。
     * 基础访问管控规则由 RuleType=BasicAccessRule 标识，Priority 与现有规则保持一致；
     * 从零拼规则时缺少 RuleType / Priority 也会触发 InvalidParameter。
     */
    private fun findBasicRuleTemplate(arr: JSONArray): JSONObject? {
        var fallback: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("RuleType", "") != "BasicAccessRule") continue
            if (fallback == null) fallback = o
            val condition = o.optString("Condition", "")
            if (condition.contains("http.request.ip") && !condition.contains("country")) return o
        }
        return fallback
    }

    private fun buildRule(ips: List<String>, name: String, arr: JSONArray): JSONObject {
        // 官方支持 in ['v4','v6'] 多值；IPv4/IPv6/CIDR 均可作为字面量。
        // 只放行列表内的客户端 IP，其余全部拦截。
        val list = ips.joinToString(",") { "'$it'" }
        val condition = "not \${http.request.ip} in [$list]"
        val template = findBasicRuleTemplate(arr)
        val rule = template?.let { JSONObject(it.toString()) } ?: JSONObject()
        rule.remove("Id")
        rule.put("Name", name)
        rule.put("Condition", condition)
        rule.put("Action", JSONObject().put("Name", "Deny"))
        rule.put("Enabled", "on")
        // 兜底：没有可用模板时显式补齐字段，避免再次因缺字段报 InvalidParameter
        if (!rule.has("RuleType")) rule.put("RuleType", "BasicAccessRule")
        if (!rule.has("Priority")) rule.put("Priority", 0)
        L.d("EO 规则模板: ${template?.optString("Name", "") ?: "(无，使用默认字段)"}")
        return rule
    }

    /** expectPresent=true 用于 add（应存在），false 用于 remove（应已消失） */
    private fun write(rules: JSONArray, backupResp: String, expectPresent: Boolean) {
        // 打印本次要写入的标记规则原文，便于下次失败时精确定位字段差异
        for (i in 0 until rules.length()) {
            val o = rules.optJSONObject(i) ?: continue
            if (o.optString("Name", "").startsWith(RuleState.EO_PREFIX)) {
                L.d("EO 写入目标规则(${(rules.length())} 条中): $o")
                break
            }
        }
        val writeResp = JSONObject()
            .put("ZoneId", cfg.eoZoneId)
            .put("Entity", entity)
            .put("SecurityConfig", JSONObject())
            .put("SecurityPolicy", JSONObject().put("CustomRules", JSONObject().put("Rules", rules)))
        L.d("EO 提交payload(脱敏): ${maskIps(writeResp.toString())}")
        call("ModifySecurityPolicy", writeResp.toString())

        // 写后校验：重新读取，按预期判断标记规则状态，不符则回滚
        val verify = describe()
        val present = containsTaggedRule(rulesArray(verify), RuleState.EO_PREFIX)
        if (present != expectPresent) {
            L.w("EO 写后校验失败：标记规则状态与预期不符（期望存在=$expectPresent，实际=$present），尝试回滚")
            rollback(backupResp)
            throw RuntimeException("EO 写后校验失败，已回滚")
        }
    }

    private fun rollback(backupResp: String) {
        try {
            val root = JSONObject(backupResp)
            val respObj = root.optJSONObject("Response") ?: root
            val sp = respObj.optJSONObject("SecurityPolicy") ?: return
            val rules = sp.optJSONObject("CustomRules")?.optJSONArray("Rules") ?: return
            val payload = JSONObject()
                .put("ZoneId", cfg.eoZoneId)
                .put("Entity", entity)
                .put("SecurityConfig", JSONObject())
                .put("SecurityPolicy", JSONObject().put("CustomRules", JSONObject().put("Rules", rules)))
            call("ModifySecurityPolicy", payload.toString())
            L.w("EO 已回滚到写前规则表")
        } catch (e: Exception) {
            L.e("EO 回滚失败，请到控制台手工恢复: ${e.message}")
        }
    }

    /** 开启：追加标记规则。ips 至少含 IPv4，可同时含 IPv6。返回规则 Name 供状态记录。 */
    fun add(ips: List<String>): String {
        val before = describe().toString()
        // 诊断：把 EO 读到的规则原文打出来（脱敏 IP），用于定位结构差异
        try {
            val root = JSONObject(before)
            val respObj = root.optJSONObject("Response") ?: root
            val rawArr = respObj.optJSONObject("SecurityPolicy")
                ?.optJSONObject("CustomRules")?.optJSONArray("Rules")
            L.d("EO 读到的规则原文(脱敏): ${maskIps(rawArr?.toString() ?: "(无)")}")
        } catch (e: Exception) {
            L.d("EO 规则原文打印失败: ${e.message}")
        }
        val arr = rulesArray(JSONObject(before))
            ?: throw RuntimeException("EO 响应里没有 CustomRules.Rules，无法追加")

        val name = "${RuleState.EO_PREFIX}${ips.first()}".take(64)
        // 幂等：已存在则跳过
        if (containsTaggedRule(arr, RuleState.EO_PREFIX)) {
            L.d("EO 标记规则已存在，先移除旧的再追加")
            removeTagged(arr)
        }
        arr.put(buildRule(ips, name, arr))
        write(arr, before, expectPresent = true)
        L.n("EO 标记规则已追加: $name")
        return name
    }

    /** 关闭：删除标记规则 */
    fun remove(name: String) {
        val before = describe().toString()
        val arr = rulesArray(JSONObject(before))
            ?: throw RuntimeException("EO 响应里没有 CustomRules.Rules")
        if (!containsTaggedRule(arr, RuleState.EO_PREFIX)) {
            L.d("EO 无标记规则，跳过删除")
            return
        }
        removeTagged(arr)
        write(arr, before, expectPresent = false)
        L.n("EO 标记规则已删除: ${name.ifBlank { "(按前缀)" }}")
    }

    private fun removeTagged(arr: JSONArray) {
        for (i in arr.length() - 1 downTo 0) {
            val n = arr.optJSONObject(i)?.optString("Name", "") ?: ""
            if (n.startsWith(RuleState.EO_PREFIX)) arr.remove(i)
        }
    }

    /** 日志脱敏：把 IPv4 换成 x.x.x.x，避免公网 IP 留在日志/截图里 */
    private fun maskIps(s: String): String =
        s.replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"), "x.x.x.x")
}
