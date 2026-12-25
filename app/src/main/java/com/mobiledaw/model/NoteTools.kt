package com.mobiledaw.model

import kotlin.math.roundToInt

/** The piano roll's Cut and Mute tools (the same tools as the playlist's). */
object NoteTools {
    /**
     * Where the Cut tool splits [note] when the finger is at [tick]: on the nearest [grid] line
     * inside the note, else the exact tick. Null when that would leave an empty piece.
     */
    fun cutTick(note: Note, tick: Float, grid: Int): Int? {
        val end = note.start + note.length
        val g = grid.coerceAtLeast(1)
        val snapped = (tick / g).roundToInt() * g
        if (snapped > note.start && snapped < end) return snapped
        val exact = tick.roundToInt()
        return if (exact > note.start && exact < end) exact else null
    }

    /** Splits every note at [indices] that crosses [at] into two notes; others stay as they are. */
    fun cut(notes: List<Note>, indices: Set<Int>, at: Int): List<Note> = notes.flatMapIndexed { i, n ->
        if (i in indices && at > n.start && at < n.start + n.length) {
            listOf(n.copy(length = at - n.start), n.copy(start = at, length = n.start + n.length - at))
        } else listOf(n)
    }

    /**
     * Mute tool: toggles the notes at [indices]. When they disagree, they all get muted (so a
     * second tap unmutes them all), like muting a mixed selection in FL Studio.
     */
    fun toggleMute(notes: List<Note>, indices: Set<Int>): List<Note> {
        val picked = indices.filter { it in notes.indices }
        if (picked.isEmpty()) return notes
        val mute = !picked.all { notes[it].muted }
        return notes.mapIndexed { i, n -> if (i in indices) n.copy(muted = mute) else n }
    }
}
