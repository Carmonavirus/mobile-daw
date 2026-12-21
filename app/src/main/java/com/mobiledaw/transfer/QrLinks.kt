package com.mobiledaw.transfer

/** What a Transfer-by-QR code holds: the pairing code and what the showing device does. */
fun qrLink(code: String, role: String) = "mobiledaw://qr/$code/$role"

/**
 * (code, role of the device showing it: "send", "receive", or "fl" for the Mobile DAW Link plugin
 * in FL Studio, which receives the open song as stems + MIDI), or null when [text] isn't one of ours.
 */
fun parseQrLink(text: String): Pair<String, String>? {
    val m = Regex("^mobiledaw://qr/([a-z0-9]{6,40})/(send|receive|fl)/?$").find(text.trim()) ?: return null
    return m.groupValues[1] to m.groupValues[2]
}
