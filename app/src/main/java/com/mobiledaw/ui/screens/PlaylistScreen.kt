package com.mobiledaw.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import com.mobiledaw.model.MAX_PLAYLIST_ROWS
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.mobiledaw.PlaylistTool
import com.mobiledaw.model.AudioClip
import com.mobiledaw.model.MASTER_TRACK_ID
import com.mobiledaw.model.MAX_MIXER_TRACKS
import com.mobiledaw.model.ClipStretch
import com.mobiledaw.model.Clip
import com.mobiledaw.model.ClipEdit
import com.mobiledaw.model.Pattern
import com.mobiledaw.model.Project
import com.mobiledaw.model.TICKS_PER_BEAT
import com.mobiledaw.model.TICKS_PER_STEP
import com.mobiledaw.ui.LabeledSlider
import com.mobiledaw.ui.formatVolume
import com.mobiledaw.ui.Segmented
import com.mobiledaw.ui.TextAction
import com.mobiledaw.ui.inkSliderColors
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.DawViewModel
import com.mobiledaw.ui.rightMouseTarget
import com.mobiledaw.ui.Wheel
import com.mobiledaw.PlayMode
import com.mobiledaw.TakeState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import com.mobiledaw.model.TICKS_PER_BAR
import com.mobiledaw.ui.theme.DawColors

private val LANE_H = 52.dp
private val HEADER_H = 24.dp
private val GUTTER_W = 40.dp
/** Space above the bar numbers when the playlist is scrolled to the top. */
private val GRID_TOP_PAD = 4.dp

/**
 * How far down the grid (in px) the bar numbers are drawn so they stay at the top of the view:
 * 0 while the rows are scrolled to the top, then following the vertical scroll.
 */
private fun rulerPin(scrollPx: Int, density: androidx.compose.ui.unit.Density): Int =
    (scrollPx - with(density) { GRID_TOP_PAD.roundToPx() }).coerceAtLeast(0)
private val HANDLE_R = 6.dp
private val HANDLE_HIT = 18.dp
/** How far the playhead may glide past the last engine reading (they arrive every ~33 ms). */
private const val PLAYHEAD_LEAD_NANOS = 60_000_000L
/** After you touch the playlist (swipe, tap, drag, pinch), it stops following the playhead for this long. */
private const val FOLLOW_PAUSE_NANOS = 4_000_000_000L

/** What a touch on the playlist grid landed on. */
private sealed interface Hit {
    data class AudioBody(val clip: AudioClip) : Hit
    data class AudioEdge(val clip: AudioClip, val left: Boolean) : Hit
    data class PatternBody(val index: Int, val clip: Clip) : Hit
    data class PatternEdge(val index: Int, val clip: Clip, val left: Boolean) : Hit
}

/** Pixel geometry shared by drawing and touch handling. */
private class Grid(val bw: Float, val lh: Float, val header: Float, val gap: Float, val minW: Float) {
    fun tickAt(x: Float): Int = (x / bw * TICKS_PER_BAR).toInt()
    fun x(tick: Int): Float = tick.toFloat() / TICKS_PER_BAR * bw
    fun top(lane: Int): Float = header + lane * lh + gap
    fun bottom(lane: Int): Float = header + (lane + 1) * lh - gap

    /** Left and right pixel edges of a clip from its start tick and length. */
    fun edges(start: Int, length: Int): Pair<Float, Float> {
        val x = x(start) + gap
        val w = (x(length) - gap * 2).coerceAtLeast(minW)
        return x to x + w
    }
}

/**
 * A pattern's notes laid out for drawing in its playlist clips: melodic notes by pitch (high on
 * top), then one row per drum sound (rack order), so a beat reads like the step sequencer.
 */
private class PatternPreview(val starts: IntArray, val lengths: IntArray, val rows: IntArray, val rowCount: Int)

private fun patternPreview(p: Project, pattern: Pattern): PatternPreview {
    class N(val start: Int, val length: Int, val key: Long)
    val notes = ArrayList<N>()
    val pitches = HashSet<Int>()
    val drumKeys = LinkedHashSet<Long>()
    for (channel in p.channels) {
        val list = pattern.notesFor(channel.id).filter { it.start < pattern.lengthTicks }
        if (list.isEmpty()) continue
        if (channel.instrument.isDrum) {
            // One row per drum sound (and per pitch, if it is played at several).
            list.map { it.pitch }.distinct().sortedDescending().forEach { drumKeys += channel.id * 128 + it }
            list.forEach { notes += N(it.start, it.length, -(channel.id * 128 + it.pitch) - 1) }
        } else {
            list.forEach { pitches += it.pitch; notes += N(it.start, it.length, it.pitch.toLong()) }
        }
    }
    val melodic = pitches.sortedDescending()
    val rowOf = HashMap<Long, Int>()
    melodic.forEachIndexed { i, pitch -> rowOf[pitch.toLong()] = i }
    drumKeys.forEachIndexed { i, k -> rowOf[-k - 1] = melodic.size + i }
    return PatternPreview(
        IntArray(notes.size) { notes[it].start },
        IntArray(notes.size) { notes[it].length },
        IntArray(notes.size) { rowOf[notes[it].key] ?: 0 },
        rowOf.size,
    )
}

/** Draws [pv]'s notes between ticks [from] and [to] of the pattern, inside the given box. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPatternNotes(
    pv: PatternPreview,
    g: Grid,
    clipX: Float,
    from: Int,
    to: Int,
    left: Float,
    right: Float,
    top: Float,
    bottom: Float,
    color: Color,
) {
    if (pv.rowCount == 0 || bottom - top < 6.dp.toPx() || right - left < 4.dp.toPx()) return
    val area = bottom - top
    // Few rows: keep the bars slim and centred instead of stretching them over the whole clip.
    val rowH = minOf(area / pv.rowCount, 7.dp.toPx())
    val y0 = top + (area - rowH * pv.rowCount) / 2f
    val barH = (rowH * 0.78f).coerceAtLeast(1f)
    val minW = 1.5.dp.toPx()
    val radius = CornerRadius(minOf(barH / 2f, 2.dp.toPx()))
    for (i in pv.starts.indices) {
        val s = maxOf(pv.starts[i], from)
        val e = minOf(pv.starts[i] + maxOf(pv.lengths[i], 1), to)
        if (e <= s) continue
        val nx = (clipX + g.x(s - from)).coerceAtLeast(left)
        val nr = minOf(clipX + g.x(e - from) - 0.5f, right)
        val w = (nr - nx).coerceAtLeast(minW)
        if (nx >= right) continue
        val ny = y0 + pv.rows[i] * rowH + (rowH - barH) / 2f
        drawRoundRect(color, Offset(nx, ny), Size(w, barH), radius)
    }
}

private fun hitTest(p: Project, g: Grid, pos: Offset, handleHit: Float, rows: Int): Hit? {
    // Round handles first (they hang under the clip's bottom corners); nearest one wins.
    var best: Hit? = null
    var bestD = handleHit
    fun consider(d: Float, hit: Hit) { if (d < bestD) { bestD = d; best = hit } }
    p.clips.forEachIndexed { i, c ->
        if (c.lane >= rows) return@forEachIndexed
        val (l, r) = g.edges(c.startTick, p.clipLength(c))
        val y = g.bottom(c.lane)
        consider((pos - Offset(l, y)).getDistance(), Hit.PatternEdge(i, c, true))
        consider((pos - Offset(r, y)).getDistance(), Hit.PatternEdge(i, c, false))
    }
    p.audioClips.forEach { c ->
        if (c.lane >= rows) return@forEach
        val (l, r) = g.edges(c.startTick, c.lengthTicks(p.bpm))
        val y = g.bottom(c.lane)
        consider((pos - Offset(l, y)).getDistance(), Hit.AudioEdge(c, true))
        consider((pos - Offset(r, y)).getDistance(), Hit.AudioEdge(c, false))
    }
    if (best != null) return best
    if (pos.y < g.header) return null
    val lane = ((pos.y - g.header) / g.lh).toInt()
    if (lane !in 0 until rows) return null
    // Audio clips are drawn on top, so they win.
    p.audioClips.lastOrNull { c ->
        val (l, r) = g.edges(c.startTick, c.lengthTicks(p.bpm))
        c.lane == lane && pos.x >= l && pos.x <= r
    }?.let { return Hit.AudioBody(it) }
    val index = p.clips.indexOfLast { c ->
        val (l, r) = g.edges(c.startTick, p.clipLength(c))
        c.lane == lane && pos.x >= l && pos.x <= r
    }
    if (index >= 0) return Hit.PatternBody(index, p.clips[index])
    return null
}

/**
 * The arrangement, FL-style: time runs left to right (one column per bar), tracks are rows.
 * Swipe sideways to move through the song. A tool bar under the rows picks what a tap does:
 * Pencil adds patterns, opens clips, drags them around and resizes them by the round handles;
 * Cut slices a clip in two; Mute silences a clip.
 */
