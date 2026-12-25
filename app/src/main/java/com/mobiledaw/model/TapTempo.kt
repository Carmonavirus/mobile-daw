package com.mobiledaw.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tap tempo: each tap's time goes in, a BPM comes out once there are two taps.
 * The BPM is the average of the last few gaps, so one early or late tap only nudges it.
 * A pause longer than [resetMs] starts a fresh count, and a tap far off the running beat
 * (a change of mind, not wobble) also starts over from the previous tap.
 */
class TapTempo(
    private val minBpm: Int = MIN_BPM,
    private val maxBpm: Int = MAX_BPM,
    private val resetMs: Long = RESET_MS,
    private val window: Int = WINDOW,
) {
    private val gaps = ArrayDeque<Long>()
    private var lastTapMs = -1L

    /** Taps in the current run (0 after a reset). */
    var taps = 0
        private set

    /** Records a tap at [nowMs] and returns the tempo so far, or null on the first tap of a run. */
    fun tap(nowMs: Long): Int? {
        val gap = if (lastTapMs < 0) -1L else nowMs - lastTapMs
        lastTapMs = nowMs
        if (gap <= 0 || gap > resetMs) {
            gaps.clear()
            taps = 1
            return null
        }
        if (gaps.isNotEmpty()) {
            val avg = gaps.average()
            // Much faster or slower than the beat so far: the tapper started a new tempo.
            if (abs(gap - avg) > avg * 0.4) gaps.clear().also { taps = 1 }
        }
        gaps.addLast(gap)
        while (gaps.size > window) gaps.removeFirst()
        taps++
        return bpmOf(gaps.average())
    }

    fun reset() {
        gaps.clear()
        lastTapMs = -1L
        taps = 0
    }

    private fun bpmOf(avgGapMs: Double): Int = (60_000.0 / avgGapMs).roundToInt().coerceIn(minBpm, maxBpm)

    companion object {
        /** Same range as DawViewModel.setBpm. */
        const val MIN_BPM = 40
        const val MAX_BPM = 240
        const val RESET_MS = 2000L
        const val WINDOW = 8
    }
}
