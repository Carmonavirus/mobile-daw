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
import androidx.compose.foundation.shape.RoundedCornerShape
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
        is QrState.Menu -> DawDialog(vm::closeQr, "Transfer by QR") {
            val scanning = canScan && !state.showCode
            Text(
                when {
                    state.forCode != null -> "The other device is waiting for a project. Tap the one to send."
                    scanning -> "Move a project to or from your laptop or another device. Everything comes along: " +
                        "its sounds, mixer, master and effects. On the other device open Projects → Transfer by QR " +
                        "so it shows a code, then pick here and scan it."
                    else -> "Move a project to or from your phone. Everything comes along: its sounds, mixer, " +
                        "master and effects. Pick here and a QR code appears; on the phone open Projects → " +
                        "Transfer by QR and scan it."
                },
                fontSize = 14.sp,
                color = DawColors.InkSoft,
            )
            Spacer(Modifier.height(14.dp))
            Text("SEND A PROJECT", fontSize = 11.sp, letterSpacing = 2.sp, color = DawColors.Muted)
            Spacer(Modifier.height(4.dp))
            val names = remember { vm.savedProjects().sortedByDescending { vm.isCurrentProject(it) } }
            LazyColumn(Modifier.heightIn(max = 240.dp)) {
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.forCode == null) TextAction("Receive a project", strong = true) { vm.qrReceive(activity) }
                TextAction("Cancel") { vm.closeQr() }
            }
            if (canScan && state.forCode == null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state.showCode) "Scan the other device's code instead" else "Other device can't scan? Show a code here instead",
                    fontSize = 13.sp,
                    color = DawColors.Muted,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.setQrShowCode(!state.showCode) }.padding(vertical = 6.dp),
                )
            }
        }
        is QrState.Showing -> DawDialog(vm::closeQr, if (state.role == "send") "Send \"${state.project ?: "project"}\"" else "Receive a project") {
            Text(
                if (state.role == "send") "On the other device open Mobile DAW → Projects → Transfer by QR → Receive a project, and scan this code."
                else "On your phone open Mobile DAW → Projects → Transfer by QR, tap the project to send, and scan this code.",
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
