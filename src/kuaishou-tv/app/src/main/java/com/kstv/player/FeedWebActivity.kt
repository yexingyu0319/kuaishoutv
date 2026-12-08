package com.kstv.player

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.net.Uri
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONArray
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import com.kstv.player.ui.Views

/**
 * 主界面：把快手 PC 网页的推荐流装进电视。
 *
 * 为什么用 WebView 而不是自己拼接口：
 *  - 快手的推荐流 /rest/v/feed/hot 需要 __NS_hxfalcon(sig4) + kww 签名，签名绑定浏览器指纹；
 *  - 官方页面跑在真实 WebView 里，签名、风控、登录态、个性化推荐全部由页面自己完成；
 *  - 我们只做一件事：把遥控器按键翻译成页面操作。
 */
class FeedWebActivity : AppCompatActivity(), JsBridge.Listener {

    companion object {
        private const val TAG = "FeedWeb"
        private const val SITE = "https://www.kuaishou.com"
        private const val PC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        /** 关闭页面最上层弹窗（登录二维码/评论面板等），返回 "closed" 表示关掉了。 */
        /**
         * 已弃用：页面把登录弹窗挂在很浅的 DOM 层，几何推算不可靠，
         * 改为返回键「双击退出」。保留常量说明踩过的坑，不再调用。
         */
        private const val JS_FIND_CLOSE_UNUSED = """(function(){
  var qr = document.querySelector('.qrcode');
  if (!qr) return '';
  var r = qr.getBoundingClientRect();
  if (r.width <= 0) return '';
  return '';
})()"""
    }

    private enum class Tab(val title: String, val route: String) {
        RECOMMENDED("推荐", "/new-reco"),
        DISCOVER("发现", "/?isHome=1"),
        FOLLOWING("关注", "/myFollow"),
        SEARCH("搜索", "/search/video")
    }

    private var selectedTab = Tab.RECOMMENDED
    private val tabButtons = mutableMapOf<Tab, TextView>()
    private lateinit var loginButton: TextView
    private var searchQuery = ""
    private var pendingLogin = false
    private lateinit var web: WebView
    private lateinit var navigation: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var progress: ProgressBar
    private lateinit var statusBar: TextView
    private lateinit var playbackPanel: LinearLayout
    private lateinit var playbackLabel: TextView
    private lateinit var playbackProgress: ProgressBar
    private lateinit var bridge: JsBridge

    private val handler = Handler(Looper.getMainLooper())
    private var loggedIn = false
    private var nickname = ""
    private var lastBackAt = 0L
    private var hasVideo = false
    private var cleanPlayback = false
    private var feedbackUntil = 0L
    private var feedbackGeneration = 0
    private val refreshPlaybackPanel = Runnable { readPlaybackFeedback() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        selectedTab = Tab.entries.getOrNull(savedInstanceState?.getInt("selectedTab") ?: 0)
            ?: Tab.RECOMMENDED
        searchQuery = savedInstanceState?.getString("searchQuery").orEmpty()
        if (selectedTab == Tab.SEARCH && searchQuery.isBlank()) selectedTab = Tab.RECOMMENDED
        goFullscreen()
        setContentView(buildRoot())

        bridge = JsBridge().also { it.listener = this }

        web.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                userAgentString = PC_UA
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(web, true)
            }
            addJavascriptInterface(bridge, "KsBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: android.webkit.WebResourceRequest?
                ): Boolean {
                    if (request?.isForMainFrame != true) return false
                    val target = request.url
                    val path = target.path.orEmpty()
                    val allowed = target.scheme == "https" && (
                        target.host == "id.kuaishou.com" ||
                            target.host == "www.kuaishou.com" && (
                                Tab.entries.any { path == it.route.substringBefore('?') } ||
                                    listOf("/short-video", "/profile", "/pt/login", "/search", "/brilliant")
                                        .any { path == it || path.startsWith("$it/") }
                                )
                        )
                    if (!allowed) {
                        Log.i(TAG, "blocked navigation -> $target")
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    Log.i(TAG, "onPageFinished $url")
                    inject(0)
                    inject(2500)
                    inject(6000)
                    if (pendingLogin && Uri.parse(url).path == Tab.FOLLOWING.route) {
                        handler.postDelayed({
                            if (pendingLogin && selectedTab == Tab.FOLLOWING) showLoginPrompt(2)
                        }, 1100)
                    }
                }

                override fun onReceivedError(
                    view: WebView?, errorCode: Int, description: String?, failingUrl: String?
                ) {
                    Log.w(TAG, "error $errorCode $description $failingUrl")
                    showStatus("页面加载失败($errorCode)，按返回键重进")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage?): Boolean {
                    Log.i(TAG, "console: ${msg?.message()}")
                    return true
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    this@FeedWebActivity.progress.visibility =
                        if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }
        }

