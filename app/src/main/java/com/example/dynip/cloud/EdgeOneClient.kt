package com.example.dynip.cloud

import com.example.dynip.core.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * EdgeOne 免费版：没有单条增删接口，只能整份读 → 改 → 整份写回。
 *
 * 与 fnOS 的 run-all-on-fnos.sh 一致：按配置的 eoRuleId 定位控制台手动建好的
 * 已有规则，只在它的 Condition IP 列表里追加 / 移除临时放行 IP；不新建、不删除
 * 规则，其余规则字节级原样带回。写后重新读取校验，不符则回滚到写前原文。
 *
 * 旧版本曾按 Name 前缀追加独立规则；那段逻辑仅保留给历史状态的一次性清理，
 * 新流程不再使用。
 */
class EdgeOneClient(private val cfg: SecureConfig) {

    data class Snapshot(
        val ruleId: String,
        val originalCondition: String,
        val addedIps: List<String>
    )

    private val host = "teo.tencentcloudapi.com"
    private val endpoint = "https://$host/"
    private val service = "teo"
    private val version = "2022-09-01"
    private val entity = "ZoneDefaultPolicy"

    /** IPv4(/掩码) 或 IPv6(/掩码)，避免把时间戳一类文本当成 IP */
    private val ipLiteral = Regex(
        """(?<!:)\b(?:\d{1,3}\.){3}\d{1,3}(?:/\d{1,2})?\b|(?<![0-9A-Za-z:])(?:[0-9A-Fa-f]{0,4}:){2,7}(?:\d{1,3}\.){3}\d{1,3}(?:/\d{1,3})?|(?<![0-9A-Za-z:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?:/\d{1,3})?"""
    )
    /** Condition 中 in [...] 内的 IP 列表 */
    private val ipListInCondition = Regex("""(\bin\s*\[)([^\]]*)(\])""", RegexOption.IGNORE_CASE)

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

    private fun describe(): JSONObject =
        call("DescribeSecurityPolicy", """{"ZoneId":"${cfg.eoZoneId}","Entity":"$entity"}""")

    private fun rulesArray(resp: JSONObject): JSONArray? =
        resp.optJSONObject("SecurityPolicy")?.optJSONObject("CustomRules")?.optJSONArray("Rules")

