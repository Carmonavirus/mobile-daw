package com.mobiledaw.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.DpSize
import com.mobiledaw.ui.theme.LocalAppScreen

/**
 * Window width classes, using the standard Material breakpoints:
 * COMPACT under 600dp (phones), MEDIUM 600–839dp (tablet in portrait, small foldables),
 * EXPANDED 840dp and up (tablet in landscape).
 */
enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }

/** The current window's width class. Updates on rotation, since rotation is handled in place. */
@Composable
fun windowWidthClass(): WindowWidthClass {
    val width = appScreenDp().first
    return when {
        width >= 840 -> WindowWidthClass.EXPANDED
        width >= 600 -> WindowWidthClass.MEDIUM
        else -> WindowWidthClass.COMPACT
    }
}

/** Side by side screens: wide enough (840dp+) and tall enough (480dp+), so a tablet in landscape, not a phone. */
@Composable
fun useSplitPanes(): Boolean =
    windowWidthClass() == WindowWidthClass.EXPANDED && appScreenDp().second >= 480

/** Landscape window (tablet or phone): the tabs and play controls share one row to save height. */
@Composable
fun isLandscapeWindow(): Boolean {
    val (w, h) = appScreenDp()
    return w > h
}

/** Window width and height in the app's dp (falls back to the system's numbers outside FitToScreen). */
@Composable
private fun appScreenDp(): Pair<Float, Float> {
    val s = LocalAppScreen.current
    if (s != DpSize.Zero) return s.width.value to s.height.value
    val c = LocalConfiguration.current
    return c.screenWidthDp.toFloat() to c.screenHeightDp.toFloat()
}
