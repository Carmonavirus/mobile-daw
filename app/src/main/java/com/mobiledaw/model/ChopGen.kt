package com.mobiledaw.model

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.serialization.Serializable

/** Sample chop settings, remembered between openings and saved on each chop channel. */
@Serializable
data class ChopSettings(
    /** How long each chop is, in ticks (½ beat … 2 bars). */
    val chopTicks: Int = TICKS_PER_BEAT,
    /** How long the generated pattern is. */
    val patternBars: Int = 8,
    /** Bars that share the same chops; the next group of this many bars gets new ones. */
    val groupBars: Int = 4,
    /** 0 = tidy (chops mostly run in order, like the original), 1 = wild (any chop, anywhere). */
    val chaos: Float = 0.4f,
    /** Each picked chop plays this many times in a row (1, 2, 4 or 8 notes). */
    val hitRepeat: Int = 1,
)

/**
 * One repeat group: the chops (slice numbers) of its phrase, played over and over for the group's
 * bars, and the group's octave (-2..+2).
 */
data class ChopGroup(
    val cells: List<Int>,
    val octave: Int = 0,
    val locked: Boolean = false,
)

/**
 * Sample chop generator: cuts a sample into equal chops on the beat grid (like a slicer), then
 * writes a pattern that plays random chops, one phrase per repeat group. Original design.
 *
 * The chopped channel plays chop i on key [ROOT_KEY] + i (see Channel.slices), so the result is
 * ordinary piano-roll notes you can move, delete or draw more of.
 */
object ChopGen {
    const val ROOT_KEY = 60
    /** Keys 60..107: what fits in the piano roll above C4. */
    const val MAX_SLICES = 48
    const val MIN_OCTAVE = -2
    const val MAX_OCTAVE = 2
    const val MIN_BPM = 40
    const val MAX_BPM = 240

    val CHOP_SIZES = listOf(
        TICKS_PER_BEAT / 2 to "½ beat",
        TICKS_PER_BEAT to "1 beat",
        TICKS_PER_BAR / 2 to "½ bar",
        TICKS_PER_BAR to "1 bar",
        TICKS_PER_BAR * 2 to "2 bars",
    )
    val PATTERN_BARS = listOf(4, 8, 16)
    val GROUP_BARS = listOf(1, 2, 4, 8)
    val HIT_REPEATS = listOf(1, 2, 4, 8)

    /** Settings made consistent: a group holds at least one phrase and fits in the pattern. */
    fun fix(s: ChopSettings): ChopSettings {
        val chop = CHOP_SIZES.map { it.first }.minByOrNull { abs(it - s.chopTicks) } ?: TICKS_PER_BEAT
        val pattern = s.patternBars.coerceIn(1, MAX_BARS)
        val phraseBars = phraseTicks(chop) / TICKS_PER_BAR
        val group = s.groupBars.coerceIn(phraseBars, maxOf(phraseBars, pattern))
        val cells = phraseTicks(chop) / chop
        val hits = HIT_REPEATS.filter { it <= cells }.minByOrNull { abs(it - s.hitRepeat) } ?: 1
        return s.copy(chopTicks = chop, patternBars = pattern, groupBars = group, chaos = s.chaos.coerceIn(0f, 1f), hitRepeat = hits)
    }

    /** The phrase a group repeats: one bar, or one chop when chops are longer than a bar. */
    fun phraseTicks(chopTicks: Int): Int = maxOf(TICKS_PER_BAR, chopTicks)

    fun cellsPerPhrase(s: ChopSettings): Int = phraseTicks(s.chopTicks) / s.chopTicks

    fun groupCount(s: ChopSettings): Int = (s.patternBars + s.groupBars - 1) / s.groupBars

    /** First and last bar (1-based) of group [index], for its card. */
    fun groupBarRange(s: ChopSettings, index: Int): IntRange {
        val first = index * s.groupBars + 1
        return first..minOf(s.patternBars, first + s.groupBars - 1)
    }

    /**
     * Slice edges (0..1 of the sample) for chops of [chopTicks] at [sampleBpm]: equal chops from
     * the start, the last one keeping the leftover if it's at least half a chop. At most [MAX_SLICES].
     */
    fun sliceEdges(seconds: Float, sampleBpm: Float, chopTicks: Int): List<Float> {
        if (seconds <= 0f || sampleBpm <= 0f) return listOf(0f, 1f)
        val chopSeconds = chopTicks.toDouble() / TICKS_PER_BEAT * 60.0 / sampleBpm
        val whole = floor(seconds / chopSeconds).toInt()
        val rest = seconds - whole * chopSeconds
        val n = (whole + if (rest >= chopSeconds * 0.5 || whole == 0) 1 else 0).coerceIn(1, MAX_SLICES)
        return (0..n).map { i -> if (i == n && n == whole + 1) 1f else minOf(1.0, i * chopSeconds / seconds).toFloat() }
    }

    /**
     * A tempo guess for a loop: the length read as 1, 2, 4, 8 or 16 bars (or a half bar), taking
     * the tempo closest to the project's. Loops are nearly always a whole number of bars.
     */
    fun guessBpm(seconds: Float, projectBpm: Int): Float {
        if (seconds <= 0f) return projectBpm.toFloat()
        val candidates = listOf(2, 4, 8, 16, 32, 64).map { beats -> beats * 60f / seconds }
            .filter { it in MIN_BPM.toFloat()..MAX_BPM.toFloat() }
        val best = candidates.minByOrNull { abs(it - projectBpm) } ?: return projectBpm.toFloat()
        return (best * 10f).roundToInt() / 10f
    }

