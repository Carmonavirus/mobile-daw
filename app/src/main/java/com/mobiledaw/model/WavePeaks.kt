package com.mobiledaw.model

import kotlin.math.abs

/** Waveform outlines for drawing a sound (playlist clips, clip windows). */
object WavePeaks {
    /**
     * The loudest point of each of [bins] equal parts of a sound, scaled so the loudest part is 1.
     * [right] (the right channel of a stereo sound) counts too when given.
     *
     * Positions are worked out in Long: `bin * frames` passes the Int limit once a sound is longer
     * than about 40 seconds at 1200 bins, which used to give a negative index and crash the app
     * as soon as a full song was imported onto the playlist.
     */
    fun of(left: FloatArray, right: FloatArray?, bins: Int): FloatArray {
        val frames = left.size
        if (frames == 0 || bins <= 0) return FloatArray(0)
        val out = FloatArray(bins)
        for (b in 0 until bins) {
            var peak = 0f
            val from = (b.toLong() * frames / bins).toInt()
            // Up to where the next part starts, so no frames fall between two parts.
            val to = maxOf(from + 1, ((b + 1).toLong() * frames / bins).toInt()).coerceAtMost(frames)
            for (i in from until to) {
                peak = maxOf(peak, abs(left[i]))
                if (right != null && i < right.size) peak = maxOf(peak, abs(right[i]))
            }
            out[b] = peak
        }
        val max = out.maxOrNull()?.takeIf { it > 0f } ?: 1f
        for (i in out.indices) out[i] /= max
        return out
    }

    /** Parts per second for playlist waveforms: 5 ms each, so a hit is drawn where it plays. */
    const val PER_SECOND = 200

    /**
     * How many parts to split a sound of [frames] at [sampleRate] into for a waveform that keeps
     * hits on the beat. A fixed count (it used to be 1200 for any length) made each part a large
     * slice of a long file: on a 3 minute stem that is 0.15 s, and a drum hit was drawn from the
     * start of its slice, up to about a third of a beat before where it really plays.
     */
    fun binsFor(frames: Int, sampleRate: Float, minBins: Int = 400, maxBins: Int = 120_000): Int {
        if (frames <= 0 || sampleRate <= 0f) return minBins
        val seconds = frames / sampleRate.toDouble()
        return (seconds * PER_SECOND).toInt().coerceIn(minBins, maxBins).coerceAtMost(frames)
    }
}
