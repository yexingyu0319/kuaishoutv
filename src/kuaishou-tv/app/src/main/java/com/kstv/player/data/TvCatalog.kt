package com.kstv.player.data

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import com.kstv.player.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal data class CatalogCard(
    val id: String,
    val title: String,
    val coverUrl: String?,
    val streamUrls: List<String>,
    val durationMs: Long,
    val live: Boolean,
    val author: String? = null,
    val watching: Long? = null,
    val streamKind: String? = null,
    val liveEid: String? = null
)

internal data class LiveCatalog(val personalized: Boolean, val rooms: List<CatalogCard>)

internal data class TvCatalog(
    val live: List<CatalogCard>,
    val recommended: List<CatalogCard>,
    val sample: Boolean,
    val cursor: Long?
)

internal class TvCatalogRepository(private val context: Context, private val endpoint: String) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private val roomEvents by lazy {
        EventSources.createFactory(client.newBuilder().readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS).build())
    }

    suspend fun loadLive(): LiveCatalog = withContext(Dispatchers.IO) {
        val origin = catalogEndpoint(endpoint)?.toHttpUrlOrNull()
            ?: throw CatalogRequestException("invalid_endpoint")
        val url = origin.newBuilder().encodedPath("/live").query(null).fragment(null)
            .addQueryParameter("limit", "20").build()
        val result = JSONObject(readJson(url.toString()))
        if (!result.getBoolean("ok")) throw CatalogRequestException("live_unavailable")
        val items = result.getJSONArray("items")
        val rooms = buildList {
            for (index in 0 until items.length()) {
                val room = items.optJSONObject(index) ?: continue
                val id = (room.opt("roomId") as? String)?.trim().orEmpty()
                val title = (room.opt("title") as? String)?.trim().orEmpty()
                val alternatives = room.optJSONArray("altUrls")
                val streams = buildList {
                    httpsUrl(room.optString("streamUrl"))?.let(::add)
                    if (alternatives != null) {
                        for (route in 0 until alternatives.length()) {
                            httpsUrl(alternatives.optString(route))?.let(::add)
                        }
                    }
                }.distinct()
                if (id.isBlank() || title.isBlank() || streams.isEmpty()) continue
                add(CatalogCard(
                    id = "live:$id",
                    title = title,
                    coverUrl = httpsUrl(room.optString("coverUrl")),
                    streamUrls = streams,
                    durationMs = 0,
                    live = true,
                    author = (room.opt("author") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                    watching = room.optLong("watching", -1).takeIf { it >= 0 },
                    streamKind = room.optString("streamKind").takeIf { it.isNotBlank() },
                    liveEid = (room.opt("eid") as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ))
            }
        }.distinctBy { it.id }
        LiveCatalog(result.getBoolean("personalized"), rooms)
    }

    fun liveRoomEvents(card: CatalogCard) = flow {
        liveRoomConnection.withLock { emitAll(openLiveRoomEvents(card)) }
    }

    private fun openLiveRoomEvents(card: CatalogCard) = callbackFlow<JSONObject> {
        val origin = catalogEndpoint(endpoint)?.toHttpUrlOrNull()
            ?: throw CatalogRequestException("invalid_endpoint")
        val roomId = card.id.removePrefix("live:")
        val url = origin.newBuilder().encodedPath("/live/room/stream").query(null).fragment(null)
            .addQueryParameter("roomId", roomId)
            .apply { card.liveEid?.let { addQueryParameter("eid", it) } }
            .build()
        val request = Request.Builder().url(url).header("Accept", "text/event-stream").build()
        if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "SSE 连接 roomId=$roomId")
        val connection = roomEvents.newEventSource(request, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val event = try {
                    JSONObject(data)
                } catch (_: JSONException) {
                    return
                }
                when (event.optString("kind")) {
                    "ready", "comment", "stat", "error" -> trySendBlocking(event)
                    "bye" -> close()
                }
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                close()
            }
        })
        awaitClose {
            connection.cancel()
            if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "SSE 断开 roomId=$roomId")
        }
    }

    suspend fun load(): TvCatalog = withContext(Dispatchers.IO) {
        if (endpoint.isBlank()) {
            readSample()
        } else {
            val started = SystemClock.elapsedRealtime()
            try {
                val url = catalogEndpoint(endpoint) ?: throw CatalogRequestException("invalid_endpoint")
                if (!hasNetwork(context)) throw CatalogRequestException("offline")
                val json = readJson(url)
                val catalog = parseCatalog(json, sample = false)
                synchronized(cacheLock) {
                    ensureActive()
                    val file = cacheFile()
                    try {
                        val output = file.startWrite()
                        try {
                            output.write(json.toByteArray(Charsets.UTF_8))
                            file.finishWrite(output)
                        } catch (e: IOException) {
                            file.failWrite(output)
                            throw e
                        }
                    } catch (_: IOException) {
                        Log.w("CatalogRefresh", "Could not save directory cache")
                    }
                }
                catalog
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                CatalogTelemetry.report(context, endpoint, "catalog_load", null, false, started, failureReason(e))
                throw e
            }
        }
    }

    suspend fun loadCached(): TvCatalog? = withContext(Dispatchers.IO) {
        synchronized(cacheLock) {
            val bytes = try {
                cacheFile().readFully()
            } catch (_: IOException) {
                return@synchronized null
            }
            if (bytes.size > MAX_CATALOG_BYTES) return@synchronized null
            try {
                parseCatalog(bytes.toString(Charsets.UTF_8), sample = false)
            } catch (_: JSONException) {
                null
            }
        }
    }

    private fun cacheFile(): AtomicFile =
        AtomicFile(File(context.filesDir, "last-tv-catalog.json"))

    suspend fun loadSample(): TvCatalog = withContext(Dispatchers.IO) { readSample() }

    private fun readSample(): TvCatalog {
        val json = context.assets.open("tv-catalog-sample.json").bufferedReader().use { it.readText() }
        return parseCatalog(json, sample = true)
    }

    private fun parseCatalog(json: String, sample: Boolean): TvCatalog {
        val catalog = JSONObject(json)
        return TvCatalog(
            live = readCards(catalog.getJSONArray("live"), live = true),
            recommended = readCards(catalog.getJSONArray("recommended"), live = false),
            sample = sample,
            cursor = if (catalog.isNull("cursor")) null else catalog.optLong("cursor")
        )
    }

    suspend fun renewStreams(cardId: String): List<String> = withContext(Dispatchers.IO) {
        val url = catalogEndpoint(endpoint)?.toHttpUrlOrNull()
            ?: return@withContext emptyList()
        val started = SystemClock.elapsedRealtime()
        val photoId = CatalogTelemetry.photoId(cardId)
        if (photoId == null) {
            CatalogTelemetry.report(context, endpoint, "resolve", null, false, started, "missing_photo_id")
            return@withContext emptyList()
        }
        val resolve = url.newBuilder()
            .setPathSegment(url.pathSize - 1, "resolve")
            .query(null)
            .addQueryParameter("photoId", photoId)
            .build()
        if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "GET ${resolve.encodedPath}?photoId=$photoId")
        try {
            val result = JSONObject(readJson(resolve.toString()))
            ensureActive()
            if (result.optString("id") != "ks-$photoId") throw CatalogRequestException("wrong_work")
            val streams = readStreams(result)
            CatalogTelemetry.report(context, endpoint, "resolve", photoId, streams.isNotEmpty(), started,
                if (streams.isEmpty()) "no_streams" else null)
            streams
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            CatalogTelemetry.report(context, endpoint, "resolve", photoId, false, started, failureReason(e))
            throw e
        }
    }

    private fun readJson(url: String): String {
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        return client.newCall(request).execute().use(::readJsonBody)
    }

    private fun readJsonBody(response: Response): String {
        if (!response.isSuccessful) throw CatalogRequestException("http_${response.code}")
        val source = response.body?.source() ?: throw CatalogRequestException("empty_body")
        if (source.request(MAX_CATALOG_BYTES + 1)) throw CatalogRequestException("body_too_large")
        return source.readUtf8()
    }

    private fun readStreams(item: JSONObject): List<String> {
        val urls = item.optJSONArray("streamUrls")
        return buildList {
            httpsUrl(item.optString("streamUrl"))?.let(::add)
            for (position in 0 until (urls?.length() ?: 0)) {
                httpsUrl(urls?.optString(position).orEmpty())?.let(::add)
            }
        }.distinct()
    }

    private fun readCards(items: JSONArray, live: Boolean): List<CatalogCard> {
        val cards = (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = (item.opt("id") as? String)?.trim().orEmpty()
            val title = (item.opt("title") as? String)?.trim().orEmpty()
            if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
            val streams = readStreams(item)
            if (streams.isEmpty()) return@mapNotNull null
            CatalogCard(
                id = "${if (live) "live" else "video"}:$id",
                title = title,
                coverUrl = httpsUrl(item.optString("coverUrl")),
                streamUrls = streams,
                durationMs = item.optLong("durationMs").coerceAtLeast(0),
                live = live
            )
        }.distinctBy { it.id }
        return cards
    }

    companion object {
        private val liveRoomConnection = Mutex()
        private const val MAX_CATALOG_BYTES = 2L * 1024 * 1024
        private val cacheLock = Any()

        @Suppress("DEPRECATION")
        fun hasNetwork(context: Context): Boolean {
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                connectivity.activeNetwork != null
            } else {
                connectivity.activeNetworkInfo?.isConnected == true
            }
        }

        private fun failureReason(error: Exception): String = when (error) {
            is CatalogRequestException -> error.reason
            is InterruptedIOException -> "timeout"
            is UnknownHostException -> "dns"
            is JSONException -> "invalid_json"
            is IOException -> "network"
            else -> "unexpected"
        }

        fun httpsUrl(value: String): String? = value.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?.toString()

        /**
         * 目录地址：https 一律允许；http 只允许私网/回环主机（局域网自建推荐源）。
         * 视频直链与封面仍然走 [httpsUrl]，不允许明文。
         */
        fun catalogEndpoint(value: String): String? = value.toHttpUrlOrNull()
            ?.takeIf {
                it.username.isEmpty() && it.password.isEmpty() &&
                    (it.isHttps || (it.scheme == "http" && isPrivateHost(it.host)))
            }
            ?.toString()

        private fun isPrivateHost(host: String): Boolean {
            if (host == "localhost") return true
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return when {
                octets[0] == 127 -> true
                octets[0] == 10 -> true
                octets[0] == 192 && octets[1] == 168 -> true
                octets[0] == 172 && octets[1] in 16..31 -> true
                else -> false
            }
        }
    }
}

private class CatalogRequestException(val reason: String) : IOException(reason)
