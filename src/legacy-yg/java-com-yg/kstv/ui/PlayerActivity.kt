package com.yg.kstv.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.yg.kstv.R
import com.yg.kstv.data.Api
import com.yg.kstv.data.Config
import com.yg.kstv.databinding.ActivityPlayerBinding
import com.yg.kstv.media.MediaProxy
import com.yg.kstv.model.Episode
import kotlinx.coroutines.launch

/**
 * 播放页：Media3 ExoPlayer + 本地代理 + 遥控器切集。
 *
 * 按键：
 *   左/右      上一集/下一集
 *   OK         显示/隐藏集数条（焦点在集数条上时 OK = 播放该集）
 *   快进/快退   ±10 秒
 *   播放暂停   暂停/继续
 *   返回       退出（焦点在集数条时先收回焦点）
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_DRAMA_ID = "drama_id"
        const val EXTRA_EPISODES = "episodes_json"
        const val EXTRA_INDEX = "index"
        private const val SEEK_STEP = 10_000L
    }

    private lateinit var binding: ActivityPlayerBinding
    private val gson = Gson()
    private val hud = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var proxy: MediaProxy? = null
    private var episodes: List<Episode> = emptyList()
    private var current = 0
    private var dramaId: String = ""
    private var seriesTitle: String = ""
    private var resolving = false

    private val hideHud = Runnable {
        binding.hud.animate().alpha(0f).setDuration(220).withEndAction { binding.hud.visibility = View.GONE }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        hideSystemUi()

        seriesTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        dramaId = intent.getStringExtra(EXTRA_DRAMA_ID).orEmpty()
        current = intent.getIntExtra(EXTRA_INDEX, 0)
        episodes = runCatching {
            val type = object : TypeToken<List<Episode>>() {}.type
            gson.fromJson<List<Episode>>(intent.getStringExtra(EXTRA_EPISODES), type) ?: emptyList()
        }.getOrDefault(emptyList())

        if (episodes.isEmpty()) {
            toast("没有可播放的分集")
            finish()
            return
        }

        buildPlayer()
        buildEpisodeBar()
        play(current.coerceIn(0, episodes.size - 1))
    }

    // ---------------- 播放 ----------------

    private fun buildPlayer() {
        val exo = ExoPlayer.Builder(this).build().apply {
            playWhenReady = true
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_BUFFERING -> showHud("缓冲中…", keep = false)
                        Player.STATE_ENDED -> {
                            if (current + 1 < episodes.size) play(current + 1)
                            else { showHud("已播完最后一集", keep = true); finish() }
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    // 常见：直链过期 / 防盗链 / 盒子不支持该编码
                    showHud("播放失败：${error.errorCodeName}", keep = true)
                    toast("播放失败，尝试下一集")
                    if (current + 1 < episodes.size) play(current + 1)
                }
            })
        }
        player = exo
        binding.playerView.player = exo
        binding.playerView.setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_NEVER)
    }

    private fun play(index: Int) {
        val ep = episodes.getOrNull(index) ?: return
        current = index
        markSelection()
        showHud("${seriesTitle}  第${ep.index}集", keep = false)
        lifecycleScope.launch {
            if (resolving) return@launch
            resolving = true
            try {
                val url = ep.url.ifBlank {
                    runCatching { Api.playUrl(dramaId, ep.id) }.getOrDefault("")
                }
                if (url.isBlank()) {
                    toast("第${ep.index}集没有播放地址")
                    return@launch
                }
                val local = localize(url)
                player?.apply {
                    setMediaItem(MediaItem.fromUri(local))
                    prepare()
                    play()
                }
            } finally {
                resolving = false
            }
        }
    }

    /** 把外链换成 127.0.0.1 代理地址：注入 Referer/UA，透传 Range。 */
    private fun localize(url: String): String {
        val p = proxy ?: MediaProxy(url, mediaHeaders()).also { proxy = it }
        p.retarget(url)
        return p.url
    }

    private fun mediaHeaders() = buildMap {
        put("User-Agent", Config.userAgent)
        put("Referer", Config.referer)
        Config.extraHeaders.forEach { (k, v) -> put(k, v) }
        if (Config.cookie.isNotBlank()) put("Cookie", Config.cookie)
    }

    // ---------------- 集数条 ----------------

    private fun buildEpisodeBar() {
        binding.episodeBar.removeAllViews()
        episodes.forEachIndexed { i, ep ->
            val cell = TextView(this).apply {
                text = ep.index.toString()
                gravity = Gravity.CENTER
                textSize = 16f
                isFocusable = true
                setTextColor(ContextCompat.getColorStateList(this@PlayerActivity, R.color.episode_text))
                setBackgroundResource(R.drawable.episode_cell)
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginEnd = dp(8) }
                setOnClickListener {
                    play(i)
                    binding.episodeScroll.visibility = View.GONE
                    binding.playerView.requestFocus()
                }
            }
            binding.episodeBar.addView(cell)
        }
    }

    private fun markSelection() {
        for (i in 0 until binding.episodeBar.childCount) {
            binding.episodeBar.getChildAt(i).isSelected = i == current
        }
    }

    private fun toggleEpisodeBar() {
        if (binding.episodeScroll.visibility == View.VISIBLE) {
            binding.episodeScroll.visibility = View.GONE
            binding.playerView.requestFocus()
        } else {
            binding.episodeScroll.visibility = View.VISIBLE
            (binding.episodeBar.getChildAt(current) ?: binding.episodeBar.getChildAt(0))?.requestFocus()
        }
    }

    // ---------------- 遥控器 ----------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val focusOnBar = binding.episodeScroll.hasFocus()
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (focusOnBar) super.onKeyDown(keyCode, event) else { step(-1); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (focusOnBar) super.onKeyDown(keyCode, event) else { step(1); true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (focusOnBar) super.onKeyDown(keyCode, event) else { toggleEpisodeBar(); true }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(SEEK_STEP); true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-SEEK_STEP); true }
            KeyEvent.KEYCODE_MENU -> { toggleEpisodeBar(); true }
            KeyEvent.KEYCODE_BACK -> {
                if (focusOnBar) { binding.episodeScroll.visibility = View.GONE; binding.playerView.requestFocus() }
                else finish()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun step(delta: Int) {
        val next = (current + delta).coerceIn(0, episodes.size - 1)
        if (next != current) play(next)
    }

    private fun togglePlay() {
        player?.let {
            if (it.isPlaying) { it.pause(); showHud("暂停", keep = true) }
            else { it.play(); hideHudNow() }
        }
    }

    private fun seekBy(delta: Long) {
        player?.let {
            val target = (it.currentPosition + delta).coerceAtLeast(0)
            it.seekTo(target)
            showHud(if (delta > 0) "快进 ${delta / 1000}s" else "快退 ${-delta / 1000}s", keep = false)
        }
    }

    // ---------------- HUD ----------------

    private fun showHud(text: String, keep: Boolean) {
        binding.hud.text = text
        binding.hud.visibility = View.VISIBLE
        binding.hud.alpha = 1f
        hud.removeCallbacks(hideHud)
        if (!keep) hud.postDelayed(hideHud, 2_600)
    }

    private fun hideHudNow() {
        hud.removeCallbacks(hideHud)
        binding.hud.visibility = View.GONE
    }

    // ---------------- 生命周期 ----------------

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        hud.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        proxy?.close()
        proxy = null
        super.onDestroy()
    }

    @SuppressLint("InlinedApi")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}