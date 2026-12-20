package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteToolsTest {
    private val bar = Note(0, TICKS_PER_BAR, 60)

    @Test fun cutSnapsToTheGrid() {
        assertEquals(TICKS_PER_STEP * 5, NoteTools.cutTick(bar, TICKS_PER_STEP * 5.3f, TICKS_PER_STEP))
    }

    @Test fun cutFallsBackToExactTickNearTheEdges() {
        val short = Note(0, TICKS_PER_STEP, 60)
        // A 1/16 note with a 1/4 grid: no grid line inside, so cut where the finger is.
        assertEquals(10, NoteTools.cutTick(short, 10f, TICKS_PER_BEAT))
        assertNull(NoteTools.cutTick(short, 0f, TICKS_PER_BEAT))
    }

    @Test fun cutMakesTwoNotesThatFillTheOriginal() {
        val out = NoteTools.cut(listOf(bar, Note(0, 24, 64)), setOf(0), TICKS_PER_BEAT)
        assertEquals(3, out.size)
        assertEquals(Note(0, TICKS_PER_BEAT, 60), out[0])
        assertEquals(Note(TICKS_PER_BEAT, TICKS_PER_BAR - TICKS_PER_BEAT, 60), out[1])
        assertEquals(Note(0, 24, 64), out[2])
    }

    @Test fun mutedNotesDoNotPlay() {
        val muted = NoteTools.toggleMute(listOf(bar, Note(0, 24, 64)), setOf(0))
        assertTrue(muted[0].muted)
        val ch = Channel(1, "Keys", Instrument.values().first())
        val pattern = Pattern(1, "P", 1, mapOf(1L to muted))
        val events = SequenceCompiler.pattern(Project(name = "T", channels = listOf(ch), patterns = listOf(pattern)), pattern).events
        assertEquals(5, events.size) // only the unmuted note
        assertEquals(64, events[3])
        // Toggle again: back on.
        assertTrue(NoteTools.toggleMute(muted, setOf(0)).none { it.muted })
    }

    @Test fun mixedSelectionAllMutes() {
        val mixed = listOf(bar.copy(muted = true), Note(0, 24, 64))
        assertTrue(NoteTools.toggleMute(mixed, setOf(0, 1)).all { it.muted })
    }
}
