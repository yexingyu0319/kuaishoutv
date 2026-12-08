package com.kstv.player.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object CatalogPlaylist {
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "playback-queue.json"))

    fun save(context: Context, cards: List<CatalogCard>) {
        val items = JSONArray()
        for (card in cards) {
            items.put(JSONObject().put("id", card.id).put("title", card.title)
                .put("streams", JSONArray(card.streamUrls)).put("live", card.live)
                .put("watching", card.watching)
                .put("eid", card.liveEid)
                .put("streamKind", card.streamKind))
        }
        val file = file(context)
        val output = file.startWrite()
        try {
            output.write(items.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun load(context: Context): List<CatalogCard> {
        val items = JSONArray(file(context).readFully().toString(Charsets.UTF_8))
        return List(items.length()) { index ->
            val item = items.getJSONObject(index)
            val urls = item.getJSONArray("streams")
            val streams = (0 until urls.length()).mapNotNull {
                TvCatalogRepository.httpsUrl(urls.optString(it))
            }.distinct()
            CatalogCard(
                item.getString("id"), item.getString("title"), null, streams, 0, item.optBoolean("live"),
                watching = item.optLong("watching", -1).takeIf { it >= 0 },
                streamKind = item.optString("streamKind").takeIf { it.isNotBlank() },
                liveEid = (item.opt("eid") as? String)?.takeIf { it.isNotBlank() }
            )
        }
    }
}
