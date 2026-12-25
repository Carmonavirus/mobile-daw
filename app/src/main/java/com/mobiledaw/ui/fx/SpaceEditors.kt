package com.mobiledaw.ui.fx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.model.DelayFeel
import com.mobiledaw.model.DelayMode
import com.mobiledaw.model.DelayNote
import com.mobiledaw.model.DelayPreset
import com.mobiledaw.model.DelaySettings
import com.mobiledaw.model.ReverbPreset
import com.mobiledaw.model.ReverbSettings
import com.mobiledaw.ui.synth.Choices
import com.mobiledaw.ui.synth.SynthCard
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// Delay and Reverb editors. Every knob has a short line saying what it does, in the words a
// producer would use; double-tap any knob to put it back to its default.

private fun formatMs(ms: Float): String = if (ms >= 1000f) "${"%.2f".format(ms / 1000f)} s" else "${ms.roundToInt()} ms"

private fun formatSeconds(s: Float): String = if (s < 10f) "${"%.1f".format(s)} s" else "${s.roundToInt()} s"

@Composable
private fun Hint(text: String) {
    Spacer(Modifier.height(6.dp))
    Text(text, fontSize = 11.sp, color = DawColors.Muted)
}

@Composable
private fun KnobRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) { content() }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 760.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> PresetCard(presets: List<T>, label: (T) -> String, blurb: (T) -> String, isOn: (T) -> Boolean, onPick: (T) -> Unit) {
    SynthCard(title = "Presets") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            presets.forEach { p -> Pill(label(p), isOn(p)) { onPick(p) } }
        }
        val on = presets.firstOrNull(isOn)
        Hint(if (on != null) blurb(on) else "Your own setting. Tap a preset to start again from it.")
    }
}

// ---- Delay ---------------------------------------------------------------------------------

