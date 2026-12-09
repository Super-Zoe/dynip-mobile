package com.example.dynip.core

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 配置备份：用用户密码加密配置 JSON，输出可换机导入的单一文本串。
 *
 * 与 FieldCipher 不同：FieldCipher 用 Android Keystore 的机器绑定密钥，
 * 只能本机解密；备份必须能在新手机/重装后解开，所以用「密码 + 随机 salt」
 * 派生密钥（PBKDF2WithHmacSHA256），密文自带 salt/IV，不依赖任何本机状态。
 *
 * 格式：v1:<Base64( salt(16) || iv(12) || ciphertext+tag )>
 * 密码错误、文件损坏或格式不符 -> null，由调用方提示用户，不写半份配置。
 */
object ConfigBackup {
    private const val PREFIX = "v1:"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256

    /** 加密明文 JSON，返回可直接存文件的文本串。 */
    fun encrypt(plainJson: String, password: CharArray): String {
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val iv = cipher.iv
        val ct = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(salt.size + iv.size + ct.size) { i ->
            when {
                i < salt.size -> salt[i]
                i < salt.size + iv.size -> iv[i - salt.size]
                else -> ct[i - salt.size - iv.size]
            }
        }
        return PREFIX + Base64.encodeToString(blob, Base64.NO_WRAP)
    }

    /** 解密文本串；密码错误 / 串损坏 / 非本格式返回 null。 */
    fun decrypt(text: String, password: CharArray): String? {
        val body = text.trim()
        if (!body.startsWith(PREFIX)) return null
        return try {
            val blob = Base64.decode(body.removePrefix(PREFIX), Base64.NO_WRAP)
            if (blob.size <= SALT_LEN + IV_LEN) return null
            val salt = blob.copyOfRange(0, SALT_LEN)
            val iv = blob.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
            val ct = blob.copyOfRange(SALT_LEN + IV_LEN, blob.size)
            val key = deriveKey(password, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            }
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }
}