@Composable
fun PlaylistScreen(vm: DawViewModel) {
    val project = vm.project
    val recording = vm.takeState == TakeState.RECORDING
    val liveEndBar = if (recording) (vm.positionTicks / TICKS_PER_BAR).toInt() + 1 else 0
    val bars = maxOf(32, project.songBars + 8, liveEndBar + 8)
    val measurer = rememberTextMeasurer()
    val projectState = rememberUpdatedState(project)
    val rows = project.rowCount
    val rowsState = rememberUpdatedState(rows)
    // Zoom: the width of one bar (pinch the grid, or the − / + buttons).
    val barW = vm.playlistBarDp.dp
    val barWState = rememberUpdatedState(barW)
    val hScroll = rememberScrollState()
    // Rows scroll up and down under the bar numbers, which stay pinned at the top (FL-style), so
    // the playhead can be placed from anywhere in a tall playlist.
    val vScroll = rememberScrollState()
    // When the finger last touched the grid (System.nanoTime), and whether one is down now:
    // the playlist doesn't page along with the song while you're working on it.
    val touch = remember { LongArray(2) }
    // Scroll position to land on after a zoom, once the new width is laid out (-1 = none).
    val pendingScroll = remember { IntArray(2).also { it[0] = -1 } }
    var viewportPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // Waveforms of the audio files, worked out once per clip list.
    val audioPeaks = remember(project.audioClips.map { it.path }.distinct()) {
        project.audioClips.map { it.path }.distinct().associateWith { vm.sampleTimePeaks(it) }
    }

    // Mini piano roll of each pattern, drawn inside its clips (worked out when notes or sounds change).
    val previews = remember(project.patterns, project.channels) {
        project.patterns.associate { it.id to patternPreview(project, it) }
    }

    // A clip being dragged or resized: drawn in its new place, saved when the finger lifts.
    var dragAudio by remember { mutableStateOf<AudioClip?>(null) }
    var dragPattern by remember { mutableStateOf<Pair<Int, Clip>?>(null) }
    // Cut tool held on a clip: the row and tick where the cut will land when the finger lifts.
    var cutPreview by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // A drag along the bar numbers: the loop region it will select when the finger lifts.
    var loopDrag by remember { mutableStateOf<IntRange?>(null) }
    // The clip whose window is open.
    var openAudioId by remember { mutableStateOf<Long?>(null) }
    var openPatternIndex by remember { mutableStateOf<Int?>(null) }
    val windowOpen = rememberUpdatedState(openAudioId != null || openPatternIndex != null)
    // Mouse only: the clip under the pointer (drawn with a ring, hand cursor).
    var hoverHit by remember { mutableStateOf<Hit?>(null) }
    // Right mouse button: delete the clip under the pointer, and every clip a right-drag crosses.
    // One Undo brings them all back.
    val eraseBefore = remember { arrayOfNulls<Project>(1) }
    val eraseCount = remember { IntArray(1) }
    fun eraseAt(pos: Offset) {
        if (openAudioId != null || openPatternIndex != null) return
        val g = with(density) { Grid(barW.toPx(), LANE_H.toPx(), HEADER_H.toPx(), 2.dp.toPx(), 4.dp.toPx()) }
        if (pos.y - rulerPin(vScroll.value, density) < g.header) return
        when (val h = hitTest(vm.project, g, pos, with(density) { HANDLE_HIT.toPx() }, vm.project.rowCount)) {
            is Hit.AudioBody -> vm.deleteAudioClip(h.clip.id)
            is Hit.AudioEdge -> vm.deleteAudioClip(h.clip.id)
            is Hit.PatternBody -> vm.deletePatternClip(h.index)
            is Hit.PatternEdge -> vm.deletePatternClip(h.index)
            null -> return
        }
        eraseCount[0]++
        hoverHit = null
    }

    // Song playhead: glides every frame between engine readings (which already include the
    // Bluetooth delay), and the playlist pages along to keep it in view, FL-style.
    var headTick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastPoll = Long.MIN_VALUE
        var lastPollNanos = 0L
        var moving = false
        var userScrollUntil = 0L
        while (true) {
            val now = withFrameNanos { it }
            val polled = vm.positionTicks.coerceAtLeast(0L)
            if (polled != lastPoll) {
                moving = lastPoll != Long.MIN_VALUE && polled > lastPoll && polled - lastPoll < TICKS_PER_BAR
                lastPoll = polled
                lastPollNanos = now
            }
            val ticksPerNano = projectState.value.bpm * TICKS_PER_BEAT / 60e9
            val ahead = if (vm.playing && moving && vm.countIn == null) {
                (now - lastPollNanos).coerceAtMost(PLAYHEAD_LEAD_NANOS) * ticksPerNano
            } else 0.0
            val target = (polled + ahead).toFloat().coerceAtMost(maxOf(1, vm.loopTicks).toFloat())
            // Never step back a hair when a fresh reading lands just behind the glide.
            headTick = if (vm.playing && target < headTick && headTick - target < TICKS_PER_STEP) headTick else target

            // A zoom asked for a new scroll position: apply it once the wider/narrower grid is laid out.
            if (pendingScroll[0] >= 0) {
                hScroll.scrollTo(pendingScroll[0])
                if (hScroll.value == pendingScroll[0] || ++pendingScroll[1] > 3) {
                    pendingScroll[0] = -1
                    pendingScroll[1] = 0
                }
            }

            // Follow mode pauses while you touch, scroll, drag or have a clip window open, and
            // for a few seconds after, so the view never jumps away from what you're editing.
            if (hScroll.isScrollInProgress || touch[1] != 0L || windowOpen.value || dragAudio != null || dragPattern != null) {
                userScrollUntil = now + FOLLOW_PAUSE_NANOS
            }
            if (touch[0] != 0L) userScrollUntil = maxOf(userScrollUntil, touch[0] + FOLLOW_PAUSE_NANOS)
            if (vm.playlistFollow && vm.mode == PlayMode.SONG && vm.playing && viewportPx > 0 && now > userScrollUntil) {
                val x = with(density) { headTick / TICKS_PER_BAR * barWState.value.toPx() }
                if (x > hScroll.value + viewportPx * 0.85f || x < hScroll.value) {
                    hScroll.scrollTo((x - viewportPx * 0.1f).toInt().coerceAtLeast(0))
                }
            }
        }
    }

    // Tap a row number -> "Add audio file" -> the system file picker -> the clip lands on that row.
    var pickLane by remember { mutableIntStateOf(0) }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.importAudioToLane(uris, pickLane)
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        PatternBar(vm)
        val importNote = when {
            vm.importingAudio -> vm.importingLabel
            else -> vm.audioImportMessage
        }
        // Only status notes (e.g. an audio import) show here; tool hints were dropped to save space.
        if (importNote != null) {
            Text(
                importNote,
                fontSize = 11.sp,
                color = DawColors.Ink,
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .clickable(enabled = vm.audioImportMessage != null) { vm.audioImportMessage = null },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxSize()
                .verticalScroll(vScroll)
                .padding(start = 8.dp, end = 8.dp, top = GRID_TOP_PAD, bottom = 52.dp),
        ) {
            // Track names stay put while the grid scrolls.
            Column(Modifier.width(GUTTER_W)) {
                // Covers the row numbers that scroll up behind the pinned bar numbers.
                Box(
                    Modifier
                        .zIndex(1f)
                        .offset { IntOffset(0, rulerPin(vScroll.value, density)) }
                        .fillMaxWidth()
                        .height(HEADER_H)
                        .background(DawColors.Paper)
                        .pointerInput(Unit) { detectTapGestures { } },
                )
                for (lane in 0 until rows) {
                    LaneNumber(
                        lane,
                        muted = vm.project.rowMuted(lane),
                        onToggleMute = { vm.togglePlaylistRowMute(lane) },
                        canDelete = rows > 1,
                        canAdd = rows < MAX_PLAYLIST_ROWS,
                        onAddAudio = { pickLane = lane; pickAudio.launch(AUDIO_TYPES) },
                        onAddLink = { vm.linkDialogLane = lane },
                        onInsertRow = { vm.insertPlaylistRow(lane) },
                        onDeleteRow = { vm.deletePlaylistRow(lane) },
                    )
                }
                if (rows < MAX_PLAYLIST_ROWS) AddRowButton(vm::addPlaylistRow)
            }
            Box(
                Modifier
                    .weight(1f)
                    .onSizeChanged { viewportPx = it.width }
                    // Mouse wheel / trackpad: Ctrl+wheel or a pinch zooms around the pointer;
                    // Shift+wheel scrolls sideways. Plain scrolling is left to the scroll areas.
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.type != PointerEventType.Scroll) continue
                                val change = event.changes.firstOrNull() ?: continue
                                val d = change.scrollDelta
                                val mods = event.keyboardModifiers
                                touch[0] = System.nanoTime()
                                if (mods.isCtrlPressed || mods.isMetaPressed) {
                                    val old = vm.playlistBarDp
                                    vm.changePlaylistZoom(old * Wheel.zoomFactor(d.y))
                                    val now = vm.playlistBarDp
                                    val focusX = change.position.x
                                    pendingScroll[0] = ((hScroll.value + focusX) * now / old - focusX).roundToInt().coerceAtLeast(0)
                                    pendingScroll[1] = 0
                                    change.consume()
                                } else if (mods.isShiftPressed && d.x == 0f) {
                                    hScroll.dispatchRawDelta(Wheel.scrollPx(d.y, density.density))
                                    change.consume()
                                }
                            }
                        }
                    }
                    // Sees every touch first: notes it (to pause follow mode) and turns two fingers
                    // into a pinch zoom, keeping the spot between the fingers in place.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            var zooming = false
                            var startDist = 0f
                            var startBar = 0f
                            var anchorX = 0f
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val now = System.nanoTime()
                                touch[0] = now
                                val pressed = event.changes.filter { it.pressed }
                                touch[1] = if (pressed.isEmpty()) 0L else now
                                if (pressed.size >= 2) {
                                    val a = pressed[0].position
                                    val b = pressed[1].position
                                    val dist = (a - b).getDistance()
                                    val focusX = (a.x + b.x) / 2f
                                    if (!zooming) {
                                        zooming = true
                                        startDist = dist
                                        startBar = barWState.value.value
                                        anchorX = hScroll.value + focusX
                                    } else if (startDist > 0f) {
                                        val target = (startBar * dist / startDist)
                                            .coerceIn(DawViewModel.PLAYLIST_BAR_MIN_DP, DawViewModel.PLAYLIST_BAR_MAX_DP)
                                        if (kotlin.math.abs(target - vm.playlistBarDp) > 0.25f) {
                                            vm.changePlaylistZoom(target)
                                            pendingScroll[0] = (anchorX * target / startBar - focusX).roundToInt().coerceAtLeast(0)
                                            pendingScroll[1] = 0
                                        }
                                    }
                                }
                                if (zooming) event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            touch[1] = 0L
                        }
                    }
                    .horizontalScroll(hScroll),
            ) {
              Box {
                Canvas(
                    Modifier
                        .width(barW * bars)
                        .height(HEADER_H + LANE_H * rows + HANDLE_R * 2)
                        .pointerHoverIcon(if (hoverHit != null) PointerIcon.Hand else PointerIcon.Default)
                        .rightMouseTarget(
                            onPress = { pos -> eraseBefore[0] = vm.project; eraseCount[0] = 0; eraseAt(pos) },
                            onDrag = { pos -> eraseAt(pos) },
                            onRelease = {
                                val before = eraseBefore[0]
                                if (before != null && eraseCount[0] > 1) vm.markUndo(before, "Deleted ${eraseCount[0]} clips")
                                eraseBefore[0] = null
                            },
                        )
                        .pointerInput(Unit) {
                            // Mouse hover: which clip is under the pointer.
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull() ?: continue
                                    val underRuler = change.position.y - rulerPin(vScroll.value, this) < HEADER_H.toPx()
                                    hoverHit = if (change.type != PointerType.Mouse || event.type == PointerEventType.Exit || underRuler) {
                                        null
                                    } else {
                                        val g = Grid(barWState.value.toPx(), LANE_H.toPx(), HEADER_H.toPx(), 2.dp.toPx(), 4.dp.toPx())
                                        hitTest(vm.project, g, change.position, HANDLE_HIT.toPx(), rowsState.value)
                                    }
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val g = Grid(barWState.value.toPx(), LANE_H.toPx(), HEADER_H.toPx(), 2.dp.toPx(), 4.dp.toPx())
                                val rowCount = rowsState.value
                                val p = projectState.value
                                val tool = vm.playlistTool
                                val hit = hitTest(p, g, down.position, HANDLE_HIT.toPx(), rowCount)
                                val lane = ((down.position.y - g.header) / g.lh).toInt()
                                val tick = g.tickAt(down.position.x)
                                // The bar numbers stay pinned at the top of the view, wherever the rows are scrolled.
                                val inRuler = down.position.y - rulerPin(vScroll.value, this) < g.header

                                fun tap() {
                                    // Tap the bar numbers to move the song playhead there.
                                    if (inRuler) {
                                        vm.switchMode(PlayMode.SONG)
                                        vm.seekToTick(tick)
                                        return
                                    }
                                    if (lane !in 0 until rowCount) return
                                    when (tool) {
                                        PlaylistTool.PENCIL -> when (hit) {
                                            is Hit.AudioBody -> openAudioId = hit.clip.id
                                            is Hit.AudioEdge -> openAudioId = hit.clip.id
                                            is Hit.PatternBody -> openPatternIndex = hit.index
                                            is Hit.PatternEdge -> openPatternIndex = hit.index
                                            null -> vm.addPatternClip(lane, tick)
                                        }
                                        PlaylistTool.CUT -> vm.cutAt(lane, tick)
                                        PlaylistTool.MUTE -> vm.toggleMuteAt(lane, tick)
                                    }
                                }

                                if (inRuler) {
                                    // Bar numbers: a tap or a drag moves the playhead to the finger. Only
                                    // after tapping Loop does a drag select the bars to loop instead
                                    // (from where the finger went down to where it lifts).
                                    val picking = vm.loopPicking
                                    var dragging = false
                                    var lifted = false
                                    var seekStep = -1
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) break // pinch zoom
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            lifted = true
                                            break
                                        }
                                        if (!dragging && kotlin.math.abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) {
                                            dragging = true
                                        }
                                        if (dragging) {
                                            change.consume()
                                            val at = g.tickAt(change.position.x).coerceAtLeast(0)
                                            if (picking) {
                                                loopDrag = vm.loopRegionFor(tick, at)
                                            } else if (at / TICKS_PER_STEP != seekStep) {
                                                // Follow the finger, one step at a time.
                                                seekStep = at / TICKS_PER_STEP
                                                vm.switchMode(PlayMode.SONG)
                                                vm.seekToTick(seekStep * TICKS_PER_STEP)
                                            }
                                        }
                                    }
                                    val selected = loopDrag
                                    loopDrag = null
                                    if (lifted && dragging && picking && selected != null) {
                                        vm.loopPicking = false
                                        vm.setLoopRegion(selected.first, selected.last + 1)
                                    } else if (lifted && !dragging) {
                                        tap()
                                    }
                                    return@awaitEachGesture
                                }

                                if (tool == PlaylistTool.CUT && lane in 0 until rowCount && !inRuler &&
                                    (vm.audioClipAt(lane, tick) != null || vm.patternClipAt(lane, tick) >= 0)
                                ) {
                                    // Cut held on a clip: a line follows the finger (on the snap grid) and
                                    // the cut lands there when the finger lifts.
                                    var at = tick
                                    cutPreview = vm.cutPreviewTick(lane, at)?.let { lane to it }
                                    down.consume()
                                    var lifted = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) break // pinch zoom: no cut
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        change.consume()
                                        if (!change.pressed) {
                                            lifted = true
                                            break
                                        }
                                        at = g.tickAt(change.position.x)
                                        cutPreview = vm.cutPreviewTick(lane, at)?.let { lane to it }
                                    }
                                    val landed = cutPreview != null
                                    cutPreview = null
                                    if (lifted && landed) vm.cutAt(lane, at)
                                    return@awaitEachGesture
                                }

                                if (tool != PlaylistTool.PENCIL || hit == null) {
                                    // Taps only; a swipe scrolls the playlist instead.
                                    if (waitForUpOrCancellation() != null) tap()
                                    return@awaitEachGesture
                                }

                                // Pencil on a clip: a drag moves it (or resizes it from a handle), a tap opens it.
                                var total = Offset.Zero
                                var dragging = false
                                var cancelled = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    // A second finger means a pinch zoom: drop the drag, leave the clip where it was.
                                    if (event.changes.count { it.pressed } > 1) {
                                        cancelled = true
                                        break
                                    }
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        break
                                    }
                                    total += change.positionChange()
                                    change.consume()
                                    if (!dragging && total.getDistance() > viewConfiguration.touchSlop) dragging = true
                                    if (!dragging) continue
                                    val dTicks = (total.x / g.bw * TICKS_PER_BAR).toInt()
                                    val dLanes = (total.y / g.lh).roundToInt()
                                    when (hit) {
                                        is Hit.AudioBody -> dragAudio = hit.clip.copy(
                                            lane = (hit.clip.lane + dLanes).coerceIn(0, rowCount - 1),
                                            startTick = vm.snapTick(hit.clip.startTick + dTicks),
                                        )
                                        is Hit.AudioEdge -> dragAudio = if (hit.left) {
                                            ClipEdit.resizeLeft(hit.clip, vm.snapTick(hit.clip.startTick + dTicks), p.bpm)
                                        } else {
                                            ClipEdit.resizeRight(hit.clip, vm.snapTick(hit.clip.endTick(p.bpm) + dTicks), p.bpm)
                                        }
                                        is Hit.PatternBody -> dragPattern = hit.index to hit.clip.movedTo(
                                            (hit.clip.lane + dLanes).coerceIn(0, rowCount - 1),
                                            vm.snapTick(hit.clip.startTick + dTicks),
                                        )
                                        is Hit.PatternEdge -> dragPattern = hit.index to if (hit.left) {
                                            ClipEdit.resizeLeft(p, hit.clip, vm.snapTick(hit.clip.startTick + dTicks))
                                        } else {
                                            ClipEdit.resizeRight(p, hit.clip, vm.snapTick(p.clipEnd(hit.clip) + dTicks))
                                        }
                                        null -> Unit
                                    }
                                }
                                if (cancelled) {
                                    // Nothing to do; the pinch handles the rest of the gesture.
                                } else if (!dragging) {
                                    tap()
                                } else {
                                    dragAudio?.let { moved -> vm.updateAudioClip(moved.id) { moved } }
                                    dragPattern?.let { (i, moved) -> vm.setPatternClip(i, moved) }
                                }
                                dragAudio = null
                                dragPattern = null
                            }
                        },
                ) {
                    val p = projectState.value
                    val g = Grid(barW.toPx(), LANE_H.toPx(), HEADER_H.toPx(), 2.dp.toPx(), 4.dp.toPx())
                    val bw = g.bw
                    val lh = g.lh
                    val header = g.header
                    val gap = g.gap
                    val handles = ArrayList<Pair<Offset, Color>>()

                    // The bar numbers are drawn on their own pinned layer below.
                    // Cells, shaded in groups of four bars (bars 1-4 plain, 5-8 shaded, ...). The
                    // shaded colour is mixed from the plain cell toward the text colour so the two
                    // stay apart on every theme; on dark themes Card and Chip were nearly equal.
                    val cellGap = if (barW < 24.dp) gap / 2f else gap
                    val plainCell = DawColors.Card
                    val shadedCell = lerp(plainCell, DawColors.Ink, if (DawColors.IsDark) 0.09f else 0.07f)
                    for (lane in 0 until rows) {
                        for (bar in 0 until bars) {
                            val cell = if (bar % 8 < 4) plainCell else shadedCell
                            drawRoundRect(
                                if (p.rowMuted(lane)) cell.copy(alpha = cell.alpha * 0.45f) else cell,
                                Offset(bar * bw + cellGap, header + lane * lh + gap),
                                Size(bw - cellGap * 2, lh - gap * 2),
                                CornerRadius(minOf(8.dp.toPx(), bw / 4f)),
                            )
                        }
                    }
                    // Grid lines for the snap setting: Beat shows a line per beat, Step a line per
                    // step (beats a bit stronger). Bar and Free keep just the bar cells. Lines that
                    // would sit too close together at this zoom are left out (steps fall back to beats).
                    val snap = vm.playlistSnap
                    val minSpacing = 5.dp.toPx()
                    val tickW = bw / TICKS_PER_BAR
                    val lineTicks = when {
                        snap != TICKS_PER_BEAT && snap != TICKS_PER_STEP -> 0
                        snap == TICKS_PER_STEP && TICKS_PER_STEP * tickW >= minSpacing -> TICKS_PER_STEP
                        TICKS_PER_BEAT * tickW >= minSpacing -> TICKS_PER_BEAT
                        else -> 0
                    }
                    if (lineTicks > 0 && rows > 0) {
                        val top = header + gap
                        val bottom = header + rows * lh - gap
                        val thin = 1.dp.toPx()
                        val beatColor = DawColors.Muted.copy(alpha = 0.32f)
                        val stepColor = DawColors.Muted.copy(alpha = 0.16f)
                        val endTick = bars * TICKS_PER_BAR
                        var t = lineTicks
                        while (t < endTick) {
                            if (t % TICKS_PER_BAR != 0) {
                                val lx = t * tickW
                                drawLine(if (t % TICKS_PER_BEAT == 0) beatColor else stepColor, Offset(lx, top), Offset(lx, bottom), thin)
                            }
                            t += lineTicks
                        }
                    }

                    // Loop region (or the one being dragged out): a light tint down the rows with
                    // lines at its ends. Its band in the bar numbers is on the pinned ruler layer.
                    (loopDrag ?: vm.loopRegion.takeIf { vm.mode == PlayMode.SONG })?.let { region ->
                        val left = g.x(region.first)
                        val right = g.x(region.last + 1)
                        val bottom = header + rows * lh
                        val accent = DawColors.Accent
                        drawRect(accent.copy(alpha = 0.07f), Offset(left, header), Size(right - left, bottom - header))
                        val w = 2.dp.toPx()
                        drawLine(accent, Offset(left + w / 2, header), Offset(left + w / 2, bottom), w)
                        drawLine(accent, Offset(right - w / 2, header), Offset(right - w / 2, bottom), w)
                    }

                    // Pattern clips
                    val draggedPattern = dragPattern
                    val hovered = hoverHit
                    p.clips.forEachIndexed { i, original ->
                        val clip = if (draggedPattern?.first == i) draggedPattern.second else original
                        val index = p.patterns.indexOfFirst { it.id == clip.patternId }
                        if (index < 0 || clip.lane >= rows) return@forEachIndexed
                        val pattern = p.patterns[index]
                        val base = DawColors.PatternColors[index % DawColors.PatternColors.size]
                        val silent = p.silent(clip)
                        val color = if (silent) base.copy(alpha = 0.3f) else base
                        val (x, right) = g.edges(clip.startTick, p.clipLength(clip))
                        val y = g.top(clip.lane)
                        val w = right - x
                        drawRoundRect(color, Offset(x, y), Size(w, lh - gap * 2), CornerRadius(10.dp.toPx()))
                        if (draggedPattern?.first == i) {
                            drawRoundRect(DawColors.Ink, Offset(x, y), Size(w, lh - gap * 2), CornerRadius(10.dp.toPx()), style = Stroke(1.5.dp.toPx()))
                        } else if (hovered.let { (it is Hit.PatternBody && it.index == i) || (it is Hit.PatternEdge && it.index == i) }) {
                            drawRoundRect(DawColors.Ink.copy(alpha = 0.35f), Offset(x, y), Size(w, lh - gap * 2), CornerRadius(10.dp.toPx()), style = Stroke(1.5.dp.toPx()))
                        }
                        val textColor = when {
                            silent -> DawColors.Muted
                            color.luminance() > 0.5f -> Color(0xFF1D1D1F)
                            else -> Color.White
                        }
                        val label = measurer.measure(
                            if (clip.muted) "${pattern.name} (muted)" else pattern.name,
                            TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = textColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = androidx.compose.ui.unit.Constraints(maxWidth = (w - 12.dp.toPx()).toInt().coerceAtLeast(1)),
                        )
                        drawText(label, topLeft = Offset(x + 6.dp.toPx(), y + 4.dp.toPx()))
                        // The pattern's notes, like a tiny piano roll, for the part this clip plays.
                        previews[pattern.id]?.let { pv ->
                            drawPatternNotes(
                                pv, g, clipX = g.x(clip.startTick), from = clip.trim, to = clip.trim + p.clipLength(clip),
                                left = x + 3.dp.toPx(), right = right - 3.dp.toPx(),
                                top = y + 4.dp.toPx() + label.size.height + 2.dp.toPx(), bottom = y + lh - gap * 2 - 4.dp.toPx(),
                                color = textColor.copy(alpha = if (silent) 0.5f else 0.85f),
                            )
                        }
                        handles += Offset(x, g.bottom(clip.lane)) to base
                        handles += Offset(right, g.bottom(clip.lane)) to base
                    }

                    // Audio clips, with the part of the waveform they play.
                    val corner = CornerRadius(10.dp.toPx())
                    val draggedAudio = dragAudio
                    p.audioClips.forEach { original ->
                        val clip = if (draggedAudio?.id == original.id) draggedAudio else original
                        if (clip.lane >= rows) return@forEach
                        val (x, right) = g.edges(clip.startTick, clip.lengthTicks(p.bpm))
                        val y = g.top(clip.lane)
                        val w = right - x
                        val h = lh - gap * 2
                        val fade = if (p.silent(clip)) 0.35f else 1f
                        drawRoundRect(DawColors.AccentSoft.copy(alpha = DawColors.AccentSoft.alpha * fade), Offset(x, y), Size(w, h), corner)
                        if (draggedAudio?.id == original.id) {
                            drawRoundRect(DawColors.Ink, Offset(x, y), Size(w, h), corner, style = Stroke(1.5.dp.toPx()))
                        } else if (hovered.let { (it is Hit.AudioBody && it.clip.id == original.id) || (it is Hit.AudioEdge && it.clip.id == original.id) }) {
                            drawRoundRect(DawColors.Ink.copy(alpha = 0.35f), Offset(x, y), Size(w, h), corner, style = Stroke(1.5.dp.toPx()))
                        }
                        val (a, b) = ClipEdit.trimFractions(clip)
                        // The waveform is laid on the real timeline (start tick to the exact end,
                        // not the box, which is inset a little and rounded to whole ticks), so a hit
                        // in the file is drawn on the beat where it plays; the box just crops it.
                        val waveX = g.x(clip.startTick)
                        val waveW = clip.exactLengthTicks(p.bpm) / TICKS_PER_BAR * bw
                        clipRect(x, y, x + w, y + h) {
                            drawWave(
                                audioPeaks[clip.path], waveX, y + 16.dp.toPx(), waveW, h - 18.dp.toPx(),
                                DawColors.Accent.copy(alpha = fade), from = a, to = b, reverse = clip.reverse,
                            )
                        }
                        val tags = buildList {
                            if (clip.reverse) add("rev")
                            if (clip.pitchSemis != 0) add((if (clip.pitchSemis > 0) "+${clip.pitchSemis}" else "${clip.pitchSemis}") + if (clip.keepsTempo) " str" else "")
                            if (clip.muted) add("muted")
                        }
                        val label = measurer.measure(
                            if (tags.isEmpty()) clip.name else clip.name + " · " + tags.joinToString(" "),
                            TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (p.silent(clip)) DawColors.Muted else DawColors.Ink),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = androidx.compose.ui.unit.Constraints(maxWidth = (w - 12.dp.toPx()).toInt().coerceAtLeast(1)),
                        )
                        drawText(label, topLeft = Offset(x + 6.dp.toPx(), y + 3.dp.toPx()))
                        handles += Offset(x, g.bottom(clip.lane)) to DawColors.Accent
                        handles += Offset(right, g.bottom(clip.lane)) to DawColors.Accent
                    }

                    // Round resize handles under each clip's edges (pencil tool only).
                    if (vm.playlistTool == PlaylistTool.PENCIL) {
                        val r = HANDLE_R.toPx()
                        handles.forEach { (c, color) ->
                            drawCircle(DawColors.Paper, r, c)
                            drawCircle(color, r, c, style = Stroke(2.dp.toPx()))
                        }
                    }

                    // Cut tool held on a clip: where the cut will land.
                    cutPreview?.let { (lane, tick) ->
                        if (lane >= rows) return@let
                        val x = g.x(tick)
                        val top = header + lane * lh
                        val bottom = top + lh
                        drawLine(DawColors.Ink, Offset(x, top), Offset(x, bottom), 2.dp.toPx())
                        val half = 5.dp.toPx()
                        val marker = Path().apply {
                            moveTo(x - half, top)
                            lineTo(x + half, top)
                            lineTo(x, top + half * 1.4f)
                            close()
                        }
                        drawPath(marker, DawColors.Ink)
                    }

                    // The take being recorded grows from its start to the playhead.
                    if (recording) {
                        val x = vm.takeStartTick.toFloat() / TICKS_PER_BAR * bw + gap
                        val y = header + vm.takeLane * lh + gap
                        val endX = vm.positionTicks.toFloat() / TICKS_PER_BAR * bw
                        val w = (endX - x).coerceAtLeast(4.dp.toPx())
                        val h = lh - gap * 2
                        drawRoundRect(RecordRed.copy(alpha = 0.22f), Offset(x, y), Size(w, h), corner)
                        drawWave(vm.takePeaks, x, y + 6.dp.toPx(), w, h - 12.dp.toPx(), RecordRed, normalize = false)
                    }
                }
                // Bar numbers on their own layer, pinned to the top of the view while the rows
                // scroll under them (only this strip redraws as you scroll).
                Canvas(Modifier.matchParentSize()) {
                    val pin = rulerPin(vScroll.value, this).toFloat()
                    val bw = barW.toPx()
                    val header = HEADER_H.toPx()
                    drawRect(DawColors.Paper, Offset(0f, pin), Size(size.width, header))
                    (loopDrag ?: vm.loopRegion.takeIf { vm.mode == PlayMode.SONG })?.let { region ->
                        val left = region.first.toFloat() / TICKS_PER_BAR * bw
                        val right = (region.last + 1).toFloat() / TICKS_PER_BAR * bw
                        val accent = DawColors.Accent
                        drawRect(accent.copy(alpha = 0.28f), Offset(left, pin), Size(right - left, header))
                        val w = 2.dp.toPx()
                        val tab = 6.dp.toPx()
                        drawLine(accent, Offset(left + w / 2, pin), Offset(left + w / 2, pin + header), w)
                        drawLine(accent, Offset(right - w / 2, pin), Offset(right - w / 2, pin + header), w)
                        drawLine(accent, Offset(left, pin + w / 2), Offset(left + tab, pin + w / 2), w)
                        drawLine(accent, Offset(right - tab, pin + w / 2), Offset(right, pin + w / 2), w)
                    }
                    // Every bar when zoomed in, every 4 or 8 when zoomed out.
                    val every = when {
                        barW >= 80.dp -> 1
                        barW >= 22.dp -> 4
                        else -> 8
                    }
                    val numberStyle = TextStyle(fontSize = 10.sp, color = DawColors.Muted)
                    for (bar in 0 until bars) {
                        if (bar % every == 0) {
                            val label = measurer.measure("${bar + 1}", numberStyle)
                            drawText(label, topLeft = Offset(bar * bw + 4.dp.toPx(), pin + (header - label.size.height) / 2f))
                        }
                    }
                    if (pin > 0f) {
                        // A thin edge under the pinned numbers, so the rows read as sliding beneath them.
                        drawLine(DawColors.Muted.copy(alpha = 0.25f), Offset(0f, pin + header), Offset(size.width, pin + header), 1.dp.toPx())
                    }
                }
                // Song playhead on its own layer, so only the line redraws each frame.
                Canvas(Modifier.matchParentSize()) {
                    if (vm.mode != PlayMode.SONG) return@Canvas
                    val x = headTick / TICKS_PER_BAR * barW.toPx()
                    val color = if (recording) RecordRed else DawColors.Accent
                    val pin = rulerPin(vScroll.value, this).toFloat()
                    val top = HEADER_H.toPx() + pin
                    val bottom = HEADER_H.toPx() + LANE_H.toPx() * rows
                    drawLine(color, Offset(x, top - 2.dp.toPx()), Offset(x, maxOf(top, bottom)), 2.dp.toPx())
                    // Marker in the bar-number ruler.
                    val half = 6.dp.toPx()
                    val marker = Path().apply {
                        moveTo(x - half, top - 11.dp.toPx())
                        lineTo(x + half, top - 11.dp.toPx())
                        lineTo(x, top - 1.dp.toPx())
                        close()
                    }
                    drawPath(marker, color)
                }
              }
            }
        }
        // Follow and zoom, floating over the grid's bottom-right corner.
        ViewControls(vm, Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 8.dp)) { factor ->
            // Button zoom keeps the middle of the screen in place.
            val old = vm.playlistBarDp
            vm.changePlaylistZoom(old * factor)
            val now = vm.playlistBarDp
            val mid = viewportPx / 2f
            pendingScroll[0] = ((hScroll.value + mid) * now / old - mid).roundToInt().coerceAtLeast(0)
            pendingScroll[1] = 0
        }
        }
        PlaylistToolBar(vm)
    }
    vm.undoSnapshot?.let {
        UndoBar(vm.undoLabel, onUndo = vm::undoDelete, onDismiss = vm::dismissUndo)
    }
    }

    openAudioId?.let { id ->
        AudioClipWindow(vm, id, onDismiss = { openAudioId = null })
    }
    openPatternIndex?.let { index ->
        PatternClipWindow(vm, index, onDismiss = { openPatternIndex = null })
    }
}

