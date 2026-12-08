package com.yg.kstv.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import com.yg.kstv.data.Config

/**
 * 网页模式（MVP 兜底路线）。
 *
 * 快手官方 H5 在 TV 上的最短路径：WebView 打开短剧页 → 注入 JS 适配遥控器与全屏视频。
 * 优点：不需要签名、不需要抓包，页面改版也不用重编。
 * 缺点：TV 浏览器体验一般、无法做原生选集/续播。
 *
 * 入口 URL 来自 config.json 的 `webShellUrl`，默认快手短剧频道。
 */
class WebShellActivity : ComponentActivity() {

    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this)
        val view = WebView(this)
        root.addView(
            view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        setContentView(root)
        web = view

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = Config.userAgent
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        view.setBackgroundColor(0xFF000000.toInt())
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.requestFocus()

        view.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(v: View, callback: CustomViewCallback) {
                root.addView(
                    v,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                view.visibility = View.GONE
            }

            override fun onHideCustomView() {
                if (root.childCount > 1) root.removeViewAt(root.childCount - 1)
                view.visibility = View.VISIBLE
                view.requestFocus()
            }
        }

        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean = false
            override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                // 页面就绪后注入 TV 适配
                v?.evaluateJavascript(TV_JS, null)
            }
            override fun onPageFinished(v: WebView?, url: String?) {
                v?.evaluateJavascript(TV_JS, null)
            }
        }

        view.loadUrl(Config.webShellUrl)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val w = web ?: return super.onKeyDown(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (w.canGoBack()) { w.goBack(); true } else { finish(); true }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // 把 OK 键转成一次点击，适配只认 click 的播放按钮
                w.evaluateJavascript(
                    "(function(){var a=document.querySelector('video');" +
                        "if(a){a.paused?a.play():null;return 'video'}return ''})()", null
                )
                super.onKeyDown(keyCode, event)
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onDestroy() {
        web?.apply {
            stopLoading()
            loadUrl("about:blank")
            destroy()
        }
        web = null
        super.onDestroy()
    }

    private companion object {
        /** TV 适配：去掉悬浮/下载条，视频占满，禁用长按菜单。 */
        const val TV_JS = """
        (function(){
          if (window.__kstv) return; window.__kstv = 1;
          var s = document.createElement('style');
          s.innerHTML = 'video{max-height:100vh !important;} *{-webkit-user-select:none !important;} .download-bar,.open-app,.app-guide{display:none !important;}';
          document.head.appendChild(s);
          document.addEventListener('contextmenu', function(e){ e.preventDefault(); });
          var vs = document.querySelectorAll('video');
          for (var i=0;i<vs.length;i++){ vs[i].setAttribute('playsinline',''); vs[i].controls = true; }
        })();
        """
    }
}