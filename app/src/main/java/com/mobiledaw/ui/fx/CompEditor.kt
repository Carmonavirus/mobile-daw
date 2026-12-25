package com.mobiledaw.ui.fx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.DawViewModel
import com.mobiledaw.model.CompPreset
import com.mobiledaw.model.CompSettings
import com.mobiledaw.ui.synth.SynthCard
import com.mobiledaw.ui.theme.DawColors
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Compressor: presets, a live curve with the level going in and a gain reduction meter, then the
 * knobs. Threshold/Ratio/Knee shape the curve; Attack/Release are how fast it reacts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompEditor(
    vm: DawViewModel,
    trackId: Long,
    effectId: Long,
    settings: CompSettings,
    bypassed: Boolean,
    onChange: (CompSettings) -> Unit,
) {
    var gr by remember { mutableFloatStateOf(0f) }
    var level by remember { mutableFloatStateOf(-120f) }
    LaunchedEffect(trackId, effectId) {
        val out = FloatArray(2)
        while (true) {
            vm.readComp(trackId, effectId, out)
            // Fast up, slower down, like a hardware meter, so short peaks stay visible.
            gr = if (out[0] >= gr) out[0] else max(out[0], gr - 1.5f)
            level = if (out[1] >= level) out[1] else max(out[1], level - 3f)
            delay(40)
        }
    }
    val s = settings
    Column {
        SynthCard(title = "Presets") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                CompPreset.entries.forEach { p -> Pill(p.label, p.settings == s) { onChange(p.settings) } }
            }
            val on = CompPreset.entries.firstOrNull { it.settings == s }
            Spacer(Modifier.height(6.dp))
            Text(on?.blurb ?: "Your own setting. Tap a preset to start again from it.", fontSize = 11.sp, color = DawColors.Muted)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 600.dp) {
                Row(
                    Modifier.widthIn(max = 860.dp).align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.weight(1f)) { MeterCard(s, gr, level, bypassed) }
                    Box(Modifier.weight(1f)) { ControlsCard(s, onChange) }
                }
            } else {
                Column {
                    MeterCard(s, gr, level, bypassed)
                    ControlsCard(s, onChange)
                }
            }
        }
    }
}

