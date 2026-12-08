package com.kstv.player

import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import android.util.Log
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.kstv.player.data.TvCatalogRepository
import com.kstv.player.data.CatalogTelemetry
import com.kstv.player.data.CatalogCard
import com.kstv.player.data.CatalogPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class CatalogPlayerActivity : AppCompatActivity() {
    private lateinit var surface: PlayerView
    private lateinit var nextTitle: TextView
    private lateinit var liveStats: TextView
    private lateinit var commentScroll: ScrollView
    private lateinit var commentText: TextView
    private var roomJob: Job? = null
    private var player: ExoPlayer? = null
    private var errorDialog: AlertDialog? = null
    private var positionMs = 0L
    private var autoplay = true
    private var streamIndex = 0
    private lateinit var queue: List<CatalogCard>
    private var streams = emptyList<String>()
    private var queueIndex = 0
    private var skipDirection = 1
    private var switching = false
    private var resolving = false
    private var touchX = 0f
    private var touchY = 0f
    private var trackingSwipe = false
    private val repository by lazy { TvCatalogRepository(applicationContext, BuildConfig.CATALOG_URL) }
    private var renewJob: Job? = null
    private var liveTimeout: Job? = null
    private val unavailableLiveRooms = mutableSetOf<Int>()
    private data class CachedStreams(val urls: List<String>, val expiresAt: Long)
    private val resolvedStreams = mutableMapOf<Int, CachedStreams>()
    private val pendingResolves = mutableMapOf<Int, Deferred<List<String>>>()
    private var waitingForRecovery: String? = null
    private var recoveryAttempted = false
    private var startupReported = false
    private var startedAt = 0L
    private val cardId get() = queue[queueIndex].id
    private val photoId get() = CatalogTelemetry.photoId(cardId)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        positionMs = savedInstanceState?.getLong("position") ?: 0L
        autoplay = savedInstanceState?.getBoolean("autoplay") ?: true
        queue = runCatching { CatalogPlaylist.load(this) }.getOrDefault(emptyList())
        queueIndex = savedInstanceState?.getInt(QUEUE_INDEX) ?: intent.getIntExtra(QUEUE_INDEX, 0)
        if (queueIndex !in queue.indices) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        surface = PlayerView(this).apply {
            useController = true
            isFocusable = true
            controllerShowTimeoutMs = 5_000
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        }
        surface.setShowPreviousButton(false)
        surface.setShowNextButton(false)
        nextTitle = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        liveStats = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(3), 0, 0)
        }
        val playbackInfo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setBackgroundColor(0xb3000000.toInt())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(nextTitle)
            addView(liveStats)
        }
        commentText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val commentHeight = dp((resources.configuration.screenHeightDp / 3).coerceIn(64, 200))
        commentScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = minOf(commentHeight, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
            }
        }.apply {
            addView(commentText)
            isFocusable = true
        }
        setContentView(FrameLayout(this).apply {
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(playbackInfo, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                setMargins(dp(24), dp(24), dp(24), 0)
            })
            val commentWidth = dp((resources.configuration.screenWidthDp / 3).coerceIn(120, 320))
            addView(commentScroll, FrameLayout.LayoutParams(commentWidth, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(24), dp(64))
            })
        })
        updateNextTitle()
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        player = ExoPlayer.Builder(this).build().apply {
            surface.player = this
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (resolving || currentMediaItem?.mediaId != cardId) return
                    liveTimeout?.cancel()
                    reportStartup(true)
                    val next = queueIndex + 1
                    if (!queue[queueIndex].live && next in queue.indices &&
                        cachedStreams(next).isEmpty() && pendingResolves[next] == null) {
                        preResolve(next)
                    }
                    if (BuildConfig.DEBUG) {
                        Log.i("CatalogPlayback", "First frame $cardId route=$streamIndex")
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && !resolving && currentMediaItem?.mediaId == cardId) {
                        if (queue[queueIndex].live) {
                            advanceLiveRoom("ended")
                            return
                        } else if (!switchCard(1)) {
                            nextTitle.text = "列表已播完"
                        }
                    }
                    if (queue[queueIndex].live && startupReported && currentMediaItem?.mediaId == cardId) {
                        if (playbackState == Player.STATE_READY) liveTimeout?.cancel()
                        if (playbackState == Player.STATE_BUFFERING) armLiveTimeout("live_buffer_timeout")
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (resolving || !queue[queueIndex].live || currentMediaItem?.mediaId != cardId) return
                    if (!playWhenReady) {
                        liveTimeout?.cancel()
                    } else if (!startupReported) {
                        armLiveTimeout("live_start_timeout")
                    } else if (playbackState == Player.STATE_BUFFERING) {
                        armLiveTimeout("live_buffer_timeout")
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (resolving || isFinishing || errorDialog?.isShowing == true) return
                    val active = player ?: return
                    positionMs = if (active.isCurrentMediaItemLive) 0L else active.currentPosition
                    autoplay = active.playWhenReady
                    val httpCode = generateSequence<Throwable>(error) { it.cause }
                        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.responseCode
                    val reason = "player_${error.errorCode}" + (httpCode?.let { "_http_$it" } ?: "")
                    report("play_error", false, reason)
                    if (tryAlternateStream(active, reason)) return
                    if (!recoveryAttempted && photoId != null && BuildConfig.CATALOG_URL.isNotBlank()) {
                        recoveryAttempted = true
                        report("play_retry", true, "auto_resolve_$reason")
                        waitingForRecovery = reason
                        resolving = true
                        if (renewJob?.isActive != true) resolveAndOpen(active)
                        return
                    }
                    handleCardFailure(reason)
                }
            })
        }
        player?.let { startPlayback(it) }
        surface.post {
            surface.requestFocus()
            surface.showController()
        }
    }

    override fun onResume() {
        super.onResume()
        if (player != null && !isFinishing) trackLiveRoom()
    }

    override fun onPause() {
        roomJob?.cancel()
        roomJob = null
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (errorDialog?.isShowing != true && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                switchCard(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.x
                touchY = event.y
                trackingSwipe = true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> trackingSwipe = false
            MotionEvent.ACTION_UP -> if (trackingSwipe) {
                trackingSwipe = false
                val dx = event.x - touchX
                if (abs(dx) > dp(64) && abs(dx) > 1.5f * abs(event.y - touchY)) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    switchCard(if (dx < 0) 1 else -1)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun switchCard(direction: Int): Boolean {
        skipDirection = direction
        return moveToAdjacentCard()
    }

    private fun moveToAdjacentCard(): Boolean {
        val active = player ?: return false
        val destination = queueIndex + skipDirection
        if (destination !in queue.indices) return false
        moveToCard(active, destination)
        return true
    }

    private fun moveToCard(active: ExoPlayer, destination: Int) {
        liveTimeout?.cancel()
        renewJob?.cancel()
        renewJob = null
        resolving = true
        active.stop()
        active.clearMediaItems()
        queueIndex = destination
        val obsolete = pendingResolves.keys.filter { abs(it - destination) > 1 }
        for (index in obsolete) pendingResolves.remove(index)?.cancel()
        positionMs = 0
        autoplay = true
        switching = true
        updateNextTitle()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) trackLiveRoom()
        startPlayback(active)
    }

    private fun advanceLiveRoom(reason: String) {
        val active = player ?: return
        liveTimeout?.cancel()
        unavailableLiveRooms.add(queueIndex)
        val destination = (1 until queue.size).asSequence()
            .map { (queueIndex + it) % queue.size }
            .firstOrNull { it !in unavailableLiveRooms }
        if (BuildConfig.DEBUG) {
            Log.i("CatalogPlayback", "Live skip card=$cardId reason=$reason next=${destination?.let { queue[it].id }}")
        }
        if (destination == null) {
            Toast.makeText(this, "列表中的直播暂不可播放，正在刷新", Toast.LENGTH_SHORT).show()
            finish()
        } else {
            moveToCard(active, destination)
        }
    }

    private fun armLiveTimeout(reason: String) {
        liveTimeout?.cancel()
        liveTimeout = lifecycleScope.launch {
            delay(12_000)
            val active = player ?: return@launch
            if (isFinishing || !active.playWhenReady) return@launch
            if (!tryAlternateStream(active, reason)) handleCardFailure(reason)
        }
    }

    private fun tryAlternateStream(active: ExoPlayer, reason: String): Boolean {
        if (streamIndex >= streams.lastIndex) return false
        report("play_retry", true, "alternate_$reason")
        streamIndex++
        openStream(active)
        return true
    }

    private fun updateNextTitle() {
        val card = queue[queueIndex]
        liveStats.visibility = if (card.live) View.VISIBLE else View.GONE
        commentScroll.visibility = liveStats.visibility
        nextTitle.text = if (card.live) {
            "直播中 · ${card.title}"
        } else {
            queue.getOrNull(queueIndex + 1)?.let { "下一条：《${it.title}》" } ?: "当前为最后一条"
        }
    }

    private fun trackLiveRoom() {
        roomJob?.cancel()
        val card = queue[queueIndex]
        if (!card.live) return
        showLiveStats(card.watching, null, loading = true)
        commentText.text = "正在连接弹幕…"
        commentScroll.scrollTo(0, 0)
        roomJob = lifecycleScope.launch {
            val messages = ArrayDeque<String>()
            var watching = card.watching
            var likes: String? = null
            while (true) {
                try {
                    repository.liveRoomEvents(card).collect { event ->
                        when (event.optString("kind")) {
                            "ready" -> {
                                if (messages.isEmpty()) commentText.text = "暂无弹幕，等观众发言…"
                                showLiveStats(watching, likes)
                            }
                            "stat" -> {
                                watching = event.optLong("watching", -1).takeIf { it >= 0 } ?: watching
                                likes = (event.opt("likes") as? String)?.takeIf { it.isNotBlank() } ?: likes
                                showLiveStats(watching, likes)
                                if (BuildConfig.DEBUG) {
                                    Log.i("CatalogPlayback", "Live stat ${card.id} watching=$watching likes=$likes")
                                }
                            }
                            "comment" -> {
                                val text = (event.opt("text") as? String)?.trim().orEmpty()
                                if (text.isBlank()) return@collect
                                val user = (event.opt("user") as? String).orEmpty()
                                messages.addLast(if (user.isBlank()) text else "$user  $text")
                                if (messages.size > 20) messages.removeFirst()
                                commentText.text = messages.joinToString("\n")
                                commentScroll.post {
                                    if (cardId == card.id) commentScroll.scrollTo(0, commentText.height)
                                }
                                if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "Live comment ${card.id}")
                            }
                            "error" -> if (messages.isEmpty()) commentText.text = "弹幕暂不可用"
                        }
                    }
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "Live events unavailable ${card.id}")
                }
                if (messages.isEmpty()) commentText.text = "弹幕重连中…"
                showLiveStats(watching, likes)
                delay(3_000)
            }
        }
    }

    private fun showLiveStats(watching: Long?, likes: String?, loading: Boolean = false) {
        val online = watching?.let { String.format(Locale.CHINA, "%,d", it) } ?: "—"
        liveStats.text = "在线 $online · 点赞 ${likes ?: "—"}" + if (loading) " · 获取中…" else ""
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun startPlayback(active: ExoPlayer) {
        recoveryAttempted = false
        waitingForRecovery = null
        startupReported = false
        startedAt = SystemClock.elapsedRealtime()
        if (queue[queueIndex].live) {
            setStreams(active, emptyList(), "live")
            return
        }
        if (switching) {
            val cached = cachedStreams(queueIndex)
            val directory = queue[queueIndex].streamUrls
            if (cached.isNotEmpty() || directory.isNotEmpty()) {
                setStreams(active, cached, if (cached.isNotEmpty()) "prefetch" else "directory")
                if (cached.isNotEmpty()) return
            }
        }
        resolveAndOpen(active)
    }

    private fun cachedStreams(index: Int): List<String> =
        resolvedStreams[index]?.takeIf { it.expiresAt > SystemClock.elapsedRealtime() }?.urls.orEmpty()

    private fun preResolve(index: Int): Deferred<List<String>> =
        pendingResolves[index] ?: lifecycleScope.async {
            val result = try {
                val id = queue[index].id
                if (BuildConfig.CATALOG_URL.isBlank() || CatalogTelemetry.photoId(id) == null) emptyList()
                else repository.renewStreams(id)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                emptyList()
            }
            if (result.isNotEmpty()) {
                resolvedStreams[index] = CachedStreams(result, SystemClock.elapsedRealtime() + 60_000L)
            }
            result
        }.also { job ->
            pendingResolves[index] = job
            job.invokeOnCompletion {
                if (pendingResolves[index] === job) pendingResolves.remove(index)
            }
        }

    private fun resolveAndOpen(active: ExoPlayer) {
        val index = queueIndex
        val playingDirectory = switching && !resolving && active.currentMediaItem?.mediaId == cardId
        resolving = !playingDirectory
        val request = preResolve(index)
        renewJob = lifecycleScope.launch {
            val renewed = request.await()
            if (player !== active || queueIndex != index || isFinishing) return@launch
            val recoveryReason = waitingForRecovery
            waitingForRecovery = null
            if (recoveryReason != null && renewed.isEmpty()) {
                handleCardFailure("recovery_resolve_failed_$recoveryReason")
                return@launch
            }
            if (playingDirectory && recoveryReason == null) {
                if (renewed.isEmpty() || renewed.first() == streams.getOrNull(streamIndex)) return@launch
                positionMs = active.currentPosition
                autoplay = active.playWhenReady
            }
            if (renewed.isEmpty() && queue[index].streamUrls.isEmpty()) {
                handleCardFailure("no_streams")
                return@launch
            }
            setStreams(active, renewed, if (renewed.isNotEmpty()) "resolve" else "directory_fallback")
        }
    }

    private fun setStreams(active: ExoPlayer, fresh: List<String>, source: String) {
        resolving = false
        streams = (fresh + queue[queueIndex].streamUrls).distinct()
        streamIndex = 0
        if (BuildConfig.DEBUG) Log.i("CatalogPlayback", "Open card=$cardId source=$source")
        openStream(active)
    }

    private fun reportStartup(ok: Boolean, reason: String? = null) {
        if (startupReported) return
        startupReported = true
        report("play_start", ok, reason)
    }

    private fun report(event: String, ok: Boolean, reason: String?) {
        CatalogTelemetry.report(applicationContext, BuildConfig.CATALOG_URL, event, photoId, ok, startedAt, reason)
    }

    private fun handleCardFailure(reason: String) {
        reportStartup(false, reason)
        report("play_failed", false, reason)
        if (queue[queueIndex].live) {
            advanceLiveRoom(reason)
            return
        }
        resolvedStreams.remove(queueIndex)
        if (moveToAdjacentCard()) return
        if (switching) {
            nextTitle.text = "当前方向没有更多可播放的视频"
            return
        }
        errorDialog = AlertDialog.Builder(this)
            .setTitle("视频暂时无法播放")
            .setPositiveButton("重试") { _, _ ->
                errorDialog = null
                report("play_retry", true, "manual_$reason")
                streamIndex = 0
                autoplay = true
                switching = false
                player?.let { startPlayback(it) }
            }
            .setNegativeButton("返回列表") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun openStream(active: ExoPlayer) {
        val uri = Uri.parse(streams[streamIndex])
        val item = MediaItem.Builder().setMediaId(cardId).setUri(uri).build()
        val card = queue[queueIndex]
        val dataSource = DefaultHttpDataSource.Factory()
        if (card.live) {
            when (card.streamKind) {
                "flv" -> active.setMediaSource(ProgressiveMediaSource.Factory(dataSource).createMediaSource(item))
                "hls" -> active.setMediaSource(HlsMediaSource.Factory(dataSource).createMediaSource(item))
                else -> active.setMediaItem(item)
            }
        } else if (uri.path?.endsWith(".m3u8", ignoreCase = true) == true) {
            active.setMediaSource(HlsMediaSource.Factory(dataSource).createMediaSource(item), positionMs)
        } else {
            active.setMediaItem(item, positionMs)
        }
        active.playWhenReady = autoplay
        if (card.live && autoplay) armLiveTimeout("live_start_timeout")
        active.prepare()
    }

    override fun onStop() {
        liveTimeout?.cancel()
        renewJob?.cancel()
        renewJob = null
        val requests = pendingResolves.values.toList()
        pendingResolves.clear()
        requests.forEach { it.cancel() }
        player?.let {
            if (it.currentMediaItem != null) {
                positionMs = if (it.isCurrentMediaItemLive) 0L else it.currentPosition
                autoplay = it.playWhenReady
            }
        }
        errorDialog?.dismiss()
        errorDialog = null
        if (::surface.isInitialized) surface.player = null
        player?.release()
        player = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val active = player
        outState.putLong("position", if (active?.isCurrentMediaItemLive == true) 0 else active?.currentPosition ?: positionMs)
        outState.putBoolean("autoplay", active?.playWhenReady ?: autoplay)
        outState.putInt(QUEUE_INDEX, queueIndex)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val QUEUE_INDEX = "catalog_queue_index"
    }
}
