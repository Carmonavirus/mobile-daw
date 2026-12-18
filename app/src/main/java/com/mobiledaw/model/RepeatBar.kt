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

/** What [copyToNextBars] did: the new notes and length, which bars were copied and how far. */
data class NextBarsCopy(val notes: List<Note>, val bars: Int, val usedBars: Int, val filledTo: Int)

/**
 * "Copy to next bars": the bars from bar 1 up to the bar holding the last note (say bars 1–4)
 * are repeated straight after it, again and again, until the pattern's end (bars 5–8 of an
 * 8-bar pattern). Those bars are empty by definition, so nothing is overwritten. If the notes
 * already reach the last bar, the pattern grows to fit one more copy (up to [maxBars]).
 * Returns null when there are no notes, or no room is left at all.
 */
fun copyToNextBars(notes: List<Note>, bars: Int, maxBars: Int = MAX_BARS): NextBarsCopy? {
    val end = bars * TICKS_PER_BAR
    val inside = notes.filter { it.start < end }
    if (inside.isEmpty()) return null
    val used = inside.maxOf { it.start } / TICKS_PER_BAR + 1
    val newBars = if (used < bars) bars else minOf(used * 2, maxBars)
    if (newBars <= used) return null
    val span = used * TICKS_PER_BAR
    val from = span
    val to = newBars * TICKS_PER_BAR
    val source = inside.filter { it.start < span }
    val copies = buildList {
        var offset = span
        while (offset < to) {
            for (n in source) {
                val s = n.start + offset
                if (s < to) add(n.copy(start = s, length = minOf(n.length, to - s)))
            }
            offset += span
        }
    }
    val kept = notes.filter { it.start !in from until to }
    return NextBarsCopy((kept + copies).sortedBy { it.start }, newBars, used, newBars)
}
