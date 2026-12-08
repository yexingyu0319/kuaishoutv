package com.kstv.player

import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.kstv.player.data.KsApi
import com.kstv.player.data.Photo
import com.kstv.player.data.Topic
import com.kstv.player.ui.Views
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 全屏短视频流。
 * 遥控器：上下 = 上一个/下一个视频，左右 = 切换话题，确认 = 暂停/播放，返回 = 退出。
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TOPIC_INDEX = "topic_index"
        const val EXTRA_PHOTO_IDS = "photo_ids"
    }

    private data class FlowItem(val photoId: String, val topicName: String, val topicIndex: Int)

    private lateinit var playerView: PlayerView
    private lateinit var player: ExoPlayer
    private lateinit var topicLabel: TextView
    private lateinit var authorLabel: TextView
    private lateinit var captionLabel: TextView
    private lateinit var statLabel: TextView
    private lateinit var loading: ProgressBar
    private lateinit var message: TextView

    private var topics: List<Topic> = emptyList()
    private var flow: List<FlowItem> = emptyList()
    private var pos = 0
    private var current: Photo? = null
    private var loadJob: Job? = null
    private var failStreak = 0
    private var triedFallback = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildRoot())
        buildPlayer()

        val startTopic = intent.getIntExtra(EXTRA_TOPIC_INDEX, 0)
        val manualIds = intent.getStringArrayExtra(EXTRA_PHOTO_IDS)

        lifecycleScope.launch {
            try {
                if (!manualIds.isNullOrEmpty()) {
                    // 手动导入的单条/多条：不依赖热点榜
                    topics = emptyList()
                    flow = manualIds.map { FlowItem(it, "手动导入", 0) }
                    pos = 0
                    playAt(0)
                    return@launch
                }

                topics = KsApi.hotRank()
                if (topics.isEmpty()) {
                    showMessage("热点榜为空，按返回键重试")
                    return@launch
                }
                flow = flatten(topics)
                pos = offsetOfTopic(startTopic).coerceIn(0, (flow.size - 1).coerceAtLeast(0))
                playAt(pos)
            } catch (t: Throwable) {
                showMessage("加载失败：${t.javaClass.simpleName}\n按返回键退出后重试")
            }
        }
    }

    // ---------- UI ----------

    private fun buildRoot(): View {
        val ctx = this
        val root = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }

        playerView = PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
        }
        root.addView(
            playerView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 右侧信息面板：竖屏视频居中后天然留白的位置
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(Views.dp(ctx, 26), Views.dp(ctx, 24), Views.dp(ctx, 26), Views.dp(ctx, 30))
            setBackgroundColor(Color.parseColor("#66000000"))
        }

        topicLabel = Views.text(ctx, "", 15f, Color.parseColor("#FFFF4E2E"), true)
        panel.addView(topicLabel)

        authorLabel = Views.text(ctx, "", 20f, Color.WHITE, true).apply {
            setPadding(0, Views.dp(ctx, 10), 0, 0)
        }
        panel.addView(authorLabel)

        captionLabel = Views.text(ctx, "", 15f, Color.parseColor("#FFD9D9E0")).apply {
            maxLines = 8
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Views.dp(ctx, 12), 0, 0)
        }
        panel.addView(captionLabel)

        statLabel = Views.text(ctx, "", 13f, Color.parseColor("#FF9A9AA6")).apply {
            setPadding(0, Views.dp(ctx, 14), 0, 0)
        }
        panel.addView(statLabel)

        val keys = Views.text(
            ctx,
            "上下 切换视频   左右 切换话题   确认 暂停",
            12f,
            Color.parseColor("#FF6E6E7A")
        ).apply { setPadding(0, Views.dp(ctx, 18), 0, 0) }
        panel.addView(keys)

        val panelWidth = Views.dp(ctx, 380)
        root.addView(
            panel,
            FrameLayout.LayoutParams(
                panelWidth,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END
            )
        )

        loading = ProgressBar(ctx).apply { visibility = View.GONE }
        root.addView(
            loading,
            FrameLayout.LayoutParams(
                Views.dp(ctx, 48),
                Views.dp(ctx, 48),
                Gravity.CENTER
            )
        )

        message = Views.text(ctx, "", 17f, Color.parseColor("#FFE0E0E6")).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(Views.dp(ctx, 40), Views.dp(ctx, 20), Views.dp(ctx, 40), Views.dp(ctx, 20))
        }
        root.addView(
            message,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        return root
    }

    private fun buildPlayer() {
        player = ExoPlayer.Builder(this).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            videoScalingMode = androidx.media3.common.C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> showLoading(true)
                        Player.STATE_READY -> showLoading(false)
                        Player.STATE_ENDED -> playAt(pos + 1)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    showLoading(false)
                    onPlayFailure()
                }
            })
        }
        playerView.player = player
    }

    // ---------- 数据与切换 ----------

    private fun flatten(list: List<Topic>): List<FlowItem> {
        val out = ArrayList<FlowItem>()
        list.forEachIndexed { ti, t ->
            for (pid in t.photoIds) out.add(FlowItem(pid, t.name, ti))
        }
        return out
    }

    private fun offsetOfTopic(topicIndex: Int): Int {
        if (topicIndex <= 0) return 0
        var acc = 0
        for (i in 0 until topicIndex.coerceAtMost(topics.size)) acc += topics[i].photoIds.size
        return acc
    }

    private fun playAt(index: Int) {
        if (flow.isEmpty()) return
        pos = ((index % flow.size) + flow.size) % flow.size
        val item = flow[pos]
        triedFallback = false
        showMessage(null)
        showLoading(true)

        topicLabel.text = "# ${item.topicName}"

        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val photo = KsApi.photo(item.photoId)
            if (photo == null) {
                failStreak++
                if (failStreak < 6) {
                    playAt(pos + 1)
                } else {
                    showLoading(false)
                    showMessage("连续多个视频取不到直链\n按返回键退出后重试")
                }
                return@launch
            }
            failStreak = 0
            current = photo
            render(photo)
            val nextId = flow[(pos + 1) % flow.size].photoId
            KsApi.prefetch(nextId)
        }
    }

    private fun render(photo: Photo) {
        authorLabel.text = if (photo.authorName.isBlank()) "@未知作者" else "@${photo.authorName}"
        captionLabel.text = photo.caption.ifBlank { "（无文案）" }
        statLabel.text = "${human(photo.viewCount)} 播放 · ${human(photo.likeCount)} 赞"

        player.setMediaItem(MediaItem.fromUri(photo.playUrl))
        player.prepare()
        player.playWhenReady = true
    }

    /** 主链路失败时退到备用码流，再失败就跳下一条。 */
    private fun onPlayFailure() {
        val photo = current
        if (photo != null && !triedFallback) {
            triedFallback = true
            val alt = photo.qualities.firstOrNull { it.url != photo.playUrl }?.url
            if (!alt.isNullOrBlank()) {
                player.setMediaItem(MediaItem.fromUri(alt))
                player.prepare()
                player.playWhenReady = true
                return
            }
        }
        playAt(pos + 1)
    }

    private fun jumpTopic(delta: Int) {
        if (topics.isEmpty()) return
        val cur = flow.getOrNull(pos)?.topicIndex ?: 0
        val target = ((cur + delta) % topics.size + topics.size) % topics.size
        playAt(offsetOfTopic(target))
    }

    private fun togglePlay() {
        player.playWhenReady = !player.playWhenReady
    }

    // ---------- 状态展示 ----------

    private fun showLoading(visible: Boolean) {
        loading.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun showMessage(text: String?) {
        if (text.isNullOrBlank()) {
            message.visibility = View.GONE
            message.text = ""
        } else {
            message.text = text
            message.visibility = View.VISIBLE
        }
    }

    private fun human(v: Long): String = when {
        v >= 100_000_000L -> String.format("%.1f亿", v / 100_000_000.0)
        v >= 10_000L -> String.format("%.1f万", v / 10_000.0)
        else -> v.toString()
    }

    // ---------- 生命周期 ----------

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_DOWN -> {
            playAt(pos + 1); true
        }
        KeyEvent.KEYCODE_DPAD_UP -> {
            playAt(pos - 1); true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            jumpTopic(1); true
        }
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            jumpTopic(-1); true
        }
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
            togglePlay(); true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        player.pause()
    }

    override fun onResume() {
        super.onResume()
        if (current != null) player.play()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        player.release()
        super.onDestroy()
    }
}