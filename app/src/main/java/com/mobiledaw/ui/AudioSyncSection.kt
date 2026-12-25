package com.mobiledaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.DawViewModel
import com.mobiledaw.audio.VisualDelay
import com.mobiledaw.model.LatencyTestTune as TestTune
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.roundToInt

/**
 * Settings → Audio sync: delays the playhead, step lights and meters so they match what you hear
 * (Bluetooth earbuds lag the screen). Auto follows the delay the device reports; the slider
 * fine-tunes it. Both are remembered for each output (speaker, wired, each pair of earbuds).
 */
@Composable
fun AudioSyncSection(vm: DawViewModel) {
    val device = vm.outputDevice
    Text("Playing through", fontSize = 12.sp, color = DawColors.Muted)
    Text(device.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
    val measured = vm.measuredLatencyMs
    Text(
        if (measured != null) "Measured delay: $measured ms" else "No delay reported for this output yet, so a typical one is used.",
        fontSize = 12.sp,
        color = DawColors.Muted,
    )
    Spacer(Modifier.height(12.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Auto", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
            Text(
                "Delay the playhead and step lights by the measured delay, so they match what you hear.",
                fontSize = 12.sp,
                color = DawColors.Muted,
            )
        }
        Switch(
            checked = vm.latencyAuto,
            onCheckedChange = vm::changeLatencyAuto,
            colors = SwitchDefaults.colors(checkedTrackColor = DawColors.Note, checkedThumbColor = DawColors.OnNote),
        )
    }
    Spacer(Modifier.height(12.dp))

    val auto = vm.latencyAuto
    val min = if (auto) DawViewModel.LATENCY_OFFSET_MIN else 0
    val max = if (auto) DawViewModel.LATENCY_OFFSET_MAX else VisualDelay.MAX_DELAY_MS
    val offset = vm.latencyOffsetMs
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (auto) "Fine-tune" else "Screen delay", fontSize = 14.sp, color = DawColors.Ink, modifier = Modifier.weight(1f))
        Text(if (auto && offset > 0) "+$offset ms" else "$offset ms", fontSize = 13.sp, color = DawColors.InkSoft)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton("−") { vm.changeLatencyOffset(offset - 5) }
        Slider(
            value = offset.toFloat(),
            onValueChange = { v ->
                val ms = v.roundToInt()
                // Sticks to 0 when close, so "no extra" is easy to find.
                vm.changeLatencyOffset(if (auto && kotlin.math.abs(ms) < (max - min) / 60) 0 else ms)
            },
            valueRange = min.toFloat()..max.toFloat(),
            colors = inkSliderColors(),
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
        )
        StepButton("+") { vm.changeLatencyOffset(offset + 5) }
    }
    Text(
        "Screen runs ${vm.uiDelayMs} ms behind the engine" +
            (if (vm.latencyEstimated) " (estimate)" else "") +
            ". If the playhead is still early, slide right; if it's late, slide left. Saved for ${device.label}.",
        fontSize = 12.sp,
        color = DawColors.Muted,
    )
    Spacer(Modifier.height(12.dp))
    LatencyTestTune(vm)
    Spacer(Modifier.height(16.dp))

    // Recording timing: extra nudge for new takes on this output.
    val rec = vm.recordTimingMs
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Recording timing", fontSize = 14.sp, color = DawColors.Ink, modifier = Modifier.weight(1f))
        Text(
            when {
                rec == 0 -> "automatic"
                rec > 0 -> "$rec ms later"
                else -> "${-rec} ms earlier"
            },
            fontSize = 13.sp,
            color = DawColors.InkSoft,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton("−") { vm.changeRecordTiming(rec - 5) }
        Slider(
            value = rec.toFloat(),
            onValueChange = { v ->
                val ms = v.roundToInt()
                vm.changeRecordTiming(if (kotlin.math.abs(ms) < 10) 0 else ms)
            },
            valueRange = -DawViewModel.RECORD_TIMING_RANGE.toFloat()..DawViewModel.RECORD_TIMING_RANGE.toFloat(),
            colors = inkSliderColors(),
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
        )
        StepButton("+") { vm.changeRecordTiming(rec + 5) }
    }
    Text(
        "New takes are lined up with what you heard automatically. If your voice still lands early " +
            "or late on ${device.label}, move this (or tap a take on the playlist, fix its Timing by ear, " +
            "and tap Use for new takes).",
        fontSize = 12.sp,
        color = DawColors.Muted,
    )
}

