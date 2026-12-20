package com.mobiledaw.model

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * A short looping tune of random plucked notes for Settings → Audio sync. You watch the notes
 * light up on a small piano roll while you listen, and slide the delay until the light and the
 * sound land together. Plucks have a sharp start so the moment each note begins is easy to hear.
 */
object LatencyTestTune {
    const val STEPS = 32 // two bars of 16th notes
    const val STEP_MS = 125 // 120 BPM
    const val LOOP_MS = STEPS * STEP_MS
    const val SAMPLE_RATE = 44100

    /** C major pentatonic from C4 to C6: always sounds fine, whatever comes out. */
    val PITCHES = intArrayOf(60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84)

    /** [start] and [length] are in 16th steps. */
    data class TestNote(val start: Int, val length: Int, val pitch: Int)

    /** One note at a time, starting on step 0, gaps and lengths mixed so you can't predict them. */
    fun randomNotes(random: Random = Random.Default): List<TestNote> {
        val out = ArrayList<TestNote>()
        var step = 0
        var lastPitch = -1
        while (step < STEPS) {
            val length = intArrayOf(1, 2, 2, 3, 4)[random.nextInt(5)].coerceAtMost(STEPS - step)
            var pitch: Int
            do pitch = PITCHES[random.nextInt(PITCHES.size)] while (pitch == lastPitch)
            out += TestNote(step, length, pitch)
            lastPitch = pitch
            // Sometimes leave a rest after the note.
            step += length + if (random.nextInt(3) == 0) 1 + random.nextInt(2) else 0
        }
        return out
    }

    /** Renders the notes as one loop of mono audio at [SAMPLE_RATE]. */
    fun render(notes: List<TestNote>): FloatArray {
        val frames = LOOP_MS * SAMPLE_RATE / 1000
        val out = FloatArray(frames)
        val attack = SAMPLE_RATE * 2 / 1000
        val release = SAMPLE_RATE * 25 / 1000
        for (n in notes) {
            val start = n.start * STEP_MS * SAMPLE_RATE / 1000
            val held = n.length * STEP_MS * SAMPLE_RATE / 1000
            val end = minOf(frames, start + held + release)
            val freq = 440.0 * 2.0.pow((n.pitch - 69) / 12.0)
            val w = 2 * PI * freq / SAMPLE_RATE
            for (i in start until end) {
                val t = i - start
                var env = exp(-t / (SAMPLE_RATE * 0.18)) // pluck decay
                if (t < attack) env *= t.toDouble() / attack
                if (t >= held) env *= 1.0 - (t - held).toDouble() / release
                val s = sin(w * t) + 0.35 * sin(2 * w * t) + 0.12 * sin(3 * w * t)
                out[i] += (0.32 * env * s).toFloat()
            }
        }
        return out
    }
}
