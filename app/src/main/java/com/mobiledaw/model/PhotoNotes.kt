package com.mobiledaw.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/** One word the phone's text reader found in the photo, its box in the photo's pixels. */
data class PhotoWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

/** A note bar found in the photo (straightened image pixels). [row] counts down from row 0. */
data class PhotoNote(val x0: Float, val x1: Float, val row: Int, val removed: Boolean = false)

/**
 * What the scan read off a photo of a piano roll: the note bars, the pitch rows they sit on, and
 * the bar grid. Row k's centre is at y = [rowPhase] + k·[rowHeight]; its pitch is [topPitch] − k.
 * Bar lines are at [barX] + n·[barWidth]; the bar starting at [barX] becomes bar 1.
 */
data class PhotoScan(
    val notes: List<PhotoNote>,
    val rowHeight: Float,
    val rowPhase: Float,
    val barWidth: Float,
    val barX: Float,
    val topPitch: Int,
    /** The pitch came from note names written in the photo (FL's "C5" labels), not a guess. */
    val pitchFromText: Boolean,
    /** The bar grid came from the bar numbers in the photo's ruler. */
    val barsFromText: Boolean,
) {
    fun rowCenter(row: Int) = rowPhase + row * rowHeight
    fun pitchOf(row: Int) = topPitch - row
}

/**
 * Reads notes off a photo or screenshot of a piano roll (FL Studio's in particular: dark grid,
 * coloured note bars, note names on the bars and keys, bar numbers on top). Plain Kotlin on ARGB
 * pixels so the phone and the web app share it.
 *
 * 1. Note pixels: saturated and bright (or close to a colour the person tapped).
 * 2. [tiltDegrees]: a photo of a screen is rarely level, so the caller straightens it first.
 * 3. Rows: note bars are one pitch row tall; their centres line up on a regular grid.
 * 4. Each row is read across: runs of note colour are notes, a darker border column splits two
 *    notes that touch.
 * 5. Bars: from the ruler's numbers when the text reader found them, otherwise from the grid
 *    lines behind the notes and the spacing the note edges line up on.
 */
object PhotoNotes {
    private fun red(c: Int) = (c shr 16) and 255
    private fun green(c: Int) = (c shr 8) and 255
    private fun blue(c: Int) = c and 255
    fun luma(c: Int) = (red(c) * 77 + green(c) * 150 + blue(c) * 29) shr 8
    private fun value(c: Int) = max(red(c), max(green(c), blue(c)))
    private fun chroma(c: Int) = value(c) - min(red(c), min(green(c), blue(c)))

    /** Pixels that look like note bars. */
    fun noteMask(px: IntArray, w: Int, h: Int, noteColor: Int? = null): BooleanArray {
        val mask = BooleanArray(w * h)
        if (noteColor != null) {
            val nr = red(noteColor); val ng = green(noteColor); val nb = blue(noteColor)
            val nv = value(noteColor).coerceAtLeast(1)
            val tol = max(70, chroma(noteColor))
            for (i in px.indices) {
                val c = px[i]
                // Compare the colour with brightness evened out (screens in photos fade at the edges).
                val v = value(c)
                if (v < nv / 2) continue
                val s = nv.toFloat() / v
                val d = abs(red(c) * s - nr) + abs(green(c) * s - ng) + abs(blue(c) * s - nb)
                mask[i] = d < tol
            }
            return mask
        }
        // Otsu's threshold on colourfulness, kept in a sane range.
        val hist = IntArray(256)
        var count = 0
        for (c in px) if (value(c) >= 60) { hist[chroma(c)]++; count++ }
        var threshold = 60
        if (count > 0) {
            var sum = 0.0
            for (i in 0..255) sum += i.toDouble() * hist[i]
            var sumB = 0.0; var wB = 0; var best = -1.0
            for (t in 0..254) {
                wB += hist[t]
                if (wB == 0) continue
                val wF = count - wB
                if (wF == 0) break
                sumB += t.toDouble() * hist[t]
                val mB = sumB / wB
                val mF = (sum - sumB) / wF
                val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
                if (between > best) { best = between; threshold = t + 1 }
            }
        }
        threshold = threshold.coerceIn(45, 110)
        for (i in px.indices) {
            val c = px[i]
            mask[i] = chroma(c) >= threshold && value(c) >= 90
        }
        return mask
    }