@Composable
private fun MeterCard(s: CompSettings, gr: Float, level: Float, bypassed: Boolean) {
    SynthCard(title = "Curve") {
        Row(Modifier.fillMaxWidth().heightIn(max = 240.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                CompCurve(s, if (bypassed) -120f else level, Modifier.widthIn(max = 380.dp))
            }
            Spacer(Modifier.width(10.dp))
            GrMeter(if (bypassed) 0f else gr, Modifier.width(30.dp).height(200.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (bypassed) {
                "Turned off."
            } else {
                "The dot is the sound going in. Above the threshold (dashed line) the curve flattens: that's how much it is turned down. " +
                    "GR shows the gain reduction right now; 3 to 6 dB on the loud parts is a usual amount."
            },
            fontSize = 11.sp,
            color = DawColors.Muted,
        )
    }
}

@Composable
private fun ControlsCard(s: CompSettings, onChange: (CompSettings) -> Unit) {
    SynthCard(title = "Controls") {
        KnobRow {
            FxKnob("Threshold", s.threshold, KnobRange(CompSettings.THRESHOLD_MIN, 0f, -18f), ::formatDb, { onChange(s.copy(threshold = snap1(it))) })
            FxKnob("Ratio", s.ratio, KnobRange(1f, CompSettings.RATIO_MAX, 4f, log = true), ::formatRatio, { onChange(s.copy(ratio = snap1(it).coerceAtLeast(1f))) })
            FxKnob("Knee", s.knee, KnobRange(0f, 24f, 6f), ::formatDb, { onChange(s.copy(knee = snap1(it))) })
        }
        Spacer(Modifier.height(8.dp))
        KnobRow {
            FxKnob("Attack", s.attack, KnobRange(0.1f, 100f, 10f, log = true), ::formatTime, { onChange(s.copy(attack = snapMs(it))) })
            FxKnob("Release", s.release, KnobRange(10f, 1000f, 100f, log = true), ::formatTime, { onChange(s.copy(release = snapMs(it))) })
            FxKnob("Makeup", s.makeup, KnobRange(0f, 24f, 0f), ::formatDb, { onChange(s.copy(makeup = snap1(it))) })
        }
        Spacer(Modifier.height(8.dp))
        KnobRow {
            FxKnob("Mix", s.mix, KnobRange(0f, 1f, 1f), ::formatPercent, { onChange(s.copy(mix = (it * 100f).roundToInt() / 100f)) })
            FxKnob(
                "SC low cut",
                if (s.scLowCut < CompSettings.SC_MIN) CompSettings.SC_MIN else s.scLowCut,
                KnobRange(CompSettings.SC_MIN, CompSettings.SC_MAX, CompSettings.SC_MIN, log = true),
                { if (it <= CompSettings.SC_MIN + 0.5f) "Off" else formatHz(it) },
                { onChange(s.copy(scLowCut = if (it <= CompSettings.SC_MIN + 0.5f) 0f else it.roundToInt().toFloat())) },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Peak", !s.rms) { onChange(s.copy(rms = false)) }
            Pill("RMS", s.rms) { onChange(s.copy(rms = true)) }
            Spacer(Modifier.width(8.dp))
            Pill("Auto makeup", s.autoMakeup) { onChange(s.copy(autoMakeup = !s.autoMakeup)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Threshold: where it starts turning down.  Ratio: how hard (4:1 = 4 dB over comes out as 1 dB).  " +
                "Knee: how gently it eases in.  Attack: how fast it grabs a hit (slower keeps the punch).  " +
                "Release: how fast it lets go.  Makeup: level back up; Auto does it for you.  " +
                "Mix: under 100% blends in the dry sound (parallel compression).  " +
                "SC low cut: the bass stops making it pump.  Peak reacts to every hit, RMS to the average (smoother).",
            fontSize = 11.sp,
            color = DawColors.Muted,
        )
    }
}

@Composable
private fun KnobRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) { content() }
}

/** Same static curve as fx::Compressor::gainComputer (gain change in dB, <= 0). */
fun compGain(levelDb: Float, threshold: Float, ratio: Float, knee: Float): Float {
    val slope = 1f / ratio.coerceIn(1f, CompSettings.RATIO_MAX) - 1f
    val over = levelDb - threshold
    if (knee > 0f && 2f * abs(over) <= knee) {
        val d = over + 0.5f * knee
        return slope * d * d / (2f * knee)
    }
    return if (over > 0f) slope * over else 0f
}

private fun autoMakeup(s: CompSettings) = if (s.autoMakeup) -0.5f * compGain(0f, s.threshold, s.ratio, s.knee) else 0f

/** Input dB (across, -60..0) against output dB (up), with the live input level as a dot. */
@Composable
private fun CompCurve(s: CompSettings, level: Float, modifier: Modifier = Modifier) {
    val lo = -60f
    Canvas(modifier.fillMaxWidth().aspectRatio(1.25f, matchHeightConstraintsFirst = true)) {
        val w = size.width
        val h = size.height
        fun px(db: Float) = (db - lo) / -lo * w
        fun py(db: Float) = (1f - (db.coerceIn(lo, 6f) - lo) / (6f - lo)) * h
        val thin = 1.dp.toPx()
        for (g in -48..0 step 12) {
            drawLine(DawColors.Line, Offset(px(g.toFloat()), 0f), Offset(px(g.toFloat()), h), thin)
            drawLine(DawColors.Line, Offset(0f, py(g.toFloat())), Offset(w, py(g.toFloat())), thin)
        }
        drawLine(DawColors.LineStrong, Offset(px(lo), py(lo)), Offset(px(0f), py(0f)), thin)
        val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
        drawLine(DawColors.AccentSoft, Offset(px(s.threshold), 0f), Offset(px(s.threshold), h), thin * 1.5f, pathEffect = dash)
        val makeup = s.makeup + autoMakeup(s)
        fun out(x: Float) = x + compGain(x, s.threshold, s.ratio, s.knee) + makeup
        val path = Path()
        val steps = 120
        for (i in 0..steps) {
            val x = lo + -lo * i / steps
            if (i == 0) path.moveTo(px(x), py(out(x))) else path.lineTo(px(x), py(out(x)))
        }
        drawPath(path, DawColors.Accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        if (level > lo) {
            val x = level.coerceAtMost(0f)
            drawCircle(DawColors.Ink, radius = 5.dp.toPx(), center = Offset(px(x), py(out(x))))
        }
    }
}

/** Gain reduction bar, 0 at the top growing down to 24 dB. */
@Composable
private fun GrMeter(gr: Float, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("GR", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DawColors.InkSoft)
        Canvas(Modifier.width(14.dp).weight(1f).fillMaxHeight()) {
            val r = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
            drawRoundRect(DawColors.Line, cornerRadius = r)
            val frac = (gr / 24f).coerceIn(0f, 1f)
            if (frac > 0f) drawRoundRect(DawColors.Accent, size = Size(size.width, size.height * frac), cornerRadius = r)
        }
        Text(if (gr < 0.05f) "0" else "-${"%.1f".format(gr)}", fontSize = 10.sp, color = DawColors.Muted, maxLines = 1)
    }
}

private fun snap1(v: Float): Float = (v * 10f).roundToInt() / 10f

private fun snapMs(v: Float): Float = if (v < 10f) (v * 10f).roundToInt() / 10f else v.roundToInt().toFloat()

private fun formatRatio(r: Float): String = if (r >= CompSettings.RATIO_MAX - 0.05f) "20:1" else "${"%.1f".format(r)}:1"

private fun formatTime(ms: Float): String = when {
    ms >= 1000f -> "${"%.2f".format(ms / 1000f)} s"
    ms < 10f -> "${"%.1f".format(ms)} ms"
    else -> "${ms.roundToInt()} ms"
}
