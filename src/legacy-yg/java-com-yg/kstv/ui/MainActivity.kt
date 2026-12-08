package com.yg.kstv.ui

import android.os.Bundle
import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.lifecycle.lifecycleScope
import com.yg.kstv.R
import com.yg.kstv.data.Api
import com.yg.kstv.model.Drama
import kotlinx.coroutines.launch

/**
 * 首页：Leanback 海报行。遥控器上下换行、左右选卡、OK 进详情。
 * Leanback 自带焦点与滚动，别自己写。
 */
class MainActivity : FragmentActivity() {

    private lateinit var browse: BrowseSupportFragment
    private val rows = ArrayObjectAdapter(ListRowPresenter())
    private val presenter = CardPresenter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browse)

        browse = supportFragmentManager.findFragmentById(R.id.browse_fragment) as BrowseSupportFragment
        browse.title = getString(R.string.app_name)
        browse.headersState = BrowseSupportFragment.HEADERS_DISABLED
        browse.brandColor = 0xFF141414.toInt()
        browse.searchAffordanceColor = 0xFFFF4906.toInt()
        browse.adapter = rows

        browse.setOnItemViewClickedListener { _, item, _, _ ->
            if (item is Drama) DetailActivity.start(this, item)
        }
        browse.setOnItemViewSelectedListener { _, item, _, _ ->
            if (item is Drama) browse.title = item.title else browse.title = getString(R.string.app_name)
        }

        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val list = runCatching { Api.feed() }
                .onFailure { Log.e("KsMain", "feed failed", it) }
                .getOrDefault(emptyList())
            Log.i("KsMain", "feed size=${list.size} configUrl=${com.yg.kstv.data.Config.api.feed.url}")
            rows.clear()
            val row = ArrayObjectAdapter(presenter)
            list.forEach { row.add(it) }
            rows.add(ListRow(HeaderItem(0, "推荐"), row))
            Log.i("KsMain", "rows=${rows.size()} rowItems=${row.size()}")
        }
    }

    override fun onResume() {
        super.onResume()
        if (rows.size() == 0) load()
    }
}