package com.serranoie.app.synced.lyrics

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CancellationException
import kotlin.math.abs

object LrcRed : LyricsProvider {
    override val service: LyricsService = LyricsService.LRC_RED

    private const val BASE = "https://lrc.red"
    private const val USER_AGENT = "Synced/1.0 (https://github.com/isaacsa51/Synced)"
    private const val DURATION_TOLERANCE_SEC = 3.0
    private const val MAX_CANDIDATES = 3

    private val apostrophes = Regex("""['’]""")
    private val nonWord = Regex("""[^\p{L}\p{N}]+""")

    internal data class Hit(
        val isrc: String,
        val title: String,
        val artist: String,
        val album: String? = null,
        val duration: Double? = null,
        val byModel: Boolean = false,
    )

    override fun find(
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
        isCurrent: () -> Boolean,
    ): List<LyricLine> {
        fun request(url: String): String? {
            if (!isCurrent()) throw CancellationException()
            return LyricsHttp.get(url, USER_AGENT)
        }

        val searchBody = request("$BASE/search.json?${LyricsHttp.query(listOf("q" to "$artist $track"))}")
            ?: return emptyList()
        val hitsJson = JSONObject(searchBody).optJSONArray("hits") ?: return emptyList()
        val candidates = selectCandidates(hitsJson.toHits(), artist, track, album, durationSec)

        for (isrc in candidates) {
            val lrc = request("$BASE/s/$isrc.lrc") ?: continue
            Lrclib.parse(lrc).ifEmpty { null }?.let { return it }
        }
        return emptyList()
    }

    internal fun selectCandidates(
        hits: List<Hit>,
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
    ): List<String> {
        val targetTitle = normalize(track)
        val targetArtist = normalize(artist)
        val targetAlbum = album?.let(::normalize)?.takeIf { it.isNotEmpty() }

        return hits.asSequence()
            .filter { it.isrc.isNotBlank() }
            .filter { hit ->
                durationSec <= 0 || hit.duration == null || hit.duration <= 0 ||
                    abs(hit.duration - durationSec) <= DURATION_TOLERANCE_SEC
            }
            .mapNotNull { hit ->
                val hitTitle = normalize(hit.title)
                val hitArtist = normalize(hit.artist)
                val titleScore = matchScore(hitTitle, targetTitle)
                val artistScore = matchScore(hitArtist, targetArtist)
                if (titleScore == 0 || artistScore == 0) return@mapNotNull null

                val albumScore = if (targetAlbum != null && !hit.album.isNullOrBlank()) {
                    matchScore(normalize(hit.album), targetAlbum) / 2
                } else {
                    0
                }
                val modelBonus = if (hit.byModel) 0 else 1
                val durationDiff = if (durationSec > 0 && hit.duration != null && hit.duration > 0) {
                    abs(hit.duration - durationSec)
                } else {
                    Double.MAX_VALUE
                }
                Triple(hit.isrc, titleScore + artistScore + albumScore + modelBonus, durationDiff)
            }
            .sortedWith(compareByDescending<Triple<String, Int, Double>> { it.second }.thenBy { it.third })
            .map { it.first }
            .distinct()
            .take(MAX_CANDIDATES)
            .toList()
    }

    private fun JSONArray.toHits(): List<Hit> = buildList(length()) {
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val isrc = obj.optString("isrc").takeIf { !obj.isNull("isrc") && it.isNotBlank() } ?: continue
            val title = obj.optString("title").takeIf { !obj.isNull("title") }.orEmpty()
            val artist = obj.optString("artist").takeIf { !obj.isNull("artist") }.orEmpty()
            val album = obj.optString("album").takeIf { !obj.isNull("album") && it.isNotBlank() }
            val duration = obj.optDouble("duration").takeIf { obj.has("duration") && !it.isNaN() }
            val byModel = obj.optBoolean("byModel", false)
            add(Hit(isrc = isrc, title = title, artist = artist, album = album, duration = duration, byModel = byModel))
        }
    }

    private fun normalize(value: String): String =
        apostrophes.replace(value.lowercase(), "")
            .let { nonWord.replace(it, " ") }
            .trim()

    private fun matchScore(candidate: String, target: String): Int {
        if (candidate.isEmpty() || target.isEmpty()) return 0
        if (candidate == target) return 4
        if (" $candidate ".contains(" $target ") || " $target ".contains(" $candidate ")) return 2
        return 0
    }
}
