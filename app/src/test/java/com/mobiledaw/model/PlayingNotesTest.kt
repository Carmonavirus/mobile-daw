package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayingNotesTest {
    private val drum = Instrument.values().first { it.isDrum }
    private val synth = Instrument.values().first { !it.isDrum }
    private val kick = Channel(1L, "Kick", drum)
    private val keys = Channel(2L, "Keys", synth)
    private val beat = TICKS_PER_STEP * 4
    private val pat = Pattern(
        3L, "Pattern 1", 1,
        mapOf(
            1L to listOf(Note(0, TICKS_PER_STEP, 36)),
            // A C major chord for one beat, then G3 for the next beat, then a muted note.
            2L to listOf(Note(0, beat, 64), Note(0, beat, 60), Note(0, beat, 67), Note(beat, beat, 55), Note(beat * 2, beat, 72, muted = true)),
        ),
    )
    private val p = Project(name = "t", channels = listOf(kick, keys), patterns = listOf(pat), clips = listOf(Clip(0, 2, 3L)))

    @Test
    fun patternModeNamesChordLowestFirstWithoutDrums() {
        assertEquals(listOf("C4", "E4", "G4"), p.notesAt(0, song = false, patternId = 3L).map(::noteName))
        assertEquals(listOf("G3"), p.notesAt(beat + 5, song = false, patternId = 3L).map(::noteName))
        assertEquals(emptyList<Int>(), p.notesAt(beat * 2, song = false, patternId = 3L))
    }

    @Test
    fun songModeFollowsClipsAndMutes() {
        assertEquals(emptyList<Int>(), p.notesAt(0, song = true, patternId = 3L))
        assertEquals(listOf(55), p.notesAt(TICKS_PER_BAR * 2 + beat, song = true, patternId = 3L))
        assertEquals(emptyList<Int>(), p.copy(mutedRows = listOf(0)).notesAt(TICKS_PER_BAR * 2, song = true, patternId = 3L))
        val mutedKeys = p.copy(channels = listOf(kick, keys.copy(mute = true)))
        assertEquals(emptyList<Int>(), mutedKeys.notesAt(0, song = false, patternId = 3L))
    }

    @Test
    fun samplesCountWhenPlayedAsAMelody() {
        val hat = Channel(4L, "Open hat", Instrument.SAMPLE, sample = "hat.wav")
        val bass = Channel(5L, "808", Instrument.SAMPLE, sample = "808.wav")
        val pattern = Pattern(
            6L, "P", 1,
            mapOf(
                4L to listOf(Note(0, TICKS_PER_STEP, hat.stepPitch)),
                5L to listOf(Note(0, beat, 36), Note(beat, beat, 43)),
            ),
        )
        val q = Project(name = "s", channels = listOf(hat, bass), patterns = listOf(pattern))
        assertEquals(listOf("C2"), q.notesAt(0, song = false, patternId = 6L).map(::noteName))
    }
}
