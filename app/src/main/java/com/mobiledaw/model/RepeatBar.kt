package com.mobiledaw.model

/**
 * Copies the notes that start in bar 1 into every other bar of a [bars]-long pattern, in the
 * same spots. What was in bars 2 and up is replaced; notes past the pattern's end are kept
 * (they're not played, same as when a pattern is shortened). The pattern length doesn't change.
 */
fun repeatFirstBar(notes: List<Note>, bars: Int): List<Note> {
    if (bars <= 1) return notes
    val end = bars * TICKS_PER_BAR
    val first = notes.filter { it.start < TICKS_PER_BAR }
    val pastEnd = notes.filter { it.start >= end }
    val copies = (1 until bars).flatMap { b -> first.map { it.copy(start = it.start + b * TICKS_PER_BAR) } }
    return (first + copies + pastEnd).sortedBy { it.start }
}
