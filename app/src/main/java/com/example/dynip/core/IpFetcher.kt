package com.example.dynip.core

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 获取本机公网 IPv4。
 * - 国内 + 境外多源并发，首个成功后短暂收集同批结果并多数投票，避免多出口环境取到不稳定结果
 * - 独立短超时客户端，不影响云 API 使用的 Net 客户端
 * - 展示场景失败时回退上次成功 IP；放行场景严格取实时 IP，绝不拿旧 IP 放行
 */
object IpFetcher {
    data class Result(val ip: String, val source: String, val fromCache: Boolean)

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

    /** 放行用：必须取到实时公网 IP，失败抛异常；成功写入缓存 */
    fun fetch(cfg: SecureConfig): String {
        val ip = query() ?: throw RuntimeException("所有 IP 服务均失败或返回非法值")
        cfg.lastPublicIp = ip
        cfg.lastPublicIpAt = System.currentTimeMillis()
        return ip
    }

    /** 展示用：5 秒内复用缓存；全部失败回退上次成功 IP（fromCache=true） */
    fun fetchForDisplay(cfg: SecureConfig): Result {
        val now = System.currentTimeMillis()
        val cached = cfg.lastPublicIp.trim()
        if (cached.isNotBlank() && isValidIPv4(cached) && now - cfg.lastPublicIpAt < 5_000L) {
            return Result(cached, "缓存", true)
        }
        val ip = query()
        if (ip != null) {
            cfg.lastPublicIp = ip
            cfg.lastPublicIpAt = System.currentTimeMillis()
            return Result(ip, "网络", false)
        }
        if (cached.isNotBlank() && isValidIPv4(cached)) return Result(cached, "上次成功", true)
        throw RuntimeException("所有 IP 服务均失败")
    }

    /** 并发请求全部源，首个成功后收集 300ms 同批结果并多数投票 */
    private fun query(): String? {
        val found = Collections.synchronizedList(mutableListOf<String>())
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
                            val ip = extractIpv4(it.body?.string().orEmpty())
                            if (ip != null) {
                                found.add(ip)
                                L.n("公网 IP 来源 $url -> $ip")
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
            return null
        }
        try {
            Thread.sleep(300)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        val snapshot = synchronized(found) { found.toList() }
        val winner = snapshot.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        L.n("公网 IP 并发探测：有效 ${snapshot.size} 个，采用 $winner")
        return winner
    }

    /** 纯文本直接全匹配；其它文本（如「当前 IP：x.x.x.x 来自于…」）提取首个 IPv4 */
    private fun extractIpv4(text: String): String? {
        val value = text.trim()
        if (exactIpv4.matches(value)) return value
        return embeddedIpv4.find(value)?.value
    }

    fun isValidIPv4(ip: String): Boolean = exactIpv4.matches(ip.trim())
}
