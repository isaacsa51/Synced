package com.serranoie.app.synced.lyrics

import java.util.concurrent.CancellationException

enum class LyricsService {
    LRCLIB,
    LRC_RED,
}

data class LyricTrack(
    val artist: String,
    val track: String,
    val album: String? = null,
    val durationSec: Long = 0L,
) {
    internal val cacheKey: String
        get() = "$artist\u0000$track\u0000$album\u0000$durationSec"
}

data class LyricsCheckout(
    val track: LyricTrack,
    val lines: List<LyricLine>,
    val service: LyricsService?,
    val fromCache: Boolean,
) {
    val hasLyrics: Boolean
        get() = lines.isNotEmpty()
}

interface LyricsRepository {
    /**
     * Cache-first lookup. Returns cached lyrics when available; otherwise fetches from [service]
     * (or all configured services in priority order when [service] is null) and caches the result.
     * Returns null on transient failure or cancellation so the caller can retry.
     */
    fun get(
        track: LyricTrack,
        service: LyricsService? = null,
        isCurrent: () -> Boolean = { true },
    ): List<LyricLine>?

    /**
     * Remote fetch bypassing the cache. Queries [service] directly when specified, or falls back
     * across configured services in priority order when [service] is null, and updates the cache.
     * Returns null on transient failure or cancellation.
     */
    fun fetch(
        track: LyricTrack,
        service: LyricsService? = null,
        isCurrent: () -> Boolean = { true },
    ): List<LyricLine>?

    /**
     * Resolves lyrics together with availability and provider metadata ([LyricsCheckout.service],
     * [LyricsCheckout.fromCache], [LyricsCheckout.hasLyrics]), using cache unless [forceRefresh] is true.
     * Returns null on transient failure or cancellation.
     */
    fun checkout(
        track: LyricTrack,
        service: LyricsService? = null,
        forceRefresh: Boolean = false,
        isCurrent: () -> Boolean = { true },
    ): LyricsCheckout?

    /** Clears cached entries for [track], or the entire cache when [track] is null. */
    fun clearCache(track: LyricTrack? = null)

    companion object {
        val default: LyricsRepository = DefaultLyricsRepository()
    }
}

class DefaultLyricsRepository(
    private val providers: List<LyricsProvider> = listOf(Lrclib, LrcRed),
    cacheSize: Int = DEFAULT_CACHE_SIZE,
) : LyricsRepository {
    private data class CacheKey(val trackKey: String, val service: LyricsService?)
    private data class CachedEntry(val lines: List<LyricLine>, val service: LyricsService?)

    private val cache = object : LinkedHashMap<CacheKey, CachedEntry>(cacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedEntry>) =
            size > cacheSize
    }

    override fun get(
        track: LyricTrack,
        service: LyricsService?,
        isCurrent: () -> Boolean,
    ): List<LyricLine>? = checkout(track, service = service, forceRefresh = false, isCurrent = isCurrent)?.lines

    override fun fetch(
        track: LyricTrack,
        service: LyricsService?,
        isCurrent: () -> Boolean,
    ): List<LyricLine>? = checkout(track, service = service, forceRefresh = true, isCurrent = isCurrent)?.lines

    override fun checkout(
        track: LyricTrack,
        service: LyricsService?,
        forceRefresh: Boolean,
        isCurrent: () -> Boolean,
    ): LyricsCheckout? {
        val cacheKey = CacheKey(track.cacheKey, service)
        if (!forceRefresh) {
            synchronized(cache) { cache[cacheKey] }?.let { cached ->
                return LyricsCheckout(
                    track = track,
                    lines = cached.lines,
                    service = cached.service,
                    fromCache = true,
                )
            }
        }

        val targetProviders = if (service == null) {
            providers
        } else {
            providers.filter { it.service == service }
        }

        var hadError = false
        for (provider in targetProviders) {
            if (!isCurrent()) return null
            val lines = try {
                provider.find(track.artist, track.track, track.album, track.durationSec, isCurrent)
            } catch (_: CancellationException) {
                return null
            } catch (_: Exception) {
                hadError = true
                continue
            }
            if (lines.isNotEmpty()) {
                synchronized(cache) { cache[cacheKey] = CachedEntry(lines, provider.service) }
                return LyricsCheckout(
                    track = track,
                    lines = lines,
                    service = provider.service,
                    fromCache = false,
                )
            }
        }

        if (hadError) return null
        synchronized(cache) { cache[cacheKey] = CachedEntry(emptyList(), null) }
        return LyricsCheckout(
            track = track,
            lines = emptyList(),
            service = null,
            fromCache = false,
        )
    }

    override fun clearCache(track: LyricTrack?) {
        synchronized(cache) {
            if (track == null) {
                cache.clear()
            } else {
                val trackKey = track.cacheKey
                cache.entries.removeAll { it.key.trackKey == trackKey }
            }
        }
    }

    companion object {
        private const val DEFAULT_CACHE_SIZE = 20
    }
}
