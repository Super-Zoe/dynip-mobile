package com.example.dynip.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 腾讯云 TC3-HMAC-SHA256 签名，逐字节对齐生产可用的 shell 版 run-all-on-fnos.sh。
 * 签名头为 content-type;host;x-tc-action（x-tc-action 值用小写 action）。
 */
object Tc3Signer {

    data class Auth(val authorization: String, val timestamp: String)

    fun sign(
        secretId: String,
        secretKey: String,
        service: String,
        host: String,
        region: String,
        action: String,
        payload: String,
        timestampSec: Long = System.currentTimeMillis() / 1000
    ): Auth {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(timestampSec * 1000))

        val algorithm = "TC3-HMAC-SHA256"
        val contentType = "application/json; charset=utf-8"
        val actionLower = action.lowercase(Locale.US)

        // 1. 规范请求串（对齐 shell：content-type / host / x-tc-action）
        val canonicalHeaders =
            "content-type:$contentType\nhost:$host\nx-tc-action:$actionLower\n"
        val signedHeaders = "content-type;host;x-tc-action"
        val canonicalRequest = listOf(
            "POST", "/", "", canonicalHeaders, signedHeaders, sha256Hex(payload)
        ).joinToString("\n")

        // 2. 待签名字符串
        val credentialScope = "$date/$service/tc3_request"
        val stringToSign = listOf(
            algorithm,
            timestampSec.toString(),
            credentialScope,
            sha256Hex(canonicalRequest)
        ).joinToString("\n")

        // 3. 派生签名密钥
        val secretDate = hmacSha256(("TC3$secretKey").toByteArray(Charsets.UTF_8), date)
        val secretService = hmacSha256(secretDate, service)
        val secretSigning = hmacSha256(secretService, "tc3_request")
        val signature = hmacSha256Hex(secretSigning, stringToSign)

        // region 仅用于请求头，不进签名；此处保留参数以对齐调用方
        @Suppress("UNUSED_VARIABLE")
        val unusedRegion = region

        val authorization =
            "$algorithm Credential=$secretId/$credentialScope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        return Auth(authorization, timestampSec.toString())
    }

    private fun sha256Hex(data: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    private fun hmacSha256Hex(key: ByteArray, data: String): String =
        hmacSha256(key, data).joinToString("") { "%02x".format(it) }
}
