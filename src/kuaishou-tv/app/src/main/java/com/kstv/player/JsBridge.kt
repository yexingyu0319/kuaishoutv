package com.kstv.player

import android.util.Log
import android.webkit.JavascriptInterface

/**
 * WebView 与原生之间的桥。
 * 页面里的 JS 通过 window.KsBridge 回调到这里。
 */
class JsBridge {

    companion object {
        private const val TAG = "KsWeb"
    }

    /** 页面诊断信息。 */
    @JavascriptInterface
    fun log(msg: String) {
        Log.i(TAG, msg)
    }

    /** 当前正在播放的视频信息，每秒上报一次。 */
    @JavascriptInterface
    fun onVideo(src: String, title: String, duration: Double, current: Double, paused: Boolean) {
        if (lastSrc != src) {
            lastSrc = src
            Log.i(TAG, "VIDEO_NEW title=$title dur=${duration.toInt()} src=${src.take(180)}")
            listener?.onVideoChanged(src, title, duration)
        }
    }

    /** 登录状态变化。 */
    @JavascriptInterface
    fun onLoginState(loggedIn: Boolean, nickname: String) {
        if (loggedIn != lastLoggedIn) {
            lastLoggedIn = loggedIn
            Log.i(TAG, "LOGIN_STATE loggedIn=$loggedIn nickname=$nickname")
            listener?.onLoginState(loggedIn, nickname)
        }
    }

    @Volatile private var lastSrc: String = ""
    @Volatile private var lastLoggedIn: Boolean = false

    var listener: Listener? = null

    interface Listener {
        fun onVideoChanged(src: String, title: String, duration: Double)
        fun onLoginState(loggedIn: Boolean, nickname: String)
    }
}