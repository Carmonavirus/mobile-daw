package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapTempoTest {
    private fun tapEvery(t: TapTempo, gapMs: Long, count: Int, start: Long = 0L): Int? {
        var bpm: Int? = null
        repeat(count) { bpm = t.tap(start + it * gapMs) }
        return bpm
    }

    @Test fun firstTapGivesNothing() {
        assertNull(TapTempo().tap(1000))
    }

    @Test fun steadyTapsGiveTheirTempo() {
        assertEquals(120, tapEvery(TapTempo(), 500, 2))
        assertEquals(120, tapEvery(TapTempo(), 500, 6))
        assertEquals(90, tapEvery(TapTempo(), 667, 5))
        assertEquals(140, tapEvery(TapTempo(), 429, 8))
    }

    @Test fun averagesWobblyTaps() {
        val t = TapTempo()
        val times = longOf(0, 480, 1010, 1490, 2005, 2500)
        var bpm: Int? = null
        times.forEach { bpm = t.tap(it) }
        assertEquals(120, bpm)
    }

    @Test fun pauseStartsOver() {
        val t = TapTempo()
        tapEvery(t, 500, 4)
        assertNull(t.tap(1500 + 2500))
        assertEquals(1, t.taps)
        assertEquals(100, t.tap(4000 + 600))
    }

    @Test fun newTempoDropsTheOldOne() {
        val t = TapTempo()
        tapEvery(t, 500, 5) // 120
        // Switch to 60 BPM straight away: the first long gap already reads 60, not a blend.
        assertEquals(60, t.tap(2000 + 1000))
        assertEquals(60, t.tap(3000 + 1000))
    }

    @Test fun clampsToRange() {
        assertEquals(TapTempo.MAX_BPM, tapEvery(TapTempo(), 100, 4))
        // 1900 ms gaps = ~32 BPM, still under the reset pause.
        assertEquals(TapTempo.MIN_BPM, tapEvery(TapTempo(), 1900, 3))
    }

    @Test fun keepsOnlyRecentTaps() {
        val t = TapTempo()
        tapEvery(t, 600, 4) // 100 BPM
        // Drift gradually to 120: once the window is full of 500s it reads 120 exactly.
        var now = 1800L
        listOf(570L, 540L, 520L, 500L).forEach { now += it; t.tap(now) }
        var bpm: Int? = null
        repeat(TapTempo.WINDOW) { now += 500; bpm = t.tap(now) }
        assertEquals(120, bpm)
    }

    private fun longOf(vararg v: Long) = v.toList()
}
