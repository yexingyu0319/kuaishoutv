package com.yg.kstv.data

import com.yg.kstv.model.Drama
import com.yg.kstv.model.Episode

/**
 * 没配置接口时用的演示数据，保证「装上去就能点、能播」。
 * 播放地址是公开测试流，用来验证 MediaProxy + ExoPlayer 这条链路。
 */
object Demo {

    const val HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
    const val MP4 = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
    const val MP4_2 = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4"
    const val HLS_2 = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"

    val dramas = listOf(
        Drama("demo-1", "演示·竖屏短剧（HLS）", desc = "验证 6 秒切片、切集、续播"),
        Drama("demo-2", "演示·横屏样片（MP4）", desc = "验证 mp4 直链 + Range seek"),
        Drama("demo-3", "演示·双流切换", desc = "验证播放失败自动降级"),
    )

    fun episodes(dramaId: String): List<Episode> = when (dramaId) {
        "demo-1" -> listOf(
            Episode(1, "demo-1-1", "第1集", HLS),
            Episode(2, "demo-1-2", "第2集", HLS_2),
            Episode(3, "demo-1-3", "第3集", HLS),
        )
        "demo-2" -> listOf(
            Episode(1, "demo-2-1", "第1集", MP4),
            Episode(2, "demo-2-2", "第2集", MP4_2),
        )
        else -> listOf(
            Episode(1, "demo-3-1", "第1集", HLS),
            Episode(2, "demo-3-2", "第2集", MP4),
        )
    }
}