package com.yg.kstv.media

import android.util.Log
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 本机回环媒体代理（红果TV 的 MediaProxy 精简版，够快手用）。
 *
 * 为什么必须有它：
 *  1. 快手 CDN 校验 Referer/UA，ExoPlayer 直接放原始 URL 会 403
 *  2. 播放器只需要一个干净地址，seek 依赖 Range，原站有时不回 206
 *  3. m3u8 里的分片也要带同样的头 → 代理顺手改写 playlist
 *
 * 用法：
 *   val proxy = MediaProxy("https://v1.kwaicdn.com/xxx.mp4", mapOf("Referer" to "https://www.kuaishou.com/"))
 *   player.setMediaItem(MediaItem.fromUri(proxy.url))   // http://127.0.0.1:port/token
 *   // onDestroy: proxy.close()
 */
class MediaProxy(
    upstream: String,
    private val headers: Map<String, String> = emptyMap(),
) : Closeable {

    private companion object {
        const val TAG = "KsMediaProxy"
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val server = ServerSocket().apply {
        reuseAddress = false
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8)
    }
    private val token = UUID.randomUUID().toString().replace("-", "") +
        UUID.randomUUID().toString().replace("-", "")
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var root: String = upstream
    @Volatile private var closed = false

    /** 给播放器的地址 */
    val url: String get() = "http://127.0.0.1:${server.localPort}/$token"

    init {
        Thread({
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                if (closed) { runCatching { socket.close() }; break }
                runCatching { pool.execute { serve(socket) } }
                    .onFailure { runCatching { socket.close() } }
            }
        }, "ks-proxy-accept").apply { isDaemon = true; start() }
    }

    /** 切集时直接改上游，不用重建代理，播放器地址保持稳定。 */
    fun retarget(newUpstream: String) {
        root = newUpstream
    }

    private fun serve(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = s.getInputStream().buffered()
            val output = s.getOutputStream().buffered()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size != 3) { writeError(output, 400); return }
            val method = parts[0]
            val path = parts[1]
            if (method !in setOf("GET", "HEAD") || !path.startsWith("/$token")) {
                writeError(output, 404); return
            }
            var range: String? = null
            var ifRange: String? = null
            var guard = 0
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                if (++guard > 200) { writeError(output, 431); return }
                val i = line.indexOf(':')
                if (i <= 0) continue
                when (line.substring(0, i).trim().lowercase()) {
                    "range" -> range = line.substring(i + 1).trim()
                    "if-range" -> ifRange = line.substring(i + 1).trim()
                }
            }
            val sub = path.removePrefix("/$token").removePrefix("/").trim()
            val target = if (sub.isEmpty()) root else join(sub)
            if (target.isBlank()) { writeError(output, 404); return }

            if (range != null && !range.matches(Regex("bytes=\\d*-\\d*"))) {
                writeError(output, 416); return
            }

            var current = target
            var hops = 0
            while (hops++ < 6) {
                val result = fetch(current, method, range, ifRange) ?: run { writeError(output, 502); return }
                if (result.code in REDIRECTS) {
                    val location = result.location ?: run { writeError(output, 502); return }
                    result.closeQuietly()
                    current = location
                    continue
                }
                result.use { resp ->
                    if (resp.code !in setOf(200, 206, 416)) {
                        Log.w(TAG, "upstream ${resp.code} $current")
                        writeError(output, 502); return
                    }
                    val type = resp.header("Content-Type").orEmpty()
                    val isManifest = current.contains(".m3u8", true) || type.contains("mpegurl", true)
                    if (isManifest && resp.code == 200 && method == "GET") {
                        val text = resp.body?.byteStream()?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val rewritten = rewritePlaylist(text, current)
                        val bytes = rewritten.toByteArray(Charsets.UTF_8)
                        output.write(
                            ("HTTP/1.1 200 OK\r\nConnection: close\r\n" +
                                "Content-Type: application/vnd.apple.mpegurl\r\n" +
                                "Content-Length: ${bytes.size}\r\n\r\n").toByteArray(Charsets.US_ASCII)
                        )
                        output.write(bytes); output.flush()
                        return
                    }
                    writeHead(output, resp.code, resp)
                    if (method == "GET") {
                        val body = resp.body?.byteStream() ?: return
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = body.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                        }
                    }
                    output.flush()
                }
                return
            }
            writeError(output, 508)
        }
    }

    /** 把 m3u8 里的相对/绝对分片地址换成走本代理的地址。 */
    private fun rewritePlaylist(text: String, base: String): String {
        val baseUrl = base.toHttpUrlOrNull() ?: return text
        return text.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    // #EXT-X-KEY:URI="..."
                    if (trimmed.contains("URI=\"")) {
                        val start = trimmed.indexOf("URI=\"") + 5
                        val end = trimmed.indexOf('"', start)
                        if (end > start) {
                            val uri = trimmed.substring(start, end)
                            val abs = baseUrl.resolve(uri)?.toString() ?: uri
                            trimmed.substring(0, start) + abs + trimmed.substring(end)
                        } else line
                    } else line
                }
                else -> baseUrl.resolve(trimmed)?.toString() ?: line
            }
        }
    }

    private fun join(child: String): String {
        val base = root.toHttpUrlOrNull() ?: return ""
        return base.resolve(child)?.toString() ?: ""
    }

    private class Resp(
        val code: Int,
        val location: String?,
        val headers: List<Pair<String, String>>,
        val body: okhttp3.ResponseBody?,
        private val raw: okhttp3.Response,
    ) : Closeable {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, true) }?.second
        override fun close() = raw.close()
        fun closeQuietly() = runCatching { raw.close() }
    }

    private fun fetch(url: String, method: String, range: String?, ifRange: String?): Resp? =
        runCatching {
            val builder = Request.Builder().url(url).header("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> builder.header(k, v) }
            range?.let { builder.header("Range", it) }
            ifRange?.let { builder.header("If-Range", it) }
            if (method == "HEAD") builder.head()
            val resp = client.newCall(builder.build()).execute()
            Resp(
                code = resp.code,
                location = resp.header("Location"),
                headers = resp.headers.names().map { it to resp.header(it).orEmpty() },
                body = resp.body,
                raw = resp,
            )
        }.getOrNull()

    private fun writeHead(output: OutputStream, status: Int, resp: Resp) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(if (status == 206) " Partial Content" else " OK").append("\r\n")
        sb.append("Connection: close\r\n")
        for (name in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges",
            "Last-Modified", "ETag", "Cache-Control")) {
            val v = resp.header(name) ?: continue
            sb.append(name).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    private fun writeError(output: OutputStream, status: Int) {
        output.write("HTTP/1.1 $status Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            .toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (bytes.size() <= 8192) {
            val b = input.read()
            if (b < 0) return null
            if (b == 10) return bytes.toString("US-ASCII").trimEnd('\r')
            bytes.write(b)
        }
        throw IOException("header too large")
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        pool.shutdownNow()
    }
}