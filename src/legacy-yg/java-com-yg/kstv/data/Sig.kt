package com.yg.kstv.data

/**
 * 签名挂点。
 *
 * 快手（kuaishou.com / kuaishouzt.com）的 Web 与 App 接口都要签名：
 *  - Web：`__NS_sig3`（protobuf 信封 → 变体 AES → base64），新版还有 `__NS_xfalcon`
 *  - App：`sig` / `__NS_sig3` + `kuaishou.server.web_st` 一整套 Cookie
 *
 * 算法本身跟版本强绑定、且属于平台私有实现，所以这里**只留接口**，由你按下面的
 * 三种方式之一注入真实实现，业务代码一行不用改：
 *
 *  1) JS 引擎：把页面里抓到的 sig3 函数（或 quickjs/WebView 里跑）暴露成 Provider
 *  2) native：逆向 so（libkwai / libkwsgmain）后 JNI 调用
 *  3) 预置：把某次抓包得到的固定 Cookie/头写进 config.json，短时间够用
 *
 * 接入后：请求会自动带上返回的头，并支持对 body 的 MD5 之类派生。
 */
object Sig {

    interface Provider {
        /**
         * @param url   完整 URL（含 query，签名要覆盖它）
         * @param body  POST 的原始字节，GET 时为 null
         * @param ts    毫秒时间戳
         * @return 要附加的请求头，例如 mapOf("__NS_sig3" to "……", "Cookie" to "did=web_……")
         */
        fun sign(url: String, body: ByteArray?, ts: Long): Map<String, String>
    }

    @Volatile
    var provider: Provider? = null
        private set

    fun install(p: Provider?) {
        provider = p
    }

    fun headers(url: String, body: ByteArray?, ts: Long = System.currentTimeMillis()): Map<String, String> =
        runCatching { provider?.sign(url, body, ts) }.getOrNull() ?: emptyMap()

    val ready: Boolean get() = provider != null
}