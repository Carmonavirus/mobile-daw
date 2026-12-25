@file:Suppress("PackageDirectoryMismatch")

package com.mobiledaw

/** Like the APK's generated BuildConfig; the build time comes from the page (see platform.js). */
internal object BuildConfig {
    val BUILD_TIME: Long get() = com.mobiledaw.web.WebBuild.TIME
    /** "build <commit>" on the live site, "local build" when run from a dev server. */
    val BUILD_LABEL: String get() = com.mobiledaw.web.WebBuild.VERSION.let {
        if (it.startsWith("web-")) "build ${it.removePrefix("web-")}" else "local build"
    }
    const val DEBUG = false
}
