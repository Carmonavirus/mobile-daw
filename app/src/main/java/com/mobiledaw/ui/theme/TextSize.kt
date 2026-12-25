package com.mobiledaw.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * The app's own text size (Settings → Appearance → Text size). The phone's Font size setting is
 * ignored (see [FitToScreen]) so every phone looks the same; this lets someone who wants bigger
 * text choose it inside the app instead. 100 % is the size the app was designed at.
 *
 * Android: the activity applies it as its font scale in attachBaseContext, so dialogs and popups
 * (their own windows) follow it too, and is rebuilt when it changes ([onChanged]). Web: Compose's
 * dialogs share the page's density, so [FitToScreen] providing it is enough.
 */
object TextSize {
    /** The choices, in percent. Kept to 130 % at most so button labels still fit on a phone. */
    val options = listOf(85 to "Small", 100 to "Default", 115 to "Large", 130 to "Larger")

    private const val PREFS = "text_size"
    private const val KEY = "percent"

    var percent by mutableIntStateOf(100)
        private set

    val scale: Float get() = percent / 100f

    /** Set by the Android activity to rebuild itself with the new size. */
    var onChanged: (() -> Unit)? = null

    fun load(context: Context) {
        percent = clamp(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 100))
    }

    fun save(context: Context, value: Int) {
        val v = clamp(value)
        if (v == percent) return
        percent = v
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, v).apply()
        onChanged?.invoke()
    }

    private fun clamp(v: Int) = options.map { it.first }.minByOrNull { kotlin.math.abs(it - v) } ?: 100
}
