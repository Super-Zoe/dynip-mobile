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

    private val sources = listOf(
        "https://api.ipify.org",
        "https://myip.ipip.net",
        "https://ip.3322.net",
        "https://api.ip.sb/ip",
        "https://ipinfo.io/ip",
        "https://ifconfig.me/ip",
        "https://icanhazip.com"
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

    /** 放行用：必须取到实时公网 IP（至少一个协议），失败抛异常；成功写入缓存 */
    fun fetch(cfg: SecureConfig): IpSet {
        val set = query()
        if (set.v4 == null && set.v6 == null) {
            throw RuntimeException("所有 IP 服务均失败或返回非法值")
        }
        cfg.lastPublicIp = set.v4 ?: ""
        cfg.lastPublicIpv6 = set.v6 ?: ""
        cfg.lastPublicIpAt = System.currentTimeMillis()
        return set
    }

    /** 展示用：5 秒内复用缓存；全部失败回退上次成功 IP（fromCache=true） */
    fun fetchForDisplay(cfg: SecureConfig): Result {
        val now = System.currentTimeMillis()
        val cached4 = cfg.lastPublicIp.trim()
        val cached6 = cfg.lastPublicIpv6.trim()
        if ((cached4.isNotEmpty() || cached6.isNotEmpty()) && now - cfg.lastPublicIpAt < 5_000L) {
            return Result(IpSet(cached4.ifBlank { null }, cached6.ifBlank { null }), "缓存", true)
        }
        val set = query()
        if (set.v4 != null || set.v6 != null) {
            cfg.lastPublicIp = set.v4 ?: ""
            cfg.lastPublicIpv6 = set.v6 ?: ""
            cfg.lastPublicIpAt = System.currentTimeMillis()
            return Result(set, "网络", false)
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
     * IPv4 / IPv6 分别多数投票，兼容「IPv6 优先但云侧仍需要 IPv4」的场景。
     */
    private fun query(): IpSet {
        val found4 = Collections.synchronizedList(mutableListOf<String>())
        val found6 = Collections.synchronizedList(mutableListOf<String>())
        val firstOk = CountDownLatch(1)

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
                                v6?.let { x -> found6.add(x) }
                                L.n("公网 IP 来源 $url -> v4=$v4 v6=$v6")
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
