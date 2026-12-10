package com.example.dynip.core

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 获取本机公网 IPv4 + IPv6。
 * - 国内 + 境外多源并发，首个成功后短暂收集同批结果，v4/v6 各自多数投票，
 *   避免多出口 / IPv6 优先环境下只拿到单一协议导致放行失败
 * - 独立短超时客户端，不影响云 API 使用的 Net 客户端
 * - 展示场景失败时回退上次成功 IP；放行场景严格取实时 IP，绝不拿旧 IP 放行
 */
object IpFetcher {
    data class IpSet(val v4: String?, val v6: String?)
    data class Result(val ipSet: IpSet, val source: String, val fromCache: Boolean) {
        /** 界面主显示：优先 IPv6（手机流量多为 IPv6 出口），无 v6 时显示 v4 */
        val display: String get() = ipSet.v6 ?: ipSet.v4 ?: ""
    }

    /** 当前出口协议与对应地址：供“自动跟随当前出口协议”显示与写入共用同一判定 */
    data class Egress(val protocol: String, val ip: String)

    private val sources = listOf(
        "https://api.ipify.org",
        "https://myip.ipip.net",
        "https://ip.3322.net",
        "https://api.ip.sb/ip",
        "https://ipinfo.io/ip",
        "https://ifconfig.me/ip",
        "https://icanhazip.com",
        // IPv6 优先专用源：有 IPv6 出口时返回 IPv6，无 IPv6 时静默失败，不影响其它源
        "https://api64.ipify.org"
    )

    /** 专用短超时客户端：纯文本探测不应沿用云 API 的 15s/30s/40s 超时 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val exactIpv4 = Regex(
        "^(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)){3}$"
    )
    private val embeddedIpv4 = Regex(
        "(?<![\\d.])(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)){3}(?![\\d.])"
    )
    /** IPv6 候选：至少两段冒号分隔的十六进制串，配合 InetAddress 规范化校验 */
    private val ipv6Candidate = Regex("""[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}""")

    /**
     * 放行用：必须取到实时公网 IP（至少一个协议），失败抛异常；成功写入缓存。
     * 【v2.20 修复】探测窗口内没抓到 IPv6 时，回退到最近一次成功缓存里的 IPv6：
     * 界面刷新那次已证明设备有 IPv6 出口，且 IPv6 前缀在会话内稳定，用它放行比漏掉 IPv6 安全。
     */
    fun fetch(cfg: SecureConfig): IpSet {
        var set = query(cfg.lastPublicIpv6.isNotBlank())
        if (set.v4 == null && set.v6 == null) {
            throw RuntimeException("所有 IP 服务均失败或返回非法值")
        }
        if (set.v6 == null) {
            val cached6 = cfg.lastPublicIpv6.trim()
            // 仅回退 5 分钟内获取的 IPv6，避免网络切换后放行到旧出口
            val fresh = System.currentTimeMillis() - cfg.lastPublicIpAt < 5 * 60 * 1000L
            val normalized = if (cached6.isBlank() || !fresh) null else normalizeIPv6(cached6)
            if (normalized != null) {
                L.d("放行探测未抓到 IPv6，回退 5 分钟内成功的 IPv6: $normalized")
                set = IpSet(set.v4, normalized)
            } else if (cached6.isNotBlank() && !fresh) {
                L.d("缓存 IPv6 已超过 5 分钟，不用于放行（避免网络切换后放行旧出口）")
            }
        }
        cfg.lastPublicIp = set.v4 ?: ""
        cfg.lastPublicIpv6 = set.v6 ?: ""
        cfg.lastPublicIpAt = System.currentTimeMillis()
        return set
    }

    /**
     * 按“自动跟随当前出口协议”从双栈结果里选唯一地址：
     * 1. 探测到 IPv6 → 跟随 IPv6（手机流量实际访问多走 v6，与 ESA 单值规则保持一致）；
     * 2. 探测不到 IPv6（或 IPv6 解析失败）→ 回退 IPv4；
     * 3. 两者都拿不到 → 返回 null，由调用方报错，绝不拿旧 IP 冒充出口。
     *
     * fetch()/fetchForDisplay() 内已做“5 分钟内缓存 IPv6”兜底，这里只负责最终选择。
     */
    fun chooseEgress(set: IpSet): Egress? {
        val v6 = set.v6?.let { normalizeIPv6(it) }
        if (!v6.isNullOrBlank()) {
            L.n("出口协议判定: IPv6 → $v6（跟随当前出口协议）")
            return Egress("IPv6", v6)
        }
        val v4 = set.v4?.trim().orEmpty()
        if (exactIpv4.matches(v4)) {
            L.n("出口协议判定: 未探测到 IPv6，回退 IPv4 → $v4")
            return Egress("IPv4", v4)
        }
        return null
    }

