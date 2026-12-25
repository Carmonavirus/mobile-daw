package com.mobiledaw.ui

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties

/** Web version of the Android file: a dialog that fills the whole browser window. */
fun fullScreenDialogProperties(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false)

/** Web version of the Android file: the browser's own safe areas, if any. */
fun Modifier.dialogBarsPadding(): Modifier = statusBarsPadding().navigationBarsPadding()
