package com.mobiledaw.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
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
    /** Row 0's note as the keyboard drawn beside the roll shows it (0 = C … 11 = B), if it's visible. */
    val pitchClass: Int? = null,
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
 * 5. Pitch: which note each row is comes from the black and white keys beside the roll, the
 *    octave from the note names (read off an enlarged [nameSheet]), else the likeliest one.
 * 6. Bars: from the ruler's numbers when the text reader found them or their spacing shows, otherwise
 *    from the grid lines behind the notes and the spacing the note edges line up on.
 */
object PhotoNotes {
    /** A pixel this much darker than its column's note colour is ink (a note name). */
    private const val INK = 0.9f

    /** On the sheet of enlarged note names: how tall one pitch row is, and the space around strips. */
    private const val NAME_ROW = 48
    private const val NAME_GAP = 24
    /** A border this much darker than the bar either side of it, just before a name, splits notes. */
    private const val DIP = 0.96f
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
        // On a dark roll, pale notes (FL's lavender, white, grey themes) stand out by brightness
        // alone: anything far brighter than the background counts too.
        val lumHist = IntArray(256)
        for (c in px) lumHist[luma(c)]++
        var acc = 0
        var bgLuma = 0
        for (i in 0..255) { acc += lumHist[i]; if (acc * 2 >= px.size) { bgLuma = i; break } }
        val bright = if (bgLuma < 90) max(bgLuma + 90, 150) else 256
        for (i in px.indices) {
            val c = px[i]
            mask[i] = (chroma(c) >= threshold && value(c) >= 90) || luma(c) >= bright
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
        val wt = b.gridWeights(singles, base)
        val v = FloatArray(singles.size)
        var bestDeg = 0f; var bestScore = -1.0
        var deg = -6f
        while (deg <= 6.001f) {
            val t = tan(deg * PI / 180).toFloat()
            for (i in v.indices) v[i] = cy[i] - cx[i] * t
            var r = base * 0.75f
            while (r <= base * 1.5f) {
                val score = resultant(v, v.size, r, wt).first - abs(deg) * 0.002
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

    private fun resultant(values: FloatArray, n: Int, period: Float, weights: FloatArray? = null): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0; var total = 0.0
        for (i in 0 until n) {
            val a = 2 * PI * values[i] / period
            val wt = weights?.get(i)?.toDouble() ?: 1.0
            sx += wt * cos(a); sy += wt * sin(a); total += wt
        }
        return hypot(sx, sy) / max(1e-9, total) to atan2(sy, sx)
    }

    /**
     * How much a bar counts when fitting the row grid: its width, so long note bars outweigh
     * small square things such as icons in a browser panel beside the roll.
     */
    private fun Blobs.gridWeights(ids: List<Int>, base: Float) =
        FloatArray(ids.size) { min(w(ids[it]).toFloat(), base * 8f) }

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
        val wt = b.gridWeights(singles, base)
        var rowH = base + 1f
        val spread = (centers.maxOrNull() ?: 0f) - (centers.minOrNull() ?: 0f)
        if (singles.size >= 3 && spread > base * 2.5f) {
            var bestScore = -1.0
            var r = base * 0.75f
            while (r <= base * 1.5f) {
                val score = resultant(centers, centers.size, r, wt).first - abs(r - (base + 1f)) / base * 0.02
                if (score > bestScore) { bestScore = score; rowH = r }
                r += max(0.02f, base * 0.0025f)
            }
        }
        val phaseAngle = resultant(centers, centers.size, rowH, wt).second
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
        val ink = IntArray(w)
        val solid = BooleanArray(w)
        for (k in firstRow..lastRow) {
            val c = rowPhase + k * rowH
            val tA = (c - 0.40f * rowH).roundToInt().coerceAtLeast(0)
            val tB = (c - 0.18f * rowH).roundToInt().coerceAtLeast(tA)
            val bA = (c + 0.18f * rowH).roundToInt().coerceAtMost(h - 1)
            val bB = (c + 0.40f * rowH).roundToInt().coerceAtMost(h - 1).coerceAtLeast(bA)
            var any = false
            val mA = (c - 0.42f * rowH).roundToInt().coerceAtLeast(0)
            val mB = (c + 0.42f * rowH).roundToInt().coerceAtMost(h - 1)
            val iA = (c - 0.3f * rowH).roundToInt().coerceAtLeast(0)
            val iB = (c + 0.3f * rowH).roundToInt().coerceAtMost(h - 1)
            for (x in 0 until w) {
                var t = 0; var bt = 0; var p1 = 0; var p2 = 0; var p3 = 0
                for (y in tA..tB) if (core(x, y)) t++
                for (y in bA..bB) if (core(x, y)) bt++
                for (y in mA..mB) if (core(x, y)) {
                    val v = value(px[y * w + x])
                    if (v > p1) { p3 = p2; p2 = p1; p1 = v } else if (v > p2) { p3 = p2; p2 = v } else if (v > p3) p3 = v
                }
                val ft = t.toFloat() / (tB - tA + 1); val fb = bt.toFloat() / (bB - bA + 1)
                // Note names darken one band, not both: a column is note if either band is.
                on[x] = ft >= 0.5f || fb >= 0.5f
                solid[x] = ft >= 0.5f && fb >= 0.5f
                // The border between two touching notes darkens the whole column; a letter leaves
                // note colour above or below it.
                bright[x] = (p1 + p2 + p3) / 3f
                // Dark marks inside the bar: the note name FL writes at the start of every note.
                var dark = 0
                val inkBelow = bright[x] * INK
                for (y in iA..iB) if (value(px[y * w + x]) < inkBelow) dark++
                ink[x] = dark
                if (on[x]) any = true
            }
            if (!any) continue
            var x = 0
            while (x < w) {
                if (!on[x]) { x++; continue }
                var e = x
                while (e < w && on[e]) e++
                splitRun(x, e, bright, rowH).flatMap { (a, b) -> splitAtLabels(a, b, bright, ink, rowH) }.forEach { (s, t) ->
                    // Short bars must be note-shaped top to bottom (not a playhead arrow or icon).
                    val shortOk = t - s >= rowH * 0.6f || (s until t).count { solid[it] } * 10 >= (t - s) * 7
                    if (t - s >= max(3f, rowH * 0.3f) && shortOk) notes += PhotoNote(s.toFloat(), t.toFloat(), k)
                }
                x = e
            }
        }
        dropKeyboard(notes, w, rowH)
        // A bright keyboard drawn as one tall block on the left: nothing left of it is a note.
        var keysEdge = -1
        for (i in 0 until b.count) {
            if (b.h(i) >= h * 0.35f && b.minX[i] < w * 0.2f && b.w(i) < w * 0.25f) keysEdge = max(keysEdge, b.maxX[i])
        }
        if (keysEdge >= 0) notes.removeAll { it.x0 < keysEdge - 2 }
        if (notes.isEmpty()) return null

        // Something bright in the very top strip, well above every other note, is the DAW's
        // toolbar or song overview, not a note.
        while (notes.isNotEmpty()) {
            val topRow = notes.minOf { it.row }
            val next = notes.filter { it.row > topRow }.minOfOrNull { it.row } ?: break
            if (rowPhase + topRow * rowH < h * 0.08f && next - topRow >= 4) notes.removeAll { it.row == topRow } else break
        }
        if (notes.isEmpty()) return null
        // Nothing above the bar numbers is a note either (toolbar icons, the song overview).
        var marks = findRuler(px, w, h, notes, rowH, rowPhase)
        if (marks != null) {
            val limit = marks.y + rowH * 0.5f
            val above = notes.filter { rowPhase + it.row * rowH < limit }
            if (above.size * 2 < notes.size) notes.removeAll(above.toSet()) else marks = null
        }

        // Re-number rows so row 0 is the top note's row.
        val top = notes.minOf { it.row }
        val shifted = notes.map { it.copy(row = it.row - top) }
        rowPhase += top * rowH

        // ---- pitch: note names in the photo, else fit the project's key around octave 4.
        val rows = shifted.map { it.row }
        val keys = pitchClassFromKeys(px, w, h, mask, shifted, rowH, rowPhase)
        val fromText = pitchFromWords(words, rowPhase, rowH, keys)
        val topPitch = fromText ?: if (keys != null) octaveFor(keys, rows) else guessTopPitch(rows, key, minor)

        // ---- bars.
        val ruler = barsFromWords(words, rowPhase - rowH / 2)
        val (barW, barX0) = ruler ?: barsFromGrid(px, w, h, mask, shifted, rowH, rowPhase).let { grid ->
            // Zoomed far out FL only numbers some bars: then the numbers have to agree with the grid lines.
            if (marks != null && (marks.width >= rowH * 5 || abs(marks.width - grid.first) < grid.first * 0.05f)) barsFromRuler(marks, shifted) else grid
        }
        // Bar 1 = the first bar holding notes.
        val first = shifted.minOf { it.x0 }
        val n = floor((first - barX0 + barW * 0.02f) / barW)
        return PhotoScan(shifted, rowH, rowPhase, barW, barX0 + n * barW, topPitch, fromText != null, ruler != null, keys)
    }

    /**
     * The piano keyboard on the left reads as a column of identical bars (one per white key):
     * many bars starting and ending at the same x near the left edge. Drops them and anything
     * left of the keyboard's right edge (tabs and buttons above it).
     */
    private fun dropKeyboard(notes: MutableList<PhotoNote>, w: Int, rowH: Float) {
        val tol = max(3f, rowH * 0.2f)
        var edge = -1f
        for (n in notes) {
            if (n.x0 > w * 0.2f) continue
            val same = notes.count { abs(it.x0 - n.x0) <= tol && abs(it.x1 - n.x1) <= tol }
            if (same >= 8) edge = max(edge, n.x1)
        }
        if (edge < 0) return
        notes.removeAll { it.x1 <= edge + tol || (it.x0 < edge - tol) }
    }

    /**
     * Two touching notes of the same pitch with only a faint border between them: FL writes a
     * name at the start of each note, so a second name inside a bar starts a second note. Split
     * at the darkest column just before it, if there is any dip there at all.
     */
    private fun splitAtLabels(s: Int, e: Int, bright: FloatArray, ink: IntArray, rowH: Float): List<Pair<Int, Int>> {
        if (e - s < rowH * 1.5f) return listOf(s to e)
        val minInk = 2
        val gap = max(3, rowH.roundToInt())
        // Left edges of the name labels in the bar.
        // A label is a cluster of inked columns at least a third of a row wide (a letter or two).
        val starts = ArrayList<Int>()
        var x = s
        var lastInk = -1000
        var clusterStart = -1
        var clusterCols = 0
        fun close() {
            if (clusterStart >= 0 && clusterCols >= 3 && lastInk - clusterStart + 1 >= rowH * 0.3f) starts += clusterStart
        }
        while (x < e) {
            if (ink[x] >= minInk) {
                if (x - lastInk > gap) { close(); clusterStart = x; clusterCols = 0 }
                clusterCols++
                lastInk = x
            }
            x++
        }
        close()
        val out = ArrayList<Pair<Int, Int>>()
        var start = s
        val reach = max(3, rowH.roundToInt())
        for (l in starts) {
            if (l - start < rowH * 1.3f || e - l < rowH * 0.5f) continue
            var best = -1
            for (c in max(start + 1, l - (rowH * 0.5f).roundToInt()) until l) if (best < 0 || bright[c] < bright[best]) best = c
            if (best < 0) continue
            var left = 0f; var right = 0f
            for (i in max(start, best - reach) until best) left = max(left, bright[i])
            for (i in best + 1..min(e - 1, best + reach)) right = max(right, bright[i])
            if (bright[best] < min(left, right) * DIP) {
                out += start to best
                start = best + 1
            }
        }
        out += start to e
        return out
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
                if (g - x <= max(2f, rowH * 0.35f) && e - g >= margin) {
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
        val m = NAME.matchEntire(text.replace(" ", "")) ?: return null
        val pc = "C D EF G A B".indexOf(m.groupValues[1].uppercase())
        if (pc < 0) return null
        val acc = when (m.groupValues[2]) { "#", "♯" -> 1; "b", "♭" -> -1; else -> 0 }
        val oct = m.groupValues[3].toIntOrNull() ?: return null
        val p = oct * 12 + pc + acc
        return p.takeIf { it in 0..127 }
    }

    /**
     * The pitch of row 0 from note names in the photo (on note bars or keys), by majority. With
     * [keys] (row 0's note as the drawn keyboard shows it, 0 = C) a name only has to be close: a
     * lost flat sign is put right by the keyboard.
     */
    fun pitchFromWords(words: List<PhotoWord>, rowPhase: Float, rowH: Float, keys: Int? = null): Int? =
        topPitchByVote(
            words.mapNotNull { wd -> flPitch(wd.text)?.let { it + ((wd.centerY - rowPhase) / rowH).roundToInt() } },
            keys,
        )

    private fun topPitchByVote(tops: List<Int>, keys: Int?): Int? {
        val votes = HashMap<Int, Int>()
        for (t in tops) {
            val top = if (keys == null) t else (t - 1..t + 1).firstOrNull { it.mod(12) == keys } ?: continue
            votes[top] = (votes[top] ?: 0) + 1
        }
        val best = votes.maxByOrNull { it.value } ?: return null
        val total = votes.values.sum()
        // One stray read can't outvote the rest; a lone name is trusted.
        return best.key.takeIf { best.value * 2 > total || total == 1 }
    }

    /** Black keys, from C. */
    private val BLACK = BooleanArray(12) { it == 1 || it == 3 || it == 6 || it == 8 || it == 10 }

    /**
     * Which note (0 = C … 11 = B) row 0 is, read off the black and white keys drawn beside the
     * roll, or off the darker black-key rows behind the notes. Null when neither is clear.
     */
    private fun pitchClassFromKeys(px: IntArray, w: Int, h: Int, mask: BooleanArray, notes: List<PhotoNote>, rowH: Float, rowPhase: Float): Int? {
        val half = (rowH * 0.25f).roundToInt()
        val maxRow = notes.maxOf { it.row }
        val rows = (-8..maxRow + 8).filter { k ->
            val c = rowPhase + k * rowH
            c - half >= 0 && c + half < h
        }
        if (rows.size < 14) return null
        /** How well [v] (one brightness per row) matches the keys with row 0 on each note. */
        fun match(v: FloatArray): Pair<Int, Double> {
            val mean = v.average()
            val dev = kotlin.math.sqrt(v.sumOf { (it - mean) * (it - mean) })
            if (dev < 1e-3) return 0 to 0.0
            var best = 0; var bestR = -1.0
            for (pc in 0 until 12) {
                val key = DoubleArray(v.size) { if (BLACK[(pc - rows[it]).mod(12)]) 0.0 else 1.0 }
                val km = key.average()
                val kd = kotlin.math.sqrt(key.sumOf { (it - km) * (it - km) })
                if (kd < 1e-3) continue
                var sum = 0.0
                for (i in v.indices) sum += (v[i] - mean) * (key[i] - km)
                val r = sum / (dev * kd)
                if (r > bestR) { bestR = r; best = pc }
            }
            return best to bestR
        }
        // The keyboard: columns left of the notes whose brightness follows the keys.
        val votes = DoubleArray(12)
        var cols = 0
        var x = 0
        val step = max(1, (rowH / 8f).roundToInt())
        val end = notes.minOf { it.x0 }.toInt()
        while (x < end) {
            val v = FloatArray(rows.size) { i ->
                val c = rowPhase + rows[i] * rowH
                var sum = 0; var n = 0
                for (y in (c - half).roundToInt()..(c + half).roundToInt()) if (y in 0 until h) { sum += luma(px[y * w + x]); n++ }
                sum.toFloat() / max(1, n)
            }
            if (v.max() - v.min() >= 40f) {
                val (pc, r) = match(v)
                if (r >= 0.75) { votes[pc] += r; cols++ }
            }
            x += step
        }
        val best = votes.indices.maxByOrNull { votes[it] } ?: 0
        if (cols >= 4 && votes[best] >= votes.sum() * 0.7) return best
        // No keyboard in the picture: the shading of the rows themselves.
        val x1 = notes.maxOf { it.x1 }.toInt().coerceAtMost(w - 1)
        val shade = FloatArray(rows.size) { i ->
            val vals = ArrayList<Float>()
            val y = (rowPhase + rows[i] * rowH).roundToInt().coerceIn(1, h - 2)
            for (cx in end..x1) if (!mask[y * w + cx]) vals += (luma(px[(y - 1) * w + cx]) + luma(px[y * w + cx]) + luma(px[(y + 1) * w + cx])) / 3f
            // A long note hides its own row; its neighbours say enough.
            if (vals.size >= 8) median(vals) else -1f
        }
        val seen = shade.filter { it >= 0f }
        if (seen.size < 14) return null
        val fill = seen.average().toFloat()
        val (pc, r) = match(FloatArray(shade.size) { if (shade[it] >= 0f) shade[it] else fill })
        return pc.takeIf { r >= 0.8 }
    }

    /** Lowest pitch the notes may start from when nothing in the picture names an octave. */
    private fun lowest(maxRow: Int) = if (maxRow <= 24) 60 else 58 - maxRow / 2

    /** Row 0's pitch given its note [pc], in the likeliest octave. */
    private fun octaveFor(pc: Int, rows: List<Int>): Int {
        val maxRow = rows.maxOrNull() ?: 0
        return (lowest(maxRow) + maxRow until lowest(maxRow) + maxRow + 12).first { it.mod(12) == pc }
    }

    /**
     * The start of every note cut out, enlarged and stacked in one tall picture, so the text
     * reader gets FL's tiny note names at a size it can read. [rows] is the row each strip shows.
     */
    class NameSheet(val px: IntArray, val w: Int, val h: Int, val stripH: Int, val rows: List<Int>)

    fun nameSheet(px: IntArray, w: Int, h: Int, scan: PhotoScan): NameSheet? {
        val zoom = NAME_ROW / scan.rowHeight
        // Longest notes first: their names are written out in full.
        val picked = scan.notes.filter { it.x1 - it.x0 >= scan.rowHeight * 1.3f }.sortedByDescending { it.x1 - it.x0 }.take(24)
        if (picked.isEmpty()) return null
        val stripH = NAME_ROW + NAME_GAP
        val sw = NAME_ROW * 3 + NAME_GAP * 2
        val sh = stripH * picked.size + NAME_GAP
        val out = IntArray(sw * sh) { 0xFFFFFFFF.toInt() }
        for ((i, n) in picked.withIndex()) {
            val top = scan.rowCenter(n.row) - scan.rowHeight * 0.38f
            val left = n.x0
            val wide = min(NAME_ROW * 3f, (n.x1 - left - 1f) * zoom).toInt()
            val tall = (NAME_ROW * 0.76f).toInt()
            // Black on white whatever the note's colour: how far each pixel is from the bar's own.
            val strip = FloatArray(wide * tall) { luma(sample(px, w, h, left + it % wide / zoom, top + it / wide / zoom)).toFloat() }
            val bar = strip.sortedArray()[strip.size / 2]
            for (k in strip.indices) strip[k] = abs(strip[k] - bar)
            val far = max(24f, strip.sortedArray()[strip.size * 98 / 100])
            // The note's own border is a line from edge to edge, not a letter.
            for (x in 0 until wide) if ((0 until tall).count { strip[it * wide + x] > far * 0.4f } > tall * 0.9f) for (y in 0 until tall) strip[y * wide + x] = 0f
            for (y in 0 until tall) if ((0 until wide).count { strip[y * wide + it] > far * 0.4f } > wide * 0.7f) for (x in 0 until wide) strip[y * wide + x] = 0f
            for (k in strip.indices) {
                val v = (255 * (1f - (strip[k] / far).coerceAtMost(1f))).toInt()
                out[(NAME_GAP + i * stripH + k / wide) * sw + NAME_GAP + k % wide] = (255 shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return NameSheet(out, sw, sh, stripH, picked.map { it.row })
    }

    /** [scan] with its pitch set from the names read on its [sheet], or unchanged. */
    fun withNames(scan: PhotoScan, sheet: NameSheet, words: List<PhotoWord>): PhotoScan {
        val tops = words.mapNotNull { wd ->
            val strip = floor((wd.centerY - NAME_GAP / 2f) / sheet.stripH).toInt()
            val row = sheet.rows.getOrNull(strip) ?: return@mapNotNull null
            flPitch(wd.text)?.let { it + row }
        }
        val top = topPitchByVote(tops, scan.pitchClass) ?: return scan
        return scan.copy(topPitch = top, pitchFromText = true)
    }

    /** The colour between pixels (bilinear). */
    private fun sample(px: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val x0 = floor(x).toInt().coerceIn(0, w - 1); val y0 = floor(y).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = (x - x0).coerceIn(0f, 1f); val fy = (y - y0).coerceIn(0f, 1f)
        val a = px[y0 * w + x0]; val b = px[y0 * w + x1]; val c = px[y1 * w + x0]; val d = px[y1 * w + x1]
        fun mix(shift: Int): Int {
            val t = ((a shr shift) and 255) * (1 - fx) + ((b shr shift) and 255) * fx
            val u = ((c shr shift) and 255) * (1 - fx) + ((d shr shift) and 255) * fx
            return (t * (1 - fy) + u * fy).roundToInt()
        }
        return (255 shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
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

    /** Lowest note in octave 4 (C4–B4; lower for a wide range), shifted to fit the project's key best. */
    fun guessTopPitch(rows: List<Int>, key: Int, minor: Boolean): Int {
        val maxRow = rows.maxOrNull() ?: 0
        val scale = if (minor) intArrayOf(0, 2, 3, 5, 7, 8, 10) else intArrayOf(0, 2, 4, 5, 7, 9, 11)
        val from = lowest(maxRow)
        var bestTop = from + maxRow
        var bestScore = -1
        for (low in from..from + 11) {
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
        // Median down the column: a grid line runs the whole height, a note's edge doesn't.
        val prof = FloatArray(w)
        val col = FloatArray(y1 - y0 + 1)
        for (x in 3 until w - 3) {
            var c = 0
            for (y in y0..y1) {
                val p = y * w + x
                if (mask[p] || mask[p - 3] || mask[p + 3]) continue
                col[c++] = luma(px[p]) - (luma(px[p - 2]) + luma(px[p + 2])) / 2f
            }
            prof[x] = if (c > (y1 - y0) / 4) { col.sort(0, c); abs(col[c / 2]) } else -1f
        }
        val xMin = notes.minOf { it.x0 }; val xMax = notes.maxOf { it.x1 }
        val lo = 3; val hi = w - 4
        val mean = (lo..hi).map { prof[it] }.filter { it >= 0f }.average().toFloat().let { if (it.isNaN()) 0f else it } + 1e-3f
        val reach = max(1, (unit * 0.12f).roundToInt())
        fun lineAt(x: Float): Float {
            val i = x.roundToInt()
            if (i - reach < lo || i + reach > hi) return -1f
            var best = -1f
            for (k in i - reach..i + reach) {
                if (prof[k] < 0f) return -1f
                best = max(best, prof[k])
            }
            return best
        }
        val first = notes.minOf { it.x0 }
        // For each spacing (in units): how strong its lines are (median line, so one panel edge
        // or keyboard border can't fake it), and where they sit. Ties go to the lines that the
        // first note starts on: a riff usually starts on a bar.
        class Level(val ratio: Float, val x: Float, val lead: Float)
        val levels = HashMap<Int, Level>()
        for (m in intArrayOf(1, 2, 4, 8, 16, 32)) {
            val bw = unit * m
            if (bw > w * 1.2f) break
            val scores = FloatArray(m)
            for (j in 0 until m) {
                var x = phase + j * unit
                x -= ceil((x - (xMin - bw)) / bw) * bw
                val vals = ArrayList<Float>()
                while (x <= xMax + bw) {
                    val v = lineAt(x)
                    if (v >= 0) vals += v
                    x += bw
                }
                scores[j] = if (vals.size >= 2) median(vals) else 0f
            }
            val top = scores.maxOrNull() ?: 0f
            var pickJ = 0; var pickD = Float.MAX_VALUE
            for (j in 0 until m) {
                if (scores[j] < top * 0.7f) continue
                val x = phase + j * unit
                val d = abs(((first - x) % bw + bw * 1.5f) % bw - bw * 0.5f)
                if (d < pickD) { pickD = d; pickJ = j }
            }
            // How far these lines stand out from the other three beats' lines.
            val others = if (m % 4 == 0) (1..3).maxOf { scores[(pickJ + it * m / 4) % m] } else 0f
            levels[m] = Level(top / mean, phase + pickJ * unit, if (m % 4 == 0) scores[pickJ] / (others + 0.5f) else Float.MAX_VALUE)
        }
        // FL's grid has a line on every step (16 to a 4/4 bar). The notes' spacing says little on
        // its own: they may all sit on half bars, or on 1/32s. So try each spacing the notes allow
        // as "one step" and keep the one the grid agrees with: lines on every step, nothing
        // halfway between steps, and stronger lines on every 4th (the beats).
        val near = max(1, (rowH * 0.08f).roundToInt())
        fun peak(x: Float): Float {
            val i = x.roundToInt()
            if (i - near < lo || i + near > hi) return -1f
            var best = -1f
            for (k in i - near..i + near) {
                if (prof[k] < 0f) return -1f
                best = max(best, prof[k])
            }
            return best
        }
        fun typical(start: Float, step: Float): Float? {
            var x = start - floor((start - xMin) / step) * step
            val vals = ArrayList<Float>()
            while (x <= xMax) { val v = peak(x); if (v >= 0) vals += v; x += step }
            if (vals.size < 2) return null
            // The middle half: a few smeared or doubled lines don't count.
            vals.sort()
            return vals.subList(vals.size / 4, vals.size - vals.size / 4).average().toFloat()
        }
        val all = (xMin.roundToInt()..xMax.roundToInt()).map { peak(it.toFloat()) }.filter { it >= 0f }.sorted()
        // What "no line" looks like here.
        val blank = (if (all.isEmpty()) 0f else all[all.size * 3 / 10]) + 0.5f
        fun strength(v: Float?) = ln(((v ?: 0f) + 0.5f) / blank).coerceIn(-0.5f, 1.5f)
        val (fineUnit, finePhase) = refineGrid(edges, unit, phase)
        var stepPx = unit
        var bestStep = -Float.MAX_VALUE
        for (d in floatArrayOf(0.5f, 1f, 2f, 3f, 4f, 6f, 8f, 12f, 16f)) {
            val s = fineUnit / d
            if (s < 4f || s * 16 > w * 1.2f) continue
            // Two steps to a unit can start on either; the notes' own lines are the sure ones.
            val on = typical(finePhase + s, s * 2)
            val halves = if (s >= 8f) typical(finePhase + s / 2, s) else null
            var beat = 0f
            for (j in 0 until 4) {
                val strong = typical(finePhase + j * s, s * 4) ?: continue
                val rest = listOfNotNull(typical(finePhase + (j + 1) * s, s * 4), typical(finePhase + (j + 2) * s, s * 4), typical(finePhase + (j + 3) * s, s * 4))
                if (rest.size == 3) beat = max(beat, ln((strong + 0.5f) / (rest.max() + 0.5f)))
            }
            val score = strength(on) - (if (halves != null) strength(halves).coerceAtLeast(0f) else 0f) + 1.5f * beat.coerceAtMost(1f) * (strength(on) * 1.5f).coerceIn(0f, 1f)
            if (score > bestStep) { bestStep = score; stepPx = s }
        }
        val bw = stepPx * 16
        val m = (bw / unit).roundToInt()
        phase = finePhase
        // Bar lines drawn stronger than every other beat's line say where bars start; otherwise the first note does.
        val barLevel = levels[m]
        val beatLevel = levels[m / 4]
        val x = if (barLevel != null && beatLevel != null && barLevel.ratio >= 1.3f * beatLevel.ratio && barLevel.ratio >= 1.6f && barLevel.lead >= 1.3f) barLevel.x
        else phase + ((first - phase) / stepPx).roundToInt() * stepPx
        return bw to x
    }

    /** The bar numbers above the notes: a bar line's x (pretty much), the bar width, the line they're on. */
    private class Ruler(val x: Float, val width: Float, val y: Float)

    /**
     * Finds the ruler by its shape, without reading it: small marks the size of digits on one
     * line, one at every bar. Marks on the notes themselves (their names) don't count.
     */
    private fun findRuler(px: IntArray, w: Int, h: Int, notes: List<PhotoNote>, rowH: Float, rowPhase: Float): Ruler? {
        val middle = notes.map { it.row }.sorted()[notes.size / 2]
        val bottom = (rowPhase + middle * rowH).roundToInt().coerceIn(0, h)
        // What stands out from its own line of pixels.
        val mark = BooleanArray(bottom * w)
        val line = IntArray(w)
        for (y in 0 until bottom) {
            for (x in 0 until w) line[x] = luma(px[y * w + x]).toFloat().roundToInt()
            val mid = line.sortedArray()[w / 2]
            for (x in 0 until w) mark[y * w + x] = abs(line[x] - mid) > 34
        }
        for (n in notes) {
            if (n.x1 - n.x0 < rowH * 1.5f) continue
            val c = rowPhase + n.row * rowH
            for (y in max(0, (c - rowH / 2).roundToInt())..min(bottom - 1, (c + rowH / 2).roundToInt()))
                for (x in max(0, n.x0.roundToInt() - 2)..min(w - 1, n.x1.roundToInt() + 2)) mark[y * w + x] = false
        }
        class Box(var x0: Int, var x1: Int, var y0: Int, var y1: Int)
        val digits = ArrayList<Box>()
        val tallest = (rowH * 0.8f).roundToInt() // a short note fills its row, a digit doesn't
        var stack = IntArray(1024)
        for (p0 in 0 until bottom * w) {
            if (!mark[p0]) continue
            val b = Box(w, 0, h, 0)
            mark[p0] = false
            var depth = 1
            stack[0] = p0
            while (depth > 0) {
                val p = stack[--depth]
                val x = p % w; val y = p / w
                b.x0 = min(b.x0, x); b.x1 = max(b.x1, x); b.y0 = min(b.y0, y); b.y1 = max(b.y1, y)
                for (yy in max(0, y - 1)..min(bottom - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) {
                    val q = yy * w + xx
                    if (!mark[q]) continue
                    mark[q] = false
                    if (depth == stack.size) stack = stack.copyOf(depth * 2)
                    stack[depth++] = q
                }
            }
            val bh = b.y1 - b.y0 + 1
            if (bh in 5..tallest && b.x1 - b.x0 + 1 <= bh * 1.3f) digits += b
        }
        // Digits side by side are one number.
        val numbers = ArrayList<Box>()
        for (d in digits.sortedBy { it.x0 }) {
            val left = numbers.lastOrNull {
                abs(d.y0 - it.y0) <= 2 && abs(d.y1 - it.y1) <= 2 && d.x0 - it.x1 <= max(2, (it.y1 - it.y0 + 1) * 2 / 5)
            }
            if (left != null) left.x1 = max(left.x1, d.x1) else numbers += d
        }
        var best: Ruler? = null
        var bestHits = 0
        val tol = max(2f, rowH * 0.2f)
        for (a in numbers) {
            val height = (a.y1 - a.y0 + 1).toFloat()
            val xs = numbers.filter { abs((it.y0 + it.y1) - (a.y0 + a.y1)) <= 4 && abs(it.y1 - it.y0 + 1 - height) <= max(2.5f, height * 0.25f) }.map { it.x0.toFloat() }
            if (xs.size < 3 || xs.size > 200) continue
            val x0 = a.x0.toFloat()
            for (other in xs) {
                val d = other - x0
                if (d < rowH * 3) continue
                val hits = HashMap<Int, Float>()
                for (x in xs) {
                    val k = ((x - x0) / d).roundToInt()
                    if (abs(x - x0 - k * d) <= tol && k !in hits) hits[k] = x
                }
                val n = hits.size
                val span = hits.keys.max() - hits.keys.min() + 1
                if (n < 3 || n * 4 < span * 3 || n * 5 < xs.size * 3 || n <= bestHits) continue
                var sk = 0.0; var sx = 0.0; var skk = 0.0; var skx = 0.0
                for ((k, x) in hits) { sk += k; sx += x; skk += k.toDouble() * k; skx += k.toDouble() * x }
                val slope = (n * skx - sk * sx) / (n * skk - sk * sk)
                bestHits = n
                best = Ruler(((sx - slope * sk) / n).toFloat(), slope.toFloat(), (a.y0 + a.y1) / 2f)
            }
        }
        return best
    }

    /** The bar grid from the ruler, set exactly on the note starts. */
    private fun barsFromRuler(ruler: Ruler, notes: List<PhotoNote>): Pair<Float, Float> {
        val starts = FloatArray(notes.size) { notes[it].x0 }
        val step = ruler.width / 16
        // FL writes a number at its bar line or a little right of it.
        val phase = (resultant(starts, starts.size, step).second / (2 * PI) * step).toFloat()
        val line = phase + floor((ruler.x - phase) / step + 0.35f) * step
        val (unit, x) = refineGrid(starts, step, line)
        return unit * 16 to x
    }

    /** The grid [unit]/[phase] fitted to the note edges by least squares: a small error adds up over bars. */
    private fun refineGrid(edges: FloatArray, unit: Float, phase: Float): Pair<Float, Float> {
        var u = unit; var p = phase
        repeat(3) {
            var n = 0; var sk = 0.0; var sx = 0.0; var skk = 0.0; var skx = 0.0
            for (x in edges) {
                val k = ((x - p) / u).roundToInt()
                if (abs(x - p - k * u) > u * 0.25f) continue
                n++; sk += k; sx += x; skk += k.toDouble() * k; skx += k.toDouble() * x
            }
            val det = n * skk - sk * sk
            if (n < 3 || det <= 0.0) return u to p
            val nu = (n * skx - sk * sx) / det
            if (abs(nu - unit) > unit * 0.05) return u to p
            u = nu.toFloat(); p = ((sx - nu * sk) / n).toFloat()
        }
        return u to p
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
