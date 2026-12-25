package com.mobiledaw.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import com.mobiledaw.ui.theme.LocalFitScale

/**
 * Window width classes, using the standard Material breakpoints:
 * COMPACT under 600dp (phones), MEDIUM 600–839dp (tablet in portrait, small foldables),
 * EXPANDED 840dp and up (tablet in landscape).
 */
enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }

/** The current window's width class. Updates on rotation, since rotation is handled in place. */
@Composable
fun windowWidthClass(): WindowWidthClass {
    val width = LocalConfiguration.current.screenWidthDp / LocalFitScale.current
    return when {
        width >= 840 -> WindowWidthClass.EXPANDED
        width >= 600 -> WindowWidthClass.MEDIUM
        else -> WindowWidthClass.COMPACT
    }
}

/** Side by side screens: wide enough (840dp+) and tall enough (480dp+), so a tablet in landscape, not a phone. */
@Composable
fun useSplitPanes(): Boolean =
    windowWidthClass() == WindowWidthClass.EXPANDED && LocalConfiguration.current.screenHeightDp / LocalFitScale.current >= 480

/** Landscape window (tablet or phone): the tabs and play controls share one row to save height. */
@Composable
fun isLandscapeWindow(): Boolean {
    val c = LocalConfiguration.current
    return c.screenWidthDp > c.screenHeightDp
}
