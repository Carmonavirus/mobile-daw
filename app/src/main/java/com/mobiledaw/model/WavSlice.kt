package com.mobiledaw.model

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Cuts a stretch out of a .wav file without decoding it: the samples are copied byte for byte and
 * the original format (channels, rate, bit depth, PCM or float) is kept, so the piece sounds exactly
 * like that part of the original. Used by "Make unique" on playlist audio clips.
 */
object WavSlice {
    class Format(val channels: Int, val sampleRate: Int, val frameBytes: Int, val dataStart: Int, val dataBytes: Int) {
        val frames: Int get() = if (frameBytes > 0) dataBytes / frameBytes else 0
        val seconds: Float get() = if (sampleRate > 0) frames.toFloat() / sampleRate else 0f
    }

    /** Reads the "fmt " and "data" chunks, or null when this isn't a .wav we can cut. */
    fun format(bytes: ByteArray): Format? {
        if (bytes.size < 12) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (tag(bytes, 0) != "RIFF" || tag(bytes, 8) != "WAVE") return null
        var pos = 12
        var channels = 0
        var rate = 0
        var align = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(bytes, pos)
            val len = buf.getInt(pos + 4).toLong().and(0xFFFFFFFFL)
            val body = pos + 8
            if (id == "fmt " && body + 16 <= bytes.size) {
                channels = buf.getShort(body + 2).toInt()
                rate = buf.getInt(body + 4)
                align = buf.getShort(body + 12).toInt() and 0xFFFF
            } else if (id == "data") {
                if (channels <= 0 || rate <= 0 || align <= 0) return null
                val avail = minOf(len, (bytes.size - body).toLong()).toInt()
                return Format(channels, rate, align, body, avail - avail % align)
            }
            val next = body + len + (len and 1L)
            if (next > bytes.size) return null
            pos = next.toInt()
        }
        return null
    }

    /**
     * A new .wav holding only [fromSeconds]..[fromSeconds]+[seconds] of [bytes], with the same format
     * chunk. Null when the file can't be read or the stretch is empty.
     */
    fun cut(bytes: ByteArray, fromSeconds: Float, seconds: Float): ByteArray? {
        val f = format(bytes) ?: return null
        val first = (fromSeconds.toDouble() * f.sampleRate).roundToInt().coerceIn(0, f.frames)
        val last = ((fromSeconds + seconds).toDouble() * f.sampleRate).roundToInt().coerceIn(first, f.frames)
        val count = last - first
        if (count <= 0) return null
        val fmt = fmtChunk(bytes) ?: return null
        val dataBytes = count * f.frameBytes
        val out = ByteBuffer.allocate(12 + fmt.size + 8 + dataBytes + (dataBytes and 1)).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".encodeToByteArray()).putInt(out.capacity() - 8).put("WAVE".encodeToByteArray())
        out.put(fmt)
        out.put("data".encodeToByteArray()).putInt(dataBytes)
        out.put(bytes, f.dataStart + first * f.frameBytes, dataBytes)
        return out.array()
    }

    /**
     * The same .wav played backwards: the frames of the "data" chunk in reverse order, each frame's
     * bytes (every channel) kept as they are. Null when the file can't be read.
     */
    fun reversed(bytes: ByteArray): ByteArray? {
        val f = format(bytes) ?: return null
        val out = bytes.copyOf()
        val n = f.frames
        val fb = f.frameBytes
        for (i in 0 until n) {
            val from = f.dataStart + (n - 1 - i) * fb
            bytes.copyInto(out, f.dataStart + i * fb, from, from + fb)
        }
        return out
    }

    /** The whole "fmt " chunk (header + body + pad byte), copied as it is. */
    private fun fmtChunk(bytes: ByteArray): ByteArray? {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val len = buf.getInt(pos + 4).toLong().and(0xFFFFFFFFL)
            val total = 8 + len + (len and 1L)
            if (tag(bytes, pos) == "fmt ") {
                if (pos + total > bytes.size) return null
                return bytes.copyOfRange(pos, pos + total.toInt())
            }
            pos = (pos + total).takeIf { it <= bytes.size }?.toInt() ?: return null
        }
        return null
    }

    private fun tag(bytes: ByteArray, at: Int): String =
        if (at + 4 > bytes.size) "" else CharArray(4) { (bytes[at + it].toInt() and 0xFF).toChar() }.concatToString()
}
