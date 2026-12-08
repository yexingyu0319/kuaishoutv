package com.kstv.player.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class CatalogLogin(catalogUrl: String) {
    private val origin = TvCatalogRepository.catalogEndpoint(catalogUrl)?.toHttpUrlOrNull()

    data class Status(val account: String?, val round: Int, val remainSec: Int)

    suspend fun start(): Int {
        val body = JSONObject(request("/login/start", post = true).toString(Charsets.UTF_8))
        if (body.optString("qrPng") != "/login/qr.png") throw IOException("Invalid QR path")
        return body.optInt("expiresInSec", 55).coerceAtLeast(0)
    }

    suspend fun status(): Status {
        val result = JSONObject(request("/login/status").toString(Charsets.UTF_8))
        val loggedIn = result.getBoolean("loggedIn")
        val account = if (loggedIn) result.optString("userId").takeIf { it.isNotBlank() && it != "null" } else null
        if (loggedIn && account == null) throw IOException("Missing account")
        return Status(account, result.optInt("round"), result.optInt("remainSec").coerceAtLeast(0))
    }

    suspend fun qr(): Bitmap = withContext(Dispatchers.IO) {
        val data = request("/login/qr.png", maxBytes = 512 * 1024L)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048) throw IOException("Invalid QR image")
        BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Invalid QR image")
    }

    suspend fun logout() {
        request("/login/logout", post = true)
    }

    private suspend fun request(path: String, post: Boolean = false, maxBytes: Long = 32 * 1024L): ByteArray =
        withContext(Dispatchers.IO) {
            val url = origin?.newBuilder()?.encodedPath(path)?.query(null)?.fragment(null)?.build()
                ?: throw IOException("Missing server")
            val builder = Request.Builder().url(url).header("Cache-Control", "no-cache, no-store")
            if (post) builder.post(ByteArray(0).toRequestBody())
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Login HTTP ${response.code}")
                val source = response.body?.source() ?: throw IOException("Empty login response")
                if (source.request(maxBytes + 1)) throw IOException("Login response too large")
                source.readByteArray()
            }
        }

    companion object {
        private val client = OkHttpClient.Builder().followRedirects(false)
            .callTimeout(5, TimeUnit.SECONDS).build()
    }
}
