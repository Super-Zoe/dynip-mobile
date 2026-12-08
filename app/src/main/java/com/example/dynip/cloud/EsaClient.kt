package com.example.dynip.cloud

import com.example.dynip.core.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * 阿里云 ESA 免费版：复用控制台手动建的 IP/网段分组（Custom List）。
 *
 * 为什么不用 CreateWafRule 新建规则：免费版该资源类型被套餐封死，
 * CreateWafRule 会返回 %s.NotSupport（先 IpSrc，去掉 Expression 后
 * 变成 Phase.IpAccessRule.Type.IpAccessRule），官方诊断=套餐不支持。
 * 改为在控制台已有的 IP 分组里「加/删一个 IP」，用 ListLists/GetList/UpdateList，
 * 这组 API 免费版查询已实测可用，且被规则引用后改一处即可全局同步。
 *
 * 核心约束（用户要求）：始终不改变分组原有的 IP。
 *   开启：GetList 读现有 Items → 追加当前公网 IP → UpdateList 写回（原有项原样保留）
 *   关闭：GetList 读现有 Items → 只移除本次加入的 IP → UpdateList 写回（原有项原样保留）
 * 快照只记「本次加了哪个 IP」，不备份整份列表，也不删任何非本次加入的项。
 */
class EsaClient(private val cfg: SecureConfig) {

    /** 开启时落地的快照：目标分组 Id + 本次加入的 IP（关闭时精确移除它） */
    data class Snapshot(val listId: String, val addedIp: String)

    private fun call(action: String, params: Map<String, String>): JSONObject {
        val body = AliyunSigner.buildBody(
            cfg.aliAk, cfg.aliSk, action, cfg.aliRegion, params
        )
        val text = Net.postForm(AliyunSigner.ENDPOINT, body)
        val resp = J.obj(text)
        // 阿里云错误响应形如 {"Code":"xxx","Message":"...","RequestId":"..."}
        val code = resp.optString("Code", "")
        if (code.isNotBlank()) {
            throw RuntimeException("ESA $action 失败: $code ${resp.optString("Message", "")} (RequestId=${resp.optString("RequestId", "")})")
        }
        return resp
    }

    /** 读取分组详情：Name/Description/Items 同源，写回时其余字段原样带回去 */
    private fun readList(listId: String): JSONObject {
        val detail = call("GetList", mapOf("Id" to listId))
        L.d("ESA GetList 原始返回(脱敏): ${maskIps(detail.toString())}")
        return detail
    }

    /** 取 Items 数组；读不到就中止，绝不盲目覆盖掉原有 IP */
    private fun itemsOf(detail: JSONObject, listId: String): JSONArray =
        detail.optJSONArray("Items")
            ?: throw RuntimeException("ESA 分组 Id=$listId 未返回 Items 数组，已中止写入（防止覆盖原有 IP）。原始返回: ${maskIps(detail.toString())}")

    /** 分组名称/描述兜底：GetList 若返回空，从 ListLists 按 Id 精确补齐 */
    private fun metaFromListLists(listId: String): Pair<String, String> {
        return try {
            val resp = call("ListLists", emptyMap<String, String>())
            val keys = resp.keys()
            while (keys.hasNext()) {
                val arr = resp.opt(keys.next()) ?: continue
                if (arr !is JSONArray) continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("Id", "").trim() == listId) {
                        return o.optString("Name", "").trim() to o.optString("Description", "").trim()
                    }
                }
            }
            "" to ""
        } catch (e: Exception) {
            L.e("ESA ListLists 元数据兜底失败: ${e.message}")
            "" to ""
        }
    }

    /** 写回分组：只改 Items；Name/Description 用读取到的原值（缺失则从 ListLists 补） */
    private fun writeBack(listId: String, detail: JSONObject, items: JSONArray) {
        var name = detail.optString("Name", "").trim()
        var desc = detail.optString("Description", "").trim()
        if (name.isBlank() || desc.isBlank()) {
            val (n, d) = metaFromListLists(listId)
            if (name.isBlank()) name = n
            if (desc.isBlank()) desc = d
        }
        if (name.isBlank()) {
            throw RuntimeException("ESA 分组 Id=$listId 读不到 Name，已中止写入（避免改掉分组名称）")
        }
        call(
            "UpdateList",
            mapOf(
                "Id" to listId,
                "Name" to name,
                "Description" to desc,
                "Items" to items.toString()
            )
        )
    }

    /** 开启：把当前公网 IP 追加进分组，原有 IP 保持不变 */
    fun add(ip: String): Snapshot {
        val listId = cfg.esaListId.trim()
        if (listId.isBlank()) throw RuntimeException("ESA 分组 ID 未配置")

        val detail = readList(listId)
        val items = itemsOf(detail, listId)
        val existing = (0 until items.length()).map { items.optString(it) }.filter { it.isNotBlank() }
        L.d("ESA 分组 Id=$listId 原有 Items(${existing.size}): ${maskIps(existing.joinToString(" "))}")

        // 已在分组内：不新增；关闭时也不移除，避免误删用户原有项
        if (existing.any { it.trim() == ip.trim() }) {
            L.d("ESA 分组已包含 $ip，跳过新增（关闭时不会移除该项）")
            return Snapshot(listId, "")
        }

        val newItems = JSONArray()
        existing.forEach { newItems.put(it) }
        newItems.put(ip)
        writeBack(listId, detail, newItems)
        L.d("ESA 分组已新增当前公网 IP: Id=$listId, +$ip（原有 ${existing.size} 项未改动）")
        return Snapshot(listId, ip)
    }

    /** 关闭：只移除本次加入的 IP，原有 IP 保持不变 */
    fun remove(snapshot: Snapshot) {
        if (snapshot.listId.isBlank()) {
            L.d("ESA 无分组 Id，跳过移除")
            return
        }
        if (snapshot.addedIp.isBlank()) {
            L.d("ESA 本次未新增 IP（原本已存在），跳过移除")
            return
        }
        val detail = readList(snapshot.listId)
        val items = itemsOf(detail, snapshot.listId)
        val kept = (0 until items.length())
            .map { items.optString(it) }
            .filter { it.isNotBlank() && it.trim() != snapshot.addedIp.trim() }
        val newItems = JSONArray()
        kept.forEach { newItems.put(it) }
        writeBack(snapshot.listId, detail, newItems)
        L.d("ESA 分组已移除本次加入的 IP: Id=${snapshot.listId}, -${snapshot.addedIp}（保留 ${kept.size} 项原有 IP）")
    }

    /** IPv4（含 CIDR）脱敏，日志不泄露真实 IP */
    private fun maskIps(s: String): String =
        s.replace(Regex("""\d{1,3}(?:\.\d{1,3}){3}(?:/\d{1,2})?"""), "x.x.x.x")
}
