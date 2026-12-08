package com.kstv.player.data

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 从 H5 作品页（v.m.chenzhongtech.com/fw/photo/<id>）的 SSR HTML 里解析播放信息。
 *
 * 实测结论：
 *  - 页面把数据塞在 `window.INIT_STATE = {...}` 里；
 *  - 该对象的**顶层 key 被做了字符位移编码**（不可读），但值内部的对象是**明文 JSON**，
 *    因此不能用固定路径取值，必须递归深搜 `mainMvUrls` / `manifest` 所在的节点；
 *  - `mainMvUrls[].url` 是**无水印原片**直链（带 clientCacheKey=<photoId>_b.mp4）；
 *  - `manifest.adaptationSet[].representation[]` 提供多码率（avc/hevc，720p/1080p）。
 */
object KsParser {

    private const val TAG = "KsParser"

    fun extractInitState(html: String): JSONObject? {
        val marker = "window.INIT_STATE"
        val at = html.indexOf(marker)
        if (at < 0) {
            Log.w(TAG, "INIT_STATE marker not found")
            return null
        }
        val start = html.indexOf('{', at)
        if (start < 0) return null
        val end = matchBrace(html, start)
        if (end < 0) {
            Log.w(TAG, "unbalanced INIT_STATE json")
            return null
        }
        return try {
            JSONObject(html.substring(start, end + 1))
        } catch (t: Throwable) {
            Log.w(TAG, "INIT_STATE is not valid json", t)
            null
        }
    }

    /** 从左花括号开始做字符串感知的括号匹配，返回对应的右花括号下标。 */
    private fun matchBrace(s: String, start: Int): Int {
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    /** 递归找出「作品对象」：同时具备 mainMvUrls 或 manifest 的节点。 */
    private fun deepFindPhoto(node: Any?, depth: Int = 0): JSONObject? {
        if (depth > 14) return null
        when (node) {
            is JSONObject -> {
                if (node.has("mainMvUrls") || (node.has("manifest") && node.has("coverUrls"))) {
                    return node
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val hit = deepFindPhoto(node.opt(k), depth + 1)
                    if (hit != null) return hit
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val hit = deepFindPhoto(node.opt(i), depth + 1)
                    if (hit != null) return hit
                }
            }
        }
        return null
    }

    private fun firstUrlFromArray(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val o = arr.optJSONObject(0) ?: return ""
        val direct = o.optString("url")
        if (direct.isNotBlank()) return direct
        val backup = o.optJSONArray("backupUrl")
        if (backup != null && backup.length() > 0) return backup.optString(0)
        return ""
    }

    fun parsePhoto(html: String, photoId: String): Photo? {
        val root = extractInitState(html) ?: return null
        val obj = deepFindPhoto(root) ?: run {
            Log.w(TAG, "photo object not found in INIT_STATE")
            return null
        }

        val coverUrl = firstUrlFromArray(obj.optJSONArray("coverUrls"))
            .ifBlank { firstUrlFromArray(obj.optJSONArray("webpCoverUrls")) }

        // 无水印原片：优先 mainMvUrls，其次 mainMvUrls[].backupUrl
        var playUrl = firstUrlFromArray(obj.optJSONArray("mainMvUrls"))

        val qualities = ArrayList<VideoQuality>()
        val adapt = obj.optJSONObject("manifest")?.optJSONArray("adaptationSet")
        if (adapt != null) {
            for (i in 0 until adapt.length()) {
                val reps = adapt.optJSONObject(i)?.optJSONArray("representation") ?: continue
                for (j in 0 until reps.length()) {
                    val rep = reps.optJSONObject(j) ?: continue
                    val url = rep.optString("url").ifBlank {
                        val b = rep.optJSONArray("backupUrl")
                        if (b != null && b.length() > 0) b.optString(0) else ""
                    }
                    if (url.isBlank()) continue
                    qualities.add(
                        VideoQuality(
                            label = rep.optString("qualityLabel").ifBlank { rep.optString("qualityType") },
                            url = url,
                            width = rep.optInt("width"),
                            height = rep.optInt("height"),
                            codec = rep.optString("videoCodec"),
                            bitrateKbps = rep.optInt("avgBitrate")
                        )
                    )
                }
            }
        }
        qualities.sortByDescending { it.bitrateKbps }

        if (playUrl.isBlank()) {
            // 没有原片就用最高码率那一路（通常是高清 avc，兼容性最好）
            playUrl = qualities.firstOrNull { it.codec == "avc" }?.url
                ?: qualities.firstOrNull()?.url
                ?: ""
        }
        if (playUrl.isBlank()) {
            Log.w(TAG, "no playable url for $photoId")
            return null
        }

        return Photo(
            id = photoId,
            authorName = obj.optString("userName"),
            caption = obj.optString("caption"),
            durationMs = obj.optLong("duration"),
            likeCount = obj.optLong("likeCount"),
            viewCount = obj.optLong("viewCount"),
            coverUrl = coverUrl,
            playUrl = playUrl,
            qualities = qualities
        )
    }
}