package com.mobiledaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mobiledaw.DawViewModel
import com.mobiledaw.model.PhotoNotes
import com.mobiledaw.model.PhotoScan
import com.mobiledaw.model.PhotoWord
import com.mobiledaw.model.TICKS_PER_BAR
import com.mobiledaw.model.TICKS_PER_STEP
import com.mobiledaw.model.noteName
import com.mobiledaw.ui.theme.DawColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Longest side the photo is read at: a phone screenshot keeps its full size, so tiny note names stay sharp. */
private const val WORK_SIDE = 2400

private val KeptColor = Color(0xFFFFC93C)
private val LeftOutColor = Color(0xFFE0675A)
private val BarColor = Color(0xFF4FC3F7)

/** The picture at reading size, turned the right way up, and its pixels. */
private class PhotoWork(val image: ImageBitmap, val px: IntArray, val w: Int, val h: Int)

/** The picture straightened and read. */
private class PhotoRead(val tilt: Float, val straight: IntArray, val scan: PhotoScan?)

private fun preparePhoto(bytes: ByteArray, quarterTurns: Int): PhotoWork? {
    val src = decodePhoto(bytes, WORK_SIDE) ?: return null
    val s = min(1f, WORK_SIDE.toFloat() / max(src.width, src.height))
    val sw = (src.width * s).roundToInt().coerceAtLeast(1)
    val sh = (src.height * s).roundToInt().coerceAtLeast(1)
    val turns = quarterTurns.mod(4)
    val w = if (turns % 2 == 1) sh else sw
    val h = if (turns % 2 == 1) sw else sh
    val image = ImageBitmap(w, h)
    val canvas = androidx.compose.ui.graphics.Canvas(image)
    canvas.save()
    canvas.translate(w / 2f, h / 2f)
    canvas.rotate(90f * turns)
    canvas.translate(-sw / 2f, -sh / 2f)
    canvas.drawImageRect(src, IntOffset.Zero, IntSize(src.width, src.height), IntOffset.Zero, IntSize(sw, sh), Paint().apply { filterQuality = FilterQuality.Medium })
    canvas.restore()
    val px = IntArray(w * h)
    image.readPixels(px)
    return PhotoWork(image, px, w, h)
}

/** A word's box moved the way straightening by [degrees] moves the picture. */
private fun PhotoWord.turned(degrees: Float, w: Int, h: Int): PhotoWord {
    val a = degrees * PI / 180
    val c = cos(a).toFloat(); val s = sin(a).toFloat()
    val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
    val dx = centerX - cx; val dy = centerY - cy
    val nx = c * dx - s * dy + cx; val ny = s * dx + c * dy + cy
    val hw = (right - left) / 2; val hh = (bottom - top) / 2
    return PhotoWord(text, nx - hw, ny - hh, nx + hw, ny + hh)
}

/**
 * Piano roll → Photo: take or pick a picture of a piano roll (FL Studio paused on a video, a
 * screenshot…), check what was read on top of the picture, then add the notes to this sound.
 */
@Composable
fun PhotoNotesDialog(vm: DawViewModel, onDismiss: () -> Unit) {
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    var turns by remember { mutableIntStateOf(0) }
    var noteColor by remember { mutableStateOf<Int?>(null) }
    var work by remember { mutableStateOf<PhotoWork?>(null) }
    var words by remember { mutableStateOf<List<PhotoWord>>(emptyList()) }
    var read by remember { mutableStateOf<PhotoRead?>(null) }
    var scan by remember { mutableStateOf<PhotoScan?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    var transpose by remember { mutableIntStateOf(0) }
    var snap by remember { mutableIntStateOf(TICKS_PER_STEP) }
    var replace by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val pickers = rememberPhotoPickers { picked ->
        bytes = picked
        turns = 0
        noteColor = null
        transpose = 0
    }

    LaunchedEffect(bytes, turns) {
        val b = bytes ?: return@LaunchedEffect
        busy = true
        failed = null
        work = null
        read = null
        scan = null
        val w = withContext(Dispatchers.Default) { preparePhoto(b, turns) }
        if (w == null) {
            failed = "Couldn't open that picture."
            busy = false
            return@LaunchedEffect
        }
        words = readPhotoText(w.image)
        work = w
    }
    LaunchedEffect(work, words, noteColor) {
        val w = work ?: return@LaunchedEffect
        busy = true
        val project = vm.project
        val r = withContext(Dispatchers.Default) {
            val tilt = PhotoNotes.tiltDegrees(w.px, w.w, w.h, noteColor)
            val straight = PhotoNotes.rotate(w.px, w.w, w.h, -tilt)
            val turned = words.map { it.turned(-tilt, w.w, w.h) }
            PhotoRead(tilt, straight, PhotoNotes.scan(straight, w.w, w.h, turned, noteColor, project.key, project.minor))
        }
        // FL's note names are too small to read in the whole picture: read them again, enlarged.
        val found = r.scan
        val sheet = if (found != null) withContext(Dispatchers.Default) { PhotoNotes.nameSheet(r.straight, w.w, w.h, found) } else null
        val names = if (sheet != null) readPhotoText(sheet.px, sheet.w, sheet.h) else emptyList()
        read = r
        scan = if (found != null && sheet != null) PhotoNotes.withNames(found, sheet, names) else found
        transpose = 0
        busy = false
    }

    Dialog(onDismissRequest = onDismiss, properties = fullScreenDialogProperties()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(DawColors.Paper)
                .dialogBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Notes from photo", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                    Text(
                        "Into ${vm.selectedChannel?.name ?: "this sound"} · ${vm.selectedPattern.name}",
                        fontSize = 12.sp,
                        color = DawColors.Muted,
                        maxLines = 1,
                    )
                }
                TextAction("Close", onClick = onDismiss)
            }
            val w = work
            val s = scan
            val r = read
            when {
                bytes == null -> PhotoStart(pickers)
                failed != null -> PhotoMessage(failed!!, pickers)
                w == null || r == null -> PhotoMessage("Reading the notes…", null)
                else -> {
                    PhotoCanvas(
                        w, r, s, transpose, picking,
                        Modifier.weight(1f),
                        onTapNote = { i ->
                            scan = s?.copy(notes = s.notes.mapIndexed { k, n -> if (k == i) n.copy(removed = !n.removed) else n })
                        },
                        onPickColor = { color ->
                            picking = false
                            noteColor = color
                        },
                        onBars = { x, width -> scan = s?.copy(barX = x, barWidth = width) },
                    )
                    PhotoControls(
                        scan = s,
                        busy = busy,
                        transpose = transpose,
                        snap = snap,
                        replace = replace,
                        picking = picking,
                        autoColour = noteColor == null,
                        onTranspose = { transpose = (transpose + it).coerceIn(-48, 48) },
                        onSnap = { snap = it },
                        onReplace = { replace = !replace },
                        onRotate = { turns = (turns + 1) % 4 },
                        onPick = { picking = !picking },
                        onAutoColour = { noteColor = null },
                        onNewPhoto = { if (pickers.canTakePhoto) pickers.takePhoto() else pickers.choosePicture() },
                        onChoose = pickers.choosePicture,
                        onAdd = {
                            if (s != null) vm.addPhotoNotes(PhotoNotes.toNotes(s, snap, transpose), replace)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoStart(pickers: PhotoPickers) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(
            "Take a picture of a piano roll, like FL Studio paused on a YouTube video, and its notes land in this piano roll.",
            fontSize = 15.sp,
            color = DawColors.Ink,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            "For the best read:\n" +
                "• Pause where the notes are still and the piano roll fills the screen.\n" +
                "• Hold the phone straight on to the screen, notes filling the picture.\n" +
                "• A screenshot works even better than a photo of a screen.\n" +
                "• Keep the bar numbers and note names (C5…) in the picture: they set the timing and pitch.",
            fontSize = 13.sp,
            color = DawColors.Muted,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (pickers.canTakePhoto) PillButton("Take a photo", filled = true, onClick = pickers.takePhoto)
            PillButton("Choose a picture", filled = !pickers.canTakePhoto, onClick = pickers.choosePicture)
        }
    }
}

@Composable
private fun PhotoMessage(text: String, pickers: PhotoPickers?) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, fontSize = 14.sp, color = DawColors.Muted)
        if (pickers != null) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (pickers.canTakePhoto) PillButton("Take a photo", filled = true, onClick = pickers.takePhoto)
                PillButton("Choose a picture", filled = false, onClick = pickers.choosePicture)
            }
        }
    }
}

