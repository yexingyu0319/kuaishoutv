package com.kstv.player.data

/** 一个话题（来自 visionHotRank），携带该话题下的作品 id 列表。 */
data class Topic(
    val id: String,
    val name: String,
    val photoIds: List<String>
)

/** 一路可播放的码流。 */
data class VideoQuality(
    val label: String,
    val url: String,
    val width: Int,
    val height: Int,
    val codec: String,
    val bitrateKbps: Int
)

/** 解析出来的单个作品，含可直连播放的地址。 */
data class Photo(
    val id: String,
    val authorName: String,
    val caption: String,
    val durationMs: Long,
    val likeCount: Long,
    val viewCount: Long,
    val coverUrl: String,
    /** 无水印原片直链（mainMvUrls），为空时回落到 qualities。 */
    val playUrl: String,
    val qualities: List<VideoQuality>
) {
    val hasPlayable: Boolean
        get() = playUrl.isNotBlank() || qualities.isNotEmpty()
}