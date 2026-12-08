package com.kstv.player.data

import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 内容层：话题榜 → 作品 id → 作品直链。
 *
 * 实测可用链路：
 *  1) POST https://www.kuaishou.com/graphql  operation=visionHotRank（带 did cookie）
 *     → 49 个话题 / 1300+ 个 photoId
 *  2) GET  https://v.m.chenzhongtech.com/fw/photo/<photoId>（SSR，无需签名）
 *     → window.INIT_STATE → 无水印 mp4 直链
 */
object KsApi {

    private const val TAG = "KsApi"

    /** 直链带时间戳签名，缓存太久会失效，这里给 8 分钟。 */
    private const val TTL_MS = 8 * 60 * 1000L

    private const val Q_HOT_RANK = """
        query visionHotRank(${'$'}page: String) {
          visionHotRank(page: ${'$'}page) {
            result
            items { id name photoIds }
          }
        }
    """

    private class Entry(val photo: Photo, val at: Long)

    private val cache = LruCache<String, Entry>(256)
    private val mutex = Mutex()
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 拉取话题榜。失败抛异常。 */
    suspend fun hotRank(): List<Topic> = withContext(Dispatchers.IO) {
        val json = KsClient.graphql(
            operationName = "visionHotRank",
            variables = mapOf("page" to "home"),
            query = Q_HOT_RANK.trimIndent()
        )
        val node = json.optJSONObject("data")?.optJSONObject("visionHotRank")
            ?: throw IllegalStateException("visionHotRank missing in response")
        if (node.optInt("result") != 1) {
            throw IllegalStateException("visionHotRank result=${node.optInt("result")}")
        }

        val items = node.optJSONArray("items") ?: return@withContext emptyList<Topic>()
        val out = ArrayList<Topic>(items.length())
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val ids = ArrayList<String>()
            val arr = it.optJSONArray("photoIds")
            if (arr != null) {
                for (j in 0 until arr.length()) {
                    val id = arr.optString(j)
                    if (id.isNotBlank()) ids.add(id)
                }
            }
            if (ids.isEmpty()) continue
            out.add(
                Topic(
                    id = it.optString("id"),
                    name = it.optString("name").ifBlank { "话题 ${i + 1}" },
                    photoIds = ids
                )
            )
        }
        out
    }

    /** 取单个作品的播放信息（带缓存 + 失败换 cookie 重试）。 */
    suspend fun photo(photoId: String): Photo? = withContext(Dispatchers.IO) {
        if (photoId.isBlank()) return@withContext null

        val now = SystemClock.elapsedRealtime()
        mutex.withLock {
            val hit = cache.get(photoId)
            if (hit != null && now - hit.at < TTL_MS) return@withContext hit.photo
        }

        var result: Photo? = null
        var attempt = 0
        while (attempt < 2 && result == null) {
            attempt++
            try {
                val html = KsClient.getHtml("https://v.m.chenzhongtech.com/fw/photo/$photoId")
                result = KsParser.parsePhoto(html, photoId)
                if (result == null) KsClient.invalidateCookie()
            } catch (t: Throwable) {
                Log.w(TAG, "fetch photo $photoId failed (attempt $attempt)", t)
                KsClient.invalidateCookie()
            }
        }

        val ok = result
        if (ok != null) {
            mutex.withLock { cache.put(photoId, Entry(ok, SystemClock.elapsedRealtime())) }
        }
        ok
    }

    /** 后台预取，不影响当前播放。 */
    fun prefetch(photoId: String) {
        if (photoId.isBlank()) return
        bg.launch {
            try {
                photo(photoId)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * 从用户输入里提取 photoId：支持纯 id、分享短链、short-video 链接、fw/photo 链接。
     */
    suspend fun extractPhotoId(input: String): String? = withContext(Dispatchers.IO) {
        val text = input.trim()
        if (text.isEmpty()) return@withContext null

        val pattern = Regex("""(?:short-video|fw/photo|photo)/([0-9a-zA-Z]{8,})""")
        pattern.find(text)?.let { return@withContext it.groupValues[1] }

        if (Regex("""^[0-9a-zA-Z]{8,}$""").matches(text)) return@withContext text

        if (text.contains("kuaishou.com") || text.contains("chenzhongtech.com")) {
            try {
                val finalUrl = KsClient.resolveRedirect(text)
                pattern.find(finalUrl)?.let { return@withContext it.groupValues[1] }
                Regex("""([0-9a-zA-Z]{10,})""").find(finalUrl)?.let {
                    return@withContext it.groupValues[1]
                }
            } catch (_: Throwable) {
            }
        }
        null
    }
}