/** FL-style tools between the rows and the play bar, plus the snap grid. */
@Composable
private fun PlaylistToolBar(vm: DawViewModel) {
    // On narrow phones the four tools plus the snap picker don't fit, so the row scrolls sideways
    // instead of squeezing the picker (which made its labels wrap into a tall pill). On wide
    // screens it still fills the width with the picker pushed to the right.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .widthIn(min = maxWidth)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton("Pencil", vm.playlistTool == PlaylistTool.PENCIL, { vm.playlistTool = PlaylistTool.PENCIL }) { c -> drawPencil(c) }
                ToolButton("Cut", vm.playlistTool == PlaylistTool.CUT, { vm.playlistTool = PlaylistTool.CUT }) { c -> drawScissors(c) }
                ToolButton("Mute", vm.playlistTool == PlaylistTool.MUTE, { vm.playlistTool = PlaylistTool.MUTE }) { c -> drawMuted(c) }
                LoopChip(vm)
            }
            Segmented(
                options = listOf(TICKS_PER_BAR to "Bar", TICKS_PER_BEAT to "Beat", TICKS_PER_STEP to "Step", 1 to "Free"),
                selected = vm.playlistSnap,
                onSelect = { vm.playlistSnap = it },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/**
 * Shows the loop region's bars once one is selected. Tap it to stop looping, or (with no loop)
 * to pick the bars by dragging along the bar numbers; tap again to cancel. Hold it for a small
 * panel where the first and last bar can be typed in.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LoopChip(vm: DawViewModel) {
    val region = vm.loopRegion
    val picking = vm.loopPicking
    val on = (region != null && vm.mode == PlayMode.SONG) || picking
    val label = when {
        picking -> "Drag bars"
        region == null -> "Loop"
        else -> {
            val first = region.first / TICKS_PER_BAR + 1
            val last = region.last / TICKS_PER_BAR + 1
            if (first == last) "Bar $first ×" else "$first–$last ×"
        }
    }
    var open by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box {
        // Icon only, like the other tools; "Drag bars" or the loop's bars sit beside the icon when set.
        Row(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(if (on) DawColors.AccentSoft else DawColors.Chip)
                .combinedClickable(
                    onClick = {
                        when {
                            picking -> vm.loopPicking = false
                            region != null -> vm.clearLoopRegion()
                            else -> vm.loopPicking = true
                        }
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        vm.loopPicking = false
                        open = true
                    },
                    onClickLabel = when {
                        picking -> "Cancel loop pick"
                        region != null -> "Stop looping"
                        else -> "Pick loop bars"
                    },
                    onLongClickLabel = "Type loop bars",
                )
                .semantics { contentDescription = label }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = DawColors.Ink
            Canvas(Modifier.size(18.dp)) { drawLoop(if (on) DawColors.Accent else tint) }
            if (region != null || picking) {
                Text(label, fontSize = 11.sp, color = tint, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LoopBarsPanel(vm, onClose = { open = false })
        }
    }
}

/** Biggest bar number that can be typed in as a loop bar. */
private const val MAX_LOOP_BAR = 999

/** Start and end bar fields for the loop region, plus Loop / Stop looping. */
@Composable
private fun LoopBarsPanel(vm: DawViewModel, onClose: () -> Unit) {
    val region = vm.loopRegion
    var from by remember { mutableStateOf(region?.let { "${it.first / TICKS_PER_BAR + 1}" } ?: "") }
    var to by remember { mutableStateOf(region?.let { "${it.last / TICKS_PER_BAR + 1}" } ?: "") }
    val a = from.toIntOrNull()
    // An empty end bar loops just the start bar.
    val b = if (to.isBlank()) a else to.toIntOrNull()
    val valid = a != null && b != null && a in 1..MAX_LOOP_BAR && b in 1..MAX_LOOP_BAR
    val apply = {
        if (valid) {
            vm.setLoopBars(a!!, b!!)
            onClose()
        }
    }
    fun digits(t: String) = t.filter { it.isDigit() }.take(3)
    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp).widthIn(max = 280.dp)) {
        Text("Loop bars", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = from,
                onValueChange = { from = digits(it) },
                singleLine = true,
                label = { Text("Start bar") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                modifier = Modifier.width(110.dp),
            )
            Text("to", fontSize = 13.sp, color = DawColors.Ink, modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedTextField(
                value = to,
                onValueChange = { to = digits(it) },
                singleLine = true,
                label = { Text("End bar") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { apply() }),
                modifier = Modifier.width(110.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Both bars are included. Or tap Loop, then drag along the bar numbers with a finger.",
            fontSize = 12.sp,
            color = DawColors.Muted,
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (region != null) {
                TextAction("Stop looping") { vm.clearLoopRegion(); onClose() }
                Spacer(Modifier.width(16.dp))
            }
            TextAction("Loop", strong = valid) { apply() }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLoop(c: Color) {
    val s = size.width
    val stroke = 1.6.dp.toPx()
    // Two arrows chasing each other round a rounded rectangle.
    drawRoundRect(
        c, Offset(s * 0.12f, s * 0.25f), Size(s * 0.76f, s * 0.5f),
        CornerRadius(s * 0.25f), style = Stroke(stroke),
    )
    val head = s * 0.13f
    drawLine(c, Offset(s * 0.5f, s * 0.25f), Offset(s * 0.5f - head, s * 0.25f - head), stroke, StrokeCap.Round)
    drawLine(c, Offset(s * 0.5f, s * 0.25f), Offset(s * 0.5f - head, s * 0.25f + head), stroke, StrokeCap.Round)
    drawLine(c, Offset(s * 0.5f, s * 0.75f), Offset(s * 0.5f + head, s * 0.75f - head), stroke, StrokeCap.Round)
    drawLine(c, Offset(s * 0.5f, s * 0.75f), Offset(s * 0.5f + head, s * 0.75f + head), stroke, StrokeCap.Round)
}

@Composable
internal fun ToolButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit,
) {
    // Icon only (no title under it) so the windows above get more height; the name stays for
    // screen readers.
    val tint = if (selected) DawColors.OnNote else DawColors.Ink
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) DawColors.Note else DawColors.Chip)
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) { this.icon(tint) }
    }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPencil(c: Color) {
    val s = size.width
    val stroke = 2.dp.toPx()
    drawLine(c, Offset(s * 0.25f, s * 0.75f), Offset(s * 0.85f, s * 0.15f), stroke * 1.6f, StrokeCap.Round)
    drawLine(c, Offset(s * 0.12f, s * 0.88f), Offset(s * 0.25f, s * 0.75f), stroke, StrokeCap.Round)
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawScissors(c: Color) {
    val s = size.width
    val stroke = 1.6.dp.toPx()
    drawCircle(c, s * 0.14f, Offset(s * 0.22f, s * 0.78f), style = Stroke(stroke))
    drawCircle(c, s * 0.14f, Offset(s * 0.78f, s * 0.78f), style = Stroke(stroke))
    drawLine(c, Offset(s * 0.32f, s * 0.68f), Offset(s * 0.75f, s * 0.08f), stroke, StrokeCap.Round)
    drawLine(c, Offset(s * 0.68f, s * 0.68f), Offset(s * 0.25f, s * 0.08f), stroke, StrokeCap.Round)
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMuted(c: Color) {
    val s = size.width
    val stroke = 1.6.dp.toPx()
    val body = Path().apply {
        moveTo(s * 0.08f, s * 0.38f)
        lineTo(s * 0.26f, s * 0.38f)
        lineTo(s * 0.48f, s * 0.18f)
        lineTo(s * 0.48f, s * 0.82f)
        lineTo(s * 0.26f, s * 0.62f)
        lineTo(s * 0.08f, s * 0.62f)
        close()
    }
    drawPath(body, c)
    drawLine(c, Offset(s * 0.62f, s * 0.36f), Offset(s * 0.9f, s * 0.64f), stroke, StrokeCap.Round)
    drawLine(c, Offset(s * 0.9f, s * 0.36f), Offset(s * 0.62f, s * 0.64f), stroke, StrokeCap.Round)
}

/**
 * A clip's window: rounded card with a title row and content. With [onRename], tapping the
 * title or "Rename" turns the title into a text field.
 */
@Composable
private fun ClipWindowFrame(
    title: String,
    onDismiss: () -> Unit,
    onRename: ((String) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(title) }
    fun finishRename() {
        val name = draft.trim()
        if (name.isNotEmpty() && name != title) onRename?.invoke(name.take(40))
        renaming = false
    }
    Dialog(onDismissRequest = { if (renaming) finishRename(); onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(DawColors.Paper)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (renaming) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        label = { Text("Clip name") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { finishRename() }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextAction("Save", strong = true) { finishRename() }
                } else {
                    Text(
                        title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DawColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .clickable(enabled = onRename != null) { draft = title; renaming = true },
                    )
                    if (onRename != null) {
                        TextAction("Rename") { draft = title; renaming = true }
                        Spacer(Modifier.width(8.dp))
                    }
                    TextAction("Done", strong = true, onClick = onDismiss)
                }
            }
            Spacer(Modifier.height(10.dp))
            // The content scrolls so the bottom rows (Mute, Clone, Delete…) are never cut off.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                content()
            }
        }
    }
}

/** Tap on an audio clip: reverse it, pitch it up or down, turn it up or down. */
@Composable
private fun AudioClipWindow(vm: DawViewModel, id: Long, onDismiss: () -> Unit) {
    val clip = vm.project.audioClips.firstOrNull { it.id == id }
    if (clip == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    fun set(transform: (AudioClip) -> AudioClip) = vm.updateAudioClip(id, transform)
    val peaks = remember(clip.path) { vm.sampleTimePeaks(clip.path) }
    ClipWindowFrame(clip.name, onDismiss, onRename = { name -> set { it.copy(name = name) } }) {
        val (a, b) = ClipEdit.trimFractions(clip)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(DawColors.AccentSoft),
        ) {
            drawWave(peaks, 0f, 4.dp.toPx(), size.width, size.height - 8.dp.toPx(), DawColors.Accent, from = a, to = b, reverse = clip.reverse)
        }
        Text(
            "%.2f s on the playlist".format(clip.playSeconds),
            fontSize = 12.sp,
            color = DawColors.Muted,
            modifier = Modifier.padding(top = 4.dp),
        )
        val src = clip.sourceSeconds.coerceAtLeast(0.001f)
        com.mobiledaw.ui.SeeNotesRow(
            vm,
            com.mobiledaw.model.NoteSource(
                title = clip.name,
                path = clip.path,
                from = clip.offset / src,
                to = (clip.offset + clip.seconds) / src,
                pitchSemis = clip.pitchSemis,
                rate = clip.rate,
                reverse = clip.reverse,
            ),
        )

        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Reverse", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                Text("Play the clip backwards.", fontSize = 12.sp, color = DawColors.Muted)
            }
            Switch(
                checked = clip.reverse,
                onCheckedChange = { on -> set { it.copy(reverse = on) } },
                colors = SwitchDefaults.colors(checkedTrackColor = DawColors.Note, checkedThumbColor = DawColors.OnNote),
            )
        }

        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Pitch", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                Text(
                    if (vm.isStretching(clip)) "Making the new pitch… playing the original meanwhile." else clip.stretch.blurb,
                    fontSize = 12.sp,
                    color = DawColors.Muted,
                )
            }
            StepButton("−", enabled = clip.pitchSemis > -12) { set { it.copy(pitchSemis = (it.pitchSemis - 1).coerceAtLeast(-12)) } }
            Text(
                when {
                    clip.pitchSemis == 0 -> "0 st"
                    clip.pitchSemis > 0 -> "+${clip.pitchSemis} st"
                    else -> "${clip.pitchSemis} st"
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = DawColors.Ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(56.dp),
            )
            StepButton("+", enabled = clip.pitchSemis < 12) { set { it.copy(pitchSemis = (it.pitchSemis + 1).coerceAtMost(12)) } }
        }
        Slider(
            value = clip.pitchSemis.toFloat(),
            onValueChange = { v -> set { it.copy(pitchSemis = v.roundToInt().coerceIn(-12, 12)) } },
            valueRange = -12f..12f,
            steps = 23,
            colors = inkSliderColors(),
        )
        // FL-style stretch mode: resample (turntable) or keep the tempo while changing the pitch.
        Segmented(
            ClipStretch.entries.map { it to it.label },
            clip.stretch,
            { mode -> set { it.copy(stretch = mode) } },
        )

        // Timing: slide the sound earlier / later without moving the clip (line a take up by ear).
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Timing", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                Text(
                    when {
                        clip.timingMs == 0 -> "As recorded. Slide the sound if it's off the beat."
                        clip.timingMs > 0 -> "${clip.timingMs} ms later"
                        else -> "${-clip.timingMs} ms earlier"
                    },
                    fontSize = 12.sp,
                    color = DawColors.Muted,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Earlier", fontSize = 12.sp, color = DawColors.Muted)
            StepButton("«", enabled = true) { vm.nudgeAudioTiming(id, -25) }
            StepButton("−", enabled = true) { vm.nudgeAudioTiming(id, -5) }
            Text(
                if (clip.timingMs > 0) "+${clip.timingMs}" else "${clip.timingMs}",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = DawColors.Ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).clickable(enabled = clip.timingMs != 0) { vm.nudgeAudioTiming(id, -clip.timingMs) },
            )
            StepButton("+", enabled = true) { vm.nudgeAudioTiming(id, 5) }
            StepButton("»", enabled = true) { vm.nudgeAudioTiming(id, 25) }
            Text("Later", fontSize = 12.sp, color = DawColors.Muted)
        }
        if (clip.recorded && clip.takeTimingMs + clip.timingMs != vm.recordTimingMs) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Sounds right now? Use this timing for new takes on ${vm.outputDevice.label}.",
                    fontSize = 12.sp,
                    color = DawColors.Muted,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                TextAction("Use for new takes") { vm.useTimingForNewTakes(clip) }
            }
        }

        ClipMixerTrackRow(vm, clip)

        LabeledSlider(
            label = "Volume",
            value = clip.gain,
            range = 0f..2f,
            display = formatVolume(clip.gain),
            snapTo = 1f,
        ) { v -> set { it.copy(gain = v) } }

        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextAction(if (clip.muted) "Unmute" else "Mute") { set { it.copy(muted = !it.muted) } }
            if (clip.reverse || clip.pitchSemis != 0 || clip.gain != 1f) {
                TextAction("Reset") { set { it.copy(reverse = false, pitchSemis = 0, gain = 1f) } }
            }
            // Clone: the same clip again, right after this one.
            TextAction("Clone") { vm.cloneAudioClip(id); onDismiss() }
            Spacer(Modifier.weight(1f))
            TextAction("Delete") { vm.deleteAudioClip(id); onDismiss() }
        }
        // FL-style Make unique: this piece gets its own sound file with only the part it plays.
        val sharing = vm.clipsSharingSound(id)
        val wholeFile = clip.offset <= 0.0005f && clip.seconds >= clip.sourceSeconds - 0.0005f
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Make unique", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                Text(
                    when {
                        vm.makingUnique -> "Making its own sound…"
                        sharing <= 1 && wholeFile -> "Already its own sound."
                        sharing > 1 -> "Shares its sound with ${sharing - 1} other clip${if (sharing > 2) "s" else ""}. " +
                            "Unique keeps only the part it plays; the original stays for the rest."
                        else -> "Keep only the part this clip plays as its own sound. The original file stays."
                    },
                    fontSize = 12.sp,
                    color = DawColors.Muted,
                )
            }
        }
        if (!vm.makingUnique && !(sharing <= 1 && wholeFile)) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextAction("Make unique") { vm.makeAudioClipUnique(id) }
                if (sharing > 1) TextAction("All $sharing pieces") { vm.makeAudioClipUnique(id, allPieces = true) }
            }
        }
        // Chop: open the sample chop tool in the piano roll with this clip's sound loaded.
        TextAction("Chop this sample", Modifier.fillMaxWidth().padding(top = 8.dp), strong = true) { vm.chopAudioClip(id); onDismiss() }
    }
}

