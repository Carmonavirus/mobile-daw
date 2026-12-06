package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistHistoryTest {
    private val pat = Pattern(1L, "Pattern 1", 1, emptyMap())
    private val base = Project(name = "t", channels = emptyList(), patterns = listOf(pat))
    private val audio = AudioClip(id = 10L, lane = 0, startTick = 0, path = "a.wav", seconds = 2f)

    private fun step(h: PlaylistHistory, from: Project, to: Project, at: Long = 0L): Project {
        h.record(from, to, at)
        return to
    }

    @Test
    fun nothingToUndoAtFirst() {
        val h = PlaylistHistory()
        assertFalse(h.canUndo(base))
        assertNull(h.undo(base))
    }

    @Test
    fun nonPlaylistChangesAreIgnored() {
        val h = PlaylistHistory()
        val p = step(h, base, base.copy(bpm = 120))
        assertFalse(h.canUndo(p))
    }

    @Test
    fun undoAndRedoAddMoveDelete() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(clips = listOf(Clip(0, 0, 1L))), 0)
        p = step(h, p, p.copy(clips = listOf(Clip(2, 3, 1L))), 10_000_000_000)
        p = step(h, p, p.copy(clips = emptyList()), 20_000_000_000)
        assertTrue(h.canUndo(p))
        p = h.undo(p)!!
        assertEquals(listOf(Clip(2, 3, 1L)), p.clips)
        p = h.undo(p)!!
        assertEquals(listOf(Clip(0, 0, 1L)), p.clips)
        assertTrue(h.canRedo(p))
        p = h.redo(p)!!
        assertEquals(listOf(Clip(2, 3, 1L)), p.clips)
        p = h.undo(p)!!
        p = h.undo(p)!!
        assertTrue(p.clips.isEmpty())
        assertFalse(h.canUndo(p))
    }

    @Test
    fun newEditClearsRedo() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(playlistRows = 9))
        p = h.undo(p)!!
        assertTrue(h.canRedo(p))
        p = step(h, p, p.copy(playlistRows = 10))
        assertFalse(h.canRedo(p))
    }

    @Test
    fun sliderDragsMergeIntoOneStep() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(audioClips = listOf(audio)), 0)
        p = step(h, p, p.copy(audioClips = listOf(audio.copy(gain = 0.9f))), 5_000_000_000)
        p = step(h, p, p.copy(audioClips = listOf(audio.copy(gain = 0.8f))), 5_100_000_000)
        p = step(h, p, p.copy(audioClips = listOf(audio.copy(gain = 0.7f))), 5_200_000_000)
        p = h.undo(p)!!
        assertEquals(1f, p.audioClips.single().gain)
        p = h.undo(p)!!
        assertTrue(p.audioClips.isEmpty())
    }

    @Test
    fun movesNeverMerge() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(audioClips = listOf(audio)), 0)
        p = step(h, p, p.copy(audioClips = listOf(audio.copy(startTick = 96))), 5_000_000_000)
        p = step(h, p, p.copy(audioClips = listOf(audio.copy(startTick = 192))), 5_100_000_000)
        p = h.undo(p)!!
        assertEquals(96, p.audioClips.single().startTick)
    }

    @Test
    fun cloneRestoresPatternListToo() {
        val h = PlaylistHistory()
        var p = base.copy(clips = listOf(Clip(0, 0, 1L)))
        val copy = pat.copy(id = 2L, name = "Pattern 2")
        p = step(h, p, p.copy(patterns = listOf(pat, copy), clips = listOf(Clip(0, 0, 2L))))
        p = h.undo(p)!!
        assertEquals(listOf(pat), p.patterns)
        assertEquals(listOf(Clip(0, 0, 1L)), p.clips)
    }

    @Test
    fun staleStepIsDropped() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(clips = listOf(Clip(0, 0, 1L))))
        // Changed behind the history's back (e.g. a reload).
        p = p.copy(clips = emptyList())
        assertFalse(h.canUndo(p))
        assertNull(h.undo(p))
    }

    @Test
    fun undoKeepsOtherProjectChanges() {
        val h = PlaylistHistory()
        var p = step(h, base, base.copy(clips = listOf(Clip(0, 0, 1L))))
        p = p.copy(bpm = 99)
        p = h.undo(p)!!
        assertEquals(99, p.bpm)
        assertTrue(p.clips.isEmpty())
    }
}
