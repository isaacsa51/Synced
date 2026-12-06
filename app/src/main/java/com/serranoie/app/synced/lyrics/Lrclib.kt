package com.serranoie.app.synced.lyrics

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CancellationException

data class LyricLine(val timeMs: Long, val text: String)

object Lrclib {
    private const val BASE = "https://lrclib.net/api"
    private const val USER_AGENT = "Synced/1.0"
    private val tag = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
    private const val CACHE_SIZE = 20
    private const val FAST_TIMEOUT_MS = 5_000
    private const val SLOW_TIMEOUT_MS = 10_000

    private val cache = object : LinkedHashMap<String, List<LyricLine>>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LyricLine>>) =
            size > CACHE_SIZE
    }

    /**
     * Synced lyrics for a track, empty when lrclib has none. Null when the lookup failed (network, server error) or
     * was dropped because [isCurrent] turned false between requests; neither is cached, so the caller can retry.
     */
    fun fetch(
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
        isCurrent: () -> Boolean = { true },
    ): List<LyricLine>? {
        val key = "$artist\u0000$track\u0000$album\u0000$durationSec"
        synchronized(cache) { cache[key] }?.let { return it }
        return try {
            find(artist, track, album, durationSec, isCurrent).also { synchronized(cache) { cache[key] = it } }
        } catch (_: Exception) {
            null
        }
    }

    private fun find(
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
        isCurrent: () -> Boolean,
    ): List<LyricLine> {
        fun request(url: String, readTimeoutMs: Int = FAST_TIMEOUT_MS): String? {
            if (!isCurrent()) throw CancellationException()
            return get(url, readTimeoutMs)
        }

        val exact = buildList {
            add("artist_name" to artist)
            add("track_name" to track)
            album?.takeIf { it.isNotBlank() }?.let { add("album_name" to it) }
            if (durationSec > 0) add("duration" to durationSec.toString())
        }
        request("$BASE/get-cached?${query(exact)}")?.let { JSONObject(it) }?.synced()?.let { return it }

        request("$BASE/search?${query(listOf("q" to "$artist $track"))}")?.let { search ->
            val results = JSONArray(search)
            for (i in 0 until results.length()) {
                val result = results.getJSONObject(i)
                if (durationSec > 0 && result.has("duration") &&
                    kotlin.math.abs(result.optDouble("duration") - durationSec) > 2
                ) continue
                result.synced()?.let { return it }
            }
        }

        return request("$BASE/get?${query(exact)}", SLOW_TIMEOUT_MS)?.let { JSONObject(it) }?.synced() ?: emptyList()
    }

    fun parse(lrc: String): List<LyricLine> =
        lrc.lineSequence()
            .flatMap { raw ->
                val stamps = tag.findAll(raw).toList()
                val text = raw.substring(stamps.lastOrNull()?.range?.last?.plus(1) ?: 0).trim()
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

    private fun query(params: List<Pair<String, String>>) =
        params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    private fun get(url: String, readTimeoutMs: Int): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = FAST_TIMEOUT_MS
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("User-Agent", USER_AGENT)
        return try {
            when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                in 400..499 -> null
                else -> throw java.io.IOException("HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }
}
