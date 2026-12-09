package com.example.dynip.core

import com.example.dynip.cloud.EdgeOneClient
import com.example.dynip.cloud.EsaClient
import com.example.dynip.cloud.LighthouseClient
import com.example.dynip.cloud.EsaClient.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 总调度：开关式临时放行。
 * enable：取当前公网 IP → 三处各自新增独立规则 → 落地状态
 * disable：按状态精确删除三处的独立规则 → 清空状态
 *
 * 尽最大努力：某一处失败不回滚其他处，但会如实记录，方便到控制台清理。
 */
class Engine(private val cfg: SecureConfig, private val state: RuleState) {

    data class Result(val ok: Boolean, val message: String)

    suspend fun enable(useLh: Boolean, useEo: Boolean, useEsa: Boolean): Result = withContext(Dispatchers.IO) {
        L.startRun()
        try {
            val missing = cfg.isReady(useLh, useEo, useEsa)
            if (missing != null) {
                L.e("配置未完成: $missing")
                return@withContext Result(false, "配置未完成: $missing")
            }

            val useCustom = cfg.useCustomIp
            L.i("=== 开启：放行${if (useCustom) "自定义 IP" else "当前公网 IP"} ===")
            // 自定义开启时用手填 IP 放行所有勾选的云；关闭时仍自动获取公网 IP
            val ip = if (useCustom) cfg.customIp.trim() else IpFetcher.fetch(cfg)
            L.i("${if (useCustom) "自定义 IP" else "当前公网 IP"}: $ip")

            var cidr = ""; var lhDesc = ""; var eoName = ""; var esaId = ""; var esaOriginalConfig = ""
            val errors = mutableListOf<String>()

            if (useLh) {
                try {
                    val r = LighthouseClient(cfg).add(ip)
                    cidr = r.first; lhDesc = r.second
                } catch (e: Exception) { errors.add("轻量: ${e.message}"); L.e("轻量失败: ${e.message}") }
            }
            if (useEo) {
                try { eoName = EdgeOneClient(cfg).add(ip) }
                catch (e: Exception) { errors.add("EO: ${e.message}"); L.e("EO失败: ${e.message}") }
            }
            if (useEsa) {
                try {
                    val snap = EsaClient(cfg).add(ip)
                    esaId = snap.ruleId; esaOriginalConfig = snap.originalConfig
                } catch (e: Exception) { errors.add("ESA: ${e.message}"); L.e("ESA失败: ${e.message}") }
            }

            state.save(RuleState.State(
                enabled = true, ip = ip,
                lhCidr = cidr, lhDesc = lhDesc,
                eoRuleName = eoName, esaRuleId = esaId,
                esaOriginalConfig = esaOriginalConfig
            ))

            val msg = if (errors.isEmpty()) "已放行 $ip（轻量/EO/ESA 全部成功）"
                      else "部分成功，IP=$ip；失败: ${errors.joinToString("; ")}"
            L.i(msg)
            Result(errors.isEmpty(), msg)
        } catch (e: Exception) {
            L.e("开启异常: ${e.message}")
            Result(false, "开启失败: ${e.message}")
        }
    }

    suspend fun disable(): Result = withContext(Dispatchers.IO) {
        L.startRun()
        try {
            val s = state.load()
            L.i("=== 关闭：撤销放行 ===")
            if (!s.enabled && s.ip.isBlank()) {
                L.i("当前没有已放行的规则")
                return@withContext Result(true, "当前没有已放行的规则")
            }
            val errors = mutableListOf<String>()

            if (s.lhCidr.isNotBlank()) {
                try { LighthouseClient(cfg).remove(s.lhCidr, s.lhDesc) }
                catch (e: Exception) { errors.add("轻量: ${e.message}"); L.e("轻量删除失败: ${e.message}") }
            }
            if (s.eoRuleName.isNotBlank()) {
                try { EdgeOneClient(cfg).remove(s.eoRuleName) }
                catch (e: Exception) { errors.add("EO: ${e.message}"); L.e("EO删除失败: ${e.message}") }
            }
            if (s.esaRuleId.isNotBlank()) {
                try {
                    EsaClient(cfg).remove(Snapshot(s.esaRuleId, s.esaOriginalConfig))
                } catch (e: Exception) { errors.add("ESA: ${e.message}"); L.e("ESA还原失败: ${e.message}") }
            }

            state.clear()
            val msg = if (errors.isEmpty()) "已撤销放行（IP=${s.ip}）"
                      else "已清空本地状态，但删除时出错: ${errors.joinToString("; ")}"
            L.i(msg)
            Result(errors.isEmpty(), msg)
        } catch (e: Exception) {
            L.e("关闭异常: ${e.message}")
            Result(false, "关闭失败: ${e.message}")
        }
    }
}
