package com.example.dynip.core

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import android.content.SharedPreferences

/**
 * 所有密钥与配置存加密 SharedPreferences（AES256/GCM，密钥在 Android Keystore）。
 * 密钥永不写入代码或明文文件。
 */
class SecureConfig(context: Context) {
    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "dynip_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // 腾讯云
    var tcSecretId: String
        get() = prefs.getString(K_TC_ID, "") ?: ""
        set(v) = prefs.edit().putString(K_TC_ID, v).apply()

    var tcSecretKey: String
        get() = prefs.getString(K_TC_KEY, "") ?: ""
        set(v) = prefs.edit().putString(K_TC_KEY, v).apply()

    var tcRegion: String
        get() = prefs.getString(K_TC_REGION, "ap-guangzhou") ?: "ap-guangzhou"
        set(v) = prefs.edit().putString(K_TC_REGION, v).apply()

    var lhInstanceId: String
        get() = prefs.getString(K_LH_INSTANCE, "") ?: ""
        set(v) = prefs.edit().putString(K_LH_INSTANCE, v).apply()

    var lhPorts: String
        get() = prefs.getString(K_LH_PORTS, "22") ?: "22"
        set(v) = prefs.edit().putString(K_LH_PORTS, v).apply()

    var eoZoneId: String
        get() = prefs.getString(K_EO_ZONE, "") ?: ""
        set(v) = prefs.edit().putString(K_EO_ZONE, v).apply()

    // EO 追加规则固定为「排他拦截」（not(... in...) + Deny）写死在 EdgeOneClient，
    // 无需可配置项；旧版本残留的 eo_action / eo_priority 偏好不再读取。

    // 阿里云
    var aliAk: String
        get() = prefs.getString(K_ALI_AK, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_AK, v).apply()

    var aliSk: String
        get() = prefs.getString(K_ALI_SK, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_SK, v).apply()

    var aliSiteId: String
        get() = prefs.getString(K_ALI_SITE, "") ?: ""
        set(v) = prefs.edit().putString(K_ALI_SITE, v).apply()

    var aliRegion: String
        get() = prefs.getString(K_ALI_REGION, "cn-hangzhou") ?: "cn-hangzhou"
        set(v) = prefs.edit().putString(K_ALI_REGION, v).apply()

    /**
     * ESA 分组 ID：控制台手动建的 IP/网段分组（Custom List, Kind=ip）。
     * 免费版不支持 API 新建 WAF 规则，改为在该分组里加/删当前公网 IP；
     * 分组被规则引用后，一处改动全局同步。原有 IP 永不改动。
     */
    var esaListId: String
        get() = prefs.getString(K_ESA_LIST, "") ?: ""
        set(v) = prefs.edit().putString(K_ESA_LIST, v).apply()

    /** 是否已完成必要配置 */
    fun isReady(lh: Boolean, eo: Boolean, esa: Boolean): String? {
        if (tcSecretId.isBlank() || tcSecretKey.isBlank()) return "腾讯云 SecretId/SecretKey 未配置"
        if (lh && lhInstanceId.isBlank()) return "轻量实例 ID 未配置"
        if (eo && eoZoneId.isBlank()) return "EO Zone ID 未配置"
        if (esa && (aliAk.isBlank() || aliSk.isBlank() || esaListId.isBlank())) return "阿里云 AK/SK/ESA分组ID 未配置（SiteId 分组方案不需要）"
        return null
    }

    fun clearAll() = prefs.edit().clear().apply()

    companion object {
        private const val K_TC_ID = "tc_secret_id"
        private const val K_TC_KEY = "tc_secret_key"
        private const val K_TC_REGION = "tc_region"
        private const val K_LH_INSTANCE = "lh_instance_id"
        private const val K_LH_PORTS = "lh_ports"
        private const val K_EO_ZONE = "eo_zone_id"
        private const val K_ALI_AK = "ali_ak"
        private const val K_ALI_SK = "ali_sk"
        private const val K_ALI_SITE = "ali_site_id"
        private const val K_ALI_REGION = "ali_region"
        private const val K_ESA_LIST = "esa_list_id"
    }
}