/**
 * Which mixer track an audio clip plays through, with a picker: the master, any mixer track, or a new
 * track named after the clip. The track's effects, volume and pan then apply to the clip.
 */
@Composable
private fun ClipMixerTrackRow(vm: DawViewModel, clip: AudioClip) {
    val p = vm.project
    var open by remember { mutableStateOf(false) }
    val routed = clip.trackId ?: p.recordingTrackId
    val track = routed?.takeIf { it != MASTER_TRACK_ID }?.let { id -> p.mixerTracks.firstOrNull { it.id == id } }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Mixer track", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Box {
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (track != null) DawColors.AccentSoft else DawColors.Chip)
                    .clickable { open = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    "→ " + (track?.name ?: "Master") + " ▾",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DawColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("Master") },
                    onClick = { open = false; vm.routeAudioClips(listOf(clip.id), MASTER_TRACK_ID) },
                )
                p.mixerTracks.forEach { t ->
                    DropdownMenuItem(
                        text = { Text(if (t.id == p.recordingTrackId) "${t.name} (recordings)" else t.name) },
                        onClick = { open = false; vm.routeAudioClips(listOf(clip.id), t.id) },
                    )
                }
                if (p.mixerTracks.size < MAX_MIXER_TRACKS) {
                    DropdownMenuItem(
                        text = { Text("+ New track \"${clip.name.take(24)}\"") },
                        onClick = { open = false; vm.routeAudioClipsToNewTrack(listOf(clip.id), clip.name) },
                    )
                }
            }
        }
    }
}

