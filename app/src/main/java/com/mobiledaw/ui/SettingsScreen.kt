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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.mobiledaw.AppInfo
import com.mobiledaw.DawViewModel
import com.mobiledaw.ui.theme.DawColors
import com.mobiledaw.ui.theme.ThemeChoice
import com.mobiledaw.ui.theme.ThemePresets
import com.mobiledaw.ui.theme.TextSize
import com.mobiledaw.ui.theme.ThemeStore

@Composable
fun SettingsScreen(vm: DawViewModel, onOpenProjects: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val updateState = com.mobiledaw.AppUpdater.state
    // Look for a newer build when Settings opens, so the Update line can say one is ready.
    androidx.compose.runtime.LaunchedEffect(Unit) { com.mobiledaw.AppUpdater.checkQuietly(context) }
    val version = AppInfo.version
    val choice = DawColors.choice
    fun pick(c: ThemeChoice) = ThemeStore.save(context, c)

    var libraryOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = fullScreenDialogProperties()) {
        // Opened from Sounds → Sound library; a dialog inside this one, so it shows on top.
        if (libraryOpen) SoundLibraryScreen(vm) { libraryOpen = false }
        Column(
            Modifier
                .fillMaxSize()
                .background(DawColors.Paper)
                .dialogBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink, modifier = Modifier.weight(1f))
                TextAction("Done", strong = true, onClick = onDismiss)
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                // ---------------------------------------------------------------- projects
                SectionCard {
                    SettingRow("Projects", "Open, rename or start a project (\"${vm.project.name}\" is open)", onOpenProjects)
                    Spacer(Modifier.height(12.dp))
                    SettingRow("Export", "WAV, MP3, stems and MIDI, saved to Downloads") { vm.openExport() }
                    // On a PC or laptop (a mouse or keyboard was used): the controls list.
                    if (Desktop.active) {
                        Spacer(Modifier.height(12.dp))
                        SettingRow("Keyboard shortcuts", "Mouse, trackpad and keyboard controls (? or F1)") {
                            onDismiss()
                            Desktop.shortcutsOpen = true
                        }
                    }
                }

                // ---------------------------------------------------------------- sync
                SectionTitle("Sync across devices")
                SectionCard { CloudSyncSection(vm) }

                // ---------------------------------------------------------------- editing
                SectionTitle("Editing")
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Hear sounds when placing", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                            Text("Plays a step or note as you place it, only while stopped.", fontSize = 12.sp, color = DawColors.Muted)
                        }
                        androidx.compose.material3.Switch(
                            checked = vm.previewOnEdit,
                            onCheckedChange = vm::changePreviewOnEdit,
                            colors = androidx.compose.material3.SwitchDefaults.colors(
                                checkedTrackColor = DawColors.Note,
                                checkedThumbColor = DawColors.OnNote,
                            ),
                        )
                    }
                }

                // ---------------------------------------------------------------- audio devices
                SectionTitle("Audio devices")
                SectionCard { AudioDevicesSection(vm) }

                // ---------------------------------------------------------------- audio sync
                SectionTitle("Audio sync (Bluetooth delay)")
                SectionCard { AudioSyncSection(vm) }

                // ---------------------------------------------------------------- sounds
                SectionTitle("Sounds")
                SectionCard {
                    Text("Drum kits", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                    Spacer(Modifier.height(6.dp))
                    DrumKitsSection(vm)
                }
                Spacer(Modifier.height(8.dp))
                SectionCard {
                    SettingRow(
                        "Sound library",
                        "SoundFonts (General MIDI), synth engines, SFZ, Freesound, Wikimedia Commons, Internet Archive, free sites, credits",
                    ) { libraryOpen = true }
                }

                // ---------------------------------------------------------------- link downloads
                SectionTitle("Link downloads")
                SectionCard { LinkDownloadsSection(vm) }

                // ---------------------------------------------------------------- appearance
                SectionTitle("Appearance")
                SectionCard {
                    Text("Themes", fontSize = 13.sp, color = DawColors.Muted)
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ThemePresets.all.forEach { preset ->
                            PresetTile(preset.name, preset.choice, selected = preset.choice == choice) { pick(preset.choice) }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    SwatchRow("Background", ThemePresets.backgrounds, choice.background) { pick(choice.copy(background = it)) }
                    Spacer(Modifier.height(14.dp))
                    SwatchRow("Notes & steps", ThemePresets.notes, choice.note) { pick(choice.copy(note = it)) }
                    Spacer(Modifier.height(14.dp))
                    SwatchRow("Accent (playhead, ghost notes, meters)", ThemePresets.accents, choice.accent) { pick(choice.copy(accent = it)) }
                }
                Spacer(Modifier.height(10.dp))
                SectionCard {
                    Text("Text size", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                    Text(
                        "Makes all text in the app bigger or smaller. Your phone's own font size is not used.",
                        fontSize = 12.sp,
                        color = DawColors.Muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Segmented(
                            options = TextSize.options.map { (pct, name) -> pct to "$name $pct%" },
                            selected = TextSize.percent,
                            onSelect = { TextSize.save(context, it) },
                        )
                    }
                }

                // ---------------------------------------------------------------- versions
                SectionTitle("Versions")
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Version $version", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                            Text("${AppInfo.buildLabel} · built ${AppInfo.buildTime}", fontSize = 12.sp, color = DawColors.Muted)
                            Text(
                                com.mobiledaw.AppUpdater.statusText(updateState)
                                    ?: "Update downloads the newest build inside the app and installs it. Your projects are kept.",
                                fontSize = 12.sp, color = DawColors.Muted,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        TextAction(com.mobiledaw.AppUpdater.buttonLabel(updateState), strong = true) {
                            com.mobiledaw.AppUpdater.onUpdateTapped(context)
                        }
                    }
                    if (updateState is com.mobiledaw.AppUpdater.State.Downloading) {
                        Spacer(Modifier.height(10.dp))
                        val pct = (updateState as com.mobiledaw.AppUpdater.State.Downloading).percent
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(DawColors.Chip)) {
                            Box(Modifier.fillMaxWidth(pct / 100f).height(6.dp).clip(RoundedCornerShape(50)).background(DawColors.Accent))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Cancel download",
                            fontSize = 12.sp, color = DawColors.InkSoft,
                            modifier = Modifier.clickable { com.mobiledaw.AppUpdater.cancel() },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Download in the browser instead",
                        fontSize = 12.sp, color = DawColors.InkSoft,
                        modifier = Modifier.clickable { AppInfo.openLatestDownload(context) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                // The version log is long, so it starts folded; tap its header to open or close it.
                var logOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(DawColors.Card)
                        .border(1.dp, DawColors.Line, RoundedCornerShape(18.dp))
                        .clickable { logOpen = !logOpen }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Version log", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                        Text(
                            if (logOpen) "Tap to hide" else "${AppInfo.releases.size} updates · tap to show what changed",
                            fontSize = 12.sp, color = DawColors.Muted,
                        )
                    }
                    Text(if (logOpen) "▾" else "▸", fontSize = 18.sp, color = DawColors.InkSoft)
                }
                Spacer(Modifier.height(8.dp))
                if (logOpen) AppInfo.releases.forEachIndexed { i, release ->
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Version ${release.version}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                            if (i == 0) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    Modifier.clip(RoundedCornerShape(50)).background(DawColors.AccentSoft).padding(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("Latest", fontSize = 11.sp, color = DawColors.Ink) }
                            }
                            Spacer(Modifier.weight(1f))
                            Text(release.localTime, fontSize = 12.sp, color = DawColors.Muted)
                        }
                        Spacer(Modifier.height(6.dp))
                        release.changes.forEach { change ->
                            Row(Modifier.padding(vertical = 3.dp)) {
                                Box(Modifier.padding(top = 7.dp).size(5.dp).clip(CircleShape).background(DawColors.Note))
                                Spacer(Modifier.width(10.dp))
                                Text(change, fontSize = 14.sp, color = DawColors.InkSoft)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                // ---------------------------------------------------------------- gestures
                SectionTitle("How to get around")
                GUIDE.forEach { (screen, tips) ->
                    SectionCard {
                        Text(screen, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
                        Spacer(Modifier.height(6.dp))
                        tips.forEach { (gesture, action) ->
                            Row(Modifier.padding(vertical = 4.dp)) {
                                Text(gesture, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DawColors.InkSoft, modifier = Modifier.width(132.dp))
                                Text(action, fontSize = 13.sp, color = DawColors.InkSoft, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Gesture guide shown in Settings, screen by screen. */
private val GUIDE = listOf(
    "Everywhere" to listOf(
        "Tap the song name" to "Open, rename or start a project.",
        "Tap BPM · key" to "Change tempo and key.",
        "Metronome (top left)" to "Click on every beat, higher on beat 1. Only you hear it; it's never exported.",
        "PAT / SONG (left of play)" to "Loop the current pattern, or play the whole playlist.",
        "Play button" to "Start / stop (just above the tabs).",
        "Progress bar" to "Shows where you are. Tap or drag it to jump.",
        "Settings → Audio sync" to "Earbuds sound late? The playhead waits for the sound. Auto measures it; fine-tune with the slider.",
    ),
    "Rack" to listOf(
        "Tap a step" to "Turn it on or off.",
        "Tap a channel's name" to "Open its channel settings: volume, pan, pitch, trim, envelope.",
        "⇄ on a channel" to "Swap its sound: Kits, Instruments (SoundFont), Synths, SFZ or online (Freesound, Commons, Archive).",
        "+ Add drums" to "Pick drums (built-in, your kits, drum sounds from the other tabs) as new channels.",
        "+ Add sounds" to "Pick instruments and synths (built-in, SoundFont, Synths, SFZ, online) as new channels.",
        "Pinch the rack" to "Squeeze to see up to 4 bars at once, spread to go back to 1.",
        "Swipe anywhere in the rack" to "Next bars (swipe left) or previous bars (swipe right).",
        "⋯ on a channel" to "Rename, channel settings, change sound, fill, clear, loop, open piano roll, delete.",
        "Long-press a name" to "Same menu as the ⋯ button.",
        "‹  ›  and dots" to "Move between bars. + on the last bar adds one.",
        "Tap a pattern" to "Select it. Tap it again for Rename, Save as template, Clone, Loop, Delete.",
        "+ next to patterns" to "New empty pattern, or one from a template.",
    ),
    "Sound library" to listOf(
        "Settings → Sounds → Sound library" to "Browse every source, each on its own page.",
        "Tap a sound" to "Hear it. + adds it to the rack; Save keeps an online sound in Drum kits.",
        "Credits & licences" to "Who made each saved sound, and a Copy credits button for releases.",
    ),
    "Piano roll" to listOf(
        "Tap empty space" to "Place a note (length = the Grid setting).",
        "Tap a note" to "Remove it.",
        "Drag a note" to "Move it in time and pitch.",
        "Drag a note's end" to "Make it longer or shorter.",
        "Drag empty space" to "Scroll with one finger (left/right and up/down).",
        "Two-finger drag" to "Scroll left/right and up/down.",
        "Pinch / spread" to "Zoom time in or out.",
        "Note labels" to "Key = only the project's scale (in-scale rows light); All = every note.",
        "Grid menu" to "Choose the snapping and new note length (1/32 … 1/2).",
        "Track chips" to "Switch which channel you edit; others show as faint notes.",
    ),
    "Playlist" to listOf(
        "Tap an empty cell" to "Place the selected pattern.",
        "Tap a clip" to "Remove it.",
        "Swipe sideways" to "Move along the song (time runs left to right).",
        "Record (right of play)" to "Record mode: big play and record buttons. Close goes back.",
        "Red record button" to "One bar of clicks (1, 2, 3, 4, GO), then it records the mic. Tap again to stop; the take lands at the playhead.",
        "Tap a recording" to "Remove it. Tap Undo to bring it back.",
        "Tap or drag the bar numbers" to "Move the playhead there.",
        "Loop button" to "Tap, then drag along the bar numbers to pick bars to loop. Tap again to stop looping. Hold to type the start and end bar.",
    ),
    "Mixer" to listOf(
        "Sliders" to "Volume and pan (pan snaps to centre).",
        "M / S" to "Mute / solo a channel.",
    ),
)

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        letterSpacing = 2.sp,
        color = DawColors.Muted,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DawColors.Card)
            .border(1.dp, DawColors.Line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) { content() }
}

@Composable
private fun SettingRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = DawColors.Ink)
            Text(subtitle, fontSize = 12.sp, color = DawColors.Muted)
        }
        Text("›", fontSize = 22.sp, color = DawColors.Muted)
    }
}

/** A tiny preview of a theme: background, a note bar with its pill, and an accent playhead. */
@Composable
private fun PresetTile(name: String, c: ThemeChoice, selected: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Canvas(
            Modifier
                .size(width = 84.dp, height = 60.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(if (selected) 2.dp else 1.dp, if (selected) DawColors.Ink else DawColors.Line, RoundedCornerShape(14.dp)),
        ) {
            drawRect(c.background)
            val h = 6.dp.toPx()
            drawRoundRect(c.note, Offset(10.dp.toPx(), 16.dp.toPx()), Size(44.dp.toPx(), h), CornerRadius(h / 2))
            drawRoundRect(c.note, Offset(26.dp.toPx(), 30.dp.toPx()), Size(48.dp.toPx(), h), CornerRadius(h / 2))
            drawRoundRect(c.accent.copy(alpha = 0.45f), Offset(16.dp.toPx(), 44.dp.toPx()), Size(30.dp.toPx(), h), CornerRadius(h / 2))
            drawLine(c.accent, Offset(36.dp.toPx(), 8.dp.toPx()), Offset(36.dp.toPx(), size.height - 8.dp.toPx()), 1.5.dp.toPx())
        }
        Spacer(Modifier.height(4.dp))
        Text(name, fontSize = 12.sp, color = if (selected) DawColors.Ink else DawColors.Muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun SwatchRow(label: String, colors: List<Color>, selected: Color, onPick: (Color) -> Unit) {
    Text(label, fontSize = 13.sp, color = DawColors.Muted)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.forEach { color ->
            val on = color == selected
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .border(if (on) 2.dp else 1.dp, if (on) DawColors.Ink else DawColors.Line, CircleShape)
                    .padding(if (on) 4.dp else 2.dp)
                    .clip(CircleShape)
                    .background(color)
                    .clickable { onPick(color) },
            )
        }
    }
}
