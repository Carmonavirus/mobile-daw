package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipSlotsTest {
    private fun channels(n: Int) = (1..n).map { Channel(it.toLong(), "Ch $it", Instrument.values().first()) }

    private fun clip(id: Long, path: String, offset: Float, seconds: Float, file: Float, start: Int = 0, lane: Int = 0) =
        AudioClip(id = id, lane = lane, startTick = start, path = path, seconds = seconds, offset = offset, fileSeconds = file)

    /** Note-on events (5 ints each) as (slot, key) pairs, for the audio clips only. */
    private fun audioEvents(p: Project): List<Pair<Int, Int>> {
        val e = SequenceCompiler.song(p).events
        return (0 until e.size / 5).map { e[it * 5] to e[it * 5 + 3] }.filter { it.first >= p.channels.size }
    }

    @Test
    fun manyClipsPlayEvenWithAFullRack() {
        // The song from marc's recording: a big rack, four long stems, plus four rows of short
        // chops cut from them and a few copies. One slot per clip ran out at 32.
        val stems = listOf("guitar.wav", "voices.wav", "bass.wav", "simple.wav")
        val clips = ArrayList<AudioClip>()
        var id = 1L
        stems.forEachIndexed { lane, path ->
            for (bar in 0 until 6) clips += clip(id++, path, bar * 2f, 2f, 120f, start = bar * TICKS_PER_BAR, lane = lane)
            for (chop in 0 until 3) clips += clip(id++, path, 30f + chop * 0.5f, 0.5f, 120f, start = 28 * TICKS_PER_BAR + chop * TICKS_PER_BEAT, lane = lane)
        }
        val p = Project(name = "t", channels = channels(20), patterns = emptyList(), audioClips = clips)
        assertEquals(36, clips.size) // more clips than the 12 slots left after the rack
        val layout = ClipSlots.layout(p)
        assertEquals(0, layout.dropped)
        assertEquals(4, layout.slots.size) // one per stem
        // Every clip plays, chops included.
        assertEquals(36, audioEvents(p).size)
        clips.forEach { assertNotNull(layout.of(it)) }
        // Same file = same slot; each distinct part = its own key.
        val guitar = clips.filter { it.path == "guitar.wav" }.map { layout.of(it)!! }
        assertEquals(1, guitar.map { it.first }.toSet().size)
        assertEquals(9, guitar.map { it.second }.toSet().size)
        assertTrue(guitar.all { it.second >= ClipSlots.ROOT_KEY })
    }

    @Test
    fun copiesOfTheSamePieceShareOneRegion() {
        val clips = (0 until 40).map { clip(it.toLong(), "loop.wav", 0f, 2f, 2f, start = it * TICKS_PER_BAR) }
        val layout = ClipSlots.layout(Project(name = "t", channels = channels(4), patterns = emptyList(), audioClips = clips))
        assertEquals(1, layout.slots.size)
        assertEquals(1, layout.slots[0].regions.size)
    }

    @Test
    fun smallFilesArePackedAndLongOnesKeepTheirOwnSlot() {
        // Chops made unique: each its own small file. They pack into one slot; a long stem doesn't.
        val chops = (0 until 12).map { clip(it.toLong(), "imports/guitar ${it + 2}.wav", 0f, 0.5f, 0.5f, start = it * TICKS_PER_BEAT) }
        val stem = clip(100L, "imports/stem.wav", 0f, 180f, 180f)
        val layout = ClipSlots.layout(Project(name = "t", channels = channels(30), patterns = emptyList(), audioClips = chops + stem))
        assertEquals(0, layout.dropped)
        assertEquals(2, layout.slots.size)
        val chopSlot = layout.slots.first { it.clips.size == 12 }
        assertEquals(12, chopSlot.sources.size)
        val stemSlot = layout.slots.first { it.clips.size == 1 }
        assertEquals(listOf("imports/stem.wav"), stemSlot.sources.map { it.path })
    }

    @Test
    fun differentMixerSettingsUseDifferentSlotsAndMutedClipsKeepTheirs() {
        val a = clip(1L, "a.wav", 0f, 1f, 4f)
        val louder = clip(2L, "a.wav", 1f, 1f, 4f).copy(gain = 1.5f)
        val reversed = clip(3L, "a.wav", 2f, 1f, 4f).copy(reverse = true)
        val routed = clip(4L, "a.wav", 0f, 1f, 4f).copy(trackId = 7L)
        val muted = clip(5L, "a.wav", 0f, 1f, 4f).copy(muted = true)
        val layout = ClipSlots.layout(Project(name = "t", channels = channels(2), patterns = emptyList(), audioClips = listOf(a, louder, reversed, routed, muted)))
        assertEquals(4, layout.slots.size)
        // A muted clip keeps its place (same slot as `a`), so muting it while playing moves nothing.
        assertEquals(layout.of(a), layout.of(muted))
        assertEquals(listOf(2, 3, 4, 5), listOf(a, louder, reversed, routed).map { layout.of(it)!!.first })
    }

    @Test
    fun regionsAreTheClipsTrimAsFractionsOfTheFile() {
        val c = clip(1L, "a.wav", 1f, 2f, 4f)
        val slot = ClipSlots.layout(Project(name = "t", channels = channels(1), patterns = emptyList(), audioClips = listOf(c))).slots.single()
        assertEquals(ClipSlots.Region("a.wav", 0.25f, 0.75f), slot.regions.single())
    }
}