/**
 * Tap on a pattern clip: mute it, open its pattern, copy it (same pattern), clone it (its own
 * pattern), split it by channel, render it as an audio clip, or delete it.
 */
@Composable
private fun PatternClipWindow(vm: DawViewModel, index: Int, onDismiss: () -> Unit) {
    val clip = vm.project.clips.getOrNull(index)
    val pattern = clip?.let { vm.project.pattern(it.patternId) }
    if (clip == null || pattern == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    ClipWindowFrame(pattern.name, onDismiss, onRename = { name -> vm.renamePattern(pattern.id, name) }) {
        val bars = vm.project.clipLength(clip).toFloat() / TICKS_PER_BAR
        Text(
            "Plays %s of %d bar%s. Drag the round handles to change that.".format(
                if (bars == bars.roundToInt().toFloat()) "${bars.roundToInt()} bar" + (if (bars.roundToInt() == 1) "" else "s") else "%.2f bars".format(bars),
                pattern.bars,
                if (pattern.bars == 1) "" else "s",
            ),
            fontSize = 12.sp,
            color = DawColors.Muted,
        )
        val sharedBy = vm.project.clips.count { it.patternId == pattern.id }
        if (sharedBy > 1) {
            Text(
                "This pattern is used by $sharedBy clips. Editing it changes all of them; Clone gives this one its own copy.",
                fontSize = 12.sp,
                color = DawColors.Muted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextAction("Edit pattern") {
                vm.selectPattern(pattern.id)
                vm.showRack()
                onDismiss()
            }
            TextAction(if (clip.muted) "Unmute" else "Mute") { vm.setPatternClip(index, clip.copy(muted = !clip.muted)) }
            Spacer(Modifier.weight(1f))
            TextAction("Delete") { vm.deletePatternClip(index); onDismiss() }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Copy: the same pattern again, right after this clip.
            TextAction("Copy") { vm.duplicatePatternClip(index); onDismiss() }
            // Clone: this clip gets a new, independent pattern.
            TextAction("Clone") { vm.makeClipUnique(index); onDismiss() }
            if (vm.channelsIn(pattern).size > 1) {
                TextAction("Split by channel") { vm.splitClipByChannel(index); onDismiss() }
            }
        }
        // Render: this clip becomes an audio clip of how it sounds (effects included), in its place.
        TextAction(
            if (vm.clipRendering) "Rendering…" else "Render as audio clip",
            Modifier.fillMaxWidth().padding(top = 8.dp),
            strong = true,
        ) {
            if (!vm.clipRendering) {
                vm.renderClipToAudio(index)
                onDismiss()
            }
        }
    }
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (enabled) DawColors.Chip else DawColors.Chip.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) DawColors.Ink else DawColors.Muted)
    }
}

