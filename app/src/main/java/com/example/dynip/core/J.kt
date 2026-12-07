package com.example.dynip.core

import org.json.JSONArray
import org.json.JSONObject

/** 轻量 JSON 工具，基于 Android 内置 org.json */
object J {
    fun obj(s: String): JSONObject = JSONObject(s)

    /** 兼容腾讯云 { "Response": {...} } 与阿里云直接对象 */
    fun response(s: String): JSONObject {
        val root = obj(s)
        return if (root.has("Response")) root.getJSONObject("Response") else root
    }

    fun error(resp: JSONObject): String? {
        val e = resp.optJSONObject("Error") ?: return null
        val code = e.optString("Code", "?")
        val msg = e.optString("Message", "")
        return "$code: $msg"
    }

    fun arr(obj: JSONObject, key: String): JSONArray =
        if (obj.has(key) && !obj.isNull(key)) obj.getJSONArray(key) else JSONArray()

    fun pretty(o: JSONObject): String = o.toString(2)
}
