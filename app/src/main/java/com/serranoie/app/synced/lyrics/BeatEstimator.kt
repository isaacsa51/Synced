package com.serranoie.app.synced.lyrics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class Beat(val periodMs: Float, val offsetMs: Float, val beatsPerBar: Int = 4)

data class Verse(val startMs: Long, val beat: Beat)

/**
 * Estimates a track's beat grid from its synced lyrics alone.
 *
 * Lyric phrases tend to start at the same point of a bar, so this fits a bar grid to the line timestamps, picks 4
 * or 3 beats per bar, then fine-tunes the beat on the lines that sit on it. Fitting single beats from scratch doesn't
 * work on real lyrics: hand-made LRC timings are off by 100–200 ms and lines come in on pickups and off-beats, which is
 * noise the size of a beat but small next to a bar.
 * Returns null when the lines don't agree on any grid better than chance; the host then keeps its free-running lights.
 */
object BeatEstimator {
    private const val BEATS_PER_BAR = 4
    private const val MIN_BAR_MS = 1333.0
    private const val MAX_BAR_MS = 4000.0
    private const val COARSE_STEP_MS = 1.0
    private const val FINE_STEP_MS = 0.02
    private const val MIN_LINES = 16
    private const val PREFERRED_BAR_MS = 2000.0
    private const val PREFERENCE_OCTAVES = 1.0
    private const val CHANCE_FACTOR = 3.0
    private const val MIN_ALIGNMENT = 0.3
    private val TRIPLE_DIVISIONS = listOf(3, 6)
    private const val DOWNBEAT_WINDOW = 0.12
    private const val MIN_OFF_DOWNBEAT = 6
    private const val METER_MARGIN = 0.4
    private const val INLIER_PASSES = 2
    private const val BEAT_INLIER_SHARE = 0.25
    private const val VERSE_LINES = 8
    private const val MIN_VERSE_LINES = 3
    private const val VERSE_GAP_BEATS = 8

    fun estimate(lines: List<LyricLine>): Beat? {
        val onsets = lines.map { it.timeMs.toDouble() }.filter { it > 0 }.distinct()
        if (onsets.size < MIN_LINES) return null
        val n = onsets.size

        fun align(period: Double, points: List<Double> = onsets): Pair<Double, Double> {
            var c = 0.0
            var s = 0.0
            for (t in points) {
                val a = 2 * PI * t / period
                c += cos(a)
                s += sin(a)
            }
            return hypot(c, s) / points.size to atan2(s, c)
        }

        fun preference(period: Double): Double {
            val octaves = ln(period / PREFERRED_BAR_MS) / ln(2.0) / PREFERENCE_OCTAVES
            return exp(-0.5 * octaves * octaves)
        }

        var best = MIN_BAR_MS
        var bestScore = -1.0
        var p = MIN_BAR_MS
        while (p <= MAX_BAR_MS) {
            val score = align(p).first * preference(p)
            if (score > bestScore) {
                bestScore = score
                best = p
            }
            p += COARSE_STEP_MS
        }
        var bar = best
        var barAlign = align(best)
        p = best - COARSE_STEP_MS
        while (p <= best + COARSE_STEP_MS) {
            val a = align(p)
            if (a.first > barAlign.first) {
                barAlign = a
                bar = p
            }
            p += FINE_STEP_MS
        }

        val (alignment, barPhase) = barAlign
        if (alignment < max(MIN_ALIGNMENT, CHANCE_FACTOR / sqrt(n.toDouble()))) return null

        var barStart = wrap(barPhase / (2 * PI) * bar, bar)
        repeat(INLIER_PASSES) {
            val downbeats = onsets.filter { abs(residual(it - barStart, bar)) < bar * DOWNBEAT_WINDOW }
            if (downbeats.size >= MIN_LINES / 2) barStart = wrap(align(bar, downbeats).second / (2 * PI) * bar, bar)
        }
        val beatsPerBar = beatsPerBar(onsets.map { wrap(it - barStart, bar) / bar })
        val roughBeat = bar / beatsPerBar
        val (beat, beatPhase) = fitGrid(onsets, roughBeat, wrap(align(roughBeat).second / (2 * PI) * roughBeat, roughBeat))
        val snapped = beatPhase + Math.round((barStart - beatPhase) / beat) * beat
        return Beat(beat.toFloat(), wrap(snapped, beat * beatsPerBar).toFloat(), beatsPerBar)
    }