    private class Blobs(val label: IntArray, val count: Int, val minX: IntArray, val maxX: IntArray, val minY: IntArray, val maxY: IntArray, val area: IntArray, val sumV: LongArray) {
        fun w(i: Int) = maxX[i] - minX[i] + 1
        fun h(i: Int) = maxY[i] - minY[i] + 1
        fun fill(i: Int) = area[i].toFloat() / (w(i) * h(i))
    }

    private fun blobs(mask: BooleanArray, px: IntArray, w: Int, h: Int): Blobs {
        val label = IntArray(w * h) { -1 }
        val minX = ArrayList<Int>(); val maxX = ArrayList<Int>(); val minY = ArrayList<Int>(); val maxY = ArrayList<Int>()
        val area = ArrayList<Int>(); val sumV = ArrayList<Long>()
        val stack = IntArray(w * h)
        for (start in mask.indices) {
            if (!mask[start] || label[start] >= 0) continue
            val id = area.size
            var sp = 0
            stack[sp++] = start
            label[start] = id
            var x0 = w; var x1 = -1; var y0 = h; var y1 = -1; var a = 0; var sv = 0L
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w; val y = p / w
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                a++; sv += value(px[p])
                if (x > 0 && mask[p - 1] && label[p - 1] < 0) { label[p - 1] = id; stack[sp++] = p - 1 }
                if (x < w - 1 && mask[p + 1] && label[p + 1] < 0) { label[p + 1] = id; stack[sp++] = p + 1 }
                if (y > 0 && mask[p - w] && label[p - w] < 0) { label[p - w] = id; stack[sp++] = p - w }
                if (y < h - 1 && mask[p + w] && label[p + w] < 0) { label[p + w] = id; stack[sp++] = p + w }
            }
            minX += x0; maxX += x1; minY += y0; maxY += y1; area += a; sumV += sv
        }
        return Blobs(label, area.size, minX.toIntArray(), maxX.toIntArray(), minY.toIntArray(), maxY.toIntArray(), area.toIntArray(), sumV.toLongArray())
    }

    /** Blobs shaped like note bars (or stacks of them): solid, not specks, not thin vertical lines. */
    private fun Blobs.noteLike(i: Int, w: Int, h: Int): Boolean {
        val bw = w(i); val bh = h(i)
        if (area[i] < max(12, (w.toLong() * h / 60000).toInt())) return false
        if (bh < 3 || bw < 3) return false
        if (fill(i) < 0.45f) return false
        if (bw > w / 3 && bh > h / 3) return false // a coloured panel, not notes
        return true
    }

    /**
     * The height of one note bar: wide blobs count more (specks and dots barely count), and the
     * lower heights win over stacks of notes in neighbouring rows.
     */
    private fun Blobs.barHeight(cand: List<Int>): Float {
        fun weighted(ids: List<Int>, frac: Float): Float {
            val sorted = ids.sortedBy { h(it) }
            val total = sorted.sumOf { w(it).toLong() }
            var acc = 0L
            for (i in sorted) { acc += w(i); if (acc >= total * frac) return h(i).toFloat() }
            return h(sorted.last()).toFloat()
        }
        val q = weighted(cand, 0.3f)
        val near = cand.filter { h(it) >= q * 0.7f && h(it) <= q * 1.45f }
        return weighted(near, 0.5f).coerceAtLeast(3f)
    }

    /**
     * How far the photo is turned, in degrees (positive = the roll's rows run down to the right).
     * Found by turning the note pixels until their rows stack up sharpest.
     */
    fun tiltDegrees(px: IntArray, w: Int, h: Int, noteColor: Int? = null): Float {
        val mask = noteMask(px, w, h, noteColor)
        val b = blobs(mask, px, w, h)
        val cand = (0 until b.count).filter { b.noteLike(it, w, h) && b.w(it) * 3 >= b.h(it) }
        if (cand.size < 3) return 0f
        val base = b.barHeight(cand)
        val singles = cand.filter { b.h(it) <= base * 1.6f && b.h(it) >= base * 0.6f }
        if (singles.size < 3) return 0f
        val cx = FloatArray(singles.size) { (b.minX[singles[it]] + b.maxX[singles[it]] + 1) / 2f }
        val cy = FloatArray(singles.size) { (b.minY[singles[it]] + b.maxY[singles[it]] + 1) / 2f }
        if ((cx.max() - cx.min()) < base * 3) return 0f
        // Turn the row grid until the note bars' centres sit on it best. Seen through a slight
        // tilt a bar looks a little taller, so the row height is searched for too.
        val v = FloatArray(singles.size)
        var bestDeg = 0f; var bestScore = -1.0
        var deg = -6f
        while (deg <= 6.001f) {
            val t = tan(deg * PI / 180).toFloat()
            for (i in v.indices) v[i] = cy[i] - cx[i] * t
            var r = base * 0.75f
            while (r <= base * 1.5f) {
                val score = resultant(v, v.size, r).first - abs(deg) * 0.002
                if (score > bestScore) { bestScore = score; bestDeg = deg }
                r += max(0.05f, base * 0.006f)
            }
            deg += 0.05f
        }
        return if (bestScore > 0.6) bestDeg else 0f
    }

    /**
     * Rotates [px] by [degrees] about the centre (clockwise on screen for positive), same size,
     * black outside. Pass −[tiltDegrees] to straighten a photo.
     */
    fun rotate(px: IntArray, w: Int, h: Int, degrees: Float): IntArray {
        if (abs(degrees) < 0.05f) return px.copyOf()
        val out = IntArray(w * h) { 0xFF000000.toInt() }
        val a = degrees * PI / 180
        val c = cos(a); val s = sin(a)
        val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0
        for (y in 0 until h) for (x in 0 until w) {
            // Inverse map: where in the source this output pixel came from.
            val dx = x - cx; val dy = y - cy
            val sx = (c * dx + s * dy + cx).roundToInt()
            val sy = (-s * dx + c * dy + cy).roundToInt()
            if (sx in 0 until w && sy in 0 until h) out[y * w + x] = px[sy * w + sx]
        }
        return out
    }

    private fun resultant(values: FloatArray, n: Int, period: Float): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0
        for (i in 0 until n) {
            val a = 2 * PI * values[i] / period
            sx += cos(a); sy += sin(a)
        }
        return hypot(sx, sy) / max(1, n) to atan2(sy, sx)
    }

    private fun median(list: List<Float>): Float {
        if (list.isEmpty()) return 0f
        val s = list.sorted()
        return s[s.size / 2]
    }

    /**
     * Finds the notes in a straightened photo. [words] are the text reader's words (empty when
     * there's no reader); [key]/[minor] pick the octave and key used when no note names are read.
     */
    fun scan(px: IntArray, w: Int, h: Int, words: List<PhotoWord> = emptyList(), noteColor: Int? = null, key: Int = 0, minor: Boolean = false): PhotoScan? {
        val mask = noteMask(px, w, h, noteColor)
        val b = blobs(mask, px, w, h)
        val cand = (0 until b.count).filter { b.noteLike(it, w, h) && b.w(it) * 3 >= b.h(it) }
        if (cand.isEmpty()) return null

        // ---- row height: the shortest common note-bar height, refined on the row centres.
        val base = b.barHeight(cand)
        val singles = cand.filter { b.h(it) <= base * 1.45f && b.h(it) >= base * 0.6f }
        val centers = FloatArray(singles.size) { (b.minY[singles[it]] + b.maxY[singles[it]] + 1) / 2f }
        var rowH = base + 1f
        val spread = (centers.maxOrNull() ?: 0f) - (centers.minOrNull() ?: 0f)
        if (singles.size >= 3 && spread > base * 2.5f) {
            var bestScore = -1.0
            var r = base * 0.75f
            while (r <= base * 1.5f) {
                val score = resultant(centers, centers.size, r).first - abs(r - (base + 1f)) / base * 0.02
                if (score > bestScore) { bestScore = score; rowH = r }
                r += max(0.02f, base * 0.0025f)
            }
        }
        val phaseAngle = resultant(centers, centers.size, rowH).second
        var rowPhase = ((phaseAngle / (2 * PI)) * rowH).toFloat()
        rowPhase = ((rowPhase % rowH) + rowH) % rowH

        // ---- core note pixels: blobs the right height, minus their darker borders and text.
        val keep = BooleanArray(b.count)
        val coreMin = IntArray(b.count)
        for (i in cand) {
            val bw = b.w(i); val bh = b.h(i)
            if (bh < rowH * 0.5f) continue
            if (bw < rowH * 0.6f && bh > rowH * 1.6f) continue // velocity stems and other upright lines
            keep[i] = true
            coreMin[i] = (b.sumV[i] / b.area[i] * 0.72).toInt()
        }
        fun core(x: Int, y: Int): Boolean {
            val p = y * w + x
            val l = b.label[p]
            return l >= 0 && keep[l] && value(px[p]) >= coreMin[l]
        }

        // ---- read each row across.
        val notes = ArrayList<PhotoNote>()
        val firstRow = ceil((rowH * 0.5f - rowPhase) / rowH).toInt()
        val lastRow = floor((h - rowH * 0.5f - rowPhase) / rowH).toInt()
        val on = BooleanArray(w)
        val bright = FloatArray(w)
        for (k in firstRow..lastRow) {
            val c = rowPhase + k * rowH
            val tA = (c - 0.40f * rowH).roundToInt().coerceAtLeast(0)
            val tB = (c - 0.18f * rowH).roundToInt().coerceAtLeast(tA)
            val bA = (c + 0.18f * rowH).roundToInt().coerceAtMost(h - 1)
            val bB = (c + 0.40f * rowH).roundToInt().coerceAtMost(h - 1).coerceAtLeast(bA)
            var any = false
            val mA = (c - 0.42f * rowH).roundToInt().coerceAtLeast(0)
            val mB = (c + 0.42f * rowH).roundToInt().coerceAtMost(h - 1)
            for (x in 0 until w) {
                var t = 0; var bt = 0; var peak = 0
                for (y in tA..tB) if (core(x, y)) t++
                for (y in bA..bB) if (core(x, y)) bt++
                for (y in mA..mB) if (core(x, y)) peak = max(peak, value(px[y * w + x]))
                val ft = t.toFloat() / (tB - tA + 1); val fb = bt.toFloat() / (bB - bA + 1)
                // Note names darken one band, not both: a column is note if either band is.
                on[x] = ft >= 0.5f || fb >= 0.5f
                // The border between two touching notes darkens the whole column; a letter leaves
                // note colour above or below it.
                bright[x] = peak.toFloat()
                if (on[x]) any = true
            }
            if (!any) continue
            var x = 0
            while (x < w) {
                if (!on[x]) { x++; continue }
                var e = x
                while (e < w && on[e]) e++
                splitRun(x, e, bright, rowH).forEach { (s, t) ->
                    if (t - s >= max(3f, rowH * 0.3f)) notes += PhotoNote(s.toFloat(), t.toFloat(), k)
                }
                x = e
            }
        }
        if (notes.isEmpty()) return null

        // Re-number rows so row 0 is the top note's row.
        val top = notes.minOf { it.row }
        val shifted = notes.map { it.copy(row = it.row - top) }
        rowPhase += top * rowH

        // ---- pitch: note names in the photo, else fit the project's key around octave 4.
        val fromText = pitchFromWords(words, rowPhase, rowH)
        val topPitch = fromText ?: guessTopPitch(shifted.map { it.row }, key, minor)

        // ---- bars.
        val ruler = barsFromWords(words, rowPhase - rowH / 2)
        val (barW, barX0) = ruler ?: barsFromGrid(px, w, h, mask, shifted, rowH, rowPhase)
        // Bar 1 = the first bar holding notes.
        val first = shifted.minOf { it.x0 }
        val n = floor((first - barX0 + barW * 0.02f) / barW)
        return PhotoScan(shifted, rowH, rowPhase, barW, barX0 + n * barW, topPitch, fromText != null, ruler != null)
    }

    /** Splits a run of note colour where a narrow darker column (two touching notes' borders) cuts it. */
    private fun splitRun(s: Int, e: Int, bright: FloatArray, rowH: Float): List<Pair<Int, Int>> {
        if (e - s < rowH * 0.8f) return listOf(s to e)
        val margin = max(2, (rowH * 0.3f).roundToInt())
        val reach = max(3, rowH.roundToInt())
        // Darker than the note on both sides of it, by a clear step.
        fun dark(x: Int): Boolean {
            var l = 0f; var r = 0f
            for (i in max(s, x - reach) until x) l = max(l, bright[i])
            for (i in x + 1..min(e - 1, x + reach)) r = max(r, bright[i])
            return bright[x] < min(l, r) * 0.88f
        }
        val out = ArrayList<Pair<Int, Int>>()
        var start = s
        var x = s + margin
        while (x < e - margin) {
            if (dark(x)) {
                var g = x
                while (g < e && dark(g)) g++
                if (g - x <= max(2f, rowH * 0.5f) && e - g >= margin) {
                    out += start to x
                    start = g
                    x = g + margin
                    continue
                }
                x = g
            } else x++
        }
        out += start to e
        return out
    }

    private val NAME = Regex("^([A-Ga-g])([#♯]|b|♭)?(-?\\d{1,2})$")

    /** FL Studio names middle C "C5" (MIDI 60). */
    fun flPitch(text: String): Int? {
        val m = NAME.matchEntire(text.trim()) ?: return null
        val pc = "C D EF G A B".indexOf(m.groupValues[1].uppercase())
        if (pc < 0) return null
        val acc = when (m.groupValues[2]) { "#", "♯" -> 1; "b", "♭" -> -1; else -> 0 }
        val oct = m.groupValues[3].toIntOrNull() ?: return null
        val p = oct * 12 + pc + acc
        return p.takeIf { it in 0..127 }
    }

    /** The pitch of row 0 from note names in the photo (on note bars or keys), by majority. */
    fun pitchFromWords(words: List<PhotoWord>, rowPhase: Float, rowH: Float): Int? {
        val votes = HashMap<Int, Int>()
        for (wd in words) {
            val p = flPitch(wd.text) ?: continue
            val row = ((wd.centerY - rowPhase) / rowH).roundToInt()
            val top = p + row
            votes[top] = (votes[top] ?: 0) + 1
        }
        val best = votes.maxByOrNull { it.value } ?: return null
        val total = votes.values.sum()
        // One stray read can't outvote the rest; a lone name is trusted.
        return best.key.takeIf { best.value * 2 > total || total == 1 }
    }

    /**
     * Bar width and a bar line's x from the ruler's bar numbers (1 2 3 … in a line above the notes).
     */
    fun barsFromWords(words: List<PhotoWord>, notesTop: Float): Pair<Float, Float>? {
        val nums = words.mapNotNull { wd ->
            val n = wd.text.trim().toIntOrNull() ?: return@mapNotNull null
            if (n !in 1..999 || wd.centerY > notesTop) null else wd to n
        }
        if (nums.size < 2) return null
        // The biggest group of numbers on one line.
        var best: List<Pair<PhotoWord, Int>> = emptyList()
        for ((wd, _) in nums) {
            val tol = max(4f, (wd.bottom - wd.top) * 0.6f)
            val line = nums.filter { abs(it.first.centerY - wd.centerY) <= tol }
            if (line.size > best.size) best = line
        }
        if (best.size < 2) return null
        val slopes = ArrayList<Float>()
        for (i in best.indices) for (j in i + 1 until best.size) {
            val dn = best[j].second - best[i].second
            if (dn != 0) slopes += (best[j].first.left - best[i].first.left) / dn
        }
        val slope = median(slopes)
        if (slope <= 4f) return null
        val good = best.count { (wd, n) -> slopes.isNotEmpty() && abs(wd.left - (best[0].first.left + (n - best[0].second) * slope)) <= slope * 0.2f }
        if (good < 2) return null
        val offset = median(best.map { (wd, n) -> wd.left - n * slope })
        // FL writes each number just right of its bar line.
        return slope to (offset + slope - max(1f, slope * 0.01f))
    }

    /** Lowest note in octave 4 (C4–B4), shifted to fit the project's key best. */
    fun guessTopPitch(rows: List<Int>, key: Int, minor: Boolean): Int {
        val maxRow = rows.maxOrNull() ?: 0
        val scale = if (minor) intArrayOf(0, 2, 3, 5, 7, 8, 10) else intArrayOf(0, 2, 4, 5, 7, 9, 11)
        var bestTop = 60 + maxRow
        var bestScore = -1
        for (low in 60..71) {
            val top = low + maxRow
            val score = rows.count { r -> (top - r - key).mod(12) in scale } * 4 +
                rows.count { r -> (top - r - key).mod(12) == 0 } // the key's root as a tie-breaker
            if (score > bestScore) { bestScore = score; bestTop = top }
        }
        return bestTop
    }

    /**
     * Bar width and a bar line's x without text: the spacing the note edges line up on, then which
     * multiple of it the photo's (strongest) grid lines repeat at.
     */
    private fun barsFromGrid(px: IntArray, w: Int, h: Int, mask: BooleanArray, notes: List<PhotoNote>, rowH: Float, rowPhase: Float): Pair<Float, Float> {
        // Note starts are the cleanest edges; ends join in when there are few distinct starts.
        val tol = max(2.5f, rowH * 0.3f)
        fun clustersOf(xs: List<Float>): List<Float> {
            val out = ArrayList<Float>()
            var group = ArrayList<Float>()
            for (x in xs.sorted()) {
                if (group.isNotEmpty() && x - group.last() > tol) { out += group.average().toFloat(); group = ArrayList() }
                group += x
            }
            if (group.isNotEmpty()) out += group.average().toFloat()
            return out
        }
        val starts = notes.map { it.x0 }
        val edgesRaw = if (clustersOf(starts).size >= 4) starts else starts + notes.map { it.x1 + 1f }
        val clusters = clustersOf(edgesRaw)
        val diffs = (1 until clusters.size).map { clusters[it] - clusters[it - 1] }
        // Upper bound for the unit; the search below finds the largest unit the edges fit.
        val dMin = if (diffs.isEmpty()) notes.map { it.x1 - it.x0 }.maxOrNull() ?: (rowH * 2) else median(diffs)
        val edges = edgesRaw.toFloatArray()
        // Largest unit the edges still line up on.
        var bestR = 0.0
        val scores = ArrayList<Pair<Float, Double>>()
        var u = 3f
        while (u <= dMin * 1.08f) {
            val r = resultant(edges, edges.size, u).first
            scores += u to r
            if (r > bestR) bestR = r
            u *= 1.004f
        }
        val unit = scores.filter { it.second >= bestR * 0.92 }.maxOfOrNull { it.first } ?: max(3f, dMin)
        var phase = (resultant(edges, edges.size, unit).second / (2 * PI) * unit).toFloat()
        phase = ((phase % unit) + unit) % unit

        // Grid-line strength per column across the roll, note pixels left out.
        val y0 = (rowPhase - rowH * 4).roundToInt().coerceIn(0, h - 1)
        val y1 = (rowPhase + (notes.maxOf { it.row } + 4) * rowH).roundToInt().coerceIn(y0, h - 1)
        val prof = FloatArray(w)
        for (x in 3 until w - 3) {
            var s = 0f; var c = 0
            for (y in y0..y1) {
                val p = y * w + x
                if (mask[p] || mask[p - 3] || mask[p + 3]) continue
                s += luma(px[p]) - (luma(px[p - 2]) + luma(px[p + 2])) / 2f
                c++
            }
            prof[x] = if (c > (y1 - y0) / 4) abs(s / c) else -1f
        }
        val xMin = notes.minOf { it.x0 }; val xMax = notes.maxOf { it.x1 }
        val lo = 3; val hi = w - 4
        val mean = (lo..hi).map { prof[it] }.filter { it >= 0f }.average().toFloat().let { if (it.isNaN()) 0f else it } + 1e-3f
        fun lineAt(x: Float): Float {
            val i = x.roundToInt()
            if (i - 1 < lo || i + 1 > hi) return -1f
            if (prof[i] < 0f || prof[i - 1] < 0f || prof[i + 1] < 0f) return -1f
            return max(prof[i], max(prof[i - 1], prof[i + 1]))
        }
        var best = 0f; var bestW = 0f; var bestX = phase
        val found = ArrayList<Triple<Int, Float, Float>>()
        for (m in intArrayOf(1, 2, 4, 8, 16, 32)) {
            val bw = unit * m
            if (bw > w * 1.2f) break
            var mBest = 0f; var mX = phase
            for (j in 0 until m) {
                var x = phase + j * unit
                // Lines over the notes' span and a bar either side.
                x -= ceil((x - (xMin - bw)) / bw) * bw
                var s = 0f; var c = 0; var top = 0f
                while (x <= xMax + bw) {
                    val v = lineAt(x)
                    if (v >= 0) { s += v; c++; top = max(top, v) }
                    x += bw
                }
                // Leave out the strongest line: the keyboard's edge or a panel border is no bar line.
                val score = if (c >= 3) (s - top) / (c - 1) else if (c == 2) (s - top) else 0f
                if (score > mBest) { mBest = score; mX = phase + j * unit }
            }
            found += Triple(m, mBest / mean, mX)
            if (mBest > best) { best = mBest; bestW = bw; bestX = mX }
        }
        val strongest = found.maxOfOrNull { it.second } ?: 0f
        if (strongest >= 1.6f) {
            // Every 2nd bar line is as strong as every bar line: take the smallest step that's
            // (nearly) as strong as the best, but never the plain unit when beats also show.
            val pick = found.filter { it.second >= strongest * 0.8f && it.first >= 2 }.minByOrNull { it.first }
                ?: found.first { it.second == strongest }
            return unit * pick.first to pick.third
        }
        // No grid lines to go on: assume the unit is a 1/16 step for short units, longer ones less.
        val steps = when {
            unit < rowH * 1.6f -> 16
            unit < rowH * 3.2f -> 8
            else -> 4
        }
        return unit * steps to phase
    }

    /** The scan as piano-roll notes, snapped to [snapTicks], moved by [transpose] semitones. */
    fun toNotes(scan: PhotoScan, snapTicks: Int, transpose: Int = 0, velocity: Int = 100): List<Note> {
        val perPx = TICKS_PER_BAR / scan.barWidth
        val limit = MAX_BARS * TICKS_PER_BAR
        val out = LinkedHashMap<Pair<Int, Int>, Note>()
        for (n in scan.notes.sortedBy { it.x0 }) {
            if (n.removed) continue
            val start = (((n.x0 - scan.barX) * perPx / snapTicks).roundToInt() * snapTicks).coerceAtLeast(0)
            // FL leaves a pixel between a note's end and the next note.
            val end = (((n.x1 + 1f - scan.barX) * perPx / snapTicks).roundToInt() * snapTicks)
            if (start >= limit) continue
            val length = (end - start).coerceAtLeast(snapTicks).coerceAtMost(limit - start)
            val pitch = (scan.pitchOf(n.row) + transpose).coerceIn(0, 127)
            out.getOrPut(pitch to start) { Note(start, length, pitch, velocity) }
        }
        return out.values.toList()
    }
}
