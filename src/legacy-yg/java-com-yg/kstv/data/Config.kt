package com.yg.kstv.data

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File

/**
 * 全站配置。所有“抓包得到的常量”都放这里，不写死在代码里。
 *
 * 运行时读取顺序：
 *   1. /sdcard/Android/data/com.yg.kstv/files/config.json   （adb push 覆盖，改完重启 App 生效）
 *   2. assets/config.json                                   （打包内置的默认值）
 *
 * 这样你换 Cookie、换接口、换字段路径都不用重新编译 APK。
 */
object Config {

    private const val TAG = "KsConfig"
    private val gson = Gson()

    const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"

    @Volatile private var loaded = false

    var cookie: String = ""
        private set
    var userAgent: String = DEFAULT_UA
        private set
    var referer: String = "https://www.kuaishou.com/"
        private set
    /** 额外请求头，例如 Origin / X-Requested-With */
    var extraHeaders: Map<String, String> = emptyMap()
        private set
    /** 网页模式入口（快手 H5 短剧频道），改这里就能换页面 */
    var webShellUrl: String = "https://www.kuaishou.com/short-drama"
        private set
    /** 接口规则：列表 / 详情 / 播放地址 */
    var api: ApiRule = ApiRule()
        private set

    data class ApiRule(
        val feed: Endpoint = Endpoint(),
        val detail: Endpoint = Endpoint(),
        val play: Endpoint = Endpoint()
    )

    data class Endpoint(
        val url: String = "",
        val method: String = "POST",
        val body: String = "",
        /** 列表节点路径，如 "data.list" */
        val listPath: String = "",
        val idPath: String = "id",
        val titlePath: String = "title",
        val coverPath: String = "cover",
        val descPath: String = "desc",
        /** 播放接口里取播放地址的路径，如 "data.playUrl" */
        val urlPath: String = "url"
    )

    fun load(ctx: Context) {
        val text = readTextFile(File(ctx.getExternalFilesDir(null), "config.json"))
            ?: readAsset(ctx, "config.json")
        if (text.isNullOrBlank()) {
            Log.w(TAG, "no config.json, running in DEMO mode")
            loaded = true
            return
        }
        runCatching {
            val root = gson.fromJson(text, JsonObject::class.java)
            cookie = root.s("cookie") ?: ""
            userAgent = root.s("userAgent") ?: DEFAULT_UA
            referer = root.s("referer") ?: referer
            webShellUrl = root.s("webShellUrl") ?: webShellUrl
            root.getAsJsonObject("headers")?.entrySet()?.forEach { e ->
                extraHeaders = extraHeaders + (e.key to e.value.asString)
            }
            root.getAsJsonObject("api")?.let { a ->
                api = ApiRule(
                    feed = a.endpoint("feed"),
                    detail = a.endpoint("detail"),
                    play = a.endpoint("play")
                )
            }
        }.onFailure { Log.e(TAG, "config parse failed", it) }
        loaded = true
    }

    fun reload(ctx: Context) { loaded = false; load(ctx) }

    private fun JsonObject.endpoint(key: String): Endpoint {
        val o = getAsJsonObject(key) ?: return Endpoint()
        return Endpoint(
            url = o.s("url") ?: "",
            method = o.s("method") ?: "POST",
            body = o.s("body") ?: "",
            listPath = o.s("listPath") ?: "",
            idPath = o.s("idPath") ?: "id",
            titlePath = o.s("titlePath") ?: "title",
            coverPath = o.s("coverPath") ?: "cover",
            descPath = o.s("descPath") ?: "desc",
            urlPath = o.s("urlPath") ?: "url"
        )
    }

    private fun JsonObject.s(k: String): String? =
        if (has(k) && !get(k).isJsonNull) get(k).asString else null

    private fun readTextFile(f: File): String? =
        runCatching { if (f.exists() && f.canRead()) f.readText() else null }.getOrNull()

    private fun readAsset(ctx: Context, name: String): String? =
        runCatching { ctx.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
}