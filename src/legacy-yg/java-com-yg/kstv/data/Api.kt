package com.yg.kstv.data

import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.yg.kstv.model.Drama
import com.yg.kstv.model.Episode
import com.yg.kstv.util.JP
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 快手内容接口客户端。
 *
 * 全部走 config.json 里的规则（url / method / body / 字段路径），所以：
 *  - 抓包拿到新接口 → 改 config.json → 重启 App，不用重编译
 *  - 没配 → 自动回退 Demo，先保证 UI 和播放链路能验收
 *
 * 快手侧抓包要点（详见 docs/03）：
 *  - Web：`POST https://www.kuaishou.com/graphql`，请求头要 `Cookie: did=web_xxx`，body 里带 GraphQL query
 *  - App：`/rest/zt/...` `/rest/n/...`，域名 api.kuaishouzt.com / kwaicdn.com
 *  - 播放地址在 `photo.playUrl` / `mainMvUrls[0].url` / `manifest` 里，多为 mp4（部分 hls）
 */
object Api {

    private const val TAG = "KsApi"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    // ---------------- 对外 ----------------

    suspend fun feed(page: Int = 1): List<Drama> {
        val ep = Config.api.feed
        if (ep.url.isBlank()) return Demo.dramas
        val root = call(ep, mapOf("page" to page.toString())) ?: return emptyList()
        val rows = JP.array(root, ep.listPath) ?: return emptyList()
        return rows.mapNotNull { node ->
            val id = JP.relStr(node, ep.idPath) ?: return@mapNotNull null
            Drama(
                id = id,
                title = JP.relStr(node, ep.titlePath) ?: return@mapNotNull null,
                cover = JP.relStr(node, ep.coverPath).orEmpty(),
                desc = JP.relStr(node, ep.descPath).orEmpty(),
            )
        }.distinctBy(Drama::id)
    }

    /**
     * 分集列表。快手 web 的短剧详情接口通常一次返回全部集，
     * 所以这里「一个接口 + 一个数组路径」就够；字段路径同样走 config。
     */
    suspend fun episodes(dramaId: String): List<Episode> {
        val ep = Config.api.detail
        if (ep.url.isBlank()) return Demo.episodes(dramaId)
        val root = call(ep, mapOf("id" to dramaId, "dramaId" to dramaId)) ?: return emptyList()
        val rows = JP.array(root, ep.listPath) ?: return emptyList()
        return rows.mapIndexedNotNull { index, node ->
            val id = JP.relStr(node, ep.idPath) ?: return@mapIndexedNotNull null
            Episode(
                index = index + 1,
                id = id,
                title = JP.relStr(node, ep.titlePath) ?: "第${index + 1}集",
                url = JP.relStr(node, "playUrl").orEmpty(),
            )
        }
    }

    /** 单独解析某一集的播放地址（接口型短剧：先拿 episodeId，再换地址）。 */
    suspend fun playUrl(dramaId: String, episodeId: String): String {
        val ep = Config.api.play
        if (ep.url.isBlank()) {
            return Demo.episodes(dramaId).firstOrNull { it.id == episodeId }?.url.orEmpty()
        }
        val root = call(ep, mapOf("id" to episodeId, "episodeId" to episodeId, "dramaId" to dramaId))
            ?: return ""
        return JP.str(root, ep.urlPath).orEmpty()
    }

    // ---------------- 内部 ----------------

    /** 把 {id} / {page} 之类占位符替换掉，再发请求。 */
    private fun expand(template: String, vars: Map<String, String>): String {
        var out = template
        for ((k, v) in vars) out = out.replace("{$k}", v)
        return out
    }

    private suspend fun call(ep: Config.Endpoint, vars: Map<String, String>): JsonElement? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = expand(ep.url, vars)
                val bodyText = if (ep.body.isBlank()) null else expand(ep.body, vars)
                val bodyBytes = bodyText?.toByteArray(Charsets.UTF_8)
                val builder = Request.Builder().url(url)
                    .header("User-Agent", Config.userAgent)
                    .header("Referer", Config.referer)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                Config.extraHeaders.forEach { (k, v) -> builder.header(k, v) }
                if (Config.cookie.isNotBlank()) builder.header("Cookie", Config.cookie)
                // 签名挂点：接了 Sig.provider 就自动带上
                Sig.headers(url, bodyBytes).forEach { (k, v) -> builder.header(k, v) }

                val request = if (ep.method.equals("GET", true) || bodyBytes == null) {
                    builder.get().build()
                } else {
                    builder.post(bodyBytes.toRequestBody(JSON)).build()
                }

                client.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    Log.i(TAG, "HTTP ${resp.code} ${request.url.encodedPath} ${text.length}B")
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "fail body=${text.take(200)}")
                        return@use null
                    }
                    JsonParser.parseString(text)
                }
            }.onFailure { Log.e(TAG, "request failed: ${ep.url}", it) }.getOrNull()
        }
}