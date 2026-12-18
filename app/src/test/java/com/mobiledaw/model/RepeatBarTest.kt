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
