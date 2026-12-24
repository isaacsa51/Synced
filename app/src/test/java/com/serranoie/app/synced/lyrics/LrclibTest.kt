package com.serranoie.app.synced.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LrclibTest {
    @Test
    fun parsesSyncedLyrics() {
        val lines = Lrclib.parse("[00:12.50] Hello\n[01:02.00][00:05.00] Chorus\nno tag\n[00:20.00]")
        assertEquals(
            listOf(
                LyricLine(5_000, "Chorus"),
                LyricLine(12_500, "Hello"),
                LyricLine(20_000, ""),
                LyricLine(62_000, "Chorus"),
            ),
            lines,
        )
    }

    @Test
    fun stripsEnhancedLrcWordTimestampsAndMetadataHeaders() {
        val lrc = """
            [ti:Creep]
            [ar:Radiohead]
            [length:03:58]

            [00:19.76]<00:19.76>When <00:20.11>you were <00:20.33>here <00:20.61>before <00:21.90>
            [00:24.59]<00:24.59>syl<00:24.80>la<00:25.00>ble <00:25.50>
        """.trimIndent()
        assertEquals(
            listOf(
                LyricLine(19_760, "When you were here before"),
                LyricLine(24_590, "syllable"),
            ),
            Lrclib.parse(lrc),
        )
    }
}
