package com.mobiledaw.ui

import androidx.compose.ui.window.DialogProperties

/**
 * Properties for a dialog that fills the whole screen. On Android 15+ (target SDK 35) dialog windows
 * are drawn edge to edge, under the navigation bar, but with the default decorFitsSystemWindows the
 * nav bar insets never reach the dialog's content, so navigationBarsPadding() is 0 and a bar pinned
 * to the bottom ends up hidden under the nav bar. decorFitsSystemWindows = false hands the insets to
 * Compose so statusBarsPadding()/navigationBarsPadding() work. The web app has its own version
 * (web/app twin/FullScreenDialog.kt).
 */
fun fullScreenDialogProperties(): DialogProperties =
    DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