/**
 * The (straightened) picture with what was read drawn on top: a box and name per note, the bar
 * lines. Pinch to zoom, drag to look around, tap a note to leave it out (or back in). The strip
 * on top holds bar markers 1 and 2: drag them onto the picture's bar lines.
 */
@Composable
private fun PhotoCanvas(
    work: PhotoWork,
    read: PhotoRead,
    scan: PhotoScan?,
    transpose: Int,
    picking: Boolean,
    modifier: Modifier,
    onTapNote: (Int) -> Unit,
    onPickColor: (Int) -> Unit,
    onBars: (Float, Float) -> Unit,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(work) { mutableFloatStateOf(1f) }
    var pan by remember(work) { mutableStateOf(Offset.Zero) }
    val measurer = rememberTextMeasurer()
    val labels = remember { HashMap<String, TextLayoutResult>() }
    val labelStyle = TextStyle(fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.SemiBold)
    val barStyle = TextStyle(fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Bold)
    val fit = if (size.width == 0) 1f else min(size.width.toFloat() / work.w, size.height.toFloat() / work.h)
    val scale = fit * zoom
    val origin = Offset((size.width - work.w * scale) / 2f, (size.height - work.h * scale) / 2f) + pan
    fun toImage(p: Offset) = Offset((p.x - origin.x) / scale, (p.y - origin.y) / scale)
    // Gesture handlers outlive a recomposition; they read the latest values through these.
    val latestScan by rememberUpdatedState(scan)
    val latestBars by rememberUpdatedState(onBars)

    // Bar markers: drag 1 to move the grid, 2 to stretch it.
    Box(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .background(Color(0xFF15191C))
            .pointerInput(scan != null, origin, scale) {
                var which = 0
                detectHorizontalDragGestures(
                    onDragStart = { at ->
                        val s = latestScan ?: return@detectHorizontalDragGestures
                        val x = toImage(at).x
                        which = if (abs(x - s.barX) <= abs(x - (s.barX + s.barWidth))) 1 else 2
                    },
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        val s = latestScan ?: return@detectHorizontalDragGestures
                        val d = dx / scale
                        if (which == 1) latestBars(s.barX + d, s.barWidth)
                        else latestBars(s.barX, (s.barWidth + d).coerceAtLeast(8f))
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = scan ?: return@Canvas
            val count = barsToShow(s, work.w)
            for (n in 0..count) {
                val x = origin.x + (s.barX + n * s.barWidth) * scale
                if (x < -40 || x > this.size.width + 40) continue
                val handle = n <= 1
                if (handle) drawCircle(BarColor, radius = 11.dp.toPx(), center = Offset(x, this.size.height / 2))
                val text = labels.getOrPut("bar${n + 1}") { measurer.measure("${n + 1}", barStyle) }
                drawText(
                    text,
                    color = if (handle) Color.Black else BarColor,
                    topLeft = Offset(x - (if (handle) text.size.width / 2f else -4f), this.size.height / 2 - text.size.height / 2f),
                )
            }
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .background(Color(0xFF0E1113))
            .onSizeChanged { size = it }
            .pointerInput(work) {
                detectTransformGestures { _, move, z, _ ->
                    zoom = (zoom * z).coerceIn(1f, 8f)
                    pan += move
                }
            }
            .pointerInput(work, scan, picking, origin, scale) {
                detectTapGestures { at ->
                    val p = toImage(at)
                    val x = p.x.roundToInt(); val y = p.y.roundToInt()
                    if (picking) {
                        if (x in 0 until work.w && y in 0 until work.h) onPickColor(read.straight[y * work.w + x])
                        return@detectTapGestures
                    }
                    val s = scan ?: return@detectTapGestures
                    val slack = 6f / scale
                    val i = s.notes.indexOfFirst { n ->
                        val c = s.rowCenter(n.row)
                        p.x >= n.x0 - slack && p.x <= n.x1 + slack && abs(p.y - c) <= s.rowHeight / 2 + slack
                    }
                    if (i >= 0) onTapNote(i)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            withTransform({
                translate(origin.x, origin.y)
                scale(scale, scale, pivot = Offset.Zero)
                rotate(-read.tilt, pivot = Offset(work.w / 2f, work.h / 2f))
            }) {
                drawImage(work.image)
            }
            val s = scan ?: return@Canvas
            // Bar lines.
            val count = barsToShow(s, work.w)
            for (n in 0..count) {
                val x = origin.x + (s.barX + n * s.barWidth) * scale
                drawLine(BarColor.copy(alpha = if (n <= 1) 0.9f else 0.55f), Offset(x, 0f), Offset(x, this.size.height), strokeWidth = if (n <= 1) 2.dp.toPx() else 1.dp.toPx())
            }
            // Notes.
            val stroke = Stroke(width = 2.dp.toPx())
            for (n in s.notes) {
                val c = s.rowCenter(n.row)
                val tl = Offset(origin.x + n.x0 * scale, origin.y + (c - s.rowHeight * 0.48f) * scale)
                val sz = Size((n.x1 - n.x0) * scale, s.rowHeight * 0.96f * scale)
                if (n.removed) {
                    drawRect(LeftOutColor.copy(alpha = 0.35f), tl, sz)
                    drawLine(LeftOutColor, tl, tl + Offset(sz.width, sz.height), strokeWidth = 2.dp.toPx())
                    drawLine(LeftOutColor, tl + Offset(0f, sz.height), tl + Offset(sz.width, 0f), strokeWidth = 2.dp.toPx())
                    continue
                }
                drawRoundRect(KeptColor, tl, sz, CornerRadius(3.dp.toPx()), style = stroke)
                if (sz.height >= 9.dp.toPx()) {
                    val name = noteName(s.pitchOf(n.row) + transpose)
                    val text = labels.getOrPut(name) { measurer.measure(name, labelStyle) }
                    val at = Offset(tl.x + 2.dp.toPx(), tl.y - text.size.height - 1.dp.toPx())
                    drawRoundRect(KeptColor, at - Offset(2f, 0f), Size(text.size.width + 4f, text.size.height.toFloat()), CornerRadius(3.dp.toPx()))
                    drawText(text, topLeft = at)
                }
            }
        }
        if (picking) {
            Text(
                "Tap a note in the picture to use its colour",
                fontSize = 13.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(8.dp).clip(RoundedCornerShape(50)).background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** Bar lines to draw: up to the picture's right edge. */
private fun barsToShow(s: PhotoScan, width: Int): Int =
    ceil((width - s.barX) / s.barWidth).toInt().coerceIn(1, 64)

@Composable
private fun PhotoControls(
    scan: PhotoScan?,
    busy: Boolean,
    transpose: Int,
    snap: Int,
    replace: Boolean,
    picking: Boolean,
    autoColour: Boolean,
    onTranspose: (Int) -> Unit,
    onSnap: (Int) -> Unit,
    onReplace: () -> Unit,
    onRotate: () -> Unit,
    onPick: () -> Unit,
    onAutoColour: () -> Unit,
    onNewPhoto: () -> Unit,
    onChoose: () -> Unit,
    onAdd: () -> Unit,
) {
    val notes = remember(scan, snap, transpose) { scan?.let { PhotoNotes.toNotes(it, snap, transpose) }.orEmpty() }
    Column(
        Modifier
            .fillMaxWidth()
            .background(DawColors.Card)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        val summary = when {
            busy -> "Reading the notes…"
            scan == null -> "No notes found. Try Note colour and tap a note, turn the picture, or take it closer and straighter."
            notes.isEmpty() -> "Every note is left out. Tap one to bring it back."
            else -> {
                val bars = (notes.maxOf { it.start + it.length } + TICKS_PER_BAR - 1) / TICKS_PER_BAR
                val low = notes.minOf { it.pitch }; val high = notes.maxOf { it.pitch }
                "${notes.size} note${if (notes.size == 1) "" else "s"} · $bars bar${if (bars == 1) "" else "s"} · ${noteName(low)} to ${noteName(high)}"
            }
        }
        Text(summary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
        if (scan != null && !busy) {
            Text(
                when {
                    scan.pitchFromText -> "Pitch read from the note names in the picture."
                    scan.pitchClass != null -> "Pitch read from the piano keys in the picture. If it sounds too high or low, use −12 or +12."
                    else -> "Pitch guessed from the song's key: check it against the picture."
                } + " " +
                    (if (scan.barsFromText) "Bars from the bar numbers." else "Bars from the grid: drag markers 1 and 2 onto two bar lines if they're off.") +
                    " Tap a note to leave it out. FL Studio calls middle C \"C5\", this app \"C4\".",
                fontSize = 12.sp,
                color = DawColors.Muted,
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Pitch", fontSize = 12.sp, color = DawColors.Muted)
            StepButton("−12") { onTranspose(-12) }
            StepButton("−1") { onTranspose(-1) }
            Text(if (transpose == 0) "0" else if (transpose > 0) "+$transpose" else "$transpose", fontSize = 13.sp, color = DawColors.Ink, modifier = Modifier.width(30.dp))
            StepButton("+1") { onTranspose(1) }
            StepButton("+12") { onTranspose(12) }
            Spacer(Modifier.width(4.dp))
            Segmented(
                options = listOf(TICKS_PER_STEP / 2 to "1/32", TICKS_PER_STEP to "1/16", TICKS_PER_STEP * 2 to "1/8", TICKS_PER_STEP * 4 to "1/4"),
                selected = snap,
                onSelect = onSnap,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DawChip("Replace notes", selected = replace, dotColor = DawColors.Accent, onClick = onReplace)
            DawChip("Turn picture", selected = false, dotColor = null, onClick = onRotate)
            DawChip("Note colour", selected = picking || !autoColour, dotColor = DawColors.Note, onClick = onPick)
            if (!autoColour) DawChip("Auto colour", selected = false, dotColor = null, onClick = onAutoColour)
            DawChip("New photo", selected = false, dotColor = null, onClick = onNewPhoto)
            DawChip("Choose picture", selected = false, dotColor = null, onClick = onChoose)
        }
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(50))
                .background(if (notes.isNotEmpty() && !busy) DawColors.Ink else DawColors.Chip)
                .clickable(enabled = notes.isNotEmpty() && !busy, onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (notes.isEmpty()) "Add to piano roll" else "Add ${notes.size} note${if (notes.size == 1) "" else "s"} to the piano roll",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (notes.isNotEmpty() && !busy) DawColors.Paper else DawColors.Muted,
            )
        }
    }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 40.dp, height = 30.dp)
            .clip(CircleShape)
            .border(1.dp, DawColors.LineStrong, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 12.sp, color = DawColors.Ink) }
}
