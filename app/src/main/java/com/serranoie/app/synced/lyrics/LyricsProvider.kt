package com.serranoie.app.synced.lyrics

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CancellationException

interface LyricsProvider {
    val service: LyricsService

    /**
     * Synced lyrics for a track, empty when the provider has none.
     * Throws on transient errors (network, 5xx, 429) or [CancellationException] when [isCurrent] turns false.
     */
    fun find(
        artist: String,
        track: String,
        album: String?,
        durationSec: Long,
        isCurrent: () -> Boolean,
    ): List<LyricLine>
}

internal object LyricsHttp {
    const val FAST_TIMEOUT_MS = 5_000
    const val SLOW_TIMEOUT_MS = 10_000

    fun query(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    fun get(
        url: String,
        userAgent: String,
        readTimeoutMs: Int = FAST_TIMEOUT_MS,
    ): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = FAST_TIMEOUT_MS
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("User-Agent", userAgent)
        return try {
            when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                429 -> throw IOException("HTTP $code")
                in 400..499 -> null
                else -> throw IOException("HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }
}
