package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloneChannelTest {
    private fun hit(step: Int) = Note(step * TICKS_PER_STEP, TICKS_PER_STEP, 39)

    private val kick = Channel(1, "Kick", Instrument.SAMPLE, volume = 0.5f, pan = -0.3f,
        sample = "sounds/kick.wav", pitchSemis = 3, mixerTrack = 9, effects = listOf(Effect(4, EffectType.EQ)))
    private val snare = Channel(2, "Snare", Instrument.SAMPLE)
    private val project = Project(
        name = "t",
        channels = listOf(kick, snare),
        patterns = listOf(
            Pattern(10, "A", bars = 2, notes = mapOf(1L to listOf(hit(0), hit(8), hit(16)), 2L to listOf(hit(4)))),
            Pattern(11, "B", notes = mapOf(1L to listOf(hit(2)))),
        ),
    )

    @Test fun cloneSitsBelowWithSameSoundAndSettings() {
        val (out, id) = cloneChannel(project, 1, 10)!!
        assertEquals(listOf(1L, id, 2L), out.channels.map { it.id })
        val c = out.channels[1]
        assertEquals("Kick 2", c.name)
        assertEquals(kick.copy(id = id, name = "Kick 2", effects = c.effects), c)
        assertEquals(1, c.effects.size)
        assertNotEquals(4L, c.effects[0].id)
    }

    @Test fun stepsInTheSelectedPatternAreCopiedOnly() {
        val (out, id) = cloneChannel(project, 1, 10)!!
        assertEquals(out.patterns[0].notesFor(1), out.patterns[0].notesFor(id))
        assertTrue(out.patterns[1].notesFor(id).isEmpty())
        assertEquals(project.patterns[1], out.patterns[1])
    }

    @Test fun namesCountUp() {
        assertEquals("Kick 3", cloneName("Kick 2", setOf("Kick", "Kick 2")))
        assertEquals("Kick 3", cloneName("Kick", setOf("Kick", "Kick 2")))
        assertEquals("808 2", cloneName("808", setOf("808")))
    }

    @Test fun missingChannelGivesNull() {
        assertNull(cloneChannel(project, 99, 10))
    }
}
