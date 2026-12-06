package com.mobiledaw.transfer

/**
 * A small QR code maker for the "Transfer by QR" pairing code: byte mode, error correction
 * level M, versions 1 to 10 (up to 213 bytes), with the best of the eight masks. Plain Kotlin,
 * so the phone and the web app draw the same code. Follows the QR standard (ISO/IEC 18004) the
 * way Project Nayuki's MIT-licensed reference generator lays it out.
 */
class QrCode private constructor(val size: Int, private val dark: Array<BooleanArray>) {

    /** True when the module at column [x], row [y] is dark. */
    operator fun get(x: Int, y: Int): Boolean = dark[y][x]

    companion object {
        private const val MAX_VERSION = 10
        // Error correction level M: codewords per block and number of blocks, by version.
        private val ECC_PER_BLOCK = intArrayOf(0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
        private val BLOCKS = intArrayOf(0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
        private const val ECL_FORMAT_BITS = 0 // M

        /** Encodes [text] (UTF-8); throws when it doesn't fit in version 10. */
        fun encode(text: String): QrCode = encode(text.encodeToByteArray())

        fun encode(data: ByteArray): QrCode {
            var version = 1
            while (true) {
                val countBits = if (version < 10) 8 else 16
                if (4 + countBits + data.size * 8 <= dataCodewords(version) * 8) break
                version++
                require(version <= MAX_VERSION) { "Too much text for a QR code" }
            }
            val capacity = dataCodewords(version) * 8
            val bits = ArrayList<Boolean>(capacity)
            fun put(value: Int, n: Int) { for (i in n - 1 downTo 0) bits += (value ushr i) and 1 != 0 }
            put(0x4, 4)
            put(data.size, if (version < 10) 8 else 16)
            for (b in data) put(b.toInt() and 0xFF, 8)
            put(0, minOf(4, capacity - bits.size))
            put(0, (8 - bits.size % 8) % 8)
            var pad = 0xEC
            while (bits.size < capacity) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
            val codewords = ByteArray(bits.size / 8)
            for (i in bits.indices) if (bits[i]) codewords[i ushr 3] = (codewords[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
            return Builder(version).build(addEcc(version, codewords))
        }

        private fun rawModules(ver: Int): Int {
            var result = (16 * ver + 128) * ver + 64
            if (ver >= 2) {
                val numAlign = ver / 7 + 2
                result -= (25 * numAlign - 10) * numAlign - 55
                if (ver >= 7) result -= 36
            }
            return result
        }

        private fun dataCodewords(ver: Int) = rawModules(ver) / 8 - ECC_PER_BLOCK[ver] * BLOCKS[ver]

        private fun addEcc(ver: Int, data: ByteArray): ByteArray {
            val numBlocks = BLOCKS[ver]
            val eccLen = ECC_PER_BLOCK[ver]
            val raw = rawModules(ver) / 8
            val numShort = numBlocks - raw % numBlocks
            val shortLen = raw / numBlocks
            val divisor = rsDivisor(eccLen)
            val blocks = ArrayList<ByteArray>()
            var k = 0
            for (i in 0 until numBlocks) {
                val datLen = shortLen - eccLen + if (i < numShort) 0 else 1
                val dat = data.copyOfRange(k, k + datLen)
                k += datLen
                val ecc = rsRemainder(dat, divisor)
                // Short blocks get a placeholder byte so every block has the same length.
                val block = if (i < numShort) dat + byteArrayOf(0) + ecc else dat + ecc
                blocks += block
            }
            val out = ArrayList<Byte>(raw)
            for (i in blocks[0].indices) {
                for (j in blocks.indices) {
                    if (i != shortLen - eccLen || j >= numShort) out += blocks[j][i]
                }
            }
            return out.toByteArray()
        }

        private fun rsDivisor(degree: Int): IntArray {
            val result = IntArray(degree)
            result[degree - 1] = 1
            var root = 1
            for (i in 0 until degree) {
                for (j in 0 until degree) {
                    result[j] = gfMul(result[j], root)
                    if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
                }
                root = gfMul(root, 0x02)
            }
            return result
        }

        private fun rsRemainder(data: ByteArray, divisor: IntArray): ByteArray {
            val result = IntArray(divisor.size)
            for (b in data) {
                val factor = (b.toInt() and 0xFF) xor result[0]
                for (i in 0 until result.size - 1) result[i] = result[i + 1]
                result[result.size - 1] = 0
                for (i in result.indices) result[i] = result[i] xor gfMul(divisor[i], factor)
            }
            return ByteArray(result.size) { result[it].toByte() }
        }

        private fun gfMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z and 0xFF
        }
    }

    private class Builder(val version: Int) {
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val function = Array(size) { BooleanArray(size) }

        fun set(x: Int, y: Int, dark: Boolean) {
            modules[y][x] = dark
            function[y][x] = true
        }

        fun build(codewords: ByteArray): QrCode {
            drawFunctionPatterns()
            drawCodewords(codewords)
            var best = 0
            var bestPenalty = Int.MAX_VALUE
            for (mask in 0 until 8) {
                applyMask(mask)
                drawFormatBits(mask)
                val p = penalty()
                if (p < bestPenalty) { best = mask; bestPenalty = p }
                applyMask(mask) // XOR again undoes it
            }
            applyMask(best)
            drawFormatBits(best)
            return QrCode(size, modules)
        }

        private fun drawFunctionPatterns() {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            finder(3, 3)
            finder(size - 4, 3)
            finder(3, size - 4)
            val pos = alignmentPositions()
            val n = pos.size
            for (i in 0 until n) for (j in 0 until n) {
                if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue
                for (dy in -2..2) for (dx in -2..2) set(pos[i] + dx, pos[j] + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
            }
            drawFormatBits(0)
            if (version >= 7) {
                var rem = version
                repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
                val bits = (version shl 12) or rem
                for (i in 0 until 18) {
                    val bit = (bits ushr i) and 1 != 0
                    val a = size - 11 + i % 3
                    val b = i / 3
                    set(a, b, bit)
                    set(b, a, bit)
                }
            }
        }

        private fun finder(x: Int, y: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until size && yy in 0 until size) set(xx, yy, dist != 2 && dist != 4)
            }
        }

        private fun alignmentPositions(): IntArray {
            if (version == 1) return IntArray(0)
            val numAlign = version / 7 + 2
            val step = (version * 8 + numAlign * 3 + 5) / (numAlign * 4 - 4) * 2
            val result = IntArray(numAlign)
            result[0] = 6
            var pos = size - 7
            for (i in numAlign - 1 downTo 1) { result[i] = pos; pos -= step }
            return result
        }

        private fun drawFormatBits(mask: Int) {
            val data = (ECL_FORMAT_BITS shl 3) or mask
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = ((data shl 10) or rem) xor 0x5412
            fun bit(i: Int) = (bits ushr i) and 1 != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9 until 15) set(14 - i, 8, bit(i))
            for (i in 0 until 8) set(size - 1 - i, 8, bit(i))
            for (i in 8 until 15) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        private fun drawCodewords(data: ByteArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) {
                    for (j in 0..1) {
                        val x = right - j
                        val upward = ((right + 1) and 2) == 0
                        val y = if (upward) size - 1 - vert else vert
                        if (!function[y][x] && i < data.size * 8) {
                            modules[y][x] = ((data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1) != 0
                            i++
                        }
                    }
                }
                right -= 2
            }
        }

        private fun applyMask(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) {
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (invert && !function[y][x]) modules[y][x] = !modules[y][x]
            }
        }

        /** The standard's mask penalty: long runs, 2x2 blocks, finder look-alikes, dark balance. */
        private fun penalty(): Int {
            var result = 0
            fun at(x: Int, y: Int, rows: Boolean) = if (rows) modules[x][y] else modules[y][x]
            for (rows in listOf(true, false)) {
                for (a in 0 until size) {
                    var run = 1
                    for (b in 1 until size) {
                        if (at(a, b, rows) == at(a, b - 1, rows)) {
                            run++
                            if (run == 5) result += 3 else if (run > 5) result++
                        } else run = 1
                    }
                    // 1:1:3:1:1 finder look-alikes with four light modules on one side.
                    for (b in 0..size - 11) {
                        var p1 = true
                        var p2 = true
                        for (k in 0 until 11) {
                            val v = at(a, b + k, rows)
                            if (v != FINDER_A[k]) p1 = false
                            if (v != FINDER_B[k]) p2 = false
                        }
                        if (p1) result += 40
                        if (p2) result += 40
                    }
                }
            }
            for (y in 0 until size - 1) for (x in 0 until size - 1) {
                val c = modules[y][x]
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3
            }
            var darkCount = 0
            for (row in modules) for (m in row) if (m) darkCount++
            val total = size * size
            val k = (kotlin.math.abs(darkCount * 20 - total * 10) + total - 1) / total - 1
            result += maxOf(0, k) * 10
            return result
        }
    }
}

private val FINDER_A = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
private val FINDER_B = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