private val RecordRed = Color(0xFFE5484D)

/** File types the "Add audio file" picker offers (Android decodes WAV, MP3, OGG, FLAC, M4A/AAC...). */
private val AUDIO_TYPES = arrayOf("audio/*", "application/ogg")

/**
 * A playlist row number with its mute light underneath (lit = the row plays, dark = muted).
 * Tapping the number opens a small menu: add an audio file, mute, insert or delete a row.
 */
@Composable
private fun LaneNumber(
    lane: Int,
    muted: Boolean,
    onToggleMute: () -> Unit,
    canDelete: Boolean,
    canAdd: Boolean,
    onAddAudio: () -> Unit,
    onAddLink: () -> Unit,
    onInsertRow: () -> Unit,
    onDeleteRow: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .height(LANE_H)
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { menu = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${lane + 1}",
                fontSize = 12.sp,
                color = if (muted) DawColors.Muted.copy(alpha = 0.5f) else DawColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (muted) "Unmute row ${lane + 1}" else "Mute row ${lane + 1}") },
                    onClick = { menu = false; onToggleMute() },
                )
                DropdownMenuItem(
                    text = { Text("Add audio file to row ${lane + 1}") },
                    onClick = { menu = false; onAddAudio() },
                )
                DropdownMenuItem(
                    text = { Text("Add audio from a link (Instagram reel)") },
                    onClick = { menu = false; onAddLink() },
                )
                if (canAdd) {
                    DropdownMenuItem(
                        text = { Text("Insert empty row above") },
                        onClick = { menu = false; onInsertRow() },
                    )
                }
                if (canDelete) {
                    DropdownMenuItem(
                        text = { Text("Delete row ${lane + 1}", color = DawColors.Mute) },
                        onClick = { menu = false; onDeleteRow() },
                    )
                }
            }
        }
        // Mute light: a generous tap area around a small round light.
        Box(
            Modifier
                .size(width = GUTTER_W, height = 20.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClickLabel = if (muted) "Unmute row ${lane + 1}" else "Mute row ${lane + 1}", onClick = onToggleMute),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(if (muted) DawColors.Chip else RowOnGreen)
                    .border(1.dp, if (muted) DawColors.Muted.copy(alpha = 0.6f) else RowOnGreen, CircleShape),
            )
        }
    }
}