        updateTabButtons()
        tabButtons.getValue(selectedTab).requestFocus()
        web.loadUrl(pageUrl())

        // 兜底：22 秒还没拿到任何视频，说明首屏数据没下来，主动重新加载一次
        handler.postDelayed({
            if (selectedTab == Tab.RECOMMENDED && !hasVideo) {
                Log.w(TAG, "22s 内未拿到视频，自动 reload")
                web.reload()
            }
        }, 22000)
    }

    private fun goFullscreen() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun buildRoot(): View {
        val ctx = this
        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        navigation = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FF151518"))
        }
        for (tab in Tab.entries) {
            val button = Views.text(ctx, tab.title, 19f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                setOnFocusChangeListener { _, _ -> updateTabButtons() }
                setOnClickListener {
                    if (tab == Tab.SEARCH) showSearch()
                    else if (selectedTab != tab) openTab(tab)
                }
            }
            tabButtons[tab] = button
            navigation.addView(button, LinearLayout.LayoutParams(Views.dp(ctx, 108), Views.dp(ctx, 44)).apply {
                val margin = Views.dp(ctx, 6)
                setMargins(margin, 0, margin, 0)
            })
        }
        loginButton = Views.text(ctx, "扫码登录", 19f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setOnFocusChangeListener { _, _ -> updateTabButtons() }
            setOnClickListener { openLogin() }
        }
        navigation.addView(loginButton, LinearLayout.LayoutParams(Views.dp(ctx, 130), Views.dp(ctx, 44)).apply {
            marginStart = Views.dp(ctx, 14)
        })
        page.addView(navigation, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Views.dp(ctx, 60)))
        val root = FrameLayout(ctx).apply { isFocusable = true }
        content = root
        page.addView(root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        web = WebView(ctx).apply {
            setBackgroundColor(Color.BLACK)
            // 不让 WebView 抢焦点：所有遥控器按键都先经过 Activity，
            // 页面操作一律走注入的 JS，不依赖 WebView 自己处理方向键。
            isFocusable = false
            isFocusableInTouchMode = false
        }
        root.addView(
            web,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        progress = ProgressBar(ctx).apply { visibility = View.VISIBLE }
        root.addView(
            progress,
            FrameLayout.LayoutParams(Views.dp(ctx, 44), Views.dp(ctx, 44), Gravity.CENTER)
        )

        statusBar = Views.text(ctx, "", 15f, Color.parseColor("#FFFFB4A8")).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(Views.dp(ctx, 20), Views.dp(ctx, 8), Views.dp(ctx, 20), Views.dp(ctx, 8))
            gravity = Gravity.CENTER
        }
        root.addView(
            statusBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        playbackLabel = Views.text(ctx, "", 16f, Color.WHITE, true)
        playbackProgress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(Color.parseColor("#FFFF683A"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
        }
        playbackPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(Views.dp(ctx, 18), Views.dp(ctx, 12), Views.dp(ctx, 18), Views.dp(ctx, 10))
            background = GradientDrawable().apply {
                cornerRadius = Views.dp(ctx, 12).toFloat()
                setColor(Color.parseColor("#E61A1A1E"))
            }
            addView(playbackLabel)
            addView(playbackProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Views.dp(ctx, 8)).apply {
                topMargin = Views.dp(ctx, 8)
            })
        }
        root.addView(playbackPanel, FrameLayout.LayoutParams(Views.dp(ctx, 280), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Views.dp(ctx, 28) })

        return page
    }

    private fun updateTabButtons() {
        for ((tab, button) in tabButtons) {
            styleButton(button, tab == selectedTab)
        }
        if (::loginButton.isInitialized) styleButton(loginButton, false)
        web.isFocusable = selectedTab != Tab.RECOMMENDED
    }

    private fun styleButton(button: TextView, selected: Boolean) {
        button.isSelected = selected
        val focused = button.hasFocus()
        button.setTextColor(when {
            focused -> Color.parseColor("#FF17171B")
            selected -> Color.parseColor("#FFFF855D")
            else -> Color.parseColor("#FFE2E2E7")
        })
        button.background = GradientDrawable().apply {
            cornerRadius = Views.dp(this@FeedWebActivity, 10).toFloat()
            setColor(when {
                focused -> Color.WHITE
                selected -> Color.parseColor("#FF312522")
                button === loginButton -> Color.parseColor("#FF26262B")
                else -> Color.TRANSPARENT
            })
        }
    }

    private fun pageUrl(): String = SITE + selectedTab.route +
        if (selectedTab == Tab.SEARCH) "?searchKey=${Uri.encode(searchQuery)}" else ""

    private fun openTab(tab: Tab) {
        pendingLogin = false
        selectedTab = tab
        hasVideo = false
        hidePlaybackFeedback()
        statusBar.visibility = View.GONE
        updateTabButtons()
        web.loadUrl(pageUrl())
    }

    private fun showSearch() {
        val input = EditText(this).apply {
            hint = "输入关键词"
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setText(searchQuery)
            selectAll()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("搜索快手视频")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索", null)
            .create()
        fun submit() {
            val query = input.text.toString().trim()
            if (query.isBlank()) {
                input.error = "请输入关键词"
                return
            }
            searchQuery = query
            dialog.dismiss()
            openTab(Tab.SEARCH)
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else { submit(); true }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun openLogin() {
        if (loggedIn) {
            showStatus("已登录")
            return
        }
        if (selectedTab != Tab.FOLLOWING) {
            openTab(Tab.FOLLOWING)
            pendingLogin = true
        } else {
            pendingLogin = true
            showLoginPrompt(2)
        }
    }

    private fun showLoginPrompt(retries: Int) {
        web.evaluateJavascript(InjectedJs.SCRIPT) {
            if (!pendingLogin) return@evaluateJavascript
            web.evaluateJavascript("window.__ksTv && window.__ksTv.loginPoint()") loginResult@{ result ->
                if (!pendingLogin) return@loginResult
                val point = runCatching { org.json.JSONArray(result) }.getOrNull()
                if (point != null && point.length() == 2) {
                    pendingLogin = false
                    tapCss(point.getDouble(0).toFloat(), point.getDouble(1).toFloat())
                } else if (retries > 0) {
                    handler.postDelayed({ if (pendingLogin) showLoginPrompt(retries - 1) }, 900)
                } else {
                    pendingLogin = false
                    showStatus("暂时无法打开扫码登录，请重试")
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selectedTab", selectedTab.ordinal)
        outState.putString("searchQuery", searchQuery)
        super.onSaveInstanceState(outState)
    }

    private fun showStatus(msg: String, autoHideMs: Long = 4000) {
        if (cleanPlayback) return
        statusBar.text = msg
        statusBar.visibility = View.VISIBLE
        handler.postDelayed({ statusBar.visibility = View.GONE }, autoHideMs)
    }

    private fun inject(delayMs: Long) {
        handler.postDelayed({
            if (!::web.isInitialized) return@postDelayed
            web.evaluateJavascript(InjectedJs.SCRIPT, null)
        }, delayMs)
    }

    private fun setCleanPlayback(enabled: Boolean) {
        cleanPlayback = enabled
        navigation.visibility = if (enabled) View.GONE else View.VISIBLE
        statusBar.visibility = View.GONE
        if (enabled) content.requestFocus() else tabButtons.getValue(selectedTab).requestFocus()
        if (!enabled) hidePlaybackFeedback()
    }

    private fun hidePlaybackFeedback() {
        feedbackGeneration++
        feedbackUntil = 0
        handler.removeCallbacks(refreshPlaybackPanel)
        playbackPanel.visibility = View.GONE
    }

    private fun playbackAction(action: String) {
        if (selectedTab != Tab.RECOMMENDED) return
        feedbackUntil = android.os.SystemClock.uptimeMillis() + 2800
        handler.removeCallbacks(refreshPlaybackPanel)
        val generation = ++feedbackGeneration
        web.evaluateJavascript("window.__ksTv && window.__ksTv.$action") {
            if (generation == feedbackGeneration) readPlaybackFeedback()
        }
    }

    private fun readPlaybackFeedback() {
        val remaining = feedbackUntil - android.os.SystemClock.uptimeMillis()
        if (remaining <= 0) {
            hidePlaybackFeedback()
            return
        }
        val generation = feedbackGeneration
        web.evaluateJavascript("window.__ksTv && window.__ksTv.playbackState()") { raw ->
            if (generation != feedbackGeneration) return@evaluateJavascript
            val state = runCatching { JSONArray(raw) }.getOrNull()
            if (state == null) {
                playbackPanel.visibility = View.GONE
            } else {
                val current = state.optDouble(0, 0.0)
                val duration = state.optDouble(1, 0.0)
                val label = if (state.optBoolean(2)) "已暂停" else "播放中"
                playbackLabel.text = if (duration > 0) "$label  ${formatPlaybackTime(current)} / ${formatPlaybackTime(duration)}" else label
                playbackProgress.visibility = if (duration > 0) View.VISIBLE else View.GONE
                if (duration > 0) playbackProgress.progress = ((current / duration).coerceIn(0.0, 1.0) * 1000).toInt()
                playbackPanel.visibility = View.VISIBLE
            }
            handler.postDelayed(refreshPlaybackPanel, remaining.coerceAtMost(500))
        }
    }

    private fun formatPlaybackTime(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }

    private fun callJs(expr: String) {
        web.evaluateJavascript(expr, null)
    }

    /** 用真实触摸事件点击页面上的一个 CSS 坐标（WebView 会转成 isTrusted 的事件）。 */
    @Suppress("DEPRECATION")
    private fun tapCss(cssX: Float, cssY: Float) {
        val scale = web.scale
        val x = cssX * scale
        val y = cssY * scale
        val t = android.os.SystemClock.uptimeMillis()
        try {
            val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
            web.dispatchTouchEvent(down)
            down.recycle()
            val up = android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_UP, x, y, 0)
            web.dispatchTouchEvent(up)
            up.recycle()
            Log.i(TAG, "tapCss ($cssX,$cssY) scale=$scale -> ($x,$y)")
        } catch (e: Throwable) {
            Log.w(TAG, "tapCss failed", e)
        }
    }

    // ---------- 遥控器 ----------

    /** 先于 onKeyDown 拿到所有按键，用于确认事件到底有没有到达 App。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val buttons = tabButtons.values.toList() + loginButton
        val focusedIndex = buttons.indexOfFirst { it.hasFocus() }
        val key = event.keyCode
        if (focusedIndex >= 0 && key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val offset = if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        buttons.getOrNull(focusedIndex + offset)?.requestFocus()
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.repeatCount == 0) {
                            if (selectedTab == Tab.RECOMMENDED) setCleanPlayback(true)
                            else if (!web.requestFocus()) content.requestFocus()
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER -> if (event.repeatCount == 0) {
                        buttons[focusedIndex].performClick()
                    }
                }
            }
            return true
        }
        if (focusedIndex >= 0 && key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                buttons[focusedIndex].performClick()
            }
            return true
        }
        if (focusedIndex < 0 && key == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (cleanPlayback) setCleanPlayback(false)
                else tabButtons.getValue(selectedTab).requestFocus()
            }
            return true
        }
        if (cleanPlayback && event.repeatCount > 0 &&
            (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_DPAD_UP)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            val c = event.keyCode
            if (c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER ||
                c == KeyEvent.KEYCODE_NUMPAD_ENTER || c == KeyEvent.KEYCODE_MENU ||
                c == KeyEvent.KEYCODE_DPAD_DOWN || c == KeyEvent.KEYCODE_DPAD_UP
            ) {
                Log.i(TAG, "dispatchKey code=$c repeat=${event.repeatCount} long=${event.isLongPress}")
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (selectedTab != Tab.RECOMMENDED && keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                tabButtons.getValue(selectedTab).requestFocus()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_PAGE_DOWN -> {
            if (selectedTab != Tab.RECOMMENDED) return super.onKeyDown(keyCode, event)
            hidePlaybackFeedback()
            callJs("window.__ksTv && window.__ksTv.next()")
            true
        }
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_PAGE_UP -> {
            if (selectedTab != Tab.RECOMMENDED) return super.onKeyDown(keyCode, event)
            hidePlaybackFeedback()
            callJs("window.__ksTv && window.__ksTv.prev()")
            true
        }
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
            if (selectedTab != Tab.RECOMMENDED) return super.onKeyDown(keyCode, event)
            if (event?.repeatCount == 0) playbackAction("toggle()")
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            playbackAction("seek(5)")
            true
        }
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            playbackAction("seek(-5)")
            true
        }
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_M -> {
            event?.startTracking()
            if (loggedIn) {
                // 已登录：菜单键直接就是「换一批」，最高频的操作放最好按的键
                Log.i(TAG, "MENU -> refresh (logged in)")
                refreshFeed()
            } else {
                Log.i(TAG, "MENU -> login")
                if (cleanPlayback) setCleanPlayback(false)
                openLogin()
            }
            true
        }
        KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_PROG_RED,
        KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE -> {
            Log.i(TAG, "REFRESH_KEY code=$keyCode")
            refreshFeed()
            true
        }
        KeyEvent.KEYCODE_INFO -> {
            // 调试：把页面结构打到 logcat
            callJs("window.__ksTv && window.__ksTv.dump()")
            showStatus("已输出页面结构到日志")
            true
        }
        KeyEvent.KEYCODE_BACK -> {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastBackAt < 1800L) {
                finish()
            } else {
                lastBackAt = now
                showStatus("再按一次返回键退出")
            }
            true
        }
        else -> super.onKeyDown(keyCode, event)
        }
    }

    /** 换一批推荐：重新加载推荐流页面，让服务端重新下发一批内容。 */
    private fun refreshFeed() {
        hidePlaybackFeedback()
        if (selectedTab != Tab.RECOMMENDED) {
            web.reload()
            return
        }
        showStatus("正在换一批推荐…")
        hasVideo = false
        web.reload()
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_M -> {
            // 长按菜单 = 扫码登录（已登录则直接换一批）
            Log.i(TAG, "LONG MENU")
            if (loggedIn) {
                refreshFeed()
            } else {
                if (cleanPlayback) setCleanPlayback(false)
                openLogin()
            }
            true
        }
        else -> super.onKeyLongPress(keyCode, event)
    }

    // ---------- 桥回调 ----------

    override fun onVideoChanged(src: String, title: String, duration: Double) {
        hasVideo = true
        runOnUiThread {
            progress.visibility = View.GONE
        }
    }

    override fun onLoginState(loggedIn: Boolean, nickname: String) {
        this.loggedIn = loggedIn
        this.nickname = nickname
        if (loggedIn && nickname.isNotBlank()) {
            runOnUiThread { showStatus("已登录：$nickname", 2500) }
        }
    }

    // ---------- 生命周期 ----------

    override fun onPause() {
        super.onPause()
        hidePlaybackFeedback()
        web.onPause()
        callJs("document.querySelectorAll('video').forEach(v=>v.pause())")
        // 把登录态 cookie 落盘，下次启动仍是登录状态
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        goFullscreen()
        callJs("window.__ksTv && window.__ksTv.autoplay()")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }
}
