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
        val per = maxOf(1, frames / bins)
        for (b in 0 until bins) {
            var peak = 0f
            val from = (b.toLong() * frames / bins).toInt()
            val to = minOf(frames, from + per)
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
}
