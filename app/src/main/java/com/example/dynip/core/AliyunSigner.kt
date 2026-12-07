package com.example.dynip.core

import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 阿里云 RPC 签名（HMAC-SHA1），对齐 shell 版 esa_waf_fw.sh。
 * 参考：https://help.aliyun.com/zh/sdk/product-overview/rpc-mechanism
 */
object AliyunSigner {

    const val ENDPOINT = "https://esa.cn-hangzhou.aliyuncs.com/"
    const val API_VERSION = "2024-09-10"

    /** 生成完整表单 body（含 Signature） */
    fun buildBody(
        accessKeyId: String,
        accessKeySecret: String,
        action: String,
        regionId: String,
        params: Map<String, String>
    ): String {
        val now = Date()
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(now)
        val nonce = java.util.UUID.randomUUID().toString()

        val all = mutableMapOf<String, String>()
        all["Action"] = action
        all["AccessKeyId"] = accessKeyId
        all["Format"] = "JSON"
        all["RegionId"] = regionId
        all["SignatureMethod"] = "HMAC-SHA1"
        all["SignatureNonce"] = nonce
        all["SignatureVersion"] = "1.0"
        all["Timestamp"] = timestamp
        all["Version"] = API_VERSION
        all.putAll(params)

        // Canonicalized Query String：按 key 排序，RFC3986 编码
        val canonical = all.entries
            .sortedBy { it.key }
            .joinToString("&") { "${percentEncode(it.key)}=${percentEncode(it.value)}" }

        val stringToSign = "POST&${percentEncode("/")}&${percentEncode(canonical)}"
        val signature = hmacSha1Base64("$accessKeySecret&", stringToSign)

        val query = canonical + "&Signature=${percentEncode(signature)}"
        return query
    }

    /** RFC3986 百分号编码（OkHttp 的 URLEncoder 会把空格变 +，这里按要求改成 %20） */
    private fun percentEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    private fun hmacSha1Base64(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return android.util.Base64.encodeToString(
            mac.doFinal(data.toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP
        )
    }
}
