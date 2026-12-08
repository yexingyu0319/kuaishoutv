package com.kstv.player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class CatalogFavorites(catalogUrl: String, private val device: String) {
    private val endpoint = TvCatalogRepository.catalogEndpoint(catalogUrl)?.toHttpUrlOrNull()?.newBuilder()
        ?.encodedPath("/favorites")?.query(null)?.fragment(null)?.addQueryParameter("device", device)?.build()

    suspend fun load(): List<CatalogCard> {
        val url = endpoint ?: throw IOException("Missing favorites endpoint")
        val items = JSONObject(execute(Request.Builder().url(url).build())).getJSONArray("items")
        return buildList {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val id = "video:ks-${item.optString("photoId")}"
                if (CatalogTelemetry.photoId(id) == null) continue
                val title = item.optString("title").ifBlank { "快手作品" }
                val cover = TvCatalogRepository.httpsUrl(item.optString("coverUrl"))
                add(CatalogCard(id, title, cover, emptyList(), 0, false))
            }
        }.distinctBy { it.id }
    }

    suspend fun set(card: CatalogCard, saved: Boolean) {
        val url = endpoint ?: throw IOException("Missing favorites endpoint")
        val photoId = CatalogTelemetry.photoId(card.id) ?: throw IOException("Missing public work ID")
        val payload = JSONObject().put("device", device).put("photoId", photoId)
            .put("title", card.title.take(200)).put("action", if (saved) "add" else "remove")
        val request = Request.Builder().url(url).post(payload.toString().toRequestBody(jsonType)).build()
        if (!JSONObject(execute(request)).optBoolean("ok")) throw IOException("Favorite was not saved")
    }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("favorites_http_${it.code}")
            val source = it.body?.source() ?: throw IOException("favorites_empty_body")
            if (source.request(512 * 1024L + 1)) throw IOException("favorites_body_too_large")
            source.readUtf8()
        }
    }

    companion object {
        private val jsonType = "application/json".toMediaType()
        private val client = OkHttpClient.Builder().followRedirects(false)
            .callTimeout(5, TimeUnit.SECONDS).build()
    }
}
