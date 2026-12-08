package com.kstv.player.data

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 快手 H5 / PC 站点访问层。
 *
 * 关键点（均为实测结论）：
 *  - PC 站 www.kuaishou.com 直接请求会被 risk-control 拦，必须先拿到 H5 站点下发的 did cookie；
 *  - did 从 https://m.kuaishou.com/ 的 Set-Cookie 里取（形如 web_<32hex>）；
 *  - 带 did 后 https://www.kuaishou.com/graphql 可正常返回（visionHotRank 已验证）；
 *  - 作品详情不依赖 graphql（visionVideoDetail 常被风控），改抓
 *    https://v.m.chenzhongtech.com/fw/photo/<photoId> 的 SSR 页面，解析内嵌 INIT_STATE。
 */
object KsClient {

    private const val TAG = "KsClient"

    const val UA_PC =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    const val UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private val JSON = "application/json; charset=utf-8".toMediaType()

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    @Volatile
    private var cookieJar: String? = null

    /**
     * 取得一份可用的 cookie（did / didv）。首次调用会访问 m.kuaishou.com 换取。
     */
    fun cookie(): String {
        cookieJar?.let { return it }
        synchronized(this) {
            cookieJar?.let { return it }
            val fresh = bootstrapCookie()
            cookieJar = fresh
            return fresh
        }
    }

    /** did 被风控失效时调用，强制换一份。 */
    fun invalidateCookie() {
        synchronized(this) {
            cookieJar = null
        }
    }

    private fun bootstrapCookie(): String {
        return try {
            val req = Request.Builder()
                .url("https://m.kuaishou.com/")
                .header("User-Agent", UA_MOBILE)
                .header("Accept", "text/html,application/xhtml+xml,*/*")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            http.newCall(req).execute().use { resp ->
                val pairs = HashMap<String, String>()
                for (raw in resp.headers("Set-Cookie")) {
                    val head = raw.substringBefore(';')
                    val idx = head.indexOf('=')
                    if (idx > 0) pairs[head.substring(0, idx).trim()] = head.substring(idx + 1).trim()
                }
                val did = pairs["did"] ?: ("web_" + UUID.randomUUID().toString().replace("-", ""))
                val didv = pairs["didv"] ?: (System.currentTimeMillis() / 1000L).toString()
                Log.i(TAG, "bootstrap did=$did")
                "did=$did; didv=$didv"
            }
        } catch (t: Throwable) {
            Log.w(TAG, "bootstrap cookie failed, fallback to random did", t)
            "did=web_" + UUID.randomUUID().toString().replace("-", "")
        }
    }

    /** GET 一个页面（H5 移动版），返回 HTML 文本。 */
    fun getHtml(url: String, referer: String = "https://v.m.chenzhongtech.com/"): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA_MOBILE)
            .header("Cookie", cookie())
            .header("Referer", referer)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for $url")
            return resp.body?.string() ?: ""
        }
    }

    /** 跟随跳转，返回最终 URL（用于解析 v.kuaishou.com 分享短链）。 */
    fun resolveRedirect(url: String, maxHops: Int = 6): String {
        var current = url
        var hop = 0
        while (hop < maxHops) {
            hop++
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", UA_MOBILE)
                .header("Cookie", cookie())
                .header("Accept", "*/*")
                .build()
            http.newCall(req).execute().use { resp ->
                val location = resp.header("Location")
                if (!location.isNullOrBlank()) {
                    current = if (location.startsWith("http")) {
                        location
                    } else {
                        val base = java.net.URI(current).toURL().let { it.protocol + "://" + it.host }
                        base + location
                    }
                } else {
                    return current
                }
            }
        }
        return current
    }

    /** 调 www.kuaishou.com/graphql。失败时抛异常，由上层决定是否重试。 */
    fun graphql(operationName: String, variables: Map<String, Any?>, query: String): JSONObject {
        val payload = JSONObject()
            .put("operationName", operationName)
            .put("variables", JSONObject(variables as Map<*, *>))
            .put("query", query)
            .toString()

        val req = Request.Builder()
            .url("https://www.kuaishou.com/graphql")
            .header("User-Agent", UA_PC)
            .header("Cookie", cookie())
            .header("Referer", "https://www.kuaishou.com/")
            .header("Origin", "https://www.kuaishou.com")
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .post(payload.toRequestBody(JSON))
            .build()

        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) throw IllegalStateException("empty graphql response, HTTP ${resp.code}")
            val json = JSONObject(body)
            // 风控统一返回 {"result":2,...}
            if (json.optInt("result", 1) == 2) {
                throw RiskControlException("risk-control hit on $operationName")
            }
            return json
        }
    }

    class RiskControlException(message: String) : Exception(message)
}