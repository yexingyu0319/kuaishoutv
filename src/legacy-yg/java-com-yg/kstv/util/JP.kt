package com.yg.kstv.util

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * 极简 JSON 路径取值器，支持：
 *   "data.list"        → 对象逐级下钻
 *   "data.list[0]"     → 数组下标
 *   "data.list[0].pic" → 混合
 *
 * 用它 + config.json 里的路径配置，接口字段变了只改配置，不改代码。
 */
object JP {

    fun get(root: JsonElement?, path: String): JsonElement? {
        if (root == null) return null
        if (path.isBlank()) return root
        var cur: JsonElement = root
        for (raw in path.split('.')) {
            if (raw.isBlank()) continue
            val name = raw.substringBefore('[')
            val idx = raw.substringAfter('[', "").substringBefore(']').toIntOrNull()
            if (name.isNotEmpty()) {
                val obj = cur as? JsonObject ?: return null
                cur = obj.get(name) ?: return null
                if (cur.isJsonNull) return null
            }
            if (idx != null) {
                val arr = cur as? JsonArray ?: return null
                if (idx < 0 || idx >= arr.size()) return null
                cur = arr.get(idx) ?: return null
                if (cur.isJsonNull) return null
            }
        }
        return cur
    }

    fun str(root: JsonElement?, path: String): String? {
        val e = get(root, path) ?: return null
        return runCatching { e.asString }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun int(root: JsonElement?, path: String): Int? {
        val e = get(root, path) ?: return null
        return runCatching { e.asInt }.getOrNull()
    }

    fun array(root: JsonElement?, path: String): JsonArray? = get(root, path) as? JsonArray

    /** 从列表节点上按相对路径取值 */
    fun relStr(node: JsonElement?, path: String): String? = if (path.isBlank()) null else str(node, path)
}