package com.mobiledaw.model

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WavSliceTest {
    /** A 16-bit stereo .wav at [rate] where frame i holds (i, -i), with an extra chunk before data. */
    private fun wav(frames: Int, rate: Int = 1000, oddChunk: Boolean = true): ByteArray {
        val extra = if (oddChunk) 8 + 3 + 1 else 0
        val data = frames * 4
        val b = ByteBuffer.allocate(12 + 24 + extra + 8 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(b.capacity() - 8).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
        if (oddChunk) b.put("LIST".toByteArray()).putInt(3).put(byteArrayOf(1, 2, 3, 0))
        b.put("data".toByteArray()).putInt(data)
        for (i in 0 until frames) b.putShort(i.toShort()).putShort((-i).toShort())
        return b.array()
    }

    private fun frame(bytes: ByteArray, f: WavSlice.Format, i: Int): Pair<Int, Int> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val o = f.dataStart + i * f.frameBytes
        return b.getShort(o).toInt() to b.getShort(o + 2).toInt()
    }

    @Test
    fun keepsOnlyTheCutPart() {
        val piece = WavSlice.cut(wav(1000), 0.25f, 0.5f)!!
        val f = WavSlice.format(piece)!!
        assertEquals(500, f.frames)
        assertEquals(1000, f.sampleRate)
        assertEquals(2, f.channels)
        assertEquals(0.5f, f.seconds, 1e-6f)
        assertEquals(250 to -250, frame(piece, f, 0))
        assertEquals(749 to -749, frame(piece, f, 499))
    }

    @Test
    fun clampsToTheFileEnd() {
        val f = WavSlice.format(WavSlice.cut(wav(1000), 0.9f, 5f)!!)!!
        assertEquals(100, f.frames)
    }

    @Test
    fun wholeFileIsTheSameSound() {
        val src = wav(400, oddChunk = false)
        assertArrayEquals(src, WavSlice.cut(src, 0f, 0.4f))
    }

    @Test
    fun rejectsEmptyAndNonWav() {
        assertNull(WavSlice.cut(wav(1000), 1.5f, 0.2f))
        assertNull(WavSlice.cut(ByteArray(40), 0f, 1f))
    }

    @Test
    fun reversedPlaysTheFramesBackwards() {
        val src = WavSlice.cut(wav(1000), 0.25f, 0.5f)!!
        val back = WavSlice.reversed(src)!!
        val f = WavSlice.format(back)!!
        assertEquals(500, f.frames)
        assertEquals(749 to -749, frame(back, f, 0))
        assertEquals(250 to -250, frame(back, f, 499))
        assertArrayEquals(src, WavSlice.reversed(back))
        assertNull(WavSlice.reversed(ByteArray(40)))
    }
}
