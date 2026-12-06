// Web version of app/src/main/java/com/mobiledaw/transfer/QrLink.kt: the same connection script
// (assets/qr/qr-transfer.js) runs right in the page. The web app shows codes; it can't scan.
@file:Suppress("PackageDirectoryMismatch", "UNUSED_PARAMETER")

package com.mobiledaw.transfer

import android.content.Context
import androidx.compose.runtime.Composable
import com.mobiledaw.web.toJs
import com.mobiledaw.web.toKotlin
import org.khronos.webgl.Int8Array
import java.io.File

private external fun dawQrStart(opts: String, bytes: Int8Array?, onEvent: (String) -> Unit, onFile: (Int8Array) -> Unit)
private external fun dawQrReply(ok: Boolean, text: String)
private external fun dawQrStop()

class QrLink(private val context: Context, private val onEvent: (String) -> Unit) {
    val canScan: Boolean get() = false

    fun scan(activity: Context, done: (Result<String?>) -> Unit) = done(Result.success(null))

    fun start(code: String?, role: String, send: File?, name: String, sounds: Int, receiveTo: File) {
        val bytes = send?.readBytes()
        val opts = buildString {
            append("{\"host\":").append(code == null)
            append(",\"role\":\"").append(role).append('"')
            append(",\"name\":").append(jsonString(name))
            append(",\"size\":").append(bytes?.size ?: 0)
            append(",\"sounds\":").append(sounds)
            if (code != null) append(",\"code\":").append(jsonString(code))
            append('}')
        }
        dawQrStart(opts, bytes?.toJs(), { onEvent(it) }) { data ->
            runCatching {
                receiveTo.parentFile?.mkdirs()
                receiveTo.writeBytes(data.toKotlin())
            }
            onEvent("{\"t\":\"file\"}")
        }
    }

    fun reply(ok: Boolean, text: String) = dawQrReply(ok, text)

    fun stop() = dawQrStop()

    @Composable
    fun Engine() {}

    private fun jsonString(s: String) = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append(' ')
            else -> append(c)
        }
        append('"')
    }
}
