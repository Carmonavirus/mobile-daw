// Web version of app/src/main/java/com/mobiledaw/audio/AudioDevices.kt: the browser's speakers and
// mics (navigator.mediaDevices in platform.js). The output is switched with AudioContext.setSinkId
// where the browser has it (Chrome, Edge); the mic with getUserMedia's deviceId everywhere.
@file:Suppress("PackageDirectoryMismatch", "UNUSED_PARAMETER")

package com.mobiledaw.audio

import android.content.Context

private external fun audioDevicesList(done: (String) -> Unit)
private external fun audioCanPickOutput(): Boolean
private external fun audioNeedNames(): Boolean
private external fun audioSetOutput(id: String)
private external fun audioSetInput(id: String)
private external fun audioWatch(onChange: () -> Unit)
private external fun askMicPermission(done: (Boolean) -> Unit)
private external fun audioActualOutput(): String
private external fun audioIsMobile(): Boolean

object AudioDevices {
    val outputNote: String?
        get() = if (audioCanPickOutput()) null
        else "This browser always plays to the system's output. Change it in your computer's or phone's sound settings (on iPhone, Control Center)."
    val inputNote: String? = null
    val needsPermissionForNames: Boolean get() = audioNeedNames()
    fun askForNames(done: () -> Unit) = askMicPermission { done() }

    private var watching = false
    /** Output names from the last [list], by device id, and the system default's name. */
    private var outputNames: Map<String, String> = emptyMap()
    private var defaultOutputName = ""

    /** What a speaker with no name is called here: a laptop's, or a phone's / tablet's own. */
    val builtInSpeakerName: String get() = if (audioIsMobile()) "This device's speaker" else "Computer speakers"

    /**
     * The output the sound goes to, for Settings → Audio sync. Follows the Output picked in
     * Settings → Audio devices (or the system default on Automatic). [engineDeviceId] is unused here.
     */
    fun current(context: Context, chosenKey: String?, engineDeviceId: Int): OutputDevice {
        val id = if (audioCanPickOutput()) audioActualOutput() else ""
        val named = if (id.isNotEmpty()) outputNames[id] else null
        if (named != null) return OutputDevice("web:$id", named, looksWireless(named))
        // Picked, but the browser is hiding names until the mic is allowed.
        if (id.isNotEmpty()) return OutputDevice("web:$id", "The output picked in Audio devices", false)
        val def = defaultOutputName.removePrefix("Default - ").removePrefix("Default – ").trim()
        if (def.isNotEmpty()) return OutputDevice("web:default:$def", def, looksWireless(def))
        return OutputDevice("web:default", builtInSpeakerName, false)
    }

    // Browsers don't say how a device is connected, so guess from its name.
    private val WIRELESS_NAME = Regex(
        "bluetooth|airpods|beats|buds|\\bear ?\\(|\\bear\\b|headset|hands-?free|jabra|bose|sony wh|sony wf|\\bwh-|\\bwf-|soundcore|jbl|skullcandy|sennheiser momentum|pixel buds",
        RegexOption.IGNORE_CASE,
    )
    private fun looksWireless(name: String) = WIRELESS_NAME.containsMatchIn(name)

    fun list(context: Context, done: (outputs: List<AudioPort>, inputs: List<AudioPort>) -> Unit) {
        audioDevicesList { text ->
            val outs = ArrayList<AudioPort>()
            val ins = ArrayList<AudioPort>()
            val names = HashMap<String, String>()
            var def = ""
            for (line in text.lines()) {
                val parts = line.split('\t')
                if (parts.size < 3) continue
                val (kind, id, label) = parts
                if (kind == "def") { def = label.trim(); continue }
                if (kind == "out" && label.isNotBlank()) names[id] = label.trim()
                if (kind == "out" && !audioCanPickOutput()) continue
                val list = if (kind == "in") ins else outs
                list += AudioPort(id, label.ifBlank { if (kind == "in") "Microphone ${ins.size + 1}" else "Speaker ${outs.size + 1}" })
            }
            outputNames = names
            defaultOutputName = def
            done(outs, ins)
        }
    }

    fun useOutput(context: Context, key: String?) = audioSetOutput(key.orEmpty())

    fun useInput(context: Context, key: String?) = audioSetInput(key.orEmpty())

    fun watch(context: Context, onChange: () -> Unit) {
        if (watching) return
        watching = true
        audioWatch(onChange)
    }
}
