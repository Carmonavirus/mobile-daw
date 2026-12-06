package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavePeaksTest {
    /**
     * Regression: a 1:55 stereo song at 44.1 kHz (the MP3 that crashed the app on import) has
     * 5,065,728 frames. Its 1200-bin playlist waveform used to overflow Int at bin 424 and read a
     * negative index.
     */
    @Test
    fun fullSongStereoDoesNotCrash() {
        val frames = 5_065_728
        val left = FloatArray(frames) { 0.1f }
        val right = FloatArray(frames) { 0.1f }
        right[frames - 10] = 0.9f  // a peak near the end lands in the last bin
        val peaks = WavePeaks.of(left, right, 1200)
        assertEquals(1200, peaks.size)
        assertEquals(1f, peaks.last(), 1e-6f)
        assertEquals(0.1f / 0.9f, peaks[600], 1e-4f)
    }

    /** The longest import (5 minutes at 48 kHz) at both waveform sizes the app uses. */
    @Test
    fun longestImportEveryBinInRange() {
        val frames = 5 * 60 * 48_000
        val left = FloatArray(frames)
        for (i in 0 until frames step 1000) left[i] = 0.5f
        for (bins in listOf(400, 1200)) {
            val peaks = WavePeaks.of(left, null, bins)
            assertEquals(bins, peaks.size)
            assertTrue(peaks.all { it == 1f })
        }
    }

    @Test
    fun shortAndEmptySounds() {
        assertEquals(0, WavePeaks.of(FloatArray(0), null, 100).size)
        val peaks = WavePeaks.of(floatArrayOf(0.5f, -1f), null, 4)
        assertEquals(4, peaks.size)
        assertEquals(1f, peaks.max(), 0f)
    }

    /**
     * marc's FL Studio stems: a 3 minute stem with a hit at bar 33 (140 BPM) used to be drawn from
     * the start of its 0.15 s slice, about a third of a beat early. Now the slice holding the hit
     * starts at most 5 ms before it.
     */
    @Test
    fun hitInLongStemIsDrawnOnItsBeat() {
        val rate = 44_100
        val frames = 180 * rate
        val left = FloatArray(frames)
        val hitSeconds = 32 * 4 * 60.0 / 140.0  // bar 33 at 140 BPM
        val hit = (hitSeconds * rate).toInt()
        for (i in hit until hit + 2000) left[i] = 0.9f
        val bins = WavePeaks.binsFor(frames, rate.toFloat())
        val peaks = WavePeaks.of(left, null, bins)
        val first = peaks.indexOfFirst { it > 0.5f }
        val drawnSeconds = first.toDouble() / bins * frames / rate
        assertTrue("drawn at $drawnSeconds, plays at $hitSeconds", hitSeconds - drawnSeconds in 0.0..0.0051)
    }
}
