package com.mobiledaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.DawViewModel
import com.mobiledaw.model.ChopGen
import com.mobiledaw.model.ChopGroup
import com.mobiledaw.model.Instrument
import com.mobiledaw.model.isChopped
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.roundToInt

private val CHOP_AUDIO_TYPES = arrayOf("audio/*", "application/ogg")

/**
 * Chop panel: sits under the piano roll while open, like the Chords panel. Load a sample, pick how
 * it's cut and how long the pattern is, then Generate: random chops land in the roll above, one
 * phrase per repeat group. Keep leaves them; Cancel puts back what was there.
 */
@Composable
fun ChopPanel(vm: DawViewModel, modifier: Modifier = Modifier) {
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.loadChopSample(uri) }
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DawColors.Card)
            .border(1.dp, DawColors.Line, shape)
            .padding(top = 10.dp, bottom = 6.dp),
    ) {
        val session = vm.chopGen
        val channel = vm.chopChannel
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Chop", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                Text(
                    if (session != null && channel != null) "${channel.name} · ${vm.chopSlices} chops" else "Sample slicer + pattern generator",
                    fontSize = 11.sp,
                    color = DawColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (session != null) {
                PillButton("Cancel", filled = false) { vm.closeChopGen(keep = false) }
                Spacer(Modifier.width(8.dp))
                PillButton("Keep", filled = true) { vm.closeChopGen(keep = true) }
            } else {
                PillButton("Close", filled = false) { vm.closeChopGen(keep = true) }
            }
        }

        if (session == null || channel == null) {
            ChopStart(vm) { picker.launch(CHOP_AUDIO_TYPES) }
            return@Column
        }

        val settings = vm.chopSettings
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            // The sample, cut into its chops.
            val bpm = channel.chopBpm.takeIf { it > 0f } ?: vm.project.bpm.toFloat()
            val regionBars = vm.chopRegionBars(bpm)
            ChopWave(
                peaks = session.peaks,
                edges = channel.slices,
                regionStart = session.regionStart,
                regionSpan = session.regionEnd - session.regionStart,
                barFrac = if (session.seconds > 0f) (240f / bpm) / session.seconds else 1f,
                regionBars = regionBars,
                selStart = session.selStart,
                selBars = session.selBars,
                minBars = vm.chopMinSelBars(),
                maxBars = vm.chopMaxSelBars(),
                onChange = vm::setChopSelection,
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 16.dp, top = 6.dp),
            )
            Text(
                (if (session.selBars == 1) "Bar ${session.selStart + 1}" else "Bars ${session.selStart + 1}–${session.selStart + session.selBars}") +
                    " of $regionBars chopped · drag to move, drag the edges to resize (up to ${vm.chopMaxSelBars()} bars)",
                fontSize = 11.sp,
                color = DawColors.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            // Hand off to the piano roll, Fruity Slicer / Serato style.
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(DawColors.Chip)
                    .border(1.dp, DawColors.Line, RoundedCornerShape(50))
                    .clickable { vm.editChopsInPianoRoll() }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("✎  Edit chops in the piano roll", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
            }

            // Generate + play.
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayButton(vm.playing, vm::toggleChopPlay, diameter = 40.dp)
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(DawColors.Note)
                        .clickable { vm.generateChops() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("↻  Generate", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.OnNote)
                }
            }

            // Tidy ↔ Wild.
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Slider(
                    value = settings.chaos,
                    onValueChange = { v -> vm.changeChopSettings { it.copy(chaos = v) } },
                    colors = inkSliderColors(),
                    modifier = Modifier.height(30.dp),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text("Tidy (in order)", fontSize = 11.sp, color = DawColors.Muted, modifier = Modifier.weight(1f))
                    Text("Wild", fontSize = 11.sp, color = DawColors.Muted)
                }
            }

            // One card per repeat group (hold and drag one to reorder).
            var dragIndex by remember { mutableIntStateOf(-1) }
            var dragOffset by remember { mutableFloatStateOf(0f) }
            val stepPx = with(LocalDensity.current) { (128.dp + 8.dp).toPx() }
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val count = session.groups.size
                val groupCount by rememberUpdatedState(count)
                val target = if (dragIndex < 0) -1 else (dragIndex + (dragOffset / stepPx).roundToInt()).coerceIn(0, count - 1)
                session.groups.forEachIndexed { i, group ->
                    val bars = ChopGen.groupBarRange(settings, i)
                    val index by rememberUpdatedState(i)
                    // Hold a card, then drag it sideways to move that group's chops to another spot.
                    val dragging = i == dragIndex
                    val dragMod = Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            if (dragging) {
                                translationX = dragOffset
                                scaleX = 1.05f
                                scaleY = 1.05f
                                alpha = 0.92f
                            }
                        }
                        .then(
                            if (!dragging && i == target && target != dragIndex) {
                                Modifier.border(2.dp, DawColors.Accent, RoundedCornerShape(16.dp))
                            } else {
                                Modifier
                            },
                        )
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragIndex = index; dragOffset = 0f },
                                onDrag = { change, amount -> change.consume(); dragOffset += amount.x },
                                onDragEnd = {
                                    val from = dragIndex
                                    val to = (from + (dragOffset / stepPx).roundToInt()).coerceIn(0, groupCount - 1)
                                    dragIndex = -1
                                    dragOffset = 0f
                                    if (from >= 0 && to != from) vm.moveChopGroup(from, to)
                                },
                                onDragCancel = { dragIndex = -1; dragOffset = 0f },
                            )
                        }
                    GroupCard(
                        modifier = dragMod,
                        title = if (bars.first == bars.last) "Bar ${bars.first}" else "Bars ${bars.first}–${bars.last}",
                        bars = (bars.last - bars.first + 1) / maxOf(1, ChopGen.phraseTicks(settings.chopTicks) / com.mobiledaw.model.TICKS_PER_BAR),
                        group = group,
                        slices = vm.chopSlices,
                        onTap = { vm.playChopGroup(i) },
                        onLock = { vm.toggleChopLock(i) },
                        onReroll = { vm.rerollChopGroup(i) },
                        onOctave = { d -> vm.shiftChopOctave(i, d) },
                    )
                }
            }

            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    SettingLabel("Chop by")
                    Segmented(ChopGen.CHOP_SIZES, settings.chopTicks, { t -> vm.changeChopSettings { it.copy(chopTicks = t) } })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    SettingLabel("Length")
                    Segmented(ChopGen.PATTERN_BARS.map { it to "$it bars" }, settings.patternBars, { b -> vm.changeChopSettings { it.copy(patternBars = b) } })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    SettingLabel("Each chop plays")
                    val cells = ChopGen.cellsPerPhrase(settings)
                    Segmented(
                        ChopGen.HIT_REPEATS.filter { it <= cells }.map { it to "×$it" },
                        settings.hitRepeat,
                        { h -> vm.changeChopSettings { it.copy(hitRepeat = h) } },
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    SettingLabel("Repeat the bar for")
                    val phraseBars = ChopGen.phraseTicks(settings.chopTicks) / com.mobiledaw.model.TICKS_PER_BAR
                    Segmented(
                        ChopGen.GROUP_BARS.filter { it in phraseBars..settings.patternBars }.map { it to if (it == 1) "1 bar" else "$it bars" },
                        settings.groupBars,
                        { b -> vm.changeChopSettings { it.copy(groupBars = b) } },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingLabel("Sample tempo")
                    val bpm = channel.chopBpm.roundToInt()
                    NumberStepper(bpm, ChopGen.MIN_BPM, ChopGen.MAX_BPM) { n -> vm.changeChopBpm(n.toFloat()) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // A second channel from this same sample (this one stays as it is).
                    DawChip("+ New channel from this sample", selected = false, dotColor = DawColors.Note) { vm.chopToNewChannel() }
                    DawChip("New sample", selected = false, dotColor = null) { picker.launch(CHOP_AUDIO_TYPES) }
                }
                Text(
                    "The chops on a card are one bar; every bar in that group plays them again, and the next group gets new ones. Tap a group to hear it, hold and drag it to move it, lock the ones you like, " +
                        "move a group up or down an octave with ▴ ▾. Set the sample tempo so the lines on the wave fall on its beats.",
                    fontSize = 11.sp,
                    color = DawColors.Muted,
                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                )
            }
        }
    }
}