/** Tape-style Delay: time (synced or free), repeats with filters and drive, wow, ducking. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DelayEditor(bpm: Int, settings: DelaySettings, onChange: (DelaySettings) -> Unit) {
    val s = settings
    Centered {
        PresetCard(DelayPreset.entries, { it.label }, { it.blurb }, { it.settings == s }) { onChange(it.settings) }

        SynthCard(title = "Echoes") {
            EchoView(s, bpm, Modifier.fillMaxWidth().height(90.dp))
            Hint("Each bar is one repeat; left echoes above the line, right below. Watch Feedback, Mode and Offset change it.")
        }

        SynthCard(title = "Time") {
            Choices(listOf("Sync to tempo", "Free (ms)"), if (s.sync) 0 else 1, { onChange(s.copy(sync = it == 0)) })
            Spacer(Modifier.height(8.dp))
            if (s.sync) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    DelayNote.entries.forEach { n -> Pill(n.label, n == s.note) { onChange(s.copy(note = n)) } }
                }
                Spacer(Modifier.height(8.dp))
                Choices(DelayFeel.entries.map { it.label }, s.feel.ordinal, { onChange(s.copy(feel = DelayFeel.entries[it])) })
                Spacer(Modifier.height(8.dp))
            }
            KnobRow {
                if (!s.sync) {
                    FxKnob("Time", s.ms, KnobRange(1f, 2000f, 375f, log = true), ::formatMs, { onChange(s.copy(ms = it.roundToInt().toFloat().coerceAtLeast(1f))) })
                }
                FxKnob(
                    "Offset R",
                    s.offset,
                    KnobRange(-0.5f, 0.5f, 0f, bipolar = true),
                    { if (abs(it) < 0.005f) "Same" else (if (it > 0) "+" else "") + "${(it * 100).roundToInt()}%" },
                    { onChange(s.copy(offset = if (abs(it) < 0.02f) 0f else it)) },
                    enabled = s.mode != DelayMode.MONO,
                )
            }
            Hint(
                "Now ${s.timeLabel(bpm)} = ${formatMs(s.seconds(bpm) * 1000f)} at $bpm BPM. Dotted echoes swing against the beat (the classic vocal echo), " +
                    "triplets roll. Offset R makes the right side a little later or earlier for width.",
            )
        }

        SynthCard(title = "Repeats") {
            KnobRow {
                FxKnob("Feedback", s.feedback, KnobRange(0f, 1f, 0.35f), ::formatPercent, { onChange(s.copy(feedback = it)) })
                FxKnob("Low cut", s.lowCut, KnobRange(20f, 2000f, 150f, log = true), ::formatHz, { onChange(s.copy(lowCut = it)) })
                FxKnob("High cut", s.highCut, KnobRange(500f, 20000f, 6000f, log = true), ::formatHz, { onChange(s.copy(highCut = it)) })
                FxKnob("Drive", s.drive, KnobRange(0f, 1f, 0.15f), ::formatPercent, { onChange(s.copy(drive = it)) })
            }
            Hint(
                "Feedback: how many repeats (it never runs away, even at 100%). The cuts work on every repeat, so the trail gets " +
                    "thinner and darker like tape. Keep Low cut above 150 Hz so echoes don't muddy the bass. Drive warms and rounds the repeats.",
            )
        }

        SynthCard(title = "Character") {
            Choices(DelayMode.entries.map { it.label }, s.mode.ordinal, { onChange(s.copy(mode = DelayMode.entries[it])) })
            Spacer(Modifier.height(8.dp))
            KnobRow {
                FxKnob("Wow", s.wow, KnobRange(0f, 1f, 0.1f), ::formatPercent, { onChange(s.copy(wow = it)) })
                FxKnob("Ducking", s.duck, KnobRange(0f, 1f, 0f), ::formatPercent, { onChange(s.copy(duck = it)) })
                FxKnob("Width", s.width, KnobRange(0f, 1f, 1f), ::formatPercent, { onChange(s.copy(width = it)) }, enabled = s.mode != DelayMode.MONO)
                FxKnob("Mix", s.mix, KnobRange(0f, 1f, 0.25f), ::formatPercent, { onChange(s.copy(mix = it)) })
            }
            Hint(
                "Ping-pong bounces the echoes left and right. Wow is a slow tape wobble. Ducking dips the echoes while the sound plays " +
                    "and lets them bloom in the gaps, so a vocal stays clear. Mix keeps the dry sound at full level up to 50%.",
            )
        }
    }
}

/** Repeats over time: bar height = level, above the line = left, below = right. */
@Composable
private fun EchoView(s: DelaySettings, bpm: Int, modifier: Modifier) {
    val left = s.seconds(bpm)
    val right = (left * (1f + s.offset)).coerceIn(DelaySettings.MIN_SECONDS, DelaySettings.MAX_SECONDS)
    val span = maxOf(left, right) * 8f
    val accent = DawColors.Accent
    val soft = DawColors.AccentSoft
    val line = DawColors.Line
    Canvas(modifier) {
        val w = size.width
        val mid = size.height / 2
        val bar = 3.dp.toPx()
        drawLine(line, Offset(0f, mid), Offset(w, mid), 1.dp.toPx())
        // The dry hit at time 0.
        drawLine(DawColors.InkSoft, Offset(bar, mid), Offset(bar, mid - mid * 0.9f), bar, cap = StrokeCap.Round)
        drawLine(DawColors.InkSoft, Offset(bar, mid), Offset(bar, mid + mid * 0.9f), bar, cap = StrokeCap.Round)
        val wet = minOf(1f, 2f * s.mix).coerceAtLeast(0.15f)
        val fb = s.feedback * 0.98f
        for (n in 1..24) {
            val level = wet * fb.pow(n - 1)
            if (level < 0.01f) break
            // Which side the nth echo is on, and when.
            val sides = when (s.mode) {
                DelayMode.PING_PONG -> listOf(if (n % 2 == 1) 0 else 1)
                else -> listOf(0, 1)
            }
            for (side in sides) {
                val t = if (s.mode == DelayMode.PING_PONG) left * n else (if (side == 0) left else right) * n
                if (t > span) continue
                val x = bar + (w - 2 * bar) * t / span
                val h = mid * 0.9f * level
                val y = if (side == 0) mid - h else mid + h
                drawLine(if (side == 0) accent else soft, Offset(x, mid), Offset(x, y), bar, cap = StrokeCap.Round)
            }
        }
    }
}

// ---- Reverb --------------------------------------------------------------------------------

