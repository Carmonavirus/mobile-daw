package com.mobiledaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mobiledaw.DawViewModel
import com.mobiledaw.model.Instrument
import com.mobiledaw.model.NOTE_NAMES
import com.mobiledaw.ui.theme.DawColors

@Composable
internal fun DawDialog(onDismiss: () -> Unit, title: String, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(DawColors.Card)
                .padding(20.dp),
        ) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
fun RenameChannelDialog(vm: DawViewModel, channelId: Long, onDismiss: () -> Unit) {
    val channel = vm.project.channels.firstOrNull { it.id == channelId } ?: return
    val original = vm.originalName(channel)
    var keepOriginal by remember { mutableStateOf(!channel.customName) }
    var name by remember { mutableStateOf(if (channel.customName) channel.name else original) }
    DawDialog(onDismiss, "Rename channel") {
        SoundNameCheckbox(keepOriginal) {
            keepOriginal = it
            if (it) name = original
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                // Typing a name of your own switches to a custom name.
                keepOriginal = false
            },
            singleLine = true,
            label = { Text(if (keepOriginal) "Name (from the sound)" else "Custom name") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        ActionRow {
            TextAction("Cancel", onClick = onDismiss)
            TextAction("Rename", strong = true) {
                vm.setChannelName(channelId, name, custom = !keepOriginal)
                onDismiss()
            }
        }
    }
}

/**
 * "Keep the sound's original name": ticked, the channel is named after its sound and follows it
 * when the sound is swapped; unticked, the channel keeps a name of your own.
 */
@Composable
fun SoundNameCheckbox(keepOriginal: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onChange(!keepOriginal) }
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Checkbox(
            checked = keepOriginal,
            onCheckedChange = onChange,
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = DawColors.Note, checkmarkColor = DawColors.OnNote),
        )
        Column {
            Text("Keep the sound's original name", fontSize = 14.sp, color = DawColors.Ink)
            Text(
                if (keepOriginal) "The name changes when you swap the sound." else "Using a custom name.",
                fontSize = 11.sp,
                color = DawColors.Muted,
            )
        }
    }
}

@Composable
fun TextAction(label: String, modifier: Modifier = Modifier, strong: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (strong) DawColors.Ink else DawColors.Chip)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        // One line always: in a tight row a wrapping label turned the button into a tall empty sliver.
        Text(
            label,
            fontSize = 14.sp,
            color = if (strong) DawColors.Paper else DawColors.Ink,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * A row of [TextAction] buttons that wraps onto a new line when the screen is too narrow (small
 * phones, large font or display size), so no button is squeezed out of sight.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
fun ProjectsDialog(vm: DawViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(vm.project.name) }
    // Re-read when a Google Drive sync brings projects from another device.
    var saved by remember(vm.cloud.revision) { mutableStateOf(vm.savedProjects()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.cloud.syncSoon(0) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.importProject(uri)
            onDismiss()
        }
    }
    DawDialog(onDismiss, "Projects") {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            label = { Text("Name") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        ActionRow {
            TextAction("Rename") { vm.renameProject(name); onDismiss() }
            TextAction("New project", strong = true) { vm.newProject(); onDismiss() }
            TextAction("Export audio") { onDismiss(); vm.openExport() }
        }
        Spacer(Modifier.height(16.dp))
        ActionRow {
            TextAction("Export project") { vm.shareProject(vm.project.name); onDismiss() }
            TextAction("Import project") {
                // Any file: chat apps and cloud drives often hand a .zip over without a zip type,
                // and the import checks the file itself.
                importer.launch(arrayOf("*/*"))
            }
            // Phone ⇄ friend's phone or laptop in one scan: the project and all its sounds go across.
            TextAction("Transfer by QR", strong = true) { onDismiss(); vm.openQr() }
        }
        Spacer(Modifier.height(14.dp))
        // Own line: squeezed beside the buttons it wrapped letter by letter on narrow screens.
        Text("OPEN", fontSize = 11.sp, letterSpacing = 2.sp, color = DawColors.Muted, maxLines = 1, modifier = Modifier.padding(start = 4.dp))
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.heightIn(max = 280.dp)) {
            items(saved, key = { it }) { item ->
                val current = vm.isCurrentProject(item)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { vm.openProject(item); onDismiss() }
                        .padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (current) DawColors.Ink else DawColors.Line))
                    Spacer(Modifier.size(10.dp))
                    Text(
                        item,
                        fontSize = 15.sp,
                        color = DawColors.Ink,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    )
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .clickable { vm.shareProject(item); onDismiss() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Share", fontSize = 13.sp, color = DawColors.Ink, fontWeight = FontWeight.Medium)
                    }
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .clickable { confirmDelete = item }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Delete", fontSize = 13.sp, color = DawColors.Mute, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
    confirmDelete?.let { target ->
        val current = vm.isCurrentProject(target)
        DawDialog({ confirmDelete = null }, "Delete \"$target\"?") {
            Text(
                "This project will be gone for good. Your recordings and drum kits stay in the library." +
                    if (current) " It's the one that's open now, so ${if (saved.size > 1) "your most recent other project opens" else "a new empty project opens"} instead." else "",
                fontSize = 14.sp,
                color = DawColors.InkSoft,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextAction("Cancel") { confirmDelete = null }
                DangerAction("Delete") {
                    vm.deleteProject(target)
                    confirmDelete = null
                    saved = vm.savedProjects()
                    name = vm.project.name
                }
            }
        }
    }
}

/**
 * "Share project" and "Import project" progress and results: packing a project with its sounds
 * into one .zip to send to a friend, and opening one a friend sent.
 */
/** What Import pack added and what it had to leave out. */
@Composable
fun PackReportDialog(vm: DawViewModel) {
    vm.packError?.let { error ->
        DawDialog(vm::closePackReport, "Couldn't import the pack") {
            Text(error, fontSize = 14.sp, color = DawColors.InkSoft)
            Spacer(Modifier.height(16.dp))
            TextAction("OK", strong = true) { vm.closePackReport() }
        }
        return
    }
    val r = vm.packReport ?: return
    fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
    DawDialog(vm::closePackReport, if (r.added > 0) "Pack imported" else "Nothing we can play") {
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item {
                val lines = buildList {
                    if (r.kit != null) add("${plural(r.kitSounds, "sound")} in the drum kit \"${r.kit}\" (sound picker → Kits).")
                    if (r.instruments.isNotEmpty()) {
                        val names = r.instruments.take(6).joinToString(", ") { it.name } + if (r.instruments.size > 6) "…" else ""
                        add("${plural(r.instruments.size, "playable instrument")}: $names (sound picker → SFZ). They play across the whole keyboard.")
                    }
                    if (r.soundFonts.isNotEmpty()) add("${plural(r.soundFonts.size, "SoundFont")} (sound picker → SoundFont instruments).")
                    if (r.wavetables.isNotEmpty()) add("${plural(r.wavetables.size, "wavetable")} for the wavetable synth: open a synth channel, tap the table name, then Imported wavetables.")
                }
                if (lines.isEmpty()) {
                    Text(
                        "\"${r.pack}\" has no audio files we can use. Packs that hold only presets need the plugin they were made for.",
                        fontSize = 14.sp,
                        color = DawColors.InkSoft,
                    )
                }
                lines.forEach {
                    Text("• $it", fontSize = 14.sp, color = DawColors.Ink, modifier = Modifier.padding(bottom = 6.dp))
                }
                if (r.skipped.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Skipped", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Muted)
                    Spacer(Modifier.height(4.dp))
                }
            }
            items(r.skipped) { s ->
                Column(Modifier.padding(bottom = 6.dp)) {
                    Text("${s.files.size} × ${s.reason}", fontSize = 13.sp, color = DawColors.InkSoft)
                    Text(
                        s.files.take(3).joinToString(", ") { it.substringAfterLast('/') } + if (s.files.size > 3) ", …" else "",
                        fontSize = 12.sp,
                        color = DawColors.Muted,
                        maxLines = 2,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        TextAction("OK", strong = true) { vm.closePackReport() }
    }
}

@Composable
fun ProjectShareDialog(vm: DawViewModel) {
    val state = vm.projectShare ?: return
    when (state) {
        is DawViewModel.ProjectShareState.Busy -> DawDialog({}, "One moment") {
            Text(state.text, fontSize = 14.sp, color = DawColors.InkSoft)
        }
        is DawViewModel.ProjectShareState.Done -> DawDialog(vm::closeProjectShare, state.title) {
            Text(state.text, fontSize = 14.sp, color = DawColors.InkSoft)
            Spacer(Modifier.height(16.dp))
            TextAction("OK", strong = true) { vm.closeProjectShare() }
        }
        is DawViewModel.ProjectShareState.Ready -> DawDialog(vm::closeProjectShare, "Share \"${state.name}\"") {
            val tenthsMb = (state.file.length() * 10 / (1024 * 1024)).coerceAtLeast(1)
            val sounds = when (state.sounds) {
                0 -> "It uses no sound files"
                1 -> "It's packed with its 1 sound"
                else -> "It's packed with its ${state.sounds} sounds"
            }
            Text(
                "$sounds, one .zip of ${tenthsMb / 10}.${tenthsMb % 10} MB. Send it to a friend: in Mobile DAW " +
                    "(phone or web) they tap Projects → Import project, or share the file to the app. " +
                    "It opens as a new project, so nothing of theirs is replaced.",
                fontSize = 14.sp,
                color = DawColors.InkSoft,
            )
            if (state.missing > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "${state.missing} sound${if (state.missing == 1) " isn't" else "s aren't"} on this device any more, so ${if (state.missing == 1) "it was" else "they were"} left out.",
                    fontSize = 13.sp,
                    color = DawColors.Mute,
                )
            }
            state.savedTo?.let {
                Spacer(Modifier.height(8.dp))
                Text(if (it.isEmpty()) "Couldn't save it to Downloads." else "Saved to $it.", fontSize = 13.sp, color = DawColors.Ink)
            }
            Spacer(Modifier.height(16.dp))
            ActionRow {
                TextAction("Share", strong = true) { vm.sendSharedProject() }
                TextAction("Save to Downloads") { vm.saveSharedProject() }
            }
            Spacer(Modifier.height(8.dp))
            val activity = androidx.compose.ui.platform.LocalContext.current
            ActionRow {
                if (vm.qrCanScan) {
                    // A friend's phone: a code appears here and their Mobile DAW scans it.
                    TextAction("QR to a friend") {
                        vm.closeProjectShare()
                        vm.openQr()
                        vm.qrSend(state.name, activity, showCode = true)
                    }
                }
                // Straight to a laptop: scan the code it shows (the web app shows one instead).
                TextAction(if (vm.qrCanScan) "QR to computer" else "Send by QR") {
                    vm.closeProjectShare()
                    vm.openQr()
                    vm.qrSend(state.name, activity)
                }
            }
            Spacer(Modifier.height(8.dp))
            TextAction("Done") { vm.closeProjectShare() }
        }
    }
}

/** A red pill button for an action that can't be undone. */
@Composable
private fun DangerAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(DawColors.Mute)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 14.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Tap tempo: tap along to the beat and the BPM follows from the second tap. It reacts on touch
 * down (not on release) so the timing is the finger's, and a 2 second pause starts a new count.
 */
@Composable
private fun TapTempoButton(vm: DawViewModel) {
    var flash by remember { mutableStateOf(0) }
    // Each opening starts a fresh count.
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.resetTapTempo() }
    // After the reset pause the hint goes back to its start text.
    androidx.compose.runtime.LaunchedEffect(flash) {
        if (flash == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(com.mobiledaw.model.TapTempo.RESET_MS)
        vm.resetTapTempo()
    }
    val taps = vm.tapCount
    val tapping = taps > 0
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(50))
                .background(if (tapping) DawColors.Accent else DawColors.Chip)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        vm.tapTempo()
                        flash++
                    }
                }
                .semantics { role = Role.Button; contentDescription = "Tap tempo" }
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "TAP",
                fontSize = 15.sp,
                letterSpacing = 3.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (tapping) androidx.compose.ui.graphics.Color.White else DawColors.Ink,
            )
        }
        Text(
            when {
                taps == 0 -> "Tap along to the beat to set the tempo" + if (Desktop.active) " (or press T)" else ""
                taps == 1 -> "Keep tapping…"
                else -> "$taps taps · ${vm.project.bpm} BPM"
            },
            fontSize = 11.sp,
            color = DawColors.Muted,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TempoKeyDialog(vm: DawViewModel, onDismiss: () -> Unit) {
    val p = vm.project
    DawDialog(onDismiss, "Tempo & key") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextAction("−") { vm.setBpm(p.bpm - 1) }
            Text(
                "${p.bpm} BPM",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            TextAction("+") { vm.setBpm(p.bpm + 1) }
        }
        Spacer(Modifier.height(8.dp))
        TapTempoButton(vm)
        Slider(
            value = p.bpm.toFloat(),
            onValueChange = { vm.setBpm(it.toInt()) },
            valueRange = 60f..200f,
            colors = inkSliderColors(),
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            NOTE_NAMES.forEachIndexed { i, n ->
                DawChip(n, selected = p.key == i, dotColor = null) { vm.setKey(i, p.minor) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Segmented(
            options = listOf(false to "Major", true to "Minor"),
            selected = p.minor,
            onSelect = { vm.setKey(p.key, it) },
        )
        Spacer(Modifier.height(16.dp))
        TextAction("Done", strong = true, onClick = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddChannelDialog(onPick: (Instrument) -> Unit, onDismiss: () -> Unit) {
    DawDialog(onDismiss, "Add channel") {
        Text("DRUMS", fontSize = 11.sp, letterSpacing = 2.sp, color = DawColors.Muted)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Instrument.entries.filter { it.addable && it.isDrum && it != Instrument.SAMPLE }.forEach { DawChip(it.label, false) { onPick(it); onDismiss() } }
        }
        Spacer(Modifier.height(12.dp))
        Text("SYNTHS", fontSize = 11.sp, letterSpacing = 2.sp, color = DawColors.Muted)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Instrument.entries.filter { it.addable && !it.isDrum }.forEach { DawChip(it.label, false) { onPick(it); onDismiss() } }
        }
    }
}

@Composable
fun inkSliderColors() = SliderDefaults.colors(
    thumbColor = DawColors.Note,
    activeTrackColor = DawColors.Note,
    inactiveTrackColor = DawColors.Line,
    activeTickColor = DawColors.Ink,
    inactiveTickColor = DawColors.Line,
)
