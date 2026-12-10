package com.example.dynip.core

import com.example.dynip.cloud.EdgeOneClient
import com.example.dynip.cloud.EsaClient
import com.example.dynip.cloud.LighthouseClient
import com.example.dynip.cloud.EsaClient.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 总调度：开关式临时放行。
 * enable：取当前公网 IP → 轻量写防火墙规则 / EO 追加到已有规则 IP 列表 / ESA 改已有规则 Config → 落地状态
 * disable：按状态精确撤销三处的放行范围 → 清空状态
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
            // 自定义 IP 忽略自动跟随结果，按其协议类型拆分；否则自动获取 IPv4+IPv6 双栈
            val ipSet: IpFetcher.IpSet
            if (useCustom) {
                val raw = cfg.customIp.trim()
                val proto = IpFetcher.detectIpProtocol(raw)
                    ?: throw RuntimeException("自定义 IP 不是合法 IPv4/IPv6: $raw")
                ipSet = if (proto == "IPv6") {
                    IpFetcher.IpSet(null, IpFetcher.normalizeIPv6(raw))
                } else {
                    IpFetcher.IpSet(raw, null)
                }
            } else {
                ipSet = IpFetcher.fetch(cfg)
            }
            val v4 = ipSet.v4?.trim()?.takeIf { IpFetcher.isValidIPv4(it) }
            val v6 = ipSet.v6?.let { IpFetcher.normalizeIPv6(it) }?.takeIf { !it.isNullOrBlank() }

            // 出口判定：自定义按手填协议；自动模式有 IPv6 就跟 IPv6，否则回退 IPv4
            val egress = if (useCustom) {
                val proto = IpFetcher.detectIpProtocol(cfg.customIp.trim())
                    ?: throw RuntimeException("自定义 IP 协议类型无法识别")
                IpFetcher.Egress(proto, if (proto == "IPv6") v6!! else v4!!)
            } else {
                IpFetcher.chooseEgress(ipSet) ?: throw RuntimeException("未获取到任何公网 IP")
            }
            // 单值 = 自定义 IP 或自动跟随开启；双栈 = 未勾选自动跟随（仅自动 IP）
            val single = useCustom || cfg.followEgressIp
            val mode = if (single) "单值(${egress.protocol})" else "双栈(IPv4+IPv6)"
            cfg.lastEgressProtocol = if (single) egress.protocol else ""
            L.i("写入模式: $mode${if (useCustom) "（自定义 IP，忽略自动跟随）" else ""}，出口 ${egress.protocol} → ${egress.ip}")

            // 单值按出口协议取一个值；双栈保留完整 v4/v6（ESA 内部仍优先 IPv6）
            val lhIp = if (single && egress.protocol == "IPv6") "" else v4.orEmpty()
            val lhIp6 = when {
                single && egress.protocol == "IPv6" -> egress.ip
                single -> null
                else -> v6
            }
            val esaIp = lhIp
            val esaIp6 = lhIp6

            var cidr = ""; var lhDesc = ""; var lhCidr6 = ""; var lhDesc6 = ""
            var eoRuleId = ""; var eoOriginalCondition = ""; var eoAddedIps = ""
            var esaId = ""; var esaOriginalConfig = ""
            var lhFallback = ""
            val errors = mutableListOf<String>()

            if (useLh) {
                try {
                    val r = LighthouseClient(cfg).add(
                        lhIp, lhIp6,
                        if (single) LighthouseClient.WriteMode.SINGLE else LighthouseClient.WriteMode.DUAL
                    )
                    r.v4?.let { cidr = it.cidr; lhDesc = it.desc }
                    r.v6?.let { lhCidr6 = it.cidr; lhDesc6 = it.desc }
                    lhFallback = r.fallback
                } catch (e: Exception) { errors.add("轻量: ${e.message}"); L.e("轻量失败: ${e.message}") }
            }
            if (useEo) {
                try {
                    // 单值只写出口那一个；双栈写全部地址，去重避免纯 IPv6 出口重复下发
                    val ips = if (single) listOf(egress.ip) else listOfNotNull(v4, v6).distinct()
                    val snap = EdgeOneClient(cfg).add(ips)
                    eoRuleId = snap.ruleId
                    eoOriginalCondition = snap.originalCondition
                    eoAddedIps = snap.addedIps.joinToString(",")
                } catch (e: Exception) { errors.add("EO: ${e.message}"); L.e("EO失败: ${e.message}") }
            }
            if (useEsa) {
                try {
                    // 单值按出口协议；双栈保留原有单值逻辑（EsaClient 内部优先 IPv6）
                    val snap = EsaClient(cfg).add(esaIp, esaIp6)
                    esaId = snap.ruleId; esaOriginalConfig = snap.originalConfig
                } catch (e: Exception) { errors.add("ESA: ${e.message}"); L.e("ESA失败: ${e.message}") }
            }

            state.save(RuleState.State(
                enabled = true, ip = egress.ip, egressProtocol = egress.protocol,
                lhCidr = cidr, lhDesc = lhDesc,
                lhCidr6 = lhCidr6, lhDesc6 = lhDesc6,
                eoRuleId = eoRuleId, eoOriginalCondition = eoOriginalCondition,
                eoAddedIps = eoAddedIps, esaRuleId = esaId,
                esaOriginalConfig = esaOriginalConfig
            ))

            val ipDesc = "$mode 出口=$egress.ip"
            val msg = when {
                errors.isNotEmpty() && lhFallback.isNotBlank() ->
                    "部分成功，$ipDesc；轻量回退: $lhFallback；失败: ${errors.joinToString("; ")}"
                errors.isNotEmpty() ->
                    "部分成功，$ipDesc；失败: ${errors.joinToString("; ")}"
                lhFallback.isNotBlank() ->
                    "已放行 $ipDesc，但轻量: $lhFallback（EO/ESA 成功）"
                else -> "已放行 $ipDesc（轻量/EO/ESA 全部成功）"
            }
            L.i(msg)
            Result(errors.isEmpty(), msg)
        } catch (e: Exception) {
            L.e("开启异常: ${e.message}")
            Result(false, "开启失败: ${e.message}")
        }
    }

    /**
     * 已开启状态下探测到出口协议/地址切换：只重建轻量规则，EO/ESA 规则保持不动。
     * 先删除状态里记录的旧规则（不管当前是否勾选轻量，避免残留），再按新出口单值写入；
     * 探测不到 IPv6 时 egress 已是 IPv4，此处自然回退到 IPv4 /32。
     */
    suspend fun reapplyLh(ipSet: IpFetcher.IpSet, egress: IpFetcher.Egress): Result = withContext(Dispatchers.IO) {
        try {
            val s = state.load()
            if (!s.enabled) return@withContext Result(true, "当前未开启，无需更新轻量规则")
            if (s.egressProtocol == egress.protocol && s.ip == egress.ip) {
                return@withContext Result(true, "出口协议与地址未变化")
            }
            L.i("=== 出口协议切换: ${s.egressProtocol.ifBlank { "未知" }} ${s.ip} → ${egress.protocol} ${egress.ip}，重建轻量规则 ===")
            val errors = mutableListOf<String>()
            val lh = LighthouseClient(cfg)

            if (s.lhCidr.isNotBlank()) {
                try { lh.remove(s.lhCidr, s.lhDesc) }
                catch (e: Exception) { errors.add("删旧IPv4: ${e.message}"); L.e("轻量旧 IPv4 删除失败: ${e.message}") }
            }
            if (s.lhCidr6.isNotBlank()) {
                try { lh.remove(s.lhCidr6, s.lhDesc6) }
                catch (e: Exception) { errors.add("删旧IPv6: ${e.message}"); L.e("轻量旧 IPv6 删除失败: ${e.message}") }
            }

            var newCidr = ""; var newDesc = ""; var newCidr6 = ""; var newDesc6 = ""
            var lhFallback = ""
            if (cfg.useLh) {
                try {
                    val lhIp = if (egress.protocol == "IPv6") "" else ipSet.v4.orEmpty()
                    val lhIp6 = if (egress.protocol == "IPv6") egress.ip else null
                    val r = lh.add(lhIp, lhIp6, LighthouseClient.WriteMode.SINGLE)
                    r.v4?.let { newCidr = it.cidr; newDesc = it.desc }
                    r.v6?.let { newCidr6 = it.cidr; newDesc6 = it.desc }
                    lhFallback = r.fallback
                } catch (e: Exception) { errors.add("写新规则: ${e.message}"); L.e("轻量新规则写入失败: ${e.message}") }
            } else {
                L.d("轻量未被勾选，仅清除旧规则，不新增")
            }

            // 只有新规则确实落地（或轻量未勾选）才推进状态；否则保留旧状态，
            // 界面会把 lastEgressProtocol 退回旧值，下次刷新可重试，避免旧规则失控。
            val writeOk = !cfg.useLh || newCidr.isNotBlank() || newCidr6.isNotBlank()
            if (writeOk) {
                state.save(s.copy(
                    ip = egress.ip, egressProtocol = egress.protocol,
                    lhCidr = newCidr, lhDesc = newDesc,
                    lhCidr6 = newCidr6, lhDesc6 = newDesc6
                ))
            } else {
                L.e("轻量新规则未写入，保留旧放行状态，下次刷新重试")
            }
            val msg = if (!writeOk) "轻量跟随出口切换失败: ${errors.joinToString("; ")}"
                      else if (lhFallback.isNotBlank()) "已切到 ${egress.protocol} ${egress.ip}，但轻量: $lhFallback"
                      else "轻量已跟随出口切换为 ${egress.protocol} ${egress.ip}"
            L.i(msg)
            Result(writeOk, msg)
        } catch (e: Exception) {
            L.e("出口协议切换处理异常: ${e.message}")
            Result(false, "更新轻量规则失败: ${e.message}")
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
            if (s.lhCidr6.isNotBlank()) {
                try { LighthouseClient(cfg).remove(s.lhCidr6, s.lhDesc6) }
                catch (e: Exception) { errors.add("轻量IPv6: ${e.message}"); L.e("轻量 IPv6 删除失败: ${e.message}") }
            }
            if (s.eoRuleId.isNotBlank() && s.eoOriginalCondition.isNotBlank()) {
                try {
                    EdgeOneClient(cfg).restore(
                        EdgeOneClient.Snapshot(
                            s.eoRuleId, s.eoOriginalCondition,
                            s.eoAddedIps.split(',').filter { it.isNotBlank() }
                        )
                    )
                } catch (e: Exception) { errors.add("EO: ${e.message}"); L.e("EO还原失败: ${e.message}") }
            } else if (s.eoRuleName.isNotBlank()) {
                // 旧版本遗留的 App 自建规则：仅历史状态迁移时清理，新流程不会新建/删除规则
                try { EdgeOneClient(cfg).removeLegacyTagged(s.eoRuleName) }
                catch (e: Exception) { errors.add("EO: ${e.message}"); L.e("EO旧规则清理失败: ${e.message}") }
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
