package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FoundNotesToPianoTest {
    // At 120 bpm one beat is 0.5 s, so one 1/16 step is 0.125 s.
    private fun n(start: Float, end: Float, midi: Float, level: Float = 1f) = FoundNote(start, end, midi, level)

    @Test
    fun snapsToSteps() {
        val notes = foundNotesToPiano(listOf(n(0.51f, 0.99f, 63.2f)), 120)
        assertEquals(listOf(Note(start = 4 * TICKS_PER_STEP, length = 4 * TICKS_PER_STEP, pitch = 63, velocity = 127)), notes)
    }

    @Test
    fun dropsBlipsAndKeepsShortNotesAtOneStep() {
        val notes = foundNotesToPiano(listOf(n(0f, 0.03f, 60f), n(1f, 1.07f, 61f)), 120)
        assertEquals(1, notes.size)
        assertEquals(61, notes[0].pitch)
        assertEquals(TICKS_PER_STEP, notes[0].length)
    }

    @Test
    fun sameKeyNotesDoNotOverlap() {
        val notes = foundNotesToPiano(listOf(n(0f, 0.6f, 60f), n(0.5f, 1f, 60f), n(0.5f, 0.6f, 60f)), 120)
        assertEquals(2, notes.size)
        assertEquals(0, notes[0].start)
        assertEquals(notes[1].start, notes[0].length)
    }

    @Test
    fun dropsNotesPastTheLastBar() {
        val bar = 2f // 4 beats at 120 bpm
        val notes = foundNotesToPiano(listOf(n(bar * MAX_BARS + 0.1f, bar * MAX_BARS + 1f, 60f), n(0f, 0.5f, 62f)), 120)
        assertEquals(listOf(62), notes.map { it.pitch })
    }

    @Test
    fun quieterNotesAreSofter() {
        val notes = foundNotesToPiano(listOf(n(0f, 0.5f, 60f, 0f), n(1f, 1.5f, 62f, 1f)), 120)
        assertEquals(60, notes[0].velocity)
        assertEquals(127, notes[1].velocity)
    }
}