    /** 展示用：5 秒内复用缓存；全部失败回退上次成功 IP（fromCache=true） */
    fun fetchForDisplay(cfg: SecureConfig): Result {
        val now = System.currentTimeMillis()
        val cached4 = cfg.lastPublicIp.trim()
        val cached6 = cfg.lastPublicIpv6.trim()
        if ((cached4.isNotEmpty() || cached6.isNotEmpty()) && now - cfg.lastPublicIpAt < 5_000L) {
            return Result(IpSet(cached4.ifBlank { null }, cached6.ifBlank { null }), "缓存", true)
        }
        val set = query(cached6.isNotBlank())
        if (set.v4 != null || set.v6 != null) {
            // 同样做 IPv6 缓存兜底（限 5 分钟内），保证界面与放行显示一致
            val v6Fresh = now - cfg.lastPublicIpAt < 5 * 60 * 1000L
            val v6 = set.v6 ?: (if (v6Fresh) cached6.ifBlank { null }?.let { normalizeIPv6(it) } else null)
            val merged = IpSet(set.v4, v6)
            cfg.lastPublicIp = merged.v4 ?: ""
            cfg.lastPublicIpv6 = merged.v6 ?: ""
            cfg.lastPublicIpAt = System.currentTimeMillis()
            return Result(merged, "网络", false)
        }
        if (cached4.isNotEmpty() || cached6.isNotEmpty()) {
            return Result(
                IpSet(cached4.ifBlank { null }, cached6.ifBlank { null }), "上次成功", true
            )
        }
        throw RuntimeException("所有 IP 服务均失败")
    }

    /**
     * 并发请求全部源，首个成功后收集 300ms 同批结果；
     * 【v2.20 修复】若设备曾拿到过 IPv6（ipv6Hint=true）而本批尚无 v6，再给 2s 宽限期，
     * 让 0.8~2.8s 才返回的 IPv6 源有机会进来；纯 IPv4 设备不等待，避免无谓变慢。
     * IPv4 / IPv6 分别多数投票。
     */
    private fun query(ipv6Hint: Boolean): IpSet {
        val found4 = Collections.synchronizedList(mutableListOf<String>())
        val found6 = Collections.synchronizedList(mutableListOf<String>())
        val firstOk = CountDownLatch(1)
        val firstV6 = CountDownLatch(1)

        sources.forEach { url ->
            val request = Request.Builder().url(url).build()
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // 静默失败，最终统一汇总；避免并发源把日志刷满
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) return
                            val text = it.body?.string().orEmpty()
                            val v4 = extractIpv4(text)
                            val v6 = extractIpv6(text)
                            if (v4 != null || v6 != null) {
                                v4?.let { x -> found4.add(x) }
                                v6?.let { x ->
                                    found6.add(x)
                                    firstV6.countDown() // 首个 IPv6 到达，可提前结束宽限期
                                }
                                L.d("公网 IP 来源 $url -> v4=$v4 v6=$v6")
                                firstOk.countDown()
                            }
                        }
                    } catch (e: Exception) {
                        // 单个源解析失败不影响其余源
                    }
                }
            })
        }

        if (!firstOk.await(8, TimeUnit.SECONDS)) {
            L.e("公网 IP 探测：8 秒内所有来源均无有效响应")
            return IpSet(null, null)
        }
        try {
            Thread.sleep(300)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        // 已知设备有 IPv6 出口但本批还没抓到时，给慢源额外 2s（首个 IPv6 到达即提前返回）
        if (ipv6Hint && found6.isEmpty()) {
            L.d("本批未抓到 IPv6，设备已知有 IPv6 出口，额外等待最多 2s")
            try {
                firstV6.await(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        val winner4 = synchronized(found4) { found4.toList() }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val winner6 = synchronized(found6) { found6.toList() }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        L.n("公网 IP 并发探测：IPv4 有效 ${found4.size} 个采用 $winner4；IPv6 有效 ${found6.size} 个采用 $winner6")
        return IpSet(winner4, winner6)
    }

    /** 纯文本直接全匹配；其它文本（如「当前 IP：x.x.x.x 来自于…」）提取首个 IPv4 */
    private fun extractIpv4(text: String): String? {
        val value = text.trim()
        if (exactIpv4.matches(value)) return value
        return embeddedIpv4.find(value)?.value
    }

    /** 从文本中提取 IPv6 并规范化为压缩形式（Inet6Address.hostAddress），排除 IPv4 */
    private fun extractIpv6(text: String): String? {
        for (m in ipv6Candidate.findAll(text)) {
            val raw = m.value
            if (raw.count { it == ':' } < 2) continue
            try {
                val addr = InetAddress.getByName(raw)
                if (addr is Inet6Address && !addr.isLinkLocalAddress && !addr.isLoopbackAddress) {
                    return addr.hostAddress.substringBefore('%')
                }
            } catch (_: Exception) {
                // 候选非法，继续下一个
            }
        }
        return null
    }

    fun isValidIPv4(ip: String): Boolean = exactIpv4.matches(ip.trim())

    /**
     * 手填 IP 的协议类型识别：IPv4 严格匹配；IPv6 必须含冒号且可被 Inet6Address 规范化。
     * 供「使用自定义 IP」场景忽略自动跟随后，按手填 IP 的协议类型生成规则。
     */
    fun detectIpProtocol(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        if (exactIpv4.matches(v)) return "IPv4"
        if (v.contains(":") && normalizeIPv6(v) != null) return "IPv6"
        return null
    }

    fun isValidIp(raw: String): Boolean = detectIpProtocol(raw) != null

    /** 合法性校验 + 规范化：供规则写入前使用 */
    fun normalizeIPv6(ip: String): String? {
        val v = ip.trim()
        return try {
            val addr = InetAddress.getByName(v)
            if (addr is Inet6Address) addr.hostAddress.substringBefore('%') else null
        } catch (_: Exception) {
            null
        }
    }
}
