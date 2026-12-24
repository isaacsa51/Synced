package com.serranoie.app.synced.lyrics

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CancellationException

data class LyricLine(val timeMs: Long, val text: String)

object Lrclib : LyricsProvider {
    override val service: LyricsService = LyricsService.LRCLIB

    private const val BASE = "https://lrclib.net/api"
    private const val USER_AGENT = "Synced/1.0"
    private val tag = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
    private val wordTag = Regex("""<\d+:\d+(?:\.\d+)?>""")

    override fun find(
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
        isCurrent: () -> Boolean,
    ): List<LyricLine> {
        fun request(url: String, readTimeoutMs: Int = LyricsHttp.FAST_TIMEOUT_MS): String? {
            if (!isCurrent()) throw CancellationException()
            return LyricsHttp.get(url, USER_AGENT, readTimeoutMs)
        }

        val exact = buildList {
            add("artist_name" to artist)
            add("track_name" to track)
            album?.takeIf { it.isNotBlank() }?.let { add("album_name" to it) }
            if (durationSec > 0) add("duration" to durationSec.toString())
        }
        request("$BASE/get-cached?${LyricsHttp.query(exact)}")?.let { JSONObject(it) }?.synced()?.let { return it }

        request("$BASE/search?${LyricsHttp.query(listOf("q" to "$artist $track"))}")?.let { search ->
            val results = JSONArray(search)
            for (i in 0 until results.length()) {
                val result = results.getJSONObject(i)
                if (durationSec > 0 && result.has("duration") &&
                    kotlin.math.abs(result.optDouble("duration") - durationSec) > 2
                ) continue
                result.synced()?.let { return it }
            }
        }

        return request("$BASE/get?${LyricsHttp.query(exact)}", LyricsHttp.SLOW_TIMEOUT_MS)
            ?.let { JSONObject(it) }?.synced() ?: emptyList()
    }

    fun parse(lrc: String): List<LyricLine> =
        lrc.lineSequence()
            .flatMap { raw ->
                val stamps = tag.findAll(raw).toList()
                val text = wordTag.replace(
                    raw.substring(stamps.lastOrNull()?.range?.last?.plus(1) ?: 0),
                    "",
                ).trim()
                stamps.map { m ->
                    val (min, sec) = m.destructured
                    LyricLine(min.toLong() * 60_000 + (sec.toDouble() * 1000).toLong(), text)
                }
            }
            .sortedBy { it.timeMs }
            .toList()

    private fun JSONObject.synced(): List<LyricLine>? =
        optString("syncedLyrics").takeIf { !isNull("syncedLyrics") && it.isNotBlank() }
            ?.let(::parse)?.ifEmpty { null }
}
