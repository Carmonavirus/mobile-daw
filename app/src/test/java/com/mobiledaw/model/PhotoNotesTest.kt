package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads notes off a drawn FL-style piano roll (dark grid, keyboard, green note bars). */
class PhotoNotesTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private class Roll(val w: Int, val h: Int, val px: IntArray)

    /** (pitch, start step, length in steps), FL-style: row 0 = [topPitch], one step = [step] px. */
    private fun draw(melody: List<Triple<Int, Int, Int>>, rowH: Int = 18, step: Int = 22, topPitch: Int = 84): Roll {
        val w = 1200; val h = 760; val x0 = 110; val gy = 60
        val px = IntArray(w * h) { rgb(30, 34, 38) }
        fun rect(a: Int, t: Int, b: Int, bt: Int, c: Int) {
            for (y in maxOf(0, t)..minOf(h - 1, bt)) for (x in maxOf(0, a)..minOf(w - 1, b)) px[y * w + x] = c
        }
        for (r in 0 until 36) {
            val p = topPitch - r; val y = gy + r * rowH
            val black = p.mod(12) in setOf(1, 3, 6, 8, 10)
            rect(x0, y, w - 1, y + rowH - 1, if (black) rgb(45, 58, 66) else rgb(52, 68, 78))
            rect(0, y, x0 - 2, y + rowH - 1, if (black) rgb(30, 30, 30) else rgb(225, 225, 225))
        }
        var s = 0
        while (x0 + s * step < w) {
            val x = x0 + s * step
            val c = if (s % 16 == 0) rgb(22, 28, 33) else if (s % 4 == 0) rgb(38, 48, 55) else rgb(47, 61, 70)
            rect(x, gy, x + (if (s % 16 == 0) 1 else 0), gy + 36 * rowH, c)
            s++
        }
        for ((p, st, len) in melody) {
            val y = gy + (topPitch - p) * rowH
            val a = x0 + st * step; val b = x0 + (st + len) * step - 1
            rect(a, y + 1, b, y + rowH - 1, rgb(61, 111, 70)) // border
            rect(a + 1, y + 2, b - 1, y + rowH - 2, rgb(122, 222, 140))
        }
        return Roll(w, h, px)
    }

    private val melody = listOf(
        Triple(72, 0, 2), Triple(75, 2, 2), Triple(79, 4, 4), Triple(77, 8, 2), Triple(75, 10, 2),
        Triple(74, 12, 4), Triple(72, 16, 1), Triple(72, 17, 1), Triple(70, 18, 2), Triple(67, 20, 6),
        Triple(68, 26, 2), Triple(72, 28, 4), Triple(75, 28, 4), Triple(79, 28, 4),
    )

    private fun expected() = melody.map { (p, s, l) -> Triple(p, s * TICKS_PER_STEP, l * TICKS_PER_STEP) }.toSet()

    @Test
    fun readsNotesStepsAndBarsFromTheGrid() {
        val roll = draw(melody)
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h, key = 0, minor = true)
        assertNotNull(scan)
        val notes = PhotoNotes.toNotes(scan!!, TICKS_PER_STEP)
        assertEquals(expected(), notes.map { Triple(it.pitch, it.start, it.length) }.toSet())
    }

    @Test
    fun straightensATiltedPhoto() {
        val roll = draw(melody)
        val tilted = PhotoNotes.rotate(roll.px, roll.w, roll.h, 2f)
        val tilt = PhotoNotes.tiltDegrees(tilted, roll.w, roll.h)
        assertTrue("tilt $tilt", kotlin.math.abs(tilt - 2f) < 0.3f)
        val straight = PhotoNotes.rotate(tilted, roll.w, roll.h, -tilt)
        val scan = PhotoNotes.scan(straight, roll.w, roll.h, key = 0, minor = true)!!
        val got = PhotoNotes.toNotes(scan, TICKS_PER_STEP).map { Triple(it.pitch, it.start, it.length) }.toSet()
        // Same tune, maybe in another octave/position: compare relative to the first note.
        fun rel(s: Set<Triple<Int, Int, Int>>): Set<Triple<Int, Int, Int>> {
            val p0 = s.minOf { it.first }; val t0 = s.minOf { it.second }
            return s.map { Triple(it.first - p0, it.second - t0, it.third) }.toSet()
        }
        assertEquals(rel(expected()), rel(got))
    }

    @Test
    fun noteNamesAndBarNumbersInThePhotoWin() {
        val roll = draw(melody, topPitch = 84)
        // FL calls MIDI 72 "C6" (middle C is "C5"): the word sits on the C row at y = 60 + (84 - 72)·18, and bar numbers 1 and 2 above.
        val words = listOf(
            PhotoWord("C6", 113f, 60f + 12 * 18 + 3, 125f, 60f + 12 * 18 + 14),
            PhotoWord("1", 113f, 44f, 119f, 54f),
            PhotoWord("2", 113f + 352, 44f, 119f + 352, 54f),
        )
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h, words, key = 5, minor = false)!!
        assertTrue(scan.pitchFromText)
        assertTrue(scan.barsFromText)
        assertEquals(352f, scan.barWidth, 1f)
        val notes = PhotoNotes.toNotes(scan, TICKS_PER_STEP)
        assertEquals(expected(), notes.map { Triple(it.pitch, it.start, it.length) }.toSet())
    }

    @Test
    fun flNoteNames() {
        assertEquals(60, PhotoNotes.flPitch("C5"))
        assertEquals(61, PhotoNotes.flPitch("C#5"))
        assertEquals(70, PhotoNotes.flPitch("Bb5"))
        assertEquals(null, PhotoNotes.flPitch("12"))
    }
}
