package com.mobiledaw.model

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One note found in a sound. Times in seconds, [midi] fractional (69.0 = A4), [level] 0..1. */
data class FoundNote(val start: Float, val end: Float, val midi: Float, val level: Float) {
    val pitch: Int get() = midi.roundToInt()
    val cents: Int get() = ((midi - pitch) * 100f).roundToInt()
    val seconds: Float get() = end - start
    val name: String get() = noteName(pitch)
}

/** Which part of which sound the note viewer looks at, and how it is played back. */
data class NoteSource(
    val title: String,
    val path: String,
    /** Used part of the file, as fractions 0..1. */
    val from: Float = 0f,
    val to: Float = 1f,
    /** Shown transposed by this much, the way the clip or channel plays it. */
    val pitchSemis: Int = 0,
    /** Playback speed (1 = as recorded); a resampled pitch change also changes speed. */
    val rate: Float = 1f,
    val reverse: Boolean = false,
) {
    val cacheKey: String get() = "$path|$from|$to"
}

/**
 * The notes in a sound over time (see fx::detectNotesFlat): a pitch line every [hopSeconds]
 * (0 = no pitch there) and the notes it was grouped into.
 */
class NoteAnalysis(
    val hopSeconds: Float,
    val pitch: FloatArray,
    val level: FloatArray,
    val notes: List<FoundNote>,
) {
    val seconds: Float get() = pitch.size * hopSeconds

    /** As played: transposed, sped up or slowed down, and/or backwards. */
    fun asPlayed(src: NoteSource): NoteAnalysis {
        if (src.pitchSemis == 0 && src.rate == 1f && !src.reverse) return this
        val hop = hopSeconds / src.rate
        val total = pitch.size * hop
        val shift = src.pitchSemis.toFloat()
        val p = FloatArray(pitch.size) { i -> pitch[if (src.reverse) pitch.size - 1 - i else i].let { if (it > 0f) it + shift else 0f } }
        val l = FloatArray(level.size) { i -> level[if (src.reverse) level.size - 1 - i else i] }
        val n = notes.map { note ->
            val a = note.start / src.rate
            val b = note.end / src.rate
            if (src.reverse) note.copy(start = total - b, end = total - a, midi = note.midi + shift) else note.copy(start = a, end = b, midi = note.midi + shift)
        }.sortedBy { it.start }
        return NoteAnalysis(hop, p, l, n)
    }

    /** The key the notes fit best (time-weighted, Krumhansl-Kessler profiles), or null. */
    fun key(): DetectedKey? {
        if (notes.size < 3) return null
        val hist = DoubleArray(12)
        for (n in notes) hist[n.pitch.mod(12)] += n.seconds.toDouble() * (0.3 + 0.7 * n.level)
        var best = -1
        var bestScore = -2.0
        for (k in 0 until 24) {
            val profile = if (k < 12) MAJOR else MINOR
            val s = correlate(hist, profile, k % 12)
            if (s > bestScore) { bestScore = s; best = k }
        }
        return if (bestScore > 0.3) DetectedKey.of(best) else null
    }

    companion object {
        private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

        private fun correlate(x: DoubleArray, profile: DoubleArray, rotate: Int): Double {
            val mx = x.average()
            val mp = profile.average()
            var sxy = 0.0
            var sxx = 0.0
            var syy = 0.0
            for (i in 0 until 12) {
                val a = x[(i + rotate) % 12] - mx
                val b = profile[i] - mp
                sxy += a * b
                sxx += a * a
                syy += b * b
            }
            return if (sxx <= 1e-12) 0.0 else sxy / sqrt(sxx * syy)
        }

        /** Reads the flat layout [hop, F, N, F pitches, F levels, N x (start, end, midi, level)]. */
        fun fromFlat(flat: FloatArray): NoteAnalysis? {
            if (flat.size < 3) return null
            val hop = flat[0]
            val f = flat[1].toInt()
            val n = flat[2].toInt()
            if (f < 0 || n < 0 || flat.size < 3 + 2 * f + 4 * n) return null
            val pitch = flat.copyOfRange(3, 3 + f)
            val level = flat.copyOfRange(3 + f, 3 + 2 * f)
            val notes = List(n) { i ->
                val o = 3 + 2 * f + 4 * i
                FoundNote(flat[o], flat[o + 1], flat[o + 2], flat[o + 3])
            }
            return NoteAnalysis(hop, pitch, level, notes)
        }

        fun semitoneRate(semis: Int): Float = 2.0.pow(semis / 12.0).toFloat()
    }
}

/** Found notes shorter than this are blips (string noise, attacks, slides), left out of a copy. */
const val MIN_COPY_SECONDS = 0.06f

/**
 * Found notes as piano-roll notes at [bpm], timed from the start of the sound: starts snap to
 * the nearest 1/16 step, lengths round to whole steps (at least one), and louder notes get a
 * higher velocity. Blips shorter than [MIN_COPY_SECONDS] are dropped, and notes that would
 * overlap on the same key are cut where the next one starts. Notes past [MAX_BARS] are dropped.
 */
fun foundNotesToPiano(found: List<FoundNote>, bpm: Int): List<Note> {
    val ticksPerSec = bpm.coerceAtLeast(1) / 60f * TICKS_PER_BEAT
    val maxTicks = MAX_BARS * TICKS_PER_BAR
    val snapped = found
        .filter { it.seconds >= MIN_COPY_SECONDS && it.pitch in 0..127 }
        .map { n ->
            val start = (n.start * ticksPerSec / TICKS_PER_STEP).roundToInt() * TICKS_PER_STEP
            val end = (n.end * ticksPerSec / TICKS_PER_STEP).roundToInt() * TICKS_PER_STEP
            Note(
                start = start.coerceAtLeast(0),
                length = (end - start).coerceAtLeast(TICKS_PER_STEP),
                pitch = n.pitch,
                velocity = (60 + 67 * n.level.coerceIn(0f, 1f)).roundToInt().coerceIn(1, 127),
            )
        }
        .filter { it.start < maxTicks }
        .sortedWith(compareBy({ it.pitch }, { it.start }, { -it.length }))
    val out = ArrayList<Note>()
    for (n in snapped) {
        val prev = out.lastOrNull()
        if (prev != null && prev.pitch == n.pitch) {
            // Same key: the earlier (or longer, on the same step) note wins; trim it at the next.
            if (n.start <= prev.start) continue
            if (prev.start + prev.length > n.start) out[out.size - 1] = prev.copy(length = n.start - prev.start)
        }
        out += n.copy(length = minOf(n.length, maxTicks - n.start))
    }
    return out.sortedWith(compareBy({ it.start }, { it.pitch }))
}
