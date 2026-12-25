package com.mobiledaw.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/**
 * Properties for a dialog that fills the whole screen. On Android 15+ (target SDK 35) dialog windows
 * are drawn edge to edge, under the navigation bar. The web app has its own version
 * (web/app twin/FullScreenDialog.kt).
 */
fun fullScreenDialogProperties(): DialogProperties =
    DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

/**
 * Keeps a full-screen dialog's content clear of the status bar, navigation bar and camera cutout.
 *
 * Compose's own WindowInsets stay 0 inside a Dialog on some phones (marc's, 2026-12-21: the See
 * notes Play bar sat under the nav bar even with decorFitsSystemWindows = false), so this also reads
 * the dialog window's own insets and its visible display frame straight from the platform view and
 * keeps the content inside the part of the screen no bar covers. Each side uses whichever is
 * largest, so nothing is padded twice.
 */
fun Modifier.dialogBarsPadding(): Modifier = composed {
    val view = LocalView.current
    var raw by remember { mutableStateOf(IntArray(4)) }
    DisposableEffect(view) {
        val root: View = view.rootView
        val frame = Rect()
        val at = IntArray(2)
        fun read() {
            // Root window insets: the bars this dialog window sits under.
            val i = ViewCompat.getRootWindowInsets(root)
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // The part of the screen no bar covers, in screen pixels. Also catches a dialog window
            // that is pushed down below the status bar but still as tall as the whole screen, so
            // its bottom runs off the screen (no inset reports that).
            root.getWindowVisibleDisplayFrame(frame)
            root.getLocationOnScreen(at)
            val next = intArrayOf(
                max(i?.left ?: 0, frame.left - at[0]),
                max(i?.top ?: 0, frame.top - at[1]),
                max(i?.right ?: 0, at[0] + root.width - frame.right),
                max(i?.bottom ?: 0, at[1] + root.height - frame.bottom),
            ).map { it.coerceAtLeast(0) }.toIntArray()
            if (!frame.isEmpty && !next.contentEquals(raw)) raw = next
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener { read() }
        root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        root.post { read() }
        onDispose { root.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    val platform = WindowInsets(raw[0], raw[1], raw[2], raw[3])
    windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars).union(platform))
}
