package com.kstv.player.data

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object CatalogTelemetry {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()
    private val publicCard = Regex("video:ks-([0-9a-zA-Z]{8,64})")
    private val scope = CoroutineScope(Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private var workerStarted = false
    private const val MAX_PENDING = 128

    fun photoId(cardId: String?): String? = cardId?.let { publicCard.matchEntire(it)?.groupValues?.get(1) }

    fun report(context: Context, endpoint: String, event: String, photoId: String?, ok: Boolean,
               started: Long, reason: String? = null) {
        if (TvCatalogRepository.catalogEndpoint(endpoint) == null) return
        val json = JSONObject()
            .put("event", event)
            .put("photoId", photoId ?: JSONObject.NULL)
            .put("ok", ok)
            .put("ms", (SystemClock.elapsedRealtime() - started).coerceAtLeast(0))
            .put("reason", reason ?: JSONObject.NULL)
            .put("ts", System.currentTimeMillis())
        synchronized(lock) {
            val prefs = context.getSharedPreferences("catalog_telemetry", Context.MODE_PRIVATE)
            val pending = JSONArray(prefs.getString("pending", "[]"))
            if (pending.length() >= MAX_PENDING) pending.remove(0)
            pending.put(json.toString())
            prefs.edit().putString("pending", pending.toString()).apply()
        }
        flush(context, endpoint)
    }

    fun flush(context: Context, endpoint: String) {
        val catalog = TvCatalogRepository.catalogEndpoint(endpoint)?.toHttpUrlOrNull() ?: return
        val url = catalog.newBuilder().encodedPath("/telemetry").query(null).fragment(null).build()
        synchronized(lock) {
            if (!workerStarted) {
                workerStarted = true
                val app = context.applicationContext
                scope.launch { drain(app, url) }
            }
        }
        wake.trySend(Unit)
    }

    private suspend fun drain(context: Context, url: HttpUrl) {
        val prefs = context.getSharedPreferences("catalog_telemetry", Context.MODE_PRIVATE)
        for (signal in wake) {
            var retryDelay = 1_000L
            while (true) {
                val entry = synchronized(lock) {
                    JSONArray(prefs.getString("pending", "[]")).optString(0)
                }
                if (entry.isEmpty()) break
                val request = Request.Builder().url(url)
                    .post(entry.toRequestBody("application/json".toMediaType()))
                    .build()
                val delivered = try {
                    client.newCall(request).execute().use { response ->
                        response.isSuccessful || (response.code in 400..499 && response.code !in listOf(408, 429))
                    }
                } catch (_: IOException) {
                    false
                }
                if (!delivered) {
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
                    continue
                }
                retryDelay = 1_000L
                synchronized(lock) {
                    val pending = JSONArray(prefs.getString("pending", "[]"))
                    if (pending.optString(0) == entry) {
                        pending.remove(0)
                        prefs.edit().putString("pending", pending.toString()).apply()
                    }
                }
            }
        }
    }
}
