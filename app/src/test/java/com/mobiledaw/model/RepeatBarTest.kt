package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatBarTest {
    private fun hit(step: Int) = Note(step * TICKS_PER_STEP, TICKS_PER_STEP, 39)

    @Test fun clapInBarOneLandsInEveryBar() {
        val out = repeatFirstBar(listOf(hit(4), hit(12)), bars = 4)
        val steps = out.map { it.start / TICKS_PER_STEP }
        assertEquals(listOf(4, 12, 20, 28, 36, 44, 52, 60), steps)
    }

    @Test fun laterBarsAreReplacedNotAddedTo() {
        val out = repeatFirstBar(listOf(hit(4), hit(18), hit(33)), bars = 3)
        assertEquals(listOf(4, 20, 36), out.map { it.start / TICKS_PER_STEP })
    }

    @Test fun lengthAndOneBarPatternsUnchanged() {
        val one = listOf(hit(0), hit(8))
        assertEquals(one, repeatFirstBar(one, bars = 1))
    }

    @Test fun emptyFirstBarClearsTheRest() {
        assertEquals(emptyList<Note>(), repeatFirstBar(listOf(hit(20)), bars = 2))
    }

    @Test fun notesPastTheEndAreKept() {
        val out = repeatFirstBar(listOf(hit(0), hit(40)), bars = 2)
        assertEquals(listOf(0, 16, 40), out.map { it.start / TICKS_PER_STEP })
    }
}

class CopyToNextBarsTest {
    private fun hit(step: Int) = Note(step * TICKS_PER_STEP, TICKS_PER_STEP, 36)
    private fun steps(notes: List<Note>) = notes.map { it.start / TICKS_PER_STEP }

    @Test fun fourBarsFillTheEmptyFourOfAnEightBarPattern() {
        // Kicks in bars 1-4 (last one in bar 4), bars 5-8 empty: like marc's screenshot.
        val out = copyToNextBars(listOf(hit(0), hit(6), hit(20), hit(50)), bars = 8)!!
        assertEquals(8, out.bars)
        assertEquals(4, out.usedBars)
        assertEquals(listOf(0, 6, 20, 50, 64, 70, 84, 114), steps(out.notes))
    }

    @Test fun twoBarsRepeatUntilTheEnd() {
        val out = copyToNextBars(listOf(hit(0), hit(20)), bars = 8)!!
        assertEquals(8, out.bars)
        assertEquals(listOf(0, 20, 32, 52, 64, 84, 96, 116), steps(out.notes))
    }

    @Test fun oddSpanIsCutAtThePatternEnd() {
        // Bars 1-3 into an 4-bar pattern: bar 4 gets bar 1 only.
        val out = copyToNextBars(listOf(hit(0), hit(20), hit(36)), bars = 4)!!
        assertEquals(listOf(0, 20, 36, 48), steps(out.notes))
    }

    @Test fun fullPatternGrowsToDouble() {
        val out = copyToNextBars(listOf(hit(0), hit(60)), bars = 4)!!
        assertEquals(8, out.bars)
        assertEquals(listOf(0, 60, 64, 124), steps(out.notes))
    }

    @Test fun growthStopsAtMaxBars() {
        val out = copyToNextBars(listOf(hit(0), hit(11 * 16)), bars = 12, maxBars = 16)!!
        assertEquals(16, out.bars)
        assertEquals(listOf(0, 176, 192), steps(out.notes))
    }

    @Test fun noNotesOrNoRoomGivesNull() {
        assertEquals(null, copyToNextBars(emptyList(), bars = 8))
        assertEquals(null, copyToNextBars(listOf(hit(16 * 15)), bars = 16, maxBars = 16))
    }

    @Test fun longNotesAreTrimmedAtTheEnd() {
        val long = Note(0, 2 * TICKS_PER_BAR, 36)
        val out = copyToNextBars(listOf(long, hit(32)), bars = 4)!!
        val copy = out.notes.last()
        assertEquals(3 * TICKS_PER_BAR, copy.start)
        assertEquals(TICKS_PER_BAR, copy.length)
    }
}
