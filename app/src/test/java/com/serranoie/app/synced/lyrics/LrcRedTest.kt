package com.serranoie.app.synced.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcRedTest {
    @Test
    fun selectsExactMatchOverCoversAndWrongDurations() {
        val hits = listOf(
            LrcRed.Hit(
                isrc = "GBAYE9300465",
                title = "Creep (Acoustic)",
                artist = "Radiohead",
                album = "Creep - EP",
                duration = 258.64,
                byModel = true,
            ),
            LrcRed.Hit(
                isrc = "QT62W2560642",
                title = "Creep (Radiohead Cover)",
                artist = "Cover by Ice",
                album = "Creep (Radiohead Cover) - Single",
                duration = 238.90,
            ),
            LrcRed.Hit(
                isrc = "GBAYE9200070",
                title = "Creep",
                artist = "Radiohead",
                album = "Pablo Honey",
                duration = 238.64,
            ),
        )

        val candidates = LrcRed.selectCandidates(
            hits = hits,
            artist = "Radiohead",
            track = "Creep",
            album = "Pablo Honey",
            durationSec = 238,
        )

        assertEquals(listOf("GBAYE9200070"), candidates)
    }

    @Test
    fun ranksByExactMatchAlbumAndNonModelWhenDurationUnknown() {
        val hits = listOf(
            LrcRed.Hit(
                isrc = "ISRC_PARTIAL",
                title = "Creep (Acoustic)",
                artist = "Radiohead",
                album = "Creep - EP",
                duration = 258.0,
                byModel = false,
            ),
            LrcRed.Hit(
                isrc = "ISRC_MODEL",
                title = "Creep",
                artist = "Radiohead",
                album = "Pablo Honey",
                duration = 238.6,
                byModel = true,
            ),
            LrcRed.Hit(
                isrc = "ISRC_BEST",
                title = "Creep",
                artist = "Radiohead",
                album = "Pablo Honey",
                duration = 238.6,
                byModel = false,
            ),
            LrcRed.Hit(
                isrc = "ISRC_OTHER_ALBUM",
                title = "Creep",
                artist = "Radiohead",
                album = "Best Of",
                duration = 238.6,
                byModel = false,
            ),
        )

        val candidates = LrcRed.selectCandidates(
            hits = hits,
            artist = "Radiohead",
            track = "Creep",
            album = "Pablo Honey",
            durationSec = 0,
        )

        assertEquals(listOf("ISRC_BEST", "ISRC_MODEL", "ISRC_OTHER_ALBUM"), candidates)
    }

    @Test
    fun matchesApostrophesPunctuationAndUnicode() {
        val hits = listOf(
            LrcRed.Hit(
                isrc = "ISRC_APOS",
                title = "Don’t Stop Me Now",
                artist = "Queen",
                duration = 209.4,
            ),
            LrcRed.Hit(
                isrc = "ISRC_JP",
                title = "夜に駆ける",
                artist = "YOASOBI",
                duration = 261.0,
            ),
        )

        assertEquals(
            listOf("ISRC_APOS"),
            LrcRed.selectCandidates(hits, "Queen", "Dont Stop Me Now", null, 209),
        )
        assertEquals(
            listOf("ISRC_JP"),
            LrcRed.selectCandidates(hits, "YOASOBI", "夜に駆ける", null, 261),
        )
    }
}