    /** 按规则 Id 唯一定位；同时兼容 Id / RuleId 两种字段名 */
    private fun findRuleIndex(arr: JSONArray, ruleId: String): Int {
        var found = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("Id", "").ifBlank { o.optString("RuleId", "") }
            if (id == ruleId) {
                if (found >= 0) throw RuntimeException("EO 规则 Id=$ruleId 在策略中重复出现，已中止")
                found = i
            }
        }
        return found
    }

    private fun isValidIpLiteral(raw: String): Boolean {
        val v = raw.trim()
        if (v.isEmpty()) return false
        if (v.contains("/")) {
            val parts = v.split("/", limit = 2)
            val prefix = parts[1].toIntOrNull() ?: return false
            if (parts[0].contains(":")) {
                if (prefix !in 0..128) return false
            } else if (prefix !in 0..32) {
                return false
            }
            return isValidIpLiteral(parts[0])
        }
        return IpFetcher.isValidIp(v)
    }

    /** 从 Condition 原文里提取 IP，保留出现顺序并去重 */
    private fun extractIps(condition: String): List<String> =
        ipLiteral.findAll(condition)
            .map { it.value }
            .filter { isValidIpLiteral(it) }
            .distinct()
            .toList()

    /** 只替换 Condition 中 in [...] 的列表内容，其他表达式原样保留 */
    private fun replaceIpsInCondition(condition: String, newIps: List<String>): String {
        val m = ipListInCondition.find(condition)
            ?: throw RuntimeException("EO 目标规则 Condition 内找不到 in [...] IP 列表，已中止")
        val inner = m.groupValues[2]
        val quote = if (inner.contains('"')) '"' else '\''
        val newInner = newIps.joinToString(",") { "$quote$it$quote" }
        return condition.replaceRange(
            m.range,
            "${m.groupValues[1]}$newInner${m.groupValues[3]}"
        )
    }

    private fun otherRulesSnapshot(arr: JSONArray, skipIndex: Int): List<String> =
        (0 until arr.length()).filter { it != skipIndex }.map { arr.optJSONObject(it)?.toString() ?: "" }

    /** 整份写回 + 写后校验；verify 返回 false 时回滚 */
    private fun write(
        rules: JSONArray,
        backupResp: String,
        backupOthers: List<String>?,
        verify: (JSONArray) -> Boolean,
        targetId: String? = cfg.eoRuleId.trim()
    ) {
        val payload = JSONObject()
            .put("ZoneId", cfg.eoZoneId)
            .put("Entity", entity)
            .put("SecurityConfig", JSONObject())
            .put("SecurityPolicy", JSONObject().put("CustomRules", JSONObject().put("Rules", rules)))
        L.d("EO 提交payload(脱敏): ${maskIps(payload.toString())}")
        call("ModifySecurityPolicy", payload.toString())

        val actual = rulesArray(describe())
        val ok = try {
            actual != null && actual.length() == rules.length() && verify(actual)
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            L.w("EO 写后校验失败：目标规则或其余规则与预期不符，尝试回滚")
            rollback(backupResp)
            throw RuntimeException("EO 写后校验失败，已回滚")
        }
        // 二次确认：除目标规则外的其他规则必须与写前完全一致（旧规则清理不做此项）
        if (backupOthers != null && targetId != null && actual != null) {
            val idx = findRuleIndex(actual, targetId)
            if (idx < 0 || otherRulesSnapshot(actual, idx) != backupOthers) {
                L.w("EO 写后发现其他规则变化，尝试回滚")
                rollback(backupResp)
                throw RuntimeException("EO 其他规则被意外修改，已回滚")
            }
        }
    }

    private fun rollback(backupResp: String) {
        try {
            val root = JSONObject(backupResp)
            val respObj = root.optJSONObject("Response") ?: root
            val rules = respObj.optJSONObject("SecurityPolicy")
                ?.optJSONObject("CustomRules")?.optJSONArray("Rules") ?: return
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

    /** 开启：在指定已有规则的 IP 白名单里追加临时 IP，返回恢复所需快照 */
    fun add(ips: List<String>): Snapshot {
        val ruleId = cfg.eoRuleId.trim()
        if (ruleId.isBlank()) throw RuntimeException("EO 规则 ID 未配置")
        val before = describe().toString()
        val arr = rulesArray(JSONObject(before))
            ?: throw RuntimeException("EO 响应里没有 CustomRules.Rules，无法修改")

        val idx = findRuleIndex(arr, ruleId)
        if (idx < 0) throw RuntimeException("EO 策略里找不到 Id=$ruleId 的规则，请检查 EO 规则 ID")
        val target = arr.optJSONObject(idx) ?: throw RuntimeException("EO 目标规则 Id=$ruleId 内容为空")
        val originalCondition = target.optString("Condition", "")
        if (originalCondition.isBlank()) throw RuntimeException("EO 目标规则 Id=$ruleId 没有 Condition")

        val oldIps = extractIps(originalCondition)
        if (oldIps.isEmpty()) throw RuntimeException("EO 目标规则 Id=$ruleId 的 Condition 内没有 IP")
        val merged = (oldIps + ips).distinct()
        val newCondition = replaceIpsInCondition(originalCondition, merged)
        if (extractIps(newCondition) != merged) {
            throw RuntimeException("EO IP 列表替换后校验不一致，已中止")
        }

        val updated = JSONObject(target.toString()).put("Condition", newCondition)
        val backupOthers = otherRulesSnapshot(arr, idx)
        val newArr = JSONArray()
        for (i in 0 until arr.length()) newArr.put(if (i == idx) updated else arr.optJSONObject(i))
        if (newArr.length() != arr.length() || otherRulesSnapshot(newArr, idx) != backupOthers) {
            throw RuntimeException("EO 其他规则被意外改动，已中止")
        }

        L.d("EO 读到的规则原文(脱敏): ${maskIps(arr.toString())}")
        L.n("EO 目标规则 Id=$ruleId：现有 ${oldIps.size} 个 IP，追加 ${ips.size} 个 → 共 ${merged.size} 个")
        write(newArr, before, backupOthers, { readArr ->
            val ridx = findRuleIndex(readArr, ruleId)
            ridx >= 0 && extractIps(readArr.optJSONObject(ridx)?.optString("Condition", "").orEmpty()) == merged
        }, targetId = ruleId)
        L.n("EO 已在规则 Id=$ruleId 追加放行 IP（其他规则未改动）")
        // 只记录本次真正新增的 IP：原本就在白名单里的值不能被撤销
        return Snapshot(ruleId, originalCondition, ips.distinct().filter { it !in oldIps })
    }

    /** 关闭：只移除本次追加的 IP，保留规则本身及期间其他人做的改动 */
    fun restore(s: Snapshot) {
        if (s.ruleId.isBlank() || s.originalCondition.isBlank()) {
            throw RuntimeException("EO 恢复快照为空，无法还原")
        }
        val before = describe().toString()
        val arr = rulesArray(JSONObject(before))
            ?: throw RuntimeException("EO 响应里没有 CustomRules.Rules，无法恢复")
        val idx = findRuleIndex(arr, s.ruleId)
        if (idx < 0) throw RuntimeException("EO 策略里找不到 Id=${s.ruleId} 的规则，无法恢复")
        val target = arr.optJSONObject(idx) ?: throw RuntimeException("EO 目标规则内容为空")

        val currentCondition = target.optString("Condition", "")
        val currentIps = extractIps(currentCondition)
        val removed = currentIps.filter { it !in s.addedIps.toSet() }
        if (removed.isEmpty()) throw RuntimeException("EO 恢复后白名单为空，已中止（避免拦截全部来源）")
        val newCondition = replaceIpsInCondition(currentCondition, removed)
        if (extractIps(newCondition) != removed) throw RuntimeException("EO 恢复后 IP 校验不一致，已中止")

        val originalIps = extractIps(s.originalCondition)
        if (removed != originalIps) {
            L.w("EO 目标规则 IP 与开启前不同，仅移除本次追加项，保留期间其他改动")
        }

        val updated = JSONObject(target.toString()).put("Condition", newCondition)
        val backupOthers = otherRulesSnapshot(arr, idx)
        val newArr = JSONArray()
        for (i in 0 until arr.length()) newArr.put(if (i == idx) updated else arr.optJSONObject(i))
        if (newArr.length() != arr.length() || otherRulesSnapshot(newArr, idx) != backupOthers) {
            throw RuntimeException("EO 其他规则被意外改动，已中止")
        }

        L.d("EO 恢复前规则原文(脱敏): ${maskIps(arr.toString())}")
        L.n("EO 目标规则 Id=${s.ruleId}：移除本次追加的 ${s.addedIps.size} 个 IP → 保留 ${removed.size} 个")
        write(newArr, before, backupOthers, { readArr ->
            val ridx = findRuleIndex(readArr, s.ruleId)
            ridx >= 0 && extractIps(readArr.optJSONObject(ridx)?.optString("Condition", "").orEmpty()) == removed
        }, targetId = s.ruleId)
        L.n("EO 已撤销临时 IP（规则未删除，其他规则未改动）")
    }

    /** 仅用于历史状态迁移：清理旧版 App 按 Name 前缀自建的规则 */
    fun removeLegacyTagged(name: String) {
        val before = describe().toString()
        val arr = rulesArray(JSONObject(before)) ?: throw RuntimeException("EO 响应里没有 CustomRules.Rules")
        val legacy = containsTaggedRule(arr)
        if (!legacy) {
            L.d("EO 无旧版标记规则，跳过清理")
            return
        }
        for (i in arr.length() - 1 downTo 0) {
            val n = arr.optJSONObject(i)?.optString("Name", "") ?: ""
            if (n.startsWith(RuleState.EO_PREFIX)) arr.remove(i)
        }
        write(arr, before, null, { readArr -> !containsTaggedRule(readArr) }, targetId = null)
        L.w("EO 已清理旧版标记规则 ${name.ifBlank { "(按前缀)" }}（一次性迁移，非新流程）")
    }

    private fun containsTaggedRule(arr: JSONArray): Boolean {
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i)?.optString("Name", "") ?: ""
            if (n.startsWith(RuleState.EO_PREFIX)) return true
        }
        return false
    }

    /** 日志脱敏：IPv4 与 IPv6 都替换，避免公网 IP 留在日志/截图里 */
    private fun maskIps(s: String): String = s
        .replace(Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?:/\d{1,2})?\b"""), "x.x.x.x")
        .replace(ipLiteral, "x:x:x:x")
}