/**
 * Test tune: random notes loop through the preview slot while a small piano roll lights each note
 * up [DawViewModel.uiDelayMs] after it was played, the same way the real playhead is delayed. When
 * the lights and the sound land together, the delay is right for these earbuds.
 */
@Composable
private fun LatencyTestTune(vm: DawViewModel) {
    val test = vm.latencyTest
    DisposableEffect(Unit) { onDispose { vm.stopLatencyTest() } }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Test tune", fontSize = 14.sp, color = DawColors.Ink)
            Text(
                "Random notes on a loop. Watch each note light up as you hear it: if the light comes " +
                    "before the sound, slide right; if it comes after, slide left.",
                fontSize = 12.sp,
                color = DawColors.Muted,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (test != null) {
            Pill("New notes", active = false) { vm.startLatencyTest(fresh = true) }
            Spacer(Modifier.width(6.dp))
        }
        Pill(if (test != null) "Stop" else "Play", active = test != null) {
            if (test != null) vm.stopLatencyTest() else vm.startLatencyTest(fresh = true)
        }
    }
    if (test == null) return
    Spacer(Modifier.height(8.dp))

    // Where in the loop you are hearing now, in ms (-1 before the first loop is heard).
    var heardMs by remember(test) { mutableFloatStateOf(-1f) }
    LaunchedEffect(test) {
        val loop = TestTune.LOOP_MS
        while (true) {
            withFrameMillis { }
            val heard = android.os.SystemClock.uptimeMillis() - vm.uiDelayMs
            val base = if (heard >= test.loopStartedAt) test.loopStartedAt else test.previousLoopAt
            heardMs = if (base <= 0L || heard < base) -1f else ((heard - base) % loop).toFloat()
        }
    }

    val noteColor = DawColors.Note
    val lit = DawColors.Accent
    val grid = DawColors.Line
    val gridStrong = DawColors.LineStrong
    val bg = DawColors.Card
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(110.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, DawColors.Line, RoundedCornerShape(10.dp)),
    ) {
        val stepW = size.width / TestTune.STEPS
        val rows = TestTune.PITCHES.size
        val rowH = size.height / rows
        for (s in 0..TestTune.STEPS step 4) {
            drawLine(if (s % 16 == 0) gridStrong else grid, Offset(s * stepW, 0f), Offset(s * stepW, size.height), 1f)
        }
        val pos = heardMs
        for (n in test.notes) {
            val row = rows - 1 - TestTune.PITCHES.indexOf(n.pitch)
            val startMs = n.start * TestTune.STEP_MS
            val endMs = (n.start + n.length) * TestTune.STEP_MS
            val on = pos >= startMs && pos < endMs
            // A bright flash for the first moment of the note: that's the bit to match by ear.
            val flash = on && pos - startMs < 90
            val pad = rowH * 0.12f
            drawRoundRect(
                color = when {
                    flash -> lit
                    on -> lit.copy(alpha = 0.75f)
                    else -> noteColor.copy(alpha = 0.35f)
                },
                topLeft = Offset(n.start * stepW + 1f, row * rowH + pad),
                size = Size(n.length * stepW - 2f, rowH - 2 * pad),
                cornerRadius = CornerRadius(rowH * 0.3f),
            )
        }
        if (pos >= 0f) {
            val x = pos / TestTune.LOOP_MS * size.width
            drawLine(lit, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }
}

@Composable
private fun Pill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) DawColors.Note else DawColors.Chip)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 13.sp, color = if (active) DawColors.OnNote else DawColors.Ink) }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(DawColors.Card)
            .border(1.dp, DawColors.Line, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 18.sp, color = DawColors.Ink) }
}
