package com.mobiledaw.transfer

/** What a Transfer-by-QR code holds: the pairing code and what the showing device does. */
fun qrLink(code: String, role: String) = "mobiledaw://qr/$code/$role"

/** (code, role of the device showing it: "send" or "receive"), or null when [text] isn't one of ours. */
fun parseQrLink(text: String): Pair<String, String>? {
    val m = Regex("^mobiledaw://qr/([a-z0-9]{6,40})/(send|receive)/?$").find(text.trim()) ?: return null
    return m.groupValues[1] to m.groupValues[2]
}