/** Before a sample is loaded: load one, or chop the sampler channel that's selected. */
@Composable
private fun ChopStart(vm: DawViewModel, onLoad: () -> Unit) {
    val selected = vm.selectedChannel?.takeIf { it.instrument == Instrument.SAMPLE && it.sample != null }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Load a loop or a song snippet. It's cut on the beat into chops, then Generate writes a pattern of random chops you can play, edit and keep.",
            fontSize = 12.sp,
            color = DawColors.Muted,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(50))
                .background(DawColors.Note)
                .clickable(enabled = !vm.importingAudio, onClick = onLoad),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (vm.importingAudio) "Loading…" else "Load a sample", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.OnNote)
        }
        if (selected != null && !selected.isChopped) {
            DawChip("Chop “${selected.name}”", selected = false, dotColor = DawColors.Note) { vm.chopSelectedChannel() }
        }
        // Chop channels already in the project: open one to keep editing it, with its settings.
        val existing = vm.chopChannels
        if (existing.isNotEmpty()) {
            Text("Or keep editing:", fontSize = 11.sp, color = DawColors.Muted)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                existing.forEach { ch -> DawChip(ch.name, selected = false, dotColor = DawColors.Note) { vm.openExistingChop(ch) } }
            }
        }
        vm.audioImportMessage?.let { Text(it, fontSize = 11.sp, color = DawColors.Muted) }
    }
}

