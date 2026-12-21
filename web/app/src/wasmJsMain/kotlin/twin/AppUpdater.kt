// Web twin of the APK's in-app updater: the web app updates itself on reload (service worker),
// so Update just keeps its old behaviour of opening the APK download.
package com.mobiledaw

import android.content.Context

object AppUpdater {
    sealed interface State {
        data object Idle : State
        data class Downloading(val percent: Int) : State
    }

    val state: State = State.Idle

    fun onUpdateTapped(context: Context) = AppInfo.openLatestDownload(context)
    fun cancel() {}
    fun checkQuietly(context: Context) {}
    fun statusText(state: State): String? = null
    fun buttonLabel(state: State): String = "Update"
}
