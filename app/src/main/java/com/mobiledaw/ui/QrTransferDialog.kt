package com.mobiledaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiledaw.DawViewModel
import com.mobiledaw.DawViewModel.QrState
import com.mobiledaw.transfer.QrCode
import com.mobiledaw.ui.theme.DawColors

/**
 * Transfer by QR: move a project between the phone and the laptop (or any two devices). One
 * shows a QR code, the other scans it, and the project with all its sounds and settings goes
 * straight across.
 */
@Composable
fun QrTransferDialog(vm: DawViewModel) {
    val state = vm.qr ?: return
    val activity = LocalContext.current
    val canScan = vm.qrCanScan
    when (state) {
        is QrState.Menu -> DawDialog(vm::closeQr, if (state.fl) "Send to FL Studio" else if (state.picking) (if (state.friend) "Send which project to your friend?" else "Send which project?") else "Transfer by QR") {
            val scanning = canScan && !state.showCode
            // The phone app says phone/computer from the phone's side, the web app from the computer's.
            val here = if (canScan) "this phone" else "this computer"
            val there = if (canScan) "computer" else "phone"
            if (state.fl) {
                FlStudioPage(vm, state, activity)
            } else if (!state.picking) {
                // Scrolls when the phone is short (landscape): five ways round plus notes.
                androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Which way? The whole project goes across: its sounds, mixer, master and effects. " +
                            "It opens as a new project, so nothing is overwritten.",
                        fontSize = 14.sp,
                        color = DawColors.InkSoft,
                    )
                    Spacer(Modifier.height(14.dp))
                    if (canScan) {
                        // Phone to phone: this one shows a code, the friend's Mobile DAW scans it.
                        SectionLabel("FRIEND'S PHONE")
                        DirectionChoice(
                            "Send to a friend",
                            "Pick a project and a QR code appears. Your friend scans it in their Mobile DAW and gets the whole project with all its sounds.",
                        ) { vm.qrToFriend() }
                        Spacer(Modifier.height(8.dp))
                        DirectionChoice(
                            "Get from a friend",
                            "Scan the code on your friend's phone and their project opens here, sounds and all.",
                        ) { vm.qrReceive(activity, showCode = false) }
                        Spacer(Modifier.height(14.dp))
                        SectionLabel("COMPUTER")
                    }
                    DirectionChoice(
                        "${here.replaceFirstChar { it.uppercase() }} → $there",
                        "Send a project from here to your $there.",
                    ) { vm.setQrPicking(true) }
                    Spacer(Modifier.height(8.dp))
                    DirectionChoice(
                        "${there.replaceFirstChar { it.uppercase() }} → $here",
                        "Get a project from your $there onto this ${if (canScan) "phone" else "computer"}.",
                    ) { vm.qrReceive(activity) }
                    if (canScan) {
                        Spacer(Modifier.height(14.dp))
                        SectionLabel("FL STUDIO")
                        DirectionChoice(
                            "This phone → FL Studio",
                            "Send the open song's stems, MIDI and sounds to the Mobile DAW Link plugin in FL Studio. Scan the code in its window.",
                        ) { vm.qrToFl() }
                        Spacer(Modifier.height(8.dp))
                        DirectionChoice(
                            "FL Studio → this phone",
                            "Get a saved FL project: tempo, channels, notes, samples and playlist. In Mobile DAW Link choose \"FL Studio → phone\", " +
                                "drop the .flp and scan the code. Plugin sounds and effects stay in FL.",
                        ) { vm.qrReceive(activity, showCode = false) }
                        val uri = LocalUriHandler.current
                        Text(
                            "Get the FL Studio plugin (Windows / Mac)",
                            fontSize = 13.sp,
                            color = DawColors.Ink,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                .clickable { runCatching { uri.openUri(FL_PLUGIN_PAGE) } }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (canScan) "With a computer you'll scan the QR code it shows (on it: Projects → Transfer by QR, choose the same way round)."
                        else "A QR code appears here. On the $there open Projects → Transfer by QR, choose the same way round and scan it.",
                        fontSize = 13.sp,
                        color = DawColors.Muted,
                    )
                    Spacer(Modifier.height(12.dp))
                    TextAction("Cancel") { vm.closeQr() }
                }
            } else {
                Text(
                    if (state.forCode != null) "The other device is waiting for a project. Tap the one to send."
                    else if (state.friend) "Tap the project and a QR code appears. Your friend opens Mobile DAW → Projects → Transfer by QR → Get from a friend and scans it."
                    else if (scanning) "Tap the project, then scan the code your $there shows."
                    else "Tap the project and a QR code appears for your $there to scan.",
                    fontSize = 14.sp,
                    color = DawColors.InkSoft,
                )
                Spacer(Modifier.height(10.dp))
                val names = remember { vm.savedProjects().sortedByDescending { vm.isCurrentProject(it) } }
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(names, key = { it }) { name ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { vm.qrSend(name, activity) }
                                .padding(horizontal = 4.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(if (vm.isCurrentProject(name)) DawColors.Ink else DawColors.Line))
                            Spacer(Modifier.size(10.dp))
                            Text(name, fontSize = 15.sp, color = DawColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(if (scanning || state.forCode != null) "Send" else "Show code", fontSize = 13.sp, color = DawColors.Ink, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.forCode == null) TextAction("Back") { vm.openQr() }
                    TextAction("Cancel") { vm.closeQr() }
                }
            }
        }
        is QrState.Showing -> DawDialog(vm::closeQr, if (state.role == "send") "Send \"${state.project ?: "project"}\"" else "Receive a project") {
            Text(
                if (state.role == "send" && canScan) "On your friend's phone open Mobile DAW → Projects → Transfer by QR → \"Get from a friend\" and scan this code. " +
                    "Their camera app works too. Everything goes across: the project and every sound it uses."
                else if (state.role == "send") "On your phone open Mobile DAW → Projects → Transfer by QR → \"Computer → this phone\", and scan this code."
                else "On ${if (canScan) "the other phone" else "your phone"} open Mobile DAW → Projects → Transfer by QR → \"This phone → computer\", tap the project and scan this code.",
                fontSize = 14.sp,
                color = DawColors.InkSoft,
            )
            Spacer(Modifier.height(14.dp))
            val qr = remember(state.code) { runCatching { QrCode.encode(state.link) }.getOrNull() }
            if (qr != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    QrImage(qr, Modifier.size(240.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Keep this screen open until it's done.", fontSize = 13.sp, color = DawColors.Muted)
            Spacer(Modifier.height(12.dp))
            TextAction("Cancel") { vm.closeQr() }
        }
        is QrState.Working -> DawDialog({}, state.title) {
            Text(state.text, fontSize = 14.sp, color = DawColors.InkSoft)
            state.progress?.let { p ->
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(DawColors.Chip)) {
                    Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).height(8.dp).clip(CircleShape).background(DawColors.Ink))
                }
                Spacer(Modifier.height(6.dp))
                Text("${(p * 100).toInt().coerceIn(0, 100)}%", fontSize = 13.sp, color = DawColors.Muted)
            }
            Spacer(Modifier.height(16.dp))
            TextAction("Cancel") { vm.closeQr() }
        }
        is QrState.Done -> DawDialog(vm::closeQr, state.title) {
            Text(state.text, fontSize = 14.sp, color = DawColors.InkSoft)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextAction("OK", strong = true) { vm.closeQr() }
                if (!state.ok) TextAction("Try again") { vm.openQr() }
            }
        }
    }
    // The connection lives in the dialog while it's open (a hidden WebView on the phone).
    vm.QrEngine()
}