/**
 * The sample's waveform. The bright part is the selection that gets chopped (with a line at each
 * chop); the rest is dimmed. Drag the selection to move it, drag its edges to resize it, or tap
 * somewhere else to move it there. Everything snaps to whole bars of the sample.
 */
@Composable
private fun ChopWave(
    peaks: List<Float>,
    edges: List<Float>,
    regionStart: Float,
    regionSpan: Float,
    /** Width of one bar as a fraction of the waveform. */
    barFrac: Float,
    regionBars: Int,
    selStart: Int,
    selBars: Int,
    minBars: Int,
    maxBars: Int,
    onChange: (start: Int, bars: Int) -> Unit,
    modifier: Modifier,
) {
    val ink = DawColors.Note
    val line = DawColors.InkSoft
    val bg = DawColors.Paper
    val accent = DawColors.Accent
    val sel by rememberUpdatedState(selStart to selBars)
    val limits by rememberUpdatedState(Triple(regionBars, minBars, maxBars))
    val frac by rememberUpdatedState(barFrac)
    val change by rememberUpdatedState(onChange)
    val handlePx = with(LocalDensity.current) { 18.dp.toPx() }
    Canvas(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val barPx = size.width * frac
                    if (barPx <= 0f) return@detectTapGestures
                    val (start, bars) = sel
                    val tapped = (pos.x / barPx).toInt()
                    if (tapped !in start until start + bars) {
                        change(tapped.coerceIn(0, maxOf(0, limits.first - bars)), bars)
                    }
                }
            }
            .pointerInput(Unit) {
                // 0 = move, 1 = left edge, 2 = right edge
                var mode = 0
                var startSel = 0 to 0
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        val barPx = size.width * frac
                        val (start, bars) = sel
                        val left = start * barPx
                        val right = (start + bars) * barPx
                        mode = when {
                            kotlin.math.abs(pos.x - right) <= handlePx -> 2
                            kotlin.math.abs(pos.x - left) <= handlePx -> 1
                            else -> 0
                        }
                        startSel = sel
                        dx = 0f
                    },
                    onHorizontalDrag = { change0, amount ->
                        change0.consume()
                        val barPx = size.width * frac
                        if (barPx <= 0f) return@detectHorizontalDragGestures
                        dx += amount
                        val steps = (dx / barPx).roundToInt()
                        val (regionBars0, min, max) = limits
                        val (s0, b0) = startSel
                        when (mode) {
                            0 -> change((s0 + steps).coerceIn(0, maxOf(0, regionBars0 - b0)), b0)
                            2 -> change(s0, (b0 + steps).coerceIn(min, minOf(max, maxOf(min, regionBars0 - s0))))
                            else -> {
                                val end = s0 + b0
                                val newStart = (s0 + steps).coerceIn(maxOf(0, end - max), maxOf(0, end - min))
                                change(newStart, end - newStart)
                            }
                        }
                    },
                )
            },
    ) {
        drawRect(bg)
        val x0 = (selStart * barFrac * size.width).coerceIn(0f, size.width)
        val x1 = ((selStart + selBars) * barFrac * size.width).coerceIn(x0, size.width)
        drawRect(accent.copy(alpha = 0.12f), Offset(x0, 0f), Size(x1 - x0, size.height))
        if (peaks.isNotEmpty()) {
            val w = size.width / peaks.size
            val mid = size.height / 2f
            peaks.forEachIndexed { i, p ->
                val h = (p * (size.height - 6f)).coerceAtLeast(1f)
                val x = i * w
                val inSel = x + w / 2f in x0..x1
                drawRect(ink.copy(alpha = if (inSel) 0.7f else 0.2f), Offset(x, mid - h / 2f), Size(maxOf(1f, w - 0.5f), h))
            }
        }
        // Bar ticks along the bottom, when bars aren't too narrow to see.
        val barPx = barFrac * size.width
        if (barPx >= 4.dp.toPx()) {
            var b = 1
            while (b * barPx < size.width) {
                drawLine(line.copy(alpha = 0.35f), Offset(b * barPx, size.height - 5.dp.toPx()), Offset(b * barPx, size.height), 1f)
                b++
            }
        }
        // Chop lines inside the selection.
        if (regionSpan > 0f) {
            edges.forEachIndexed { i, e ->
                if (i == 0 || i == edges.lastIndex) return@forEachIndexed
                val x = (e - regionStart) / regionSpan * size.width
                drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            }
        }
        // Selection edges, with grips.
        val stroke = 2.dp.toPx()
        drawRoundRect(accent, Offset(x0, 0f), Size(x1 - x0, size.height), CornerRadius(4.dp.toPx()), style = Stroke(stroke))
        val gripH = size.height * 0.45f
        val gripW = 4.dp.toPx()
        for (x in listOf(x0, x1)) {
            drawRoundRect(accent, Offset(x - gripW / 2f, (size.height - gripH) / 2f), Size(gripW, gripH), CornerRadius(gripW / 2f))
        }
    }
}

