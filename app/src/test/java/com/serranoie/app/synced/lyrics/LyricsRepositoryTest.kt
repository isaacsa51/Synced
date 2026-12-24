package com.serranoie.app.synced.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class LyricsRepositoryTest {
    private val sampleTrack = LyricTrack("Artist", "Track", "Album", 200)
    private val primaryLines = listOf(LyricLine(1_000, "From LRCLIB"))
    private val fallbackLines = listOf(LyricLine(2_000, "From lrc.red"))

    private fun fakeProvider(
        service: LyricsService,
        block: () -> List<LyricLine>,
    ) = object : LyricsProvider {
        override val service: LyricsService = service
        override fun find(
            artist: String,
            track: String,
            album: String?,
            durationSec: Long,
            isCurrent: () -> Boolean,
        ): List<LyricLine> = block()
    }

    @Test
    fun getUsesCacheFirstAndKeepsPrimaryPriority() {
        var primaryCalls = 0
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    primaryLines
                },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    fallbackLines
                },
            )
        )

        assertEquals(primaryLines, repo.get(sampleTrack))
        assertEquals(primaryLines, repo.get(sampleTrack))
        assertEquals(1, primaryCalls)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun getWithExplicitServiceRoutesDirectlyToThatService() {
        var primaryCalls = 0
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    primaryLines
                },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    fallbackLines
                },
            )
        )

        assertEquals(fallbackLines, repo.get(sampleTrack, service = LyricsService.LRC_RED))
        assertEquals(0, primaryCalls)
        assertEquals(1, fallbackCalls)

        // Default priority lookup stays isolated from service-specific cache entry
        assertEquals(primaryLines, repo.get(sampleTrack))
        assertEquals(1, primaryCalls)
    }

    @Test
    fun fetchBypassesCacheAndUpdatesCachedResult() {
        var primaryCalls = 0
        val updatedLines = listOf(LyricLine(3_000, "Updated LRCLIB"))
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    if (primaryCalls == 1) primaryLines else updatedLines
                },
                fakeProvider(LyricsService.LRC_RED) { emptyList() },
            )
        )

        assertEquals(primaryLines, repo.get(sampleTrack))
        assertEquals(updatedLines, repo.fetch(sampleTrack))
        assertEquals(updatedLines, repo.get(sampleTrack))
        assertEquals(2, primaryCalls)
    }

    @Test
    fun checkoutReturnsProviderAndCacheMetadata() {
        var primaryCalls = 0
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    emptyList()
                },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    fallbackLines
                },
            )
        )

        val live = repo.checkout(sampleTrack)!!
        assertEquals(fallbackLines, live.lines)
        assertEquals(LyricsService.LRC_RED, live.service)
        assertFalse(live.fromCache)
        assertTrue(live.hasLyrics)

        val cached = repo.checkout(sampleTrack)!!
        assertEquals(fallbackLines, cached.lines)
        assertEquals(LyricsService.LRC_RED, cached.service)
        assertTrue(cached.fromCache)
        assertTrue(cached.hasLyrics)
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun checkoutCachesEmptyMissWhenNoServiceHasLyrics() {
        var primaryCalls = 0
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    emptyList()
                },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    emptyList()
                },
            )
        )

        val miss = repo.checkout(sampleTrack)!!
        assertEquals(emptyList<LyricLine>(), miss.lines)
        assertNull(miss.service)
        assertFalse(miss.fromCache)
        assertFalse(miss.hasLyrics)

        val cachedMiss = repo.checkout(sampleTrack)!!
        assertTrue(cachedMiss.fromCache)
        assertFalse(cachedMiss.hasLyrics)
        assertNull(cachedMiss.service)
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun clearCacheEvictsTrackOrAllEntries() {
        var primaryCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    primaryLines
                },
            )
        )

        repo.get(sampleTrack)
        repo.clearCache(sampleTrack)
        repo.get(sampleTrack)
        assertEquals(2, primaryCalls)

        repo.clearCache()
        repo.get(sampleTrack)
        assertEquals(3, primaryCalls)
    }

    @Test
    fun returnsNullWithoutCachingWhenFallbackFailsWithTransientError() {
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) { emptyList() },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    if (fallbackCalls == 1) throw IOException("timeout")
                    fallbackLines
                },
            )
        )

        assertNull(repo.get(sampleTrack))
        assertEquals(fallbackLines, repo.get(sampleTrack))
        assertEquals(2, fallbackCalls)
    }

    @Test
    fun returnsNullWithoutCachingWhenPrimaryErrorsAndFallbackHasNoResults() {
        var primaryCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) {
                    primaryCalls++
                    if (primaryCalls == 1) throw IOException("503")
                    primaryLines
                },
                fakeProvider(LyricsService.LRC_RED) { emptyList() },
            )
        )

        assertNull(repo.get(sampleTrack))
        assertEquals(primaryLines, repo.get(sampleTrack))
        assertEquals(2, primaryCalls)
    }

    @Test
    fun doesNotCallFallbackWhenCancelled() {
        var fallbackCalls = 0
        val repo: LyricsRepository = DefaultLyricsRepository(
            listOf(
                fakeProvider(LyricsService.LRCLIB) { throw CancellationException() },
                fakeProvider(LyricsService.LRC_RED) {
                    fallbackCalls++
                    fallbackLines
                },
            )
        )

        assertNull(repo.checkout(sampleTrack))
        assertEquals(0, fallbackCalls)
    }
}