    /**
     * Splits the lyrics into verses (up to [VERSE_LINES] lines, broken at long instrumental gaps) and re-fits the
     * beat's phase on each one, keeping the song-wide tempo. One phase for the whole song fails on songs whose
     * sections enter at different points of the bar (pickups in the verse, late entries in the chorus), and a small
     * tempo error adds up over minutes; a phase per verse keeps both bounded to one verse.
     * Verses with too few lines to trust keep the song-wide phase.
     */
    fun verses(lines: List<LyricLine>, beat: Beat): List<Verse> {
        val period = beat.periodMs.toDouble()
        val bar = period * beat.beatsPerBar
        val groups = mutableListOf<MutableList<Long>>()
        for (t in lines.map { it.timeMs }.filter { it > 0 }.distinct().sorted()) {
            val group = groups.lastOrNull()
            if (group == null || group.size >= VERSE_LINES || t - group.last() > VERSE_GAP_BEATS * period) {
                groups += mutableListOf(t)
            } else {
                group += t
            }
        }
        return groups.map { group ->
            var c = 0.0
            var s = 0.0
            for (t in group) {
                val a = 2 * PI * (t - beat.offsetMs) / period
                c += cos(a)
                s += sin(a)
            }
            val shift = if (group.size < MIN_VERSE_LINES) 0.0 else atan2(s, c) / (2 * PI) * period
            Verse(group.first(), beat.copy(offsetMs = wrap(beat.offsetMs + shift, bar).toFloat()))
        }
    }

    /**
     * The fit finds where phrases repeat, not how many beats fill that span. Lines on the downbeat fit any
     * division, so only the rest vote: each scores how close it sits to a beat of a k-beat grid anchored on the
     * downbeat. Downbeat lines are left out because jitter hurts short beats more and would tilt the vote. 3 and 6
     * cover 3/4 found as one or two bars; 4 wins unless a triple grid fits much better, because on real 4/4 lyrics
     * the 6 grid scores up to ~0.33 by chance while true 3/4 scores 0.7+.
     */
    private fun beatsPerBar(barPositions: List<Double>): Int {
        val offDownbeat = barPositions.filter { it in DOWNBEAT_WINDOW..1 - DOWNBEAT_WINDOW }
        if (offDownbeat.size < MIN_OFF_DOWNBEAT) return BEATS_PER_BAR
        fun score(k: Int) = offDownbeat.sumOf { cos(2 * PI * k * it) } / offDownbeat.size
        val triple = TRIPLE_DIVISIONS.maxBy(::score)
        return if (score(triple) > max(score(BEATS_PER_BAR), 0.0) + METER_MARGIN) triple else BEATS_PER_BAR
    }

    /**
     * Least-squares fit of `t = phase + period · k` over the lines near the grid, k being each line's beat number.
     * The circular fit leaves the period a fraction of a ms off, which adds up to tens of ms by the end of a song;
     * this fixes period and phase together, and off-grid lines can't drag it because they're left out.
     */
    private fun fitGrid(onsets: List<Double>, period: Double, phase: Double): Pair<Double, Double> {
        var p = period
        var ph = phase
        repeat(INLIER_PASSES) {
            val points = onsets.filter { abs(residual(it - ph, p)) < p * BEAT_INLIER_SHARE }
            if (points.size < MIN_LINES / 2) return p to wrap(ph, p)
            val ks = points.map { Math.round((it - ph) / p).toDouble() }
            val kMean = ks.average()
            val tMean = points.average()
            val spread = ks.sumOf { (it - kMean) * (it - kMean) }
            if (spread == 0.0) return p to wrap(ph, p)
            p = points.indices.sumOf { (ks[it] - kMean) * (points[it] - tMean) } / spread
            ph = tMean - p * kMean
        }
        return p to wrap(ph, p)
    }

    private fun residual(value: Double, period: Double) = wrap(value + period / 2, period) - period / 2

    private fun wrap(value: Double, period: Double) = (value % period + period) % period
}
