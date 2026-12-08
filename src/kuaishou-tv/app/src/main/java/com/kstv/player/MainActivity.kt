package com.kstv.player

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kstv.player.data.KsApi
import com.kstv.player.data.Topic
import com.kstv.player.ui.Views
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var grid: RecyclerView
    private lateinit var status: TextView
    private lateinit var adapter: TopicAdapter

    private val topics = ArrayList<Topic>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildRoot())
        loadTopics()
    }

    private fun buildRoot(): View {
        val ctx = this
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FF0F0F12"))
            setPadding(Views.dp(ctx, 40), Views.dp(ctx, 26), Views.dp(ctx, 40), Views.dp(ctx, 20))
        }

        val titleRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val title = Views.text(ctx, "快手TV", 34f, Color.parseColor("#FFFF4E2E"), true)
        titleRow.addView(title)

        val hint = Views.text(ctx, "  热点话题 · 选择后开始刷", 15f, Color.parseColor("#FF9A9AA6"))
        titleRow.addView(hint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        root.addView(titleRow)

        status = Views.text(ctx, getString(R.string.loading), 17f, Color.parseColor("#FF9A9AA6")).apply {
            gravity = Gravity.CENTER
            setPadding(0, Views.dp(ctx, 40), 0, 0)
        }
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        adapter = TopicAdapter()

        grid = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, 4)
            setHasFixedSize(true)
            setPadding(0, Views.dp(ctx, 16), 0, 0)
            clipToPadding = false
            this.adapter = this@MainActivity.adapter
            visibility = View.GONE
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val footer = Views.text(
            ctx,
            "数据来自快手公开热点榜 · 上下键翻页 · 确认键进入",
            13f,
            Color.parseColor("#FF6E6E7A")
        )
        root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    private fun loadTopics() {
        status.visibility = View.VISIBLE
        status.text = getString(R.string.loading)
        grid.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val list = KsApi.hotRank()
                topics.clear()
                topics.addAll(list)
                adapter.notifyDataSetChanged()

                if (topics.isEmpty()) {
                    status.text = getString(R.string.empty)
                    status.visibility = View.VISIBLE
                } else {
                    status.visibility = View.GONE
                    grid.visibility = View.VISIBLE
                }
            } catch (t: Throwable) {
                status.text = "加载失败：${t.javaClass.simpleName}\n按「确认键」重试"
                status.visibility = View.VISIBLE
                grid.visibility = View.GONE
            }
        }
    }

    private fun openTopic(index: Int) {
        if (index !in topics.indices) return
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_TOPIC_INDEX, index)
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (topics.isEmpty() &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            loadTopics()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private inner class TopicViewHolder(val card: View) : RecyclerView.ViewHolder(card) {
        init {
            card.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) openTopic(pos)
            }
        }
    }

    private inner class TopicAdapter : RecyclerView.Adapter<TopicViewHolder>() {

        override fun getItemCount(): Int = topics.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TopicViewHolder {
            val ctx = parent.context
            val card = Views.topicCard(ctx)
            val m = Views.dp(ctx, 8)
            card.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Views.dp(ctx, 104)
            ).apply { setMargins(m, m, m, m) }
            return TopicViewHolder(card)
        }

        override fun onBindViewHolder(holder: TopicViewHolder, position: Int) {
            val topic = topics[position]
            val label = holder.card.tag as? TextView
            label?.text = "${topic.name}\n\n${topic.photoIds.size} 条"
        }
    }
}