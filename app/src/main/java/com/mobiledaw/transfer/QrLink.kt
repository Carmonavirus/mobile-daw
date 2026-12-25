package com.mobiledaw.transfer

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Base64

/**
 * Phone side of Transfer by QR. The connection itself is the same JavaScript the web app runs
 * (assets/qr/qr-transfer.js, WebRTC through PeerJS), here inside a hidden WebView, so phone and
 * laptop always speak exactly the same language. Scanning uses Google Play services' code
 * scanner: no camera permission, the scanner screen comes from Play services.
 *
 * Web twin: web/app/src/wasmJsMain/kotlin/twin/QrLink.kt.
 */
class QrLink(private val context: Context, private val onEvent: (String) -> Unit) {

    /** The phone can scan; the web app can only show codes. */
    val canScan: Boolean get() = true

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var loaded = false
    private var pending: String? = null

    @Volatile private var source: RandomAccessFile? = null
    @Volatile private var sink: FileOutputStream? = null
    @Volatile private var target: File? = null

    /** Opens Play services' QR scanner; [done] gets the text, null when cancelled, or an error. */
    fun scan(activity: Context, done: (Result<String?>) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        runCatching {
            GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { done(Result.success(it.rawValue ?: "")) }
                .addOnCanceledListener { done(Result.success(null)) }
                .addOnFailureListener { done(Result.failure(it)) }
        }.onFailure { done(Result.failure(it)) }
    }

    /**
     * Starts the link: shows a code ([code] null) or joins one. [send] is the project .zip to
     * send; when receiving, the file arrives in [receiveTo] and a {"t":"file"} event follows.
     */
    fun start(code: String?, role: String, send: File?, name: String, sounds: Int, receiveTo: File) {
        closeFiles()
        source = send?.let { RandomAccessFile(it, "r") }
        target = receiveTo
        val opts = JSONObject()
            .put("host", code == null)
            .put("role", role)
            .put("name", name)
            .put("size", send?.length() ?: 0L)
            .put("sounds", sounds)
        if (code != null) opts.put("code", code)
        run("dawQrStart(${JSONObject.quote(opts.toString())})")
    }

    /** Receiver: tells the sender whether the project opened. */
    fun reply(ok: Boolean, text: String) = run("dawQrReply($ok, ${JSONObject.quote(text)})")

    fun stop() {
        if (loaded) web?.evaluateJavascript("dawQrStop()", null)
        pending = null
        closeFiles()
    }

    private fun closeFiles() {
        runCatching { source?.close() }
        runCatching { sink?.close() }
        source = null
        sink = null
    }

    private fun run(js: String) {
        val w = webView()
        if (loaded) w.evaluateJavascript(js, null) else pending = js
    }

    /** Keeps the hidden WebView in the open dialog (and the screen on while it's there). */
    @Composable
    fun Engine() {
        AndroidView(
            factory = {
                webView().also { w ->
                    (w.parent as? ViewGroup)?.removeView(w)
                    w.keepScreenOn = true
                }
            },
            modifier = Modifier.size(1.dp),
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(): WebView = web ?: WebView(context.applicationContext).also { w ->
        web = w
        w.settings.javaScriptEnabled = true
        w.addJavascriptInterface(Bridge(), "DawQr")
        w.webViewClient = WebViewClient()
        fun asset(name: String) = context.assets.open("qr/$name").use { it.readBytes().decodeToString() }
        val html = "<!doctype html><html><head><meta charset=\"utf-8\"></head><body>" +
            "<script>${asset("peerjs.min.js")}</script>" +
            "<script>${asset("qr-transfer.js")}</script>" +
            "<script>${asset("android.js")}</script>" +
            "</body></html>"
        // An https base makes it a secure page, as WebRTC expects.
        w.loadDataWithBaseURL("https://mobile-daw.app/", html, "text/html", "utf-8", null)
    }

    /** Called from JavaScript, on the WebView's bridge thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun loaded() = main.post {
            loaded = true
            pending?.let { web?.evaluateJavascript(it, null) }
            pending = null
        }

        @JavascriptInterface
        fun event(json: String) { main.post { onEvent(json) } }

        @JavascriptInterface
        fun read(offset: Double, length: Int): String {
            val f = source ?: return ""
            val buf = ByteArray(length)
            synchronized(f) {
                f.seek(offset.toLong())
                f.readFully(buf)
            }
            return Base64.getEncoder().encodeToString(buf)
        }

        @JavascriptInterface
        fun begin(meta: String) {
            val t = target ?: return
            runCatching { sink?.close() }
            t.parentFile?.mkdirs()
            sink = FileOutputStream(t)
        }

        @JavascriptInterface
        fun write(b64: String) {
            sink?.write(Base64.getDecoder().decode(b64))
        }

        @JavascriptInterface
        fun finish() {
            runCatching { sink?.close() }
            sink = null
            main.post { onEvent("{\"t\":\"file\"}") }
        }
    }
}