@Composable
private fun GroupCard(
    modifier: Modifier = Modifier,
    title: String,
    /** How many times the group's one-bar phrase plays (its bars). */
    bars: Int,
    group: ChopGroup,
    slices: Int,
    onTap: () -> Unit,
    onLock: () -> Unit,
    onReroll: () -> Unit,
    onOctave: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val locked = group.locked
    Column(
        modifier
            .width(128.dp)
            .clip(shape)
            .background(if (locked) DawColors.ChipActive else DawColors.Paper)
            .border(if (locked) 1.5.dp else 1.dp, if (locked) DawColors.Ink else DawColors.Line, shape)
            .clickable(onClick = onTap)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SmallButton(onLock) { Text(if (locked) "●" else "○", fontSize = 12.sp, color = if (locked) DawColors.Ink else DawColors.Muted) }
            Spacer(Modifier.weight(1f))
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink, maxLines = 1)
            Spacer(Modifier.weight(1f))
            SmallButton(onReroll) { Text("↻", fontSize = 15.sp, color = DawColors.InkSoft) }
        }
        // The chops of one bar; every bar of the group plays these same chops.
        Text(
            if (bars > 1) "Repeats ×$bars" else "Plays once",
            fontSize = 10.sp,
            color = DawColors.Muted,
            maxLines = 1,
        )
        Text(
            group.cells.joinToString(" ") { "${it + 1}" },
            fontSize = 11.sp,
            color = DawColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        CellsGlyph(group.cells, slices, Modifier.padding(vertical = 6.dp).size(width = 108.dp, height = 34.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SmallButton({ onOctave(-1) }) { Text("▾", fontSize = 15.sp, color = DawColors.InkSoft) }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    group.octave == 0 -> "Octave 0"
                    group.octave > 0 -> "Octave +${group.octave}"
                    else -> "Octave ${group.octave}"
                },
                fontSize = 11.sp,
                color = if (group.octave == 0) DawColors.Muted else DawColors.Ink,
            )
            Spacer(Modifier.weight(1f))
            SmallButton({ onOctave(1) }) { Text("▴", fontSize = 15.sp, color = DawColors.InkSoft) }
        }
    }
}

/** The phrase's chops as little bars, higher for later chops in the sample. */
@Composable
private fun CellsGlyph(cells: List<Int>, slices: Int, modifier: Modifier) {
    val ink = DawColors.Note
    Canvas(modifier) {
        if (cells.isEmpty()) return@Canvas
        val barH = 4.dp.toPx()
        val w = size.width / cells.size
        cells.forEachIndexed { k, c ->
            val y = size.height - barH - (c.toFloat() / maxOf(1, slices - 1)) * (size.height - barH)
            drawRoundRect(ink, Offset(k * w + 1f, y), Size((w - 2f).coerceAtLeast(2f), barH), CornerRadius(barH / 2f))
        }
        drawRect(ink.copy(alpha = 0.08f), style = Stroke(1f))
    }
}

@Composable
private fun SmallButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(26.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }
}
