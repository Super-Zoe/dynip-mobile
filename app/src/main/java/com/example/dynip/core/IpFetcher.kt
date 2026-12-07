package com.example.dynip.core

/**
 * 获取本机公网 IPv4。多服务回退，任一返回合法 IPv4 即采用。
 * 注意：手机流量多为 CGNAT 共享出口，此 IP 非手机独占，详见 README 风险说明。
 */
object IpFetcher {
    // 纯文本返回 IP 的服务；按顺序尝试
    private val sources = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
        "https://ipinfo.io/ip",
        "https://icanhazip.com"
    )

    private val ipv4Regex = Regex(
        "^(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d{2}|[1-9]?\\d)){3}$"
    )

    fun fetch(): String {
        val errors = mutableListOf<String>()
        for (url in sources) {
            try {
                val raw = Net.get(url).trim()
                val ip = raw.lines().firstOrNull()?.trim().orEmpty()
                if (ipv4Regex.matches(ip)) {
                    L.d("公网 IP 来源 $url -> $ip")
                    return ip
                }
                errors.add("$url 返回非法值: ${ip.take(40)}")
            } catch (e: Exception) {
                errors.add("$url 失败: ${e.message?.take(80)}")
            }
        }
        throw RuntimeException("所有 IP 服务均失败: ${errors.joinToString("; ")}")
    }

    fun isValidIPv4(ip: String): Boolean = ipv4Regex.matches(ip.trim())
}