/** Reverb: presets, a picture of the room's response, and the knobs in three groups. */
@Composable
fun ReverbEditor(settings: ReverbSettings, onChange: (ReverbSettings) -> Unit) {
    val s = settings
    Centered {
        PresetCard(ReverbPreset.entries, { it.label }, { it.blurb }, { it.settings == s }) { onChange(it.settings) }

        SynthCard(title = "Room") {
            DecayView(s, Modifier.fillMaxWidth().height(90.dp))
            Hint("The dry hit, the gap (pre-delay), the first reflections, then the tail fading by 60 dB over the Decay time.")
        }

        SynthCard(title = "Space") {
            KnobRow {
                FxKnob("Pre-delay", s.predelay, KnobRange(0f, 250f, 20f), { "${it.roundToInt()} ms" }, { onChange(s.copy(predelay = it.roundToInt().toFloat())) })
                FxKnob("Size", s.size, KnobRange(0f, 1f, 0.5f), ::formatPercent, { onChange(s.copy(size = it)) })
                FxKnob("Decay", s.decay, KnobRange(0.2f, 20f, 1.8f, log = true), ::formatSeconds, { onChange(s.copy(decay = it)) })
                FxKnob("Diffusion", s.diffusion, KnobRange(0f, 1f, 0.8f), ::formatPercent, { onChange(s.copy(diffusion = it)) })
            }
            Hint(
                "Pre-delay: a gap before the room answers; 10-40 ms keeps a voice upfront and clear. Size: how big the room is. " +
                    "Decay: how long the tail lasts. Diffusion: separate echoes (low) to a smooth wash (high); keep it high on drums.",
            )
        }

        SynthCard(title = "Tone") {
            KnobRow {
                FxKnob("Damping", s.damping, KnobRange(1000f, 20000f, 6000f, log = true), ::formatHz, { onChange(s.copy(damping = it)) })
                FxKnob("Bass decay", s.bass, KnobRange(0.5f, 2f, 1f, log = true), { "x${"%.2f".format(it)}" }, { onChange(s.copy(bass = if (abs(it - 1f) < 0.03f) 1f else it)) })
                FxKnob("Low cut", s.lowCut, KnobRange(20f, 1000f, 200f, log = true), ::formatHz, { onChange(s.copy(lowCut = it)) })
                FxKnob("High cut", s.highCut, KnobRange(1000f, 20000f, 9000f, log = true), ::formatHz, { onChange(s.copy(highCut = it)) })
            }
            Hint(
                "Damping: highs above this fade faster, like soft walls; lower = darker. Bass decay: lows ring longer (warm, above x1) " +
                    "or shorter (tight, below x1). The cuts only touch the reverb: cut lows so it doesn't muddy the mix, cut highs to tame harsh \"s\" sounds.",
            )
        }

        SynthCard(title = "Output") {
            KnobRow {
                FxKnob("Early", s.early, KnobRange(0f, 1f, 0.5f), ::formatPercent, { onChange(s.copy(early = it)) })
                FxKnob("Movement", s.mod, KnobRange(0f, 1f, 0.3f), ::formatPercent, { onChange(s.copy(mod = it)) })
                FxKnob("Width", s.width, KnobRange(0f, 1.5f, 1f), ::formatPercent, { onChange(s.copy(width = it)) })
                FxKnob("Mix", s.mix, KnobRange(0f, 1f, 0.2f), ::formatPercent, { onChange(s.copy(mix = it)) })
            }
            Hint(
                "Early: the first reflections that tell your ear how close the walls are. Movement: a slow shimmer that keeps the tail from " +
                    "ringing. Width: 0 = mono, 100% = natural, more = extra wide. Mix keeps the dry sound at full level up to 50%; on the master, 5-15% is plenty.",
            )
        }
    }
}

/** Energy over time: the dry hit, pre-delay gap, early taps, then the exponential tail. */
@Composable
private fun DecayView(s: ReverbSettings, modifier: Modifier) {
    val accent = DawColors.Accent
    val soft = DawColors.AccentSoft
    val line = DawColors.Line
    val ink = DawColors.InkSoft
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val bottom = h - 2.dp.toPx()
        val span = (s.predelay / 1000f + s.decay * 1.1f).coerceAtLeast(0.5f)
        fun x(t: Float) = 3.dp.toPx() + (w - 6.dp.toPx()) * (t / span)
        drawLine(line, Offset(0f, bottom), Offset(w, bottom), 1.dp.toPx())
        drawLine(ink, Offset(x(0f), bottom), Offset(x(0f), h * 0.05f), 3.dp.toPx(), cap = StrokeCap.Round)
        val pre = s.predelay / 1000f
        val scale = 0.3f + 1.2f * s.size
        val erMs = floatArrayOf(4.3f, 9.7f, 15.1f, 21.7f, 29.3f, 37.9f)
        erMs.forEachIndexed { i, ms ->
            val t = pre + ms * scale / 1000f
            val level = s.early * (0.75f - i * 0.1f)
            if (level > 0.02f) drawLine(soft, Offset(x(t), bottom), Offset(x(t), bottom - (bottom - h * 0.1f) * level), 2.dp.toPx(), cap = StrokeCap.Round)
        }
        // Tail envelope in dB, drawn on a 60 dB scale: a straight line down over the Decay time.
        val path = Path()
        val steps = 80
        val wet = minOf(1f, 2f * s.mix).coerceAtLeast(0.25f) * 0.8f
        for (i in 0..steps) {
            val t = pre + (span - pre) * i / steps
            val db = -60f * (t - pre) / s.decay
            val y = bottom - (bottom - h * 0.1f) * wet * ((db + 60f) / 60f).coerceIn(0f, 1f)
            if (i == 0) path.moveTo(x(t), bottom) else path.lineTo(x(t), y)
        }
        drawPath(path, accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        if (ln(s.bass) > 0.05f || ln(s.bass) < -0.05f) {
            // The bass tail, thinner and fainter: longer or shorter than the mids.
            val bass = Path()
            for (i in 0..steps) {
                val t = pre + (span - pre) * i / steps
                val db = -60f * (t - pre) / (s.decay * s.bass)
                val y = bottom - (bottom - h * 0.1f) * wet * ((db + 60f) / 60f).coerceIn(0f, 1f)
                if (i == 0) bass.moveTo(x(t), bottom) else bass.lineTo(x(t), y)
            }
            drawPath(bass, soft, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}
