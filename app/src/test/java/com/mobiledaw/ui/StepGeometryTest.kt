package com.mobiledaw.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StepGeometryTest {
    // One bar, no gaps: 16 cells of 10 px.
    private val one = StepGeometry(width = 160f, shown = 1, barSpacing = 0f, cellGap = 0f, page = 0, bars = 8)

    @Test fun picksCellUnderFinger() {
        assertEquals(0, one.stepAt(0f))
        assertEquals(0, one.stepAt(9.9f))
        assertEquals(1, one.stepAt(10f))
        assertEquals(15, one.stepAt(159f))
    }

    @Test fun clampsOutsideTheStrip() {
        assertEquals(0, one.stepAt(-50f))
        assertEquals(15, one.stepAt(500f))
    }

    @Test fun fourBarsWithSpacingAndPage() {
        // 4 bars of 160 px, 6 px between bars, 0 gap between cells, showing bars 5-8.
        val g = StepGeometry(width = 4 * 160f + 3 * 6f, shown = 4, barSpacing = 6f, cellGap = 0f, page = 4, bars = 8)
        assertEquals(64, g.stepAt(1f))
        assertEquals(64 + 16, g.stepAt(166f + 1f))
        assertEquals(64 + 16 + 3, g.stepAt(166f + 35f))
        assertEquals(127, g.stepAt(10_000f))
        assertEquals(64, g.firstStep)
        assertEquals(127, g.lastStep)
        // centerOf and stepAt agree.
        for (s in 64..127) assertEquals(s, g.stepAt(g.centerOf(s)))
    }

    @Test fun barsPastTheEndCannotBePicked() {
        // Showing 4 bars from bar 1 of a 2-bar pattern: the empty slots clamp to the last real step.
        val g = StepGeometry(width = 4 * 100f, shown = 4, barSpacing = 0f, cellGap = 0f, page = 0, bars = 2)
        assertEquals(31, g.lastStep)
        assertEquals(31, g.stepAt(350f))
    }

    @Test fun cellGapsBelongToLeftCell() {
        val g = StepGeometry(width = 16 * 10f + 15 * 2f, shown = 1, barSpacing = 0f, cellGap = 2f, page = 0, bars = 1)
        assertEquals(0, g.stepAt(11f))
        assertEquals(1, g.stepAt(12f))
        for (s in 0..15) assertEquals(s, g.stepAt(g.centerOf(s)))
    }
}