/** Where the Mobile DAW Link plugin's installers are (built by .github/workflows/fl-plugin.yml). */
const val FL_PLUGIN_PAGE = "https://github.com/Carmonavirus/mobile-daw/releases/tag/fl-plugin-build"

/**
 * "This phone → FL Studio": what goes across, the Drums choice, then scan the Mobile DAW Link
 * plugin's code (or Send, when its code was scanned already).
 */
@Composable
private fun FlStudioPage(vm: DawViewModel, state: QrState.Menu, activity: android.content.Context) {
    Text(
        "The open song (\"${vm.project.name}\") goes to the Mobile DAW Link plugin: every channel as a stem from bar 1, " +
            "MIDI for the song, each channel and each pattern, and your samples. Audio clips on the playlist always come as audio.",
        fontSize = 14.sp,
        color = DawColors.InkSoft,
    )
    Spacer(Modifier.height(14.dp))
    Text("Drums", fontSize = 15.sp, color = DawColors.Ink, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
    FlOption(
        "Sounds and MIDI",
        "Each drum channel as an audio stem, plus its MIDI notes.",
        selected = vm.flDrumAudio,
    ) { vm.chooseFlDrumAudio(true) }
    Spacer(Modifier.height(6.dp))
    FlOption(
        "MIDI notes only",
        "No drum stems: just their notes (and their samples), to play with your own drums in FL.",
        selected = !vm.flDrumAudio,
    ) { vm.chooseFlDrumAudio(false) }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction(if (state.forCode != null) "Send to FL Studio" else "Scan FL Studio's code", strong = true) { vm.qrFlGo(activity) }
        if (state.forCode == null) TextAction("Back") { vm.openQr() }
        TextAction("Cancel") { vm.closeQr() }
    }
}

/** One choice of the FL Studio page, a card with a dot that shows which one is picked. */
@Composable
private fun FlOption(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) DawColors.Chip else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(14.dp).clip(CircleShape).background(if (selected) DawColors.Ink else DawColors.Line),
        )
        Spacer(Modifier.size(12.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = DawColors.Ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            Text(detail, fontSize = 12.sp, color = DawColors.InkSoft)
        }
    }
}

/** Small caps heading over a group of cards: "FRIEND'S PHONE". */
@Composable
private fun SectionLabel(text: String) {
    Text(text, fontSize = 11.sp, letterSpacing = 2.sp, color = DawColors.Muted, modifier = Modifier.padding(bottom = 6.dp))
}

/** One way round, as a big tappable card: "This phone → computer". */
@Composable
private fun DirectionChoice(title: String, detail: String, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(DawColors.Chip)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, fontSize = 16.sp, color = DawColors.Ink, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(detail, fontSize = 13.sp, color = DawColors.InkSoft)
    }
}

/** Black modules on white with the standard quiet border, so any scanner reads it. */
@Composable
private fun QrImage(qr: QrCode, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White)) {
        val quiet = 4
        val cell = size.minDimension / (qr.size + quiet * 2)
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            if (qr[x, y]) {
                drawRect(
                    Color.Black,
                    topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                    // A hair bigger so neighbouring modules join without seams.
                    size = Size(cell + 0.5f, cell + 0.5f),
                )
            }
        }
    }
}