/** Colour of a playlist row's mute light while the row plays. */
private val RowOnGreen = Color(0xFF3DBE6A)

/** "+" under the row numbers: adds a row at the bottom of the playlist. */
@Composable
private fun AddRowButton(onClick: () -> Unit) {
    Box(
        Modifier
            .padding(top = 4.dp)
            .height(36.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(DawColors.Chip)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text("+", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
    }
}

/**
 * Small floating pill: Follow (the view pages along with the song while it plays) and zoom − / +.
 * [onZoom] gets the factor to multiply the bar width by.
 */
@Composable
private fun ViewControls(vm: DawViewModel, modifier: Modifier, onZoom: (Float) -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(DawColors.Paper.copy(alpha = 0.94f))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val follow = vm.playlistFollow
        Box(
            Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (follow) DawColors.Note else DawColors.Chip)
                .clickable { vm.changePlaylistFollow(!follow) }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Follow",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (follow) DawColors.OnNote else DawColors.Muted,
            )
        }
        val zoomOut = vm.playlistBarDp > DawViewModel.PLAYLIST_BAR_MIN_DP + 0.5f
        val zoomIn = vm.playlistBarDp < DawViewModel.PLAYLIST_BAR_MAX_DP - 0.5f
        StepButton("−", enabled = zoomOut) { onZoom(1f / 1.4f) }
        StepButton("+", enabled = zoomIn) { onZoom(1.4f) }
    }
}

