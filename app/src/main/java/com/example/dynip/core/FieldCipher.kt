package com.example.dynip.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * 应用层字段级加密工具。
 *
 * 主密钥由 Android Keystore 生成并保存（AES-256，不可导出），
 * 每个字段独立加密、每次使用随机 12 字节 IV，输出格式：v1:<Base64(IV || 密文)>。
 * 明文不落盘；解密失败返回 null，由调用方决定降级策略。
 */
object FieldCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "dynip_field_cipher_v1"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    /** 加密后的值统一带此前缀，用于区分历史明文 */
    const val PREFIX = "v1:"

    private fun key(): java.security.Key {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    /** 字段级加密：空串保持空串，其余返回 v1:... */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        // Keystore 密钥设置了 setRandomizedEncryptionRequired(true)，不允许调用方
        // 自带 IV（否则报 Caller-provided IV not permitted）。改为让 Keystore
        // 在 init(ENCRYPT_MODE) 时自动生成 IV，再通过 cipher.iv 取回拼进密文。
        // 输出格式仍是 v1:<Base64(IV||密文)>，与旧数据兼容，decrypt 无需改动。
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
        }
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(iv.size + ct.size) { i ->
            if (i < iv.size) iv[i] else ct[i - iv.size]
        }
        return PREFIX + Base64.encodeToString(blob, Base64.NO_WRAP)
    }

    /** 判断是否为本工具加密过的值 */
    fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)

    /**
     * 字段级解密。
     * @return 明文；非本工具格式或校验失败返回 null（调用方按历史明文/空值处理）
     */
    fun decrypt(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!isEncrypted(stored)) return null
        return try {
            val blob = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (blob.size <= IV_LEN) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(
                    Cipher.DECRYPT_MODE,
                    key(),
                    GCMParameterSpec(TAG_BITS, blob.copyOfRange(0, IV_LEN))
                )
            }
            String(cipher.doFinal(blob.copyOfRange(IV_LEN, blob.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
