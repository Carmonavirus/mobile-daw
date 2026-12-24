package com.mobiledaw.ui.theme

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min

/**
 * Makes the app lay out the same on every phone. The screens are designed for a phone at least
 * [DESIGN_MIN_WIDTH] wide with the normal text size. On a smaller phone, or one set to a larger
 * "Display size", everything is drawn a little smaller (down to [MIN_SHRINK]) so it still fits
 * as designed; a very large system "Font size" is capped at [MAX_FONT_SCALE] so labels don't push
 * buttons off the screen. Dialogs inherit this too. Phones that already fit are left untouched.
 */
@Composable
fun FitToScreen(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = LocalDensity.current
        val shortSide = min(maxWidth, maxHeight)
        val shrink = if (shortSide < DESIGN_MIN_WIDTH && shortSide > 0.dp) {
            (shortSide / DESIGN_MIN_WIDTH).coerceAtLeast(MIN_SHRINK)
        } else {
            1f
        }
        val fontScale = base.fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        if (shrink == 1f && fontScale == base.fontScale) {
            content()
        } else {
            CompositionLocalProvider(LocalDensity provides Density(base.density * shrink, fontScale)) { content() }
        }
    }
}

/** Narrowest screen (portrait width) the layouts are designed for. */
val DESIGN_MIN_WIDTH = 380.dp

/** Never draw smaller than this share of normal size, however small the screen. */
const val MIN_SHRINK = 0.8f

/** System font size is followed between these (Android's "Large" is 1.15). */
const val MIN_FONT_SCALE = 0.85f
const val MAX_FONT_SCALE = 1.15f
