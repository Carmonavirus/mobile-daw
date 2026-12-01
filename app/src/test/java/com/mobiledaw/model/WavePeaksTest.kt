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
}