    /** New chops for every unlocked group (locked ones stay). Each group differs from the one before. */
    fun generate(old: List<ChopGroup>, s: ChopSettings, slices: Int, random: Random): List<ChopGroup> {
        val count = groupCount(s)
        val cells = cellsPerPhrase(s)
        val out = ArrayList<ChopGroup>(count)
        for (g in 0 until count) {
            val prev = old.getOrNull(g)
            if (prev != null && prev.locked) {
                out += prev.copy(cells = fit(prev.cells, cells, slices))
                continue
            }
            out += ChopGroup(phrase(s, slices, random, avoid = out.lastOrNull()?.cells), octave = prev?.octave ?: 0)
        }
        return out
    }

    /** New chops for one group. */
    fun reroll(groups: List<ChopGroup>, index: Int, s: ChopSettings, slices: Int, random: Random): List<ChopGroup> =
        groups.mapIndexed { i, g ->
            if (i != index) g else g.copy(cells = phrase(s, slices, random, avoid = g.cells))
        }

    /** The groups' cells resized for new settings or a new number of slices. */
    fun refit(groups: List<ChopGroup>, s: ChopSettings, slices: Int): List<ChopGroup> =
        groups.map { it.copy(cells = fit(it.cells, cellsPerPhrase(s), slices)) }

    private fun fit(cells: List<Int>, n: Int, slices: Int): List<Int> {
        if (cells.isEmpty()) return List(n) { it % maxOf(1, slices) }
        return List(n) { cells[it % cells.size].mod(maxOf(1, slices)) }
    }

    /**
     * One phrase of chops. Tidy runs on through the sample (chop, next chop, …) like the original
     * loop, with the odd repeat; wild jumps anywhere and stutters more.
     */
    fun phrase(s: ChopSettings, slices: Int, random: Random, avoid: List<Int>? = null): List<Int> {
        val total = cellsPerPhrase(s)
        if (slices <= 1) return List(total) { 0 }
        // Each pick plays hitRepeat times in a row: pick fewer chops, then repeat each one.
        val hits = s.hitRepeat.coerceIn(1, total)
        val n = (total + hits - 1) / hits
        fun expand(picks: List<Int>) = List(total) { picks[it / hits] }
        val chaos = s.chaos.coerceIn(0f, 1f)
        val keepRun = 0.1f + 0.75f * (1f - chaos)
        // The odd repeated chop (a stutter): a little more often when tidy, rare when wild, and
        // never three of the same in a row.
        // (No stutters when every chop already repeats.)
        val stutter = if (hits > 1) 0f else 0.1f - 0.06f * chaos
        var best: List<Int> = emptyList()
        repeat(12) {
            val cells = ArrayList<Int>(n)
            // Tidy phrases tend to start where a phrase of the sample starts.
            val starts = (0 until slices step n).toList()
            cells += if (random.nextFloat() < 0.6f * (1f - chaos) && starts.isNotEmpty()) starts.random(random) else random.nextInt(slices)
            for (k in 1 until n) {
                val r = random.nextFloat()
                val prev = cells.last()
                val twice = cells.size >= 2 && cells[cells.size - 2] == prev
                cells += when {
                    r < keepRun -> (prev + 1) % slices
                    r < keepRun + stutter && !twice -> prev
                    // A jump: anywhere in the sample but the chop that just played.
                    else -> (prev + 1 + random.nextInt(slices - 1)) % slices
                }
            }
            best = expand(cells)
            if (avoid == null || best != avoid) return best
        }
        return best
    }

    /**
     * Cards for chops already in a pattern (e.g. edited in the piano roll): each group's phrase is
     * read from its first bar, a cell with no chop on its step taking the one before it.
     */
    fun groupsFrom(notes: List<Note>, s: ChopSettings, slices: Int): List<ChopGroup> {
        val cells = cellsPerPhrase(s)
        return List(groupCount(s)) { g ->
            val start = g * s.groupBars * TICKS_PER_BAR
            var last = 0
            var octave: Int? = null
            val phrase = List(cells) { k ->
                val t = start + k * s.chopTicks
                val n = notes.filter { it.start in t until t + s.chopTicks && it.pitch - ROOT_KEY in 0 until maxOf(1, slices) }
                    .minByOrNull { it.start }
                if (n != null) {
                    last = n.pitch - ROOT_KEY
                    if (octave == null) octave = n.tune / 12
                }
                last
            }
            ChopGroup(phrase, octave = (octave ?: 0).coerceIn(MIN_OCTAVE, MAX_OCTAVE))
        }
    }

    /** The pattern's notes: each group's phrase repeated over its bars, at its octave. */
    fun notes(groups: List<ChopGroup>, s: ChopSettings): List<Note> {
        val out = ArrayList<Note>()
        val phrase = phraseTicks(s.chopTicks)
        val end = s.patternBars * TICKS_PER_BAR
        groups.forEachIndexed { g, group ->
            val groupStart = g * s.groupBars * TICKS_PER_BAR
            val groupEnd = minOf(end, groupStart + s.groupBars * TICKS_PER_BAR)
            var t = groupStart
            while (t < groupEnd) {
                group.cells.forEachIndexed { k, cell ->
                    val start = t + k * s.chopTicks
                    if (start < groupEnd) {
                        val length = minOf(s.chopTicks, groupEnd - start)
                        out += Note(start, length, ROOT_KEY + cell, tune = group.octave * 12)
                    }
                }
                t += phrase
            }
        }
        return out
    }
}
