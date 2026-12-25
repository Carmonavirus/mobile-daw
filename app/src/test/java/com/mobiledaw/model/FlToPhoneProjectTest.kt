package com.mobiledaw.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL Studio -> phone: the project.json that the Mobile DAW Link plugin builds from a saved FL
 * project (fl-plugin/src/plugin/PhonePackage.cpp, here its output for the plugin test's "FL beat":
 * a Sampler kick, a Serum channel, a sample FL lost, a 20-bar pattern and a dropped vocal WAV)
 * must open with the app's own project code, the way Transfer by QR imports it.
 */
class FlToPhoneProjectTest {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    private val fromPlugin = """
            {"name":"FL beat","bpm":150,"channels":[{"id":1,"name":"Kick","instrument":"SAMPLE","sample":"imports/FL beat/Kick 1.wav"},
            {"id":2,"name":"Serum Lead","instrument":"LEAD"},
            {"id":3,"name":"Lost snare","instrument":"SNARE"}],"patterns":[{"id":4,"name":"Beat","bars":1,"notes":{"1":[{"start":0,"length":24,"pitch":60,"velocity":100},
            {"start":96,"length":24,"pitch":60,"velocity":100},
            {"start":192,"length":24,"pitch":60,"velocity":100},
            {"start":288,"length":24,"pitch":60,"velocity":100}],"2":[{"start":0,"length":192,"pitch":72,"velocity":90}]}},
            {"id":5,"name":"Long 1","bars":16,"notes":{"2":[{"start":0,"length":96,"pitch":64,"velocity":100}]}},
            {"id":6,"name":"Long 2","bars":4,"notes":{"2":[{"start":768,"length":96,"pitch":67,"velocity":100}]}}],"clips":[{"lane":0,"bar":0,"patternId":4,"nudge":0,"trim":0,"length":0},
            {"lane":0,"bar":1,"patternId":4,"nudge":0,"trim":0,"length":0},
            {"lane":2,"bar":0,"patternId":5,"nudge":0,"trim":0,"length":0},
            {"lane":2,"bar":16,"patternId":6,"nudge":0,"trim":0,"length":0}],"audioClips":[{"id":7,"lane":3,"startTick":0,"path":"imports/FL beat/Vox take.wav","seconds":2.0,"name":"Vox take","trackId":0,"offset":0.0,"fileSeconds":2.0}],"playlistRows":8}
    """.trimIndent()

    @Test
    fun pluginProjectOpens() {
        val p = json.decodeFromString(Project.serializer(), fromPlugin)
        assertEquals("FL beat", p.name)
        assertEquals(150, p.bpm)
        val kick = p.channels.first { it.name == "Kick" }
        assertEquals(Instrument.SAMPLE, kick.instrument)
        assertEquals("imports/FL beat/Kick 1.wav", kick.sample)
        val lead = p.channels.first { it.name == "Serum Lead" }
        assertEquals(Instrument.LEAD, lead.instrument)
        assertNull(lead.sample)
        assertEquals(Instrument.SNARE, p.channels.first { it.name == "Lost snare" }.instrument)

        val beat = p.patterns.first { it.name == "Beat" }
        assertEquals(4, beat.notesFor(kick.id).size)
        assertEquals(90, beat.notesFor(lead.id).single().velocity)
        // Longer than MAX_BARS: two parts, and every note fits its pattern.
        val long = p.patterns.filter { it.name.startsWith("Long") }
        assertEquals(listOf(16, 4), long.map { it.bars })
        p.patterns.forEach { pat ->
            assertTrue(pat.bars in 1..MAX_BARS)
            pat.notes.values.flatten().forEach { n -> assertTrue(n.start + n.length <= pat.lengthTicks) }
        }
        // Every clip points at a pattern and stays inside it.
        p.clips.forEach { c ->
            val pat = p.pattern(c.patternId)!!
            assertTrue(c.trim + c.length <= pat.lengthTicks)
        }
        assertEquals(listOf(0, 16), p.clips.filter { c -> long.any { it.id == c.patternId } }.map { it.bar })

        val vox = p.audioClips.single()
        assertEquals("Vox take", vox.name)
        assertEquals(MASTER_TRACK_ID, vox.trackId)
        assertEquals(2.0f, vox.seconds, 0.01f)
        // Ids are unique across channels, patterns and audio clips (Project.nextId relies on it).
        val ids = p.channels.map { it.id } + p.patterns.map { it.id } + p.audioClips.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        // The sounds the project uses are what the plugin packed.
        assertEquals(setOf("imports/FL beat/Kick 1.wav", "imports/FL beat/Vox take.wav"), (p.channels.mapNotNull { it.sample } + p.audioClips.map { it.path }).toSet())
    }
}
