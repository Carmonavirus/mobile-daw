package com.mobiledaw.ui.theme

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min

/**
 * Makes the app look the same on every phone, whatever the phone's own "Display size" and
 * "Font size" settings. On a phone (short side under [TABLET_MIN_SIDE]) the app is laid out as
 * if the screen's short side were exactly [PHONE_WIDTH] wide, the size it was designed on, and
 * text uses the app's own Text size setting ([TextSize], 100 % by default). So everything takes the same share of the screen on every phone:
 * a phone set to a big Display size no longer gets bigger buttons that push others off screen.
 * Tablets and computer windows keep their own scale (with normal text size), since stretching a
 * phone layout over them would make everything huge. Dialogs inherit this too.
 */
@Composable
fun FitToScreen(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = LocalDensity.current
        val shortSide = min(maxWidth, maxHeight)
        val scale = if (shortSide > 0.dp && shortSide < TABLET_MIN_SIDE) {
            (shortSide / PHONE_WIDTH).coerceIn(MIN_SCALE, MAX_SCALE)
        } else {
            1f
        }
        // The window's size in the app's own dp, for layout decisions (see WindowSize.kt).
        val screen = DpSize(maxWidth / scale, maxHeight / scale)
        val fontScale = TextSize.scale
        if (scale == 1f && base.fontScale == fontScale) {
            CompositionLocalProvider(LocalAppScreen provides screen) { content() }
        } else {
            CompositionLocalProvider(
                LocalDensity provides Density(base.density * scale, fontScale),
                LocalAppScreen provides screen,
            ) { content() }
        }
    }
}

/** The phone width (portrait) every phone is laid out at: a normal 1080-pixel phone at default size. */
val PHONE_WIDTH = 411.dp

/** Screens whose short side is at least this are tablets/computers and keep their own scale. */
val TABLET_MIN_SIDE = 600.dp

/** Limits for odd screens (very tiny or very wide phones), so nothing gets absurdly small or big. */
const val MIN_SCALE = 0.6f
const val MAX_SCALE = 1.4f

/**
 * The app window's size in the app's own dp (after any scaling). On Android the activity already
 * scales the density, so the system's screenWidthDp no longer matches the app's dp; use this.
 * Unset (zero) outside [FitToScreen].
 */
val LocalAppScreen = staticCompositionLocalOf { DpSize.Zero }