/** Mirrored peak bars across a box, one bar every 2 dp; [from]..[to] picks part of the file. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWave(
    peaks: FloatArray?,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    color: Color,
    normalize: Boolean = true,
    from: Float = 0f,
    to: Float = 1f,
    reverse: Boolean = false,
) {
    if (peaks == null || peaks.isEmpty() || w <= 0f || h <= 0f) return
    val step = 2.dp.toPx()
    val mid = y + h / 2f
    val scale = if (normalize) 1f else 1f / (peaks.maxOrNull()?.coerceAtLeast(0.05f) ?: 1f)
    val n = peaks.size
    var px = 0f
    while (px < w) {
        // The part of the file under this bar (from..to picks the used part; reversed clips read
        // it backwards). Takes the loudest peak in that stretch, so hits are neither dropped when
        // zoomed out nor smeared earlier than where they play when zoomed in.
        val t0 = px / w
        val t1 = minOf(1f, (px + step) / w)
        val a0 = if (reverse) 1f - t1 else t0
        val a1 = if (reverse) 1f - t0 else t1
        val i0 = ((from + (to - from) * a0) * n).toInt().coerceIn(0, n - 1)
        val i1 = ((from + (to - from) * a1) * n).toInt().coerceIn(i0 + 1, n)
        var peak = 0f
        for (i in i0 until i1) if (peaks[i] > peak) peak = peaks[i]
        val a = (peak * scale).coerceIn(0.03f, 1f) * h / 2f
        drawLine(color, Offset(x + px, mid - a), Offset(x + px, mid + a), 1.2.dp.toPx())
        px += step
    }
}
