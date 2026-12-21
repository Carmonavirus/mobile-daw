package com.mobiledaw

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Settings → Versions → Update, inside the app: checks the "latest-build" GitHub release,
 * downloads the newest APK with a progress bar and hands it to Android's installer, so the
 * browser is never needed. The release notes carry "build N" (CI's run number, which is also
 * the APK's versionCode), so the app can tell whether the published build is newer than itself.
 */
object AppUpdater {
    private const val RELEASE_API = "https://api.github.com/repos/Carmonavirus/mobile-daw/releases/tags/latest-build"
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        /** [build] is null when the release doesn't say which build it is (older releases). */
        data class Available(val build: Int?) : State
        data class Downloading(val percent: Int) : State
        /** Downloaded and checked; [needsPermission] means Android must first allow installs from this app. */
        data class Ready(val needsPermission: Boolean) : State
        data class Failed(val message: String) : State
    }

    var state: State by mutableStateOf(State.Idle)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private fun apkFile(context: Context) = File(File(context.cacheDir, "updates").apply { mkdirs() }, "mobile-daw.apk")

    private fun currentBuild(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    /** One tap on the Update button: check, then download, then install, depending on where we are. */
    fun onUpdateTapped(context: Context) {
        val app = context.applicationContext
        when (state) {
            is State.Checking, is State.Downloading -> Unit
            is State.Available -> download(app)
            is State.Ready -> install(context)
            else -> check(app, downloadIfNewer = true)
        }
    }

    fun cancel() {
        job?.cancel()
        state = State.Idle
    }

    /** Quiet check (e.g. when Settings opens) so the button can say "Update available". */
    fun checkQuietly(context: Context) {
        if (state == State.Idle || state == State.UpToDate || state is State.Failed) check(context.applicationContext, downloadIfNewer = false)
    }

    private fun check(context: Context, downloadIfNewer: Boolean) {
        job?.cancel()
        state = State.Checking
        job = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchPublishedBuild() } }
            result.onFailure {
                state = if (downloadIfNewer) State.Failed("Couldn't reach the update server. Check your internet and try again.") else State.Idle
                return@launch
            }
            val (build, updatedAt) = result.getOrThrow()
            val newer = when {
                build != null -> build > currentBuild(context)
                // No build number in the notes: newer if it was published well after this APK was built.
                updatedAt != null -> updatedAt > BuildConfig.BUILD_TIME + 10 * 60_000L
                else -> true
            }
            if (!newer) {
                apkFile(context).delete()
                state = State.UpToDate
            } else {
                state = State.Available(build)
                if (downloadIfNewer) download(context)
            }
        }
    }

    /** (build number from the notes, asset upload time in epoch millis). */
    private fun fetchPublishedBuild(): Pair<Int?, Long?> {
        val conn = URL(RELEASE_API).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val build = Regex("""\bbuild (\d+)""").find(json.optString("body"))?.groupValues?.get(1)?.toIntOrNull()
            val assets = json.optJSONArray("assets")
            var updatedAt: Long? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == "mobile-daw.apk") {
                    updatedAt = runCatching { java.time.Instant.parse(a.getString("updated_at")).toEpochMilli() }.getOrNull()
                }
            }
            return build to updatedAt
        } finally {
            conn.disconnect()
        }
    }

    /** GitHub answers with a redirect to its download host; follow it by hand to be safe. */
    private fun openFollowingRedirects(start: URL): HttpURLConnection {
        var url = start
        repeat(6) {
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            if (code in 300..399) {
                url = URL(url, conn.getHeaderField("Location"))
                conn.disconnect()
            } else {
                if (code != 200) { conn.disconnect(); error("HTTP $code") }
                return conn
            }
        }
        error("Too many redirects")
    }

    private fun download(context: Context) {
        job?.cancel()
        state = State.Downloading(0)
        job = scope.launch {
            val file = apkFile(context)
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val part = File(file.parentFile, file.name + ".part")
                    val conn = openFollowingRedirects(URL(AppInfo.LATEST_APK_URL))
                    try {
                        val total = conn.contentLengthLong
                        var done = 0L
                        var lastPercent = -1
                        conn.inputStream.use { input ->
                            part.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (total > 0) {
                                        val p = (done * 100 / total).toInt()
                                        if (p != lastPercent) {
                                            lastPercent = p
                                            withContext(Dispatchers.Main) { state = State.Downloading(p) }
                                        }
                                    }
                                }
                            }
                        }
                        if (total > 0 && done != total) error("Download was cut off")
                    } finally {
                        conn.disconnect()
                    }
                    // Only hand Android a file that really is this app.
                    val info = context.packageManager.getPackageArchiveInfo(part.path, 0)
                    if (info?.packageName != context.packageName) {
                        part.delete()
                        error("The downloaded file isn't a Mobile DAW build")
                    }
                    file.delete()
                    if (!part.renameTo(file)) error("Couldn't save the update")
                }
            }
            ok.onFailure {
                if (it is kotlinx.coroutines.CancellationException) return@launch
                state = State.Failed("Download failed (${it.message ?: "unknown error"}). Tap Update to try again.")
                return@launch
            }
            state = State.Ready(needsPermission = !canInstall(context))
            install(context)
        }
    }

    private fun canInstall(context: Context) =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    private fun install(context: Context) {
        val file = apkFile(context)
        if (!file.exists()) {
            state = State.Idle
            onUpdateTapped(context)
            return
        }
        if (!canInstall(context)) {
            // One-time Android switch: "Allow from this source". Coming back and tapping Install finishes it.
            state = State.Ready(needsPermission = true)
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return
        }
        state = State.Ready(needsPermission = false)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            state = State.Failed("Android couldn't open the installer. Tap Update to try again.")
        }
    }

    /** Short line for under the Update button. */
    fun statusText(state: State): String? = when (state) {
        State.Idle -> null
        State.Checking -> "Checking for a newer build…"
        State.UpToDate -> "You're on the newest build."
        is State.Available -> "A newer build is ready" + (state.build?.let { " (build $it)" } ?: "") + ". Tap Update."
        is State.Downloading -> "Downloading the update… ${state.percent}%"
        is State.Ready -> if (state.needsPermission)
            "Turn on \"Allow from this source\" for Mobile DAW, come back, then tap Install."
        else "Downloaded. Tap Install to finish (your projects are kept)."
        is State.Failed -> state.message
    }

    fun buttonLabel(state: State): String = when (state) {
        State.Checking -> "Checking…"
        is State.Downloading -> "${state.percent}%"
        is State.Ready -> "Install"
        else -> "Update"
    }
}
