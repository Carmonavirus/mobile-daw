package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class LatencyTestTuneTest {
    @Test fun notesFitTheLoopOneAtATime() {
        repeat(200) { seed ->
            val notes = LatencyTestTune.randomNotes(Random(seed))
            assertEquals(0, notes.first().start)
            notes.zipWithNext().forEach { (a, b) ->
                assertTrue(b.start >= a.start + a.length)
                assertTrue(a.pitch != b.pitch)
            }
            assertTrue(notes.last().start + notes.last().length <= LatencyTestTune.STEPS)
            assertTrue(notes.all { it.pitch in LatencyTestTune.PITCHES })
        }
    }

    @Test fun audioStartsExactlyOnEachNote() {
        val notes = listOf(LatencyTestTune.TestNote(0, 2, 60), LatencyTestTune.TestNote(8, 1, 72))
        val pcm = LatencyTestTune.render(notes)
        assertEquals(LatencyTestTune.LOOP_MS * LatencyTestTune.SAMPLE_RATE / 1000, pcm.size)
        val noteTwo = 8 * LatencyTestTune.STEP_MS * LatencyTestTune.SAMPLE_RATE / 1000
        // Silent just before the second note, loud within 5 ms of it.
        assertTrue((noteTwo - 200 until noteTwo).all { abs(pcm[it]) < 1e-4f })
        val ms5 = LatencyTestTune.SAMPLE_RATE * 5 / 1000
        assertTrue((noteTwo until noteTwo + ms5).maxOf { abs(pcm[it]) } > 0.1f)
        assertTrue(pcm.all { abs(it) <= 1f })
    }
}
