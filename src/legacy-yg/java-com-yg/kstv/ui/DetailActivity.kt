package com.yg.kstv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.google.gson.Gson
import com.yg.kstv.R
import com.yg.kstv.data.Api
import com.yg.kstv.databinding.ActivityDetailBinding
import com.yg.kstv.model.Drama
import com.yg.kstv.model.Episode
import kotlinx.coroutines.launch

class DetailActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_ID = "drama_id"
        private const val EXTRA_TITLE = "drama_title"
        private const val EXTRA_COVER = "drama_cover"
        private const val EXTRA_DESC = "drama_desc"

        fun start(context: Context, drama: Drama) {
            context.startActivity(
                Intent(context, DetailActivity::class.java)
                    .putExtra(EXTRA_ID, drama.id)
                    .putExtra(EXTRA_TITLE, drama.title)
                    .putExtra(EXTRA_COVER, drama.cover)
                    .putExtra(EXTRA_DESC, drama.desc)
            )
        }
    }

    private lateinit var binding: ActivityDetailBinding
    private val gson = Gson()
    private var episodes: List<Episode> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        binding.title.text = intent.getStringExtra(EXTRA_TITLE)
        binding.desc.text = intent.getStringExtra(EXTRA_DESC)
        binding.poster.load(intent.getStringExtra(EXTRA_COVER)) {
            crossfade(true)
            placeholder(R.drawable.card_placeholder)
            error(R.drawable.card_placeholder)
        }

        lifecycleScope.launch {
            episodes = runCatching { Api.episodes(id) }.getOrDefault(emptyList())
            binding.meta.text = "共 ${episodes.size} 集"
            buildEpisodes(id)
        }
    }

    private fun buildEpisodes(dramaId: String) {
        binding.episodeBar.removeAllViews()
        if (episodes.isEmpty()) {
            val tip = TextView(this).apply {
                text = "没有获取到分集"
                setTextColor(0xFFAAAAAA.toInt())
            }
            binding.episodeBar.addView(tip)
            return
        }
        episodes.forEachIndexed { i, ep ->
            val cell = TextView(this).apply {
                text = ep.index.toString()
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColorStateList(this@DetailActivity, R.color.episode_text))
                textSize = 18f
                isFocusable = true
                setBackgroundResource(R.drawable.episode_cell)
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(56)).apply {
                    marginEnd = dp(10)
                }
                setOnClickListener { play(dramaId, i) }
            }
            binding.episodeBar.addView(cell)
            if (i == 0) cell.requestFocus()
        }
    }

    private fun play(dramaId: String, index: Int) {
        val intent = Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_TITLE, intent.getStringExtra(EXTRA_TITLE))
            .putExtra(PlayerActivity.EXTRA_DRAMA_ID, dramaId)
            .putExtra(PlayerActivity.EXTRA_EPISODES, gson.toJson(episodes))
            .putExtra(PlayerActivity.EXTRA_INDEX, index)
        startActivity(intent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}