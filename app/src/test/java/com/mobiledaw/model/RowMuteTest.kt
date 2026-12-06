package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RowMuteTest {
    private val ch = Channel(1L, "Kick", Instrument.values().first())
    private val pat = Pattern(1L, "Pattern 1", 1, mapOf(1L to listOf(Note(0, TICKS_PER_STEP, 60))))
    private val base = Project(
        name = "t",
        channels = listOf(ch),
        patterns = listOf(pat),
        clips = listOf(Clip(0, 0, 1L), Clip(1, 1, 1L)),
        audioClips = listOf(AudioClip(id = 10L, lane = 2, startTick = 0, path = "a.wav", seconds = 2f)),
    )

    /** Note-on events (5 ints each) as (slot, start) pairs. */
    private fun events(p: Project): List<Pair<Int, Int>> {
        val e = SequenceCompiler.song(p).events
        return (0 until e.size / 5).map { e[it * 5] to e[it * 5 + 1] }
    }

    @Test
    fun mutedRowsDoNotPlay() {
        assertEquals(3, events(base).size)
        val muted = base.copy(mutedRows = listOf(0, 2))
        // Only the clip on row 2 (index 1), one bar in, still plays; the audio on row 3 is silent too.
        assertEquals(listOf(0 to TICKS_PER_BAR), events(muted))
        assertTrue(muted.silent(muted.clips[0]))
        assertFalse(muted.silent(muted.clips[1]))
        assertTrue(muted.silent(muted.audioClips[0]))
    }

    @Test
    fun rowMuteIsUndoable() {
        val h = PlaylistHistory()
        val muted = base.copy(mutedRows = listOf(1))
        h.record(base, muted, 0L)
        assertTrue(h.canUndo(muted))
        val back = h.undo(muted)!!
        assertEquals(emptyList<Int>(), back.mutedRows)
        assertEquals(listOf(1), h.redo(back)!!.mutedRows)
    }

    @Test
    fun savedAndLoadedWithTheProject() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val text = json.encodeToString(Project.serializer(), base.copy(mutedRows = listOf(3)))
        assertEquals(listOf(3), json.decodeFromString(Project.serializer(), text).mutedRows)
        // Older projects without the field load with no muted rows.
        val old = json.encodeToString(Project.serializer(), base).replace(",\"mutedRows\":[]", "")
        assertEquals(emptyList<Int>(), json.decodeFromString(Project.serializer(), old).mutedRows)
    }

    @Test
    fun songEndsAtTheLastClipThatIsHeard() {
        // Pattern clips end after bars 1 and 2; the 2 s audio clip (row 3) ends inside bar 2 at 140 BPM.
        val long = base.copy(clips = base.clips + Clip(3, 9, 1L))
        assertEquals(10 * TICKS_PER_BAR, SequenceCompiler.song(long).loopTicks)
        // Muting the row with the late clip ends the song after bar 2 instead.
        assertEquals(2 * TICKS_PER_BAR, SequenceCompiler.song(long.copy(mutedRows = listOf(3))).loopTicks)
        // The playlist still shows every clip.
        assertEquals(10, long.copy(mutedRows = listOf(3)).songBars)
    }
}
