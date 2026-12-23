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


    /**
     * marc's FL screenshot (2026-12-22, a YouTube video paused on FL's piano roll), redrawn:
     * pale lavender notes with faint borders and their names at the start, every grid line
     * equally faint (bars look like beats), white keyboard, 4 bars numbered 1–5 on top.
     * It read as ~16 bars before: the notes weren't colourful enough and bars came from beats.
     */
    private val marcsNotes = listOf(
        "B6" to (10 to 12), "A6" to (14 to 12), "Ab6" to (4 to 9), "Ab6" to (24 to 16), "Gb6" to (40 to 14),
        "E6" to (0 to 9), "E6" to (46 to 14), "D6" to (50 to 7), "D6" to (58 to 4), "Db6" to (28 to 16),
        "Db6" to (54 to 10), "B5" to (16 to 16), "B5" to (40 to 16), "A5" to (6 to 9), "A5" to (33 to 16),
        "A5" to (49 to 9), "Ab5" to (0 to 12), "Ab5" to (20 to 16), "Ab5" to (56 to 4), "Gb5" to (32 to 16),
        "Gb5" to (48 to 14), "E5" to (6 to 9), "E5" to (18 to 16), "D5" to (34 to 16), "D5" to (50 to 14),
        "Db5" to (4 to 12), "Db5" to (16 to 16), "A4" to (0 to 12), "B3" to (32 to 16), "B3" to (48 to 16),
        "A3" to (16 to 16), "Gb3" to (0 to 12),
    )

    /** [late] = steps before the tune starts; [marks] = draw the toolbar's icons and the bar numbers. */
    private fun drawMarcs(late: Int = 0, marks: Boolean = false): Pair<Roll, List<PhotoWord>> {
        val w = 1665 + late * 25; val h = 1080; val x0 = 100; val top = 163; val rowH = 18.27f; val step = 24.15f
        val px = IntArray(w * h) { rgb(22, 24, 23) }
        fun rect(a: Int, t: Int, b: Int, bt: Int, c: Int) {
            for (y in maxOf(0, t)..minOf(h - 1, bt)) for (x in maxOf(0, a)..minOf(w - 1, b)) px[y * w + x] = c
        }
        // Every step line alike, darker than the background.
        var s = 0
        while (x0 + s * step < w) { val x = (x0 + s * step).toInt(); rect(x, 60, x, 960, rgb(12, 14, 13)); s++ }
        // Keyboard and the tab above it.
        rect(10, 60, 97, 960, rgb(225, 225, 228))
        for (k in 0 until 26) rect(10, 90 + k * 36, 66, 100 + k * 36, rgb(30, 30, 32))
        rect(12, 10, 97, 55, rgb(206, 201, 224))
        rect(100, 36, 107, 46, rgb(206, 201, 224)) // playhead arrow
        val words = ArrayList<PhotoWord>()
        for ((name, at) in marcsNotes) {
            val st = at.first + late; val len = at.second
            val pitch = PhotoNotes.flPitch(name)!!
            val y = (top + (83 - pitch) * rowH).toInt()
            val a = (x0 + st * step).toInt(); val b = (x0 + (st + len) * step).toInt() - 1
            rect(a, y - 8, b, y + 8, rgb(190, 186, 206))
            rect(a + 1, y - 7, b - 1, y + 7, rgb(206, 201, 224))
            // The name: a few grey glyph strokes at the start.
            for (g in 0 until 3) rect(a + 3 + g * 5, y - 4, a + 5 + g * 5, y + 4, rgb(120, 116, 135))
            words += PhotoWord(name, a + 2f, y - 5f, a + 18f, y + 5f)
        }
        for (n in 2..5) words += PhotoWord("$n", x0 + (n - 1) * 16 * step + 2, 40f, x0 + (n - 1) * 16 * step + 9, 50f)
        if (marks) {
            for ((x, c) in listOf(62 to rgb(120, 220, 140), 86 to rgb(120, 220, 140), 180 to rgb(230, 180, 70), 206 to rgb(230, 230, 230))) rect(x, 14, x + 13, 28, c)
            for (n in 2..5) {
                val x = (x0 + (n - 1) * 16 * step).toInt() + 1
                rect(x, 40, x + 5, 41, rgb(150, 150, 150)); rect(x + 4, 40, x + 5, 49, rgb(150, 150, 150)); rect(x, 48, x + 5, 49, rgb(150, 150, 150))
            }
        }
        // Velocity stems under the roll.
        for ((_, at) in marcsNotes) { val x = (x0 + at.first * step).toInt(); rect(x, 1020, x + 1, 1080, rgb(200, 200, 205)) }
        return Roll(w, h, px) to words
    }

    private fun marcsExpected() = marcsNotes.map { (name, at) ->
        Triple(PhotoNotes.flPitch(name)!!, at.first * TICKS_PER_STEP, at.second * TICKS_PER_STEP)
    }.toSet()

    @Test
    fun marcsScreenshotFourBarsWithoutText() {
        val (roll, _) = drawMarcs()
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h)!!
        assertEquals(24.15f * 16, scan.barWidth, 3f)
        val got = PhotoNotes.toNotes(scan, TICKS_PER_STEP).map { Triple(it.pitch, it.start, it.length) }.toSet()
        // No text reader: same tune, pitch may sit in another octave/key.
        val shift = marcsExpected().minOf { it.first } - got.minOf { it.first }
        assertEquals(marcsExpected(), got.map { Triple(it.first + shift, it.second, it.third) }.toSet())
    }

    /**
     * marc's screenshot with FL's toolbar in it (2026-12-23): the icons were read as notes and bar
     * 1 came out 3 beats early. The bar numbers say where bars start, also when the tune starts late.
     */
    @Test
    fun barNumbersSayWhereBarsStart() {
        for (late in listOf(0, 4)) {
            val (roll, _) = drawMarcs(late, marks = true)
            val scan = PhotoNotes.scan(roll.px, roll.w, roll.h)!!
            val got = PhotoNotes.toNotes(scan, TICKS_PER_STEP).map { Triple(it.pitch, it.start, it.length) }.toSet()
            val shift = marcsExpected().minOf { it.first } - got.minOf { it.first }
            assertEquals(marcsExpected().map { Triple(it.first, it.second + late * TICKS_PER_STEP, it.third) }.toSet(), got.map { Triple(it.first + shift, it.second, it.third) }.toSet())
        }
    }

    @Test
    fun marcsScreenshotWithNamesAndBarNumbers() {
        val (roll, words) = drawMarcs()
        // The phone's reader sometimes drops the flat or reads it as ♭: the majority wins.
        val noisy = words.mapIndexed { i, wd -> if (i % 5 == 2) wd.copy(text = wd.text.replace("b", "")) else if (i % 5 == 3) wd.copy(text = wd.text.replace("b", "♭")) else wd }
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h, noisy)!!
        assertTrue(scan.pitchFromText)
        assertTrue(scan.barsFromText)
        val got = PhotoNotes.toNotes(scan, TICKS_PER_STEP).map { Triple(it.pitch, it.start, it.length) }.toSet()
        assertEquals(marcsExpected(), got)
    }

    /**
     * marc's second FL screenshot, redrawn: a sample browser with a column of white icons beside
     * the roll, 12 notes that mostly start on half bars, beat lines darker than step lines. The
     * icons set the row height before (every note read twice) and the pitch was a guess.
     */
    private val secondNotes = listOf(
        "Db7" to (56 to 8), "B6" to (16 to 9), "B6" to (48 to 9), "A6" to (0 to 9), "A6" to (32 to 16),
        "Ab6" to (24 to 9), "E6" to (8 to 16), "A5" to (32 to 32), "Ab5" to (0 to 32),
        "B3" to (32 to 32), "A3" to (16 to 16), "Gb3" to (0 to 16),
    )

    private fun drawSecond(): Roll {
        val w = 2340; val h = 1080; val x0 = 478; val rowH = 18.27f; val step = 14.35f
        val px = IntArray(w * h) { rgb(22, 24, 23) }
        fun rect(a: Int, t: Int, b: Int, bt: Int, c: Int) {
            for (y in maxOf(0, t)..minOf(h - 1, bt)) for (x in maxOf(0, a)..minOf(w - 1, b)) px[y * w + x] = c
        }
        fun rowY(pitch: Int) = 135 + (85 - pitch) * rowH
        for (s in 0..128) { val x = (x0 + s * step).toInt(); rect(x, 60, x, 960, if (s % 4 == 0) rgb(8, 10, 9) else rgb(17, 19, 18)) }
        // The sample browser: a white icon on every line.
        for (k in 0 until 36) rect(62, 60 + k * 26, 74, 72 + k * 26, rgb(230, 230, 230))
        // The keyboard.
        rect(390, 60, 474, 960, rgb(200, 200, 208))
        for (p in 41..88) if (p % 12 in listOf(1, 3, 6, 8, 10)) rect(390, (rowY(p) - 9).toInt(), 445, (rowY(p) + 8).toInt(), rgb(30, 30, 32))
        for ((name, at) in secondNotes) {
            val y = rowY(PhotoNotes.flPitch(name)!!).toInt()
            val a = (x0 + at.first * step).toInt(); val b = (x0 + (at.first + at.second) * step).toInt() - 1
            rect(a, y - 8, b, y + 8, rgb(206, 201, 224))
            for (g in 0 until 3) rect(a + 2 + g * 5, y - 4, a + 4 + g * 5, y + 4, rgb(120, 116, 135))
        }
        return Roll(w, h, px)
    }

    @Test
    fun marcsSecondScreenshotPitchFromTheKeys() {
        val roll = drawSecond()
        assertEquals(0f, PhotoNotes.tiltDegrees(roll.px, roll.w, roll.h), 0.1f)
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h)!!
        val expected = secondNotes.map { (name, at) -> Triple(PhotoNotes.flPitch(name)!!, at.first * TICKS_PER_STEP, at.second * TICKS_PER_STEP) }.toSet()
        assertEquals(1, scan.pitchClass)
        assertEquals(expected, PhotoNotes.toNotes(scan, TICKS_PER_STEP).map { Triple(it.pitch, it.start, it.length) }.toSet())
    }

    @Test
    fun namesOnTheEnlargedSheetSetTheOctave() {
        val roll = drawSecond()
        val scan = PhotoNotes.scan(roll.px, roll.w, roll.h)!!
        val wrong = scan.copy(topPitch = scan.topPitch + 12)
        val sheet = PhotoNotes.nameSheet(roll.px, roll.w, roll.h, wrong)!!
        // Read back with every flat sign lost: the keyboard puts those right.
        val words = sheet.rows.mapIndexed { i, row ->
            val name = secondNotes.first { PhotoNotes.flPitch(it.first) == scan.pitchOf(row) }.first.replace("b", "")
            PhotoWord(name, 24f, i * sheet.stripH + 28f, 90f, i * sheet.stripH + 56f)
        }
        val fixed = PhotoNotes.withNames(wrong, sheet, words)
        assertEquals(85, fixed.topPitch)
        assertTrue(fixed.pitchFromText)
    }

    @Test
    fun flNoteNames() {
        assertEquals(60, PhotoNotes.flPitch("C5"))
        assertEquals(61, PhotoNotes.flPitch("C#5"))
        assertEquals(70, PhotoNotes.flPitch("Bb5"))
        assertEquals(null, PhotoNotes.flPitch("12"))
    }
}
