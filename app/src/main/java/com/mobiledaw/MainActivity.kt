package com.mobiledaw

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import com.mobiledaw.ui.DawApp
import com.mobiledaw.ui.theme.DawColors
import com.mobiledaw.ui.theme.DawTheme
import com.mobiledaw.ui.theme.ThemeStore

class MainActivity : ComponentActivity() {
    private val vm: DawViewModel by viewModels()

    /** True when this activity replaces one that went away for a config change (onStop skipped onPause). */
    private var resumedFromConfigChange = false

    /** Rebuilds the activity so a new Text size reaches every window (see TextSize). */
    private val rebuild: () -> Unit = { recreate() }

    /**
     * Same UI size on every phone. The phone's own Display size and Font size settings are
     * replaced here, before anything is drawn: a phone is laid out as if its short side were
     * [com.mobiledaw.ui.theme.PHONE_WIDTH] wide, with the app's own Text size (Settings). Doing it on the activity
     * (not only inside Compose) also covers dialogs and popups, which get their own window and
     * read the density from the activity again. Tablets keep their density.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val res = newBase.resources
        val dm = res.displayMetrics
        val override = Configuration()
        // The phone's Font size is ignored; the app's own Text size setting is used instead.
        com.mobiledaw.ui.theme.TextSize.load(newBase)
        override.fontScale = com.mobiledaw.ui.theme.TextSize.scale
        val shortPx = minOf(dm.widthPixels, dm.heightPixels)
        if (res.configuration.smallestScreenWidthDp in 1 until TABLET_MIN_DP && shortPx > 0) {
            val phoneDp = com.mobiledaw.ui.theme.PHONE_WIDTH.value
            val dpi = (shortPx * 160f / phoneDp).toInt()
            val native = res.configuration.densityDpi
            override.densityDpi = dpi.coerceIn((native * 0.6f).toInt(), (native * 1.4f).toInt())
        }
        applyOverrideConfiguration(override)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resumedFromConfigChange = savedInstanceState?.getBoolean(KEY_CONFIG_CHANGE) == true
        allowRotationOnTablets()
        // Google sign-in for Drive sync shows its consent screen over this activity.
        com.mobiledaw.cloud.CloudPlatform.attach(this)
        ThemeStore.load(this)
        // A new Text size is rebuilt into the activity's font scale, so every dialog follows it.
        com.mobiledaw.ui.theme.TextSize.onChanged = rebuild
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(transparent, transparent),
            navigationBarStyle = SystemBarStyle.light(transparent, transparent),
        )
        setContent {
            // Dark icons on light themes, light icons on dark themes.
            val dark = DawColors.IsDark
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            DawTheme { DawApp(vm) }
        }
        // Opened with "Share" or "Open with" on an audio file (not again after a rotation/restore).
        if (savedInstanceState == null) vm.receiveShared(intent)
    }

    /**
     * Tablets (smallest side 600dp or more) turn freely, like any app. Phones also turn to
     * landscape, but only after a 3-second countdown (see [PhoneTurn]), so a phone tilted by
     * accident while working doesn't flip. Rotation is handled in place (configChanges in the
     * manifest), so the activity isn't recreated and playback keeps going.
     */
    private val isTablet get() = resources.configuration.smallestScreenWidthDp >= TABLET_MIN_DP

    private val phoneTurn by lazy {
        PhoneTurn(
            context = this,
            onCountdown = { vm.turnCountdown = it },
            onTurn = { landscape ->
                requestedOrientation =
                    if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            },
        )
    }

    private fun allowRotationOnTablets() {
        if (isTablet) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        } else {
            // A phone keeps whatever it was turned to before (e.g. after coming back to the app).
            phoneTurn.landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // A foldable opening or closing changes the smallest width: follow it.
        val tablet = newConfig.smallestScreenWidthDp >= TABLET_MIN_DP
        if (tablet) {
            phoneTurn.cancel()
            if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_FULL_USER) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            }
        } else if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_FULL_USER) {
            // Folded back into a phone: start upright, the countdown handles turning from here.
            phoneTurn.landscape = false
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isTablet) phoneTurn.start()
    }

    override fun onPause() {
        phoneTurn.stop()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.receiveShared(intent)
    }

    override fun onStart() {
        super.onStart()
        if (resumedFromConfigChange) {
            resumedFromConfigChange = false
            return
        }
        vm.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_CONFIG_CHANGE, isChangingConfigurations)
    }

    override fun onStop() {
        // Never stop the music just because the screen is being rebuilt (e.g. a rotation).
        if (isChangingConfigurations) {
            super.onStop()
            return
        }
        vm.onPause()
        super.onStop()
    }

    override fun onDestroy() {
        if (com.mobiledaw.ui.theme.TextSize.onChanged === rebuild) com.mobiledaw.ui.theme.TextSize.onChanged = null
        super.onDestroy()
    }

    private companion object {
        const val TABLET_MIN_DP = 600
        const val KEY_CONFIG_CHANGE = "config_change"
    }
}
