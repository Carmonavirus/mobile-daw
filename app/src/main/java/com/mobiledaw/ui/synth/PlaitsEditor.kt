package com.mobiledaw.ui.synth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mobiledaw.DawViewModel
import com.mobiledaw.model.Instrument
import com.mobiledaw.model.PlaitsModel
import com.mobiledaw.model.PlaitsPatch
import com.mobiledaw.ui.TextAction
import com.mobiledaw.ui.dialogBarsPadding
import com.mobiledaw.ui.fullScreenDialogProperties
import com.mobiledaw.ui.fx.FxKnob
import com.mobiledaw.ui.fx.KnobRange
import com.mobiledaw.ui.fx.Pill
import com.mobiledaw.ui.fx.formatPercent
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * The Plaits synth screen for a Macro channel: pick one of Plaits' synthesis models and play with
 * its three macro knobs (Harmonics, Timbre, Morph), plus the voice's decay, low-pass-gate colour
 * and level. Starts from the channel's preset; "Back to preset" drops the edits.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaitsEditor(vm: DawViewModel, channelId: Long) {
    val channel = vm.project.channels.firstOrNull { it.id == channelId }
    if (channel == null || channel.instrument != Instrument.MACRO) {
        LaunchedEffect(Unit) { vm.closePlaits() }
        return
    }
    val patch = vm.plaitsPatchOf(channel)
    val model = patch.engine
    val set: (PlaitsPatch) -> Unit = { vm.setPlaits(channelId, it) }
    val presetName = vm.sounds.macroPresets.getOrNull(channel.variant)?.name

    Dialog(onDismissRequest = vm::closePlaits, properties = fullScreenDialogProperties()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(DawColors.Paper)
                .dialogBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(channel.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Plaits synth", fontSize = 12.sp, color = DawColors.Muted)
                }
                TextAction("Done", strong = true, onClick = vm::closePlaits)
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = 760.dp)) {
                        SynthCard(title = "Sound") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    (presetName ?: "Preset") + if (channel.plaits != null) " (edited)" else "",
                                    fontSize = 14.sp,
                                    color = DawColors.Ink,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (channel.plaits != null) TextAction("Back to preset") { vm.setPlaits(channelId, null) }
                            }
                            Hint("Pick another preset with ⇄ Change in the channel's settings; your edits here start from it.")
                        }
                        SynthCard(title = "Model") {
                            PlaitsModel.entries.groupBy { it.group }.forEach { (group, models) ->
                                Text(group.uppercase(), fontSize = 10.sp, letterSpacing = 2.sp, color = DawColors.Muted)
                                Spacer(Modifier.height(4.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    models.forEach { m -> Pill(m.label, m == model) { set(patch.copy(model = m.ordinal)) } }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                        SynthCard(title = model.label) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                                FxKnob("Harmonics", patch.harmonics, KnobRange(0f, 1f, 0.5f), ::formatPercent, { set(patch.copy(harmonics = snap(it))) })
                                FxKnob("Timbre", patch.timbre, KnobRange(0f, 1f, 0.5f), ::formatPercent, { set(patch.copy(timbre = snap(it))) })
                                FxKnob("Morph", patch.morph, KnobRange(0f, 1f, 0.5f), ::formatPercent, { set(patch.copy(morph = snap(it))) })
                            }
                            Hint("Harmonics: ${model.harmonics}.  Timbre: ${model.timbre}.  Morph: ${model.morph}.")
                            Spacer(Modifier.height(8.dp))
                            Switch("Second output: ${model.aux.lowercase()}", patch.aux) { set(patch.copy(aux = it)) }
                        }
                        SynthCard(title = "Voice") {
                            val gated = !model.selfDecaying
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                                FxKnob("Decay", patch.decay, KnobRange(0f, 1f, 0.5f), ::formatPercent, { set(patch.copy(decay = snap(it))) }, enabled = gated)
                                FxKnob("Colour", patch.colour, KnobRange(0f, 1f, 0.5f), ::formatPercent, { set(patch.copy(colour = snap(it))) }, enabled = gated)
                                FxKnob(
                                    "Level",
                                    patch.level,
                                    KnobRange(0.05f, 4f, 1f, log = true),
                                    { "%+.1f dB".format(20f * log10(it)) },
                                    { set(patch.copy(level = (it * 100f).roundToInt() / 100f)) },
                                )
                            }
                            Hint(
                                if (gated) {
                                    "Decay: how long the sound rings after the note ends. Colour: the low-pass gate, from dark and soft to bright and open."
                                } else {
                                    "${model.label} rings out by itself (Morph sets how long), so Decay and Colour don't apply."
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Synthesis models from Plaits by Emilie Gillet (Mutable Instruments), MIT licence. Not affiliated with or endorsed by Mutable Instruments.",
                            fontSize = 10.sp,
                            color = DawColors.Muted,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
            Keyboard(startOctave = if (model.group == "Drums") 2 else 4, onNote = { pitch, on -> if (on) vm.preview(channel, pitch) })
        }
    }
}

@Composable
private fun Hint(text: String) {
    Spacer(Modifier.height(6.dp))
    Text(text, fontSize = 11.sp, color = DawColors.Muted)
}

private fun snap(v: Float): Float = (v * 100f).roundToInt() / 100f
