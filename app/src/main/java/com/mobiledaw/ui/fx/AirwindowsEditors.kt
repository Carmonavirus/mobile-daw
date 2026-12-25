package com.mobiledaw.ui.fx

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.model.ConsoleSettings
import com.mobiledaw.model.ConsoleVoice
import com.mobiledaw.model.TapePreset
import com.mobiledaw.model.TapeSettings
import com.mobiledaw.ui.synth.SynthCard
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

// Editors for the effects ported from Airwindows (Chris Johnson, MIT licence):
// Tape (ToTape6) and Console (Channel9). Knobs and ranges follow the original plugins.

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

@Composable
private fun Credit(plugin: String) {
    Hint("Based on Airwindows $plugin by Chris Johnson (MIT licence).")
}

/** dB knobs land on 0.1 dB and stick to 0 near the middle. */
private fun snapDb(db: Float): Float = if (abs(db) < 0.25f) 0f else (db * 10f).roundToInt() / 10f

private fun snapPct(v: Float): Float = (v * 100f).roundToInt() / 100f

// ---- Tape ----------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TapeEditor(settings: TapeSettings, onChange: (TapeSettings) -> Unit) {
    val s = settings
    Centered {
        SynthCard(title = "Presets") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                TapePreset.entries.forEach { p -> Pill(p.label, p.settings == s) { onChange(p.settings) } }
            }
            val on = TapePreset.entries.firstOrNull { it.settings == s }
            Hint(on?.blurb ?: "Your own setting. Tap a preset to start again from it.")
        }
        SynthCard(title = "Tape") {
            KnobRow {
                FxKnob("Input", s.input, KnobRange(-12f, 12f, 0f, bipolar = true), ::formatDb, { onChange(s.copy(input = snapDb(it))) })
                FxKnob("Soften", s.soften, KnobRange(0f, 1f, 0.5f), ::formatPercent, { onChange(s.copy(soften = snapPct(it))) })
                FxKnob("Head bump", s.headBump, KnobRange(0f, 1f, 0.3f), ::formatPercent, { onChange(s.copy(headBump = snapPct(it))) })
            }
            Spacer(Modifier.height(8.dp))
            KnobRow {
                FxKnob("Flutter", s.flutter, KnobRange(0f, 1f, 0.5f), ::formatPercent, { onChange(s.copy(flutter = snapPct(it))) })
                FxKnob("Output", s.output, KnobRange(-12f, 12f, -4f, bipolar = true), ::formatDb, { onChange(s.copy(output = snapDb(it))) })
                FxKnob("Mix", s.mix, KnobRange(0f, 1f, 1f), ::formatPercent, { onChange(s.copy(mix = snapPct(it))) })
            }
            Hint(
                "Input: how hard you hit the tape (more = thicker, more saturated). Soften: rounds off harsh highs. " +
                    "Head bump: the low-end lift of a tape head. Flutter: the pitch wobble of the tape moving. " +
                    "Output: level out (tape adds about 4 dB, so -4 dB matches bypass). Mix: blend with the dry sound.",
            )
            Credit("ToTape6")
        }
    }
}

// ---- Console -------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleEditor(settings: ConsoleSettings, onChange: (ConsoleSettings) -> Unit) {
    val s = settings
    Centered {
        SynthCard(title = "Desk") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                ConsoleVoice.entries.forEach { v -> Pill(v.label, v == s.voice) { onChange(s.copy(voice = v)) } }
            }
            Hint(s.voice.blurb)
        }
        SynthCard(title = "Console") {
            KnobRow {
                FxKnob("Drive", s.drive, KnobRange(0f, 1f, 0.25f), { "${(it * 200).roundToInt()}%" }, { onChange(s.copy(drive = snapPct(it))) })
                FxKnob(
                    "Output",
                    s.output,
                    KnobRange(0f, 1f, 1f),
                    { if (it <= 0.001f) "-inf dB" else formatDb(20f * log10(it)) },
                    { onChange(s.copy(output = snapPct(it))) },
                )
            }
            Hint(
                "Put it on every channel and bus, like the strips of a real desk. The desk picks the character; " +
                    "Drive pushes the circuits (up to 100% it fades in the saturation, past it gets fatter). Output trims the level.",
            )
            Credit("Channel9")
        }
    }
}
