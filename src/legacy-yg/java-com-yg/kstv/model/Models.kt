package com.yg.kstv.model

data class Drama(
    val id: String,
    val title: String,
    val cover: String = "",
    val desc: String = "",
    val episodeCount: Int = 0,
    val author: String = "",
)

data class Episode(
    val index: Int,          // 从 1 开始
    val id: String,
    val title: String,
    val url: String = "",    // 解析后的播放地址，空表示还没解析
)

/** 一次播放任务：把整季的地址一次性带进播放器，省得来回请求接口。 */
data class PlayTask(
    val title: String,
    val episodes: List<Episode>,
    val startIndex: Int = 1,
)