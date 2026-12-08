package com.kstv.player

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kstv.player.data.CatalogCard
import com.kstv.player.data.CatalogFavorites
import com.kstv.player.data.CatalogLogin
import com.kstv.player.data.CatalogPlaylist
import com.kstv.player.data.CatalogTelemetry
import com.kstv.player.data.LiveCatalog
import com.kstv.player.data.TvCatalog
import com.kstv.player.data.TvCatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.abs

class CatalogActivity : AppCompatActivity() {
    private enum class Tab(val label: String) { LIVE("直播"), RECOMMENDED("推荐"), MINE("我的") }

    private val repository by lazy { TvCatalogRepository(applicationContext, BuildConfig.CATALOG_URL) }
    private val adapter by lazy { CatalogCardAdapter(::openCard, ::showCardActions) }
    private val tabs = mutableMapOf<Tab, TextView>()
    private lateinit var grid: RecyclerView
    private lateinit var status: TextView
    private lateinit var sampleLabel: TextView
    private lateinit var accountButton: Button
    private var selected = Tab.RECOMMENDED
    private var catalog: TvCatalog? = null
    private var failed = false
    private var showingCache = false
    private var refreshing = false
    private var catalogLoad: Job? = null
    private var liveCatalog: LiveCatalog? = null
    private var liveLoad: Job? = null
    private var liveRefresh: Job? = null
    private var liveFailed = false
    private var autoRefresh: Job? = null
    private val favorites by lazy {
        CatalogFavorites(BuildConfig.CATALOG_URL, if (touchDevice) "phone" else "tv")
    }
    private val login by lazy { CatalogLogin(BuildConfig.CATALOG_URL) }
    private var account: String? = null
    private var savedCards = emptyList<CatalogCard>()
    private var favoritesLoaded = false
    private var favoritesFailed = false
    private val favoritesRefresh = Channel<Unit>(Channel.CONFLATED)
    private var favoritesJob: Job? = null
    private var loginDialog: AlertDialog? = null
    private var loginJob: Job? = null
    private var accountAction: Job? = null
    private val columns get() = if (resources.configuration.screenWidthDp < 720) 3 else 5
    private val touchDevice by lazy {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        uiMode != Configuration.UI_MODE_TYPE_TELEVISION &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var tabSwipe = false
    private lateinit var tabHeader: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = Tab.entries.firstOrNull { it.name == savedInstanceState?.getString("catalog_tab") }
            ?: if (savedInstanceState?.getBoolean("show_favorites") == true) Tab.MINE else Tab.RECOMMENDED
        setContentView(buildLayout())
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!touchDevice && currentFocus !in tabs.values) {
                    tabs.getValue(selected).requestFocus()
                } else if (selected != Tab.RECOMMENDED) {
                    selectTab(Tab.RECOMMENDED)
                    tabs.getValue(selected).requestFocus()
                } else {
                    finish()
                }
            }
        })
        render()
        if (!touchDevice) tabs.getValue(selected).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        CatalogTelemetry.flush(applicationContext, BuildConfig.CATALOG_URL)
        if (BuildConfig.CATALOG_URL.isNotBlank()) {
            favoritesJob = lifecycleScope.launch {
                while (true) {
                    try {
                        if (loginDialog == null && accountAction?.isActive != true &&
                            TvCatalogRepository.hasNetwork(this@CatalogActivity)) {
                            val current = login.status().account
                            if (loginDialog == null && accountAction?.isActive != true) {
                                updateAccount(current)
                                if (current != null) loadFavorites(current)
                            }
                        }
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        if (account != null && selected == Tab.MINE && !favoritesLoaded) {
                            favoritesFailed = true
                            render()
                        }
                    }
                    withTimeoutOrNull(15_000L) { favoritesRefresh.receive() }
                }
            }
        }
        if (catalog == null || (selected == Tab.RECOMMENDED && BuildConfig.CATALOG_URL.isNotBlank())) {
            loadCatalog()
        }
        if (selected == Tab.LIVE) loadLive()
        if (BuildConfig.CATALOG_URL.isNotBlank()) {
            autoRefresh = lifecycleScope.launch {
                while (true) {
                    delay(90_000)
                    if (selected == Tab.RECOMMENDED && focusedCardPosition() == RecyclerView.NO_POSITION) {
                        loadCatalog()
                    }
                }
            }
        }
    }

    override fun onPause() {
        autoRefresh?.cancel()
        favoritesJob?.cancel()
        loginDialog?.dismiss()
        catalogLoad?.cancel()
        liveLoad?.cancel()
        liveRefresh?.cancel()
        liveLoad = null
        catalogLoad = null
        refreshing = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("catalog_tab", selected.name)
        super.onSaveInstanceState(outState)
    }

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 19, 18))
            setPadding(dp(30), dp(12), dp(30), dp(12))
        }
        val header = FrameLayout(this)
        tabHeader = header
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER }
        for (tab in Tab.entries) {
            val button = text(tab.label, 18f).apply {
                id = View.generateViewId()
                gravity = Gravity.CENTER
                isFocusable = true
                setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener { selectTab(tab) }
                setOnFocusChangeListener { _, _ -> updateTabs() }
            }
            tabs[tab] = button
            button.minWidth = dp(72)
            nav.addView(button, LinearLayout.LayoutParams(-2, dp(38)).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
        }
        val navButtons = Tab.entries.map(tabs::getValue)
        navButtons.forEachIndexed { index, button ->
            button.nextFocusLeftId = navButtons[(index - 1).coerceAtLeast(0)].id
            button.nextFocusRightId = navButtons[(index + 1).coerceAtMost(navButtons.lastIndex)].id
        }
        header.addView(nav, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        sampleLabel = text("", 13f).apply { setTextColor(Color.rgb(172, 178, 175)) }
        if (touchDevice) sampleLabel.setOnClickListener { selectTab(Tab.RECOMMENDED) }
        if (!touchDevice) {
            header.addView(sampleLabel, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        }
        root.addView(header, LinearLayout.LayoutParams(-1, dp(58)))
        if (touchDevice) {
            root.addView(sampleLabel, LinearLayout.LayoutParams(-1, dp(30)))
        }
        accountButton = Button(this).apply {
            text = "退出登录"
            setOnClickListener { confirmLogout() }
        }
        root.addView(accountButton, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })

        val body = FrameLayout(this)
        grid = RecyclerView(this).apply {
            id = View.generateViewId()
            layoutManager = GridLayoutManager(this@CatalogActivity, columns)
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            adapter = this@CatalogActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, dp(6), 0, dp(12))
        }
        status = text("", 18f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener {
                when (selected) {
                    Tab.LIVE -> loadLive()
                    Tab.MINE -> if (account == null) showLogin() else favoritesRefresh.trySend(Unit)
                    Tab.RECOMMENDED -> if (failed) loadCatalog(explicit = true)
                }
            }
            isClickable = false
            setOnFocusChangeListener { _, focused -> background = rounded(if (focused) 0xff344039.toInt() else Color.TRANSPARENT, 14) }
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        body.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun selectTab(tab: Tab) {
        if (tab == Tab.MINE) favoritesRefresh.trySend(Unit)
        if (selected == tab) {
            if (tab == Tab.LIVE) loadLive()
            if (tab == Tab.RECOMMENDED && BuildConfig.CATALOG_URL.isNotBlank()) loadCatalog(explicit = true)
            return
        }
        selected = tab
        render()
        grid.scrollToPosition(0)
        if (tab == Tab.LIVE) loadLive()
        if (tab == Tab.RECOMMENDED && (failed || showingCache) && BuildConfig.CATALOG_URL.isNotBlank()) {
            loadCatalog(explicit = true)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU && event.repeatCount == 0) {
                if (selected == Tab.LIVE) {
                    loadLive()
                    return true
                }
                if (selected == Tab.RECOMMENDED && BuildConfig.CATALOG_URL.isNotBlank()) {
                    loadCatalog(explicit = true)
                    return true
                }
                val position = focusedCardPosition()
                val card = adapter.currentList.getOrNull(position)
                if (card != null) {
                    showCardActions(card)
                    return true
                }
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && (currentFocus in tabs.values || currentFocus == accountButton)) {
                val moved = if (accountButton.visibility == View.VISIBLE && currentFocus != accountButton) {
                    accountButton.requestFocus()
                } else if (status.visibility == View.VISIBLE) {
                    status.requestFocus()
                } else {
                    grid.getChildAt(0)?.requestFocus() == true
                }
                if (moved) return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                val position = currentFocus?.let(grid::findContainingViewHolder)?.bindingAdapterPosition ?: -1
                if (accountButton.visibility == View.VISIBLE && (currentFocus == status || position in 0 until columns)) {
                    accountButton.requestFocus()
                    return true
                }
                if (currentFocus == accountButton || currentFocus == status || position in 0 until columns) {
                    tabs.getValue(selected).requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun focusedCardPosition(): Int =
        currentFocus?.let(grid::findContainingViewHolder)?.bindingAdapterPosition ?: RecyclerView.NO_POSITION

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!touchDevice) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
                tabSwipe = event.y <= tabHeader.bottom ||
                    event.x <= dp(24) || event.x >= window.decorView.width - dp(24)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tabSwipe = false
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (tabSwipe) {
                val deltaY = event.y - touchStartY
                if (abs(deltaY) >= dp(52) && abs(deltaY) > abs(event.x - touchStartX)) {
                    val canceled = MotionEvent.obtain(event)
                    canceled.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(canceled)
                    canceled.recycle()
                    tabSwipe = false
                    val step = if (deltaY < 0) 1 else -1
                    Tab.entries.getOrNull(selected.ordinal + step)?.let(::selectTab)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun loadCatalog(explicit: Boolean = false) {
        if (catalogLoad?.isActive == true) {
            if (!explicit) return
            catalogLoad?.cancel()
        }
        failed = false
        refreshing = true
        render()
        catalogLoad = lifecycleScope.launch {
            try {
                catalog = repository.load()
                showingCache = false
                val loaded = catalog
                if (BuildConfig.DEBUG && loaded != null) {
                    Log.i("CatalogRefresh", "cursor=${loaded.cursor} ids=${loaded.recommended.joinToString(",") { it.id }}")
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                failed = true
                try {
                    val cached = repository.loadCached()
                    showingCache = cached != null
                    catalog = cached ?: repository.loadSample()
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    // Leave the retry control available even if the bundled asset cannot be read.
                }
            }
            refreshing = false
            if (touchDevice && selected == Tab.RECOMMENDED) grid.scrollToPosition(0)
            render(focusCardAt = if (!failed && !touchDevice && selected == Tab.RECOMMENDED) 0 else null)
        }
    }

    private fun loadLive() {
        if (liveLoad?.isActive == true) return
        liveRefresh?.cancel()
        liveRefresh = lifecycleScope.launch {
            delay(60_000)
            if (selected == Tab.LIVE) loadLive()
        }
        liveFailed = false
        if (selected == Tab.LIVE && liveCatalog == null) render()
        liveLoad = lifecycleScope.launch {
            try {
                liveCatalog = repository.loadLive()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                liveFailed = true
            }
            if (selected == Tab.LIVE) {
                val position = focusedCardPosition()
                val focused = adapter.currentList.getOrNull(position)
                val restoreFocus = focused != null && liveCatalog?.rooms.orEmpty().none { it.id == focused.id }
                render(focusCardAt = position.takeIf { restoreFocus })
            }
        }
    }

    private fun render(focusCardAt: Int? = null) {
        updateTabs()
        val current = catalog
        val cards = when (selected) {
            Tab.LIVE -> liveCatalog?.rooms.orEmpty()
            Tab.RECOMMENDED -> current?.recommended.orEmpty()
            Tab.MINE -> if (account != null) {
                val available = current?.recommended.orEmpty().associateBy { it.id }
                savedCards.map { saved ->
                    available[saved.id]?.copy(title = saved.title, coverUrl = saved.coverUrl ?: available[saved.id]?.coverUrl)
                        ?: saved
                }
            } else emptyList()
        }
        accountButton.visibility = if (selected == Tab.MINE && account != null) View.VISIBLE else View.GONE
        sampleLabel.text = when {
            selected == Tab.LIVE -> when (liveCatalog?.personalized) {
                true -> "为你推荐"
                false -> "热门直播"
                null -> ""
            }
            current == null || selected == Tab.MINE -> ""
            refreshing -> "正在刷新…"
            showingCache && touchDevice -> "离线目录 · 点推荐重试"
            showingCache -> "离线目录 · 回到推荐标签按确认重试"
            failed && current.sample && selected == Tab.RECOMMENDED ->
                if (touchDevice) "内置样本 · 点推荐重试" else "内置样本 · 回到推荐标签按确认重试"
            current.sample && selected == Tab.RECOMMENDED -> "内置样本 · 链接可能过期"
            current.sample -> ""
            failed -> "刷新失败 · 保留上次列表"
            touchDevice -> "在顶部上下滑动切换栏目"
            selected == Tab.RECOMMENDED -> "${cards.size} 条视频 · 菜单键刷新"
            else -> ""
        }
        sampleLabel.visibility = if (sampleLabel.text.isEmpty()) View.GONE else View.VISIBLE
        if (touchDevice) {
            sampleLabel.gravity = if (selected == Tab.LIVE) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER
            sampleLabel.isClickable = selected == Tab.RECOMMENDED && (showingCache || failed)
        }
        grid.visibility = if (cards.isEmpty()) View.GONE else View.VISIBLE
        status.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
        val canRetry = when (selected) {
            Tab.LIVE -> liveFailed || liveCatalog?.rooms?.isEmpty() == true
            Tab.MINE -> account == null || favoritesFailed
            Tab.RECOMMENDED -> failed
        }
        status.isClickable = canRetry
        status.isFocusable = true
        if (!touchDevice) {
            status.background = rounded(
                if (status.hasFocus()) 0xff344039.toInt() else if (selected == Tab.MINE && account == null) 0xff26302a.toInt() else Color.TRANSPARENT,
                14
            )
        } else {
            status.background = rounded(if (selected == Tab.MINE && account == null) 0xff26302a.toInt() else Color.TRANSPARENT, 14)
        }
        status.text = when {
            selected == Tab.LIVE && liveFailed -> "直播列表加载失败，按确认重试"
            selected == Tab.LIVE && liveCatalog == null -> "正在加载直播…"
            selected == Tab.LIVE -> "暂无可播放的直播，按确认刷新"
            selected == Tab.MINE && account == null -> "扫码登录"
            selected == Tab.MINE && favoritesFailed -> "收藏加载失败，按确认重试"
            selected == Tab.MINE && !favoritesLoaded -> "正在加载收藏…"
            selected == Tab.MINE -> "暂无收藏"
            failed -> "加载失败，按确认重试"
            current == null -> "正在加载…"
            else -> "暂无可播放的推荐视频"
        }
        val currentTab = selected
        adapter.submitList(cards) {
            if (focusCardAt != null && selected == currentTab) {
                if (cards.isEmpty()) {
                    status.requestFocus()
                } else {
                    val next = focusCardAt.coerceAtMost(cards.lastIndex)
                    grid.scrollToPosition(next)
                    grid.doOnPreDraw {
                        if (selected == currentTab) {
                            val card = grid.findViewHolderForAdapterPosition(next)?.itemView
                            if (card?.requestFocus() != true) tabs.getValue(selected).requestFocus()
                        }
                    }
                }
            }
        }
    }

    private fun updateTabs() {
        for ((tab, button) in tabs) {
            val active = selected == tab
            val tint = if (active) Color.WHITE else if (button.hasFocus()) 0xff343d38.toInt() else Color.TRANSPARENT
            button.background = rounded(tint, 36).apply {
                if (button.hasFocus()) setStroke(dp(2), 0xffd5dfd9.toInt())
            }
            button.isSelected = active
            button.setTextColor(if (active) 0xff141917.toInt() else 0xffafb8b3.toInt())
        }
    }

    private fun openCard(card: CatalogCard) {
        if (!TvCatalogRepository.hasNetwork(this)) {
            AlertDialog.Builder(this)
                .setMessage("离线不可播放，请连网后重试")
                .setPositiveButton("确定", null)
                .show()
            return
        }
        if (!canPlay(card)) {
            showCardActions(card)
            return
        }
        val queue = adapter.currentList.filter(::canPlay)
        val index = queue.indexOfFirst { it.id == card.id }
        val saved = runCatching { CatalogPlaylist.save(this, if (index >= 0) queue else listOf(card)) }
        if (saved.isFailure) {
            AlertDialog.Builder(this).setMessage("无法打开播放列表，请重试")
                .setPositiveButton("确定", null).show()
            return
        }
        startActivity(Intent(this, CatalogPlayerActivity::class.java)
            .putExtra(CatalogPlayerActivity.QUEUE_INDEX, index.coerceAtLeast(0)))
    }

    private fun canPlay(card: CatalogCard): Boolean = card.streamUrls.isNotEmpty() ||
        (BuildConfig.CATALOG_URL.isNotBlank() && CatalogTelemetry.photoId(card.id) != null)

    private fun showCardActions(card: CatalogCard) {
        if (card.live) return
        val saved = savedCards.any { it.id == card.id }
        val dialog = AlertDialog.Builder(this)
            .setTitle(card.title)
            .setNegativeButton("返回", null)
            .setNeutralButton(if (saved) "取消收藏" else "收藏") { _, _ ->
                changeFavorite(card, !saved)
            }
        if (!canPlay(card)) {
            dialog.setMessage("暂无可用播放地址")
        } else {
            dialog.setPositiveButton("播放") { _, _ -> openCard(card) }
        }
        dialog.show()
    }

    private fun updateAccount(current: String?) {
        if (current == account) return
        account = current
        liveCatalog = null
        liveLoad?.cancel()
        liveLoad = null
        if (selected == Tab.LIVE) loadLive()
        savedCards = emptyList()
        favoritesLoaded = false
        favoritesFailed = false
        if (selected == Tab.MINE) render()
    }

    private suspend fun loadFavorites(current: String) {
        val cards = favorites.load()
        if (account != current) return
        val redraw = cards != savedCards || !favoritesLoaded || favoritesFailed
        savedCards = cards
        favoritesLoaded = true
        favoritesFailed = false
        if (redraw && selected == Tab.MINE) render()
    }

    private fun showLogin() {
        if (loginDialog != null || accountAction?.isActive == true) return
        val qr = ImageView(this).apply {
            contentDescription = "快手登录二维码"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val message = text("正在获取二维码…", 16f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(qr, LinearLayout.LayoutParams(dp(224), dp(224)))
            addView(message, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(this).setTitle("用手机快手扫码登录")
            .setView(content).setNegativeButton("返回", null).create()
        loginDialog = dialog
        dialog.setOnDismissListener {
            loginJob?.cancel()
            loginJob = null
            loginDialog = null
            favoritesRefresh.trySend(Unit)
            if (!touchDevice) status.requestFocus()
        }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        loginJob = lifecycleScope.launch {
            try {
                val existing = login.status().account
                if (existing != null) {
                    completeLogin(existing, dialog)
                    return@launch
                }
                val expires = login.start()
                message.text = "请用手机快手扫码 · 剩余 ${expires} 秒"
                val images = launch {
                    while (true) {
                        try {
                            qr.setImageBitmap(login.qr())
                        } catch (canceled: CancellationException) {
                            throw canceled
                        } catch (_: Exception) {
                            qr.setImageDrawable(null)
                        }
                        delay(3_000L)
                    }
                }
                while (true) {
                    val state = try {
                        login.status()
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        message.text = "连接中断，正在重试…"
                        delay(2_000L)
                        continue
                    }
                    if (state.account != null) {
                        images.cancel()
                        completeLogin(state.account, dialog)
                        return@launch
                    }
                    message.text = "请用手机快手扫码 · 剩余 ${state.remainSec} 秒"
                    delay(2_000L)
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                message.text = "暂时无法获取二维码，请返回后重试"
            }
        }
    }

    private fun completeLogin(current: String, dialog: AlertDialog) {
        selected = Tab.MINE
        updateAccount(current)
        dialog.dismiss()
    }

    private fun changeFavorite(card: CatalogCard, saved: Boolean) {
        val current = account
        if (current == null) {
            AlertDialog.Builder(this).setMessage("请先扫码登录")
                .setPositiveButton("扫码登录") { _, _ -> selectTab(Tab.MINE); showLogin() }
                .setNegativeButton("返回", null).show()
            return
        }
        if (accountAction?.isActive == true) return
        accountAction = lifecycleScope.launch {
            try {
                val verified = login.status().account
                if (verified != current) {
                    updateAccount(verified)
                    Toast.makeText(this@CatalogActivity, "登录状态已变更，请重试", Toast.LENGTH_SHORT).show()
                } else {
                    favorites.set(card, saved)
                    favoritesRefresh.trySend(Unit)
                    loadFavorites(current)
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                Toast.makeText(this@CatalogActivity, "收藏操作失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmLogout() {
        if (accountAction?.isActive == true) return
        AlertDialog.Builder(this).setTitle("退出登录")
            .setMessage("退出当前快手账号？")
            .setNegativeButton("取消", null)
            .setPositiveButton("退出登录") { _, _ ->
                accountAction = lifecycleScope.launch {
                    try {
                        login.logout()
                        updateAccount(null)
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        Toast.makeText(this@CatalogActivity, "退出失败，请重试", Toast.LENGTH_SHORT).show()
                    }
                }
            }.show()
    }

    private fun text(label: String, size: Float) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(Color.WHITE)
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private inner class CatalogCardAdapter(
        private val onOpen: (CatalogCard) -> Unit,
        private val onActions: (CatalogCard) -> Unit
    ) :
        androidx.recyclerview.widget.ListAdapter<CatalogCard, CatalogCardView>(
            object : androidx.recyclerview.widget.DiffUtil.ItemCallback<CatalogCard>() {
                override fun areItemsTheSame(old: CatalogCard, new: CatalogCard) = old.id == new.id
                override fun areContentsTheSame(old: CatalogCard, new: CatalogCard) = old == new
            }
        ) {
        private val covers = CatalogCovers()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CatalogCardView = CatalogCardView(
            (parent.width - parent.paddingLeft - parent.paddingRight) / columns - dp(16), onOpen, onActions
        )

        override fun onBindViewHolder(holder: CatalogCardView, position: Int) = holder.bind(getItem(position), covers)

        override fun onViewRecycled(holder: CatalogCardView) {
            holder.clearCover()
        }
    }

    private inner class CatalogCardView(
        width: Int, onOpen: (CatalogCard) -> Unit, onActions: (CatalogCard) -> Unit,
        val container: LinearLayout = LinearLayout(this@CatalogActivity)
    ) : RecyclerView.ViewHolder(container) {
        private val cover = FrameLayout(this@CatalogActivity)
        private val image = android.widget.ImageView(this@CatalogActivity)
        private val badge = text("", 12f)
        private val title = text("", 15f)
        private val liveDetails = text("", 12f).apply { setTextColor(0xffafb8b3.toInt()) }
        private var coverJob: kotlinx.coroutines.Job? = null
        private var card: CatalogCard? = null

        init {
            container.orientation = LinearLayout.VERTICAL
            container.isFocusable = true
            container.layoutParams = RecyclerView.LayoutParams(-1, -2)
            container.setPadding(dp(8), dp(4), dp(8), dp(14))
            cover.clipToOutline = true
            image.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            cover.addView(image, FrameLayout.LayoutParams(-1, -1))
            badge.gravity = Gravity.CENTER
            badge.setPadding(dp(5), dp(2), dp(5), dp(2))
            badge.background = rounded(0xd9141917.toInt(), 4)
            cover.addView(badge, FrameLayout.LayoutParams(-2, -2))
            container.addView(cover, LinearLayout.LayoutParams(-1, (width.coerceAtLeast(dp(80)) * 9) / 16))
            title.maxLines = 1
            title.setPadding(0, dp(7), 0, 0)
            container.addView(title, LinearLayout.LayoutParams(-1, -2))
            liveDetails.maxLines = 1
            liveDetails.setPadding(0, dp(3), 0, 0)
            container.addView(liveDetails, LinearLayout.LayoutParams(-1, -2))
            container.setOnClickListener { card?.let(onOpen) }
            container.setOnLongClickListener {
                card?.let(onActions)
                true
            }
            container.setOnFocusChangeListener { _, focus ->
                container.background = rounded(if (focus) 0xff313b36.toInt() else Color.TRANSPARENT, 13)
                title.setTextColor(if (focus) Color.WHITE else 0xffbec6c1.toInt())
            }
            title.setTextColor(0xffbec6c1.toInt())
        }

        fun bind(item: CatalogCard, covers: CatalogCovers) {
            card = item
            clearCover()
            title.text = item.title
            val metadata = listOfNotNull(
                item.author,
                item.watching?.let { "${String.format(Locale.CHINA, "%,d", it)} 人在线" }
            ).joinToString(" · ")
            liveDetails.text = metadata
            liveDetails.visibility = if (item.live && metadata.isNotEmpty()) View.VISIBLE else View.GONE
            container.contentDescription = if (item.live) listOf("直播中", item.title, metadata).filter { it.isNotBlank() }.joinToString("，") else item.title
            val shade = listOf(0xff2c4541, 0xff4c3b34, 0xff3a4056, 0xff4d3c50, 0xff344d3a)
            cover.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(shade[item.id.hashCode().mod(shade.size)].toInt(), 0xff1b2420.toInt())
            ).apply { cornerRadius = dp(9).toFloat() }
            badge.text = if (item.live) "直播中" else duration(item.durationMs)
            badge.layoutParams = FrameLayout.LayoutParams(
                -2, -2, Gravity.END or (if (item.live) Gravity.TOP else Gravity.BOTTOM)
            ).apply {
                setMargins(0, dp(6), 0, dp(6))
                marginEnd = dp(6)
            }
            badge.background = rounded(if (item.live) 0xffb52b3b.toInt() else 0xd9141917.toInt(), 4)
            badge.visibility = if (badge.text.isEmpty()) View.GONE else View.VISIBLE
            item.coverUrl?.let { url ->
                coverJob = lifecycleScope.launch {
                    covers.load(url)?.let(image::setImageBitmap)
                }
            }
        }

        fun clearCover() {
            coverJob?.cancel()
            image.setImageDrawable(null)
        }

        private fun duration(ms: Long): String {
            if (ms == 0L) return ""
            val seconds = ms / 1000
            return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        }
    }

}
