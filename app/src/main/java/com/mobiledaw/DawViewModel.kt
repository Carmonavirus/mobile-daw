package com.mobiledaw

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobiledaw.audio.NativeEngine
import com.mobiledaw.audio.Recorder
import com.mobiledaw.audio.StretchCache
import com.mobiledaw.audio.WavDecoder
import com.mobiledaw.model.stepPitch
import com.mobiledaw.model.isChopped
import com.mobiledaw.model.KitLibrary
import com.mobiledaw.model.AudioClip
import com.mobiledaw.model.Channel
import com.mobiledaw.model.Clip
import com.mobiledaw.model.DemoProject
import com.mobiledaw.model.Effect
import com.mobiledaw.model.EffectType
import com.mobiledaw.model.ClipSettings
import com.mobiledaw.model.EqSettings
import com.mobiledaw.model.MASTER_TRACK_ID
import com.mobiledaw.model.channelFxId
import com.mobiledaw.model.MAX_EFFECTS
import com.mobiledaw.model.MAX_MIXER_TRACKS
import com.mobiledaw.model.MixerTrack
import com.mobiledaw.model.PitchSettings
import com.mobiledaw.model.Instrument
import com.mobiledaw.model.Note
import com.mobiledaw.model.Pattern
import com.mobiledaw.model.Project
import com.mobiledaw.model.ProjectStore
import com.mobiledaw.model.SequenceCompiler
import com.mobiledaw.model.TICKS_PER_BAR
import com.mobiledaw.model.TICKS_PER_BEAT
import com.mobiledaw.model.TICKS_PER_STEP
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tab(val label: String) { PLAYLIST("Playlist"), RACK("Rack"), PIANO("Piano"), MIXER("Mixer") }

/** PATTERN loops the selected pattern; SONG plays the playlist arrangement. */
enum class PlayMode { PATTERN, SONG }

/** A side of the wide-screen split view. */
enum class PaneSide { LEFT, RIGHT }

/** Where a mic recording is: idle, counting in (1, 2, 3, GO) or recording. */
enum class TakeState { IDLE, COUNTING, RECORDING }

class DawViewModel(app: Application) : AndroidViewModel(app) {
    /** The application, for code below that runs after construction (files, content resolver). */
    private val ctx: Application = app
    private val store = ProjectStore(app)
    val kits = KitLibrary(app)
    private val templateStore = com.mobiledaw.model.TemplateStore(app)
    var templates by mutableStateOf(templateStore.list())
        private set

    /** Which sample path each engine channel slot currently holds. */
    private val loadedSamples = arrayOfNulls<String>(NativeEngine.MAX_CHANNELS)
    /** SoundFont hits we know how to record, by pseudo path: (bank, preset, key). */
    private val soundFontHits = HashMap<String, Triple<Int, Int, Int>>()
    private val samplePeakCache = HashMap<String, Float>()

    // The patch each engine slot last received, so unchanged sounds aren't resent.
    // Declared before init{} because syncEngine()/syncSynth() (run from init) reads it.
    private val sentPatches = arrayOfNulls<com.mobiledaw.model.SynthPatch>(NativeEngine.MAX_CHANNELS)
    /** Imported wavetables sent to each engine slot (paths), like [sentPatches]. */
    private val sentTables = arrayOfNulls<String>(NativeEngine.MAX_CHANNELS)

    /** Bumped when an imported wavetable finished loading, so the editor redraws it. */
    var wavetablesLoaded by mutableIntStateOf(0)
        private set

    /** What each engine slot was last sent with setMacroPatch, so syncs don't resend it. */
    private val sentPlaits = arrayOfNulls<com.mobiledaw.model.PlaitsPatch>(NativeEngine.MAX_CHANNELS)
    /** The Macro channel whose Plaits synth screen is open, or null. */
    var plaitsEditorChannelId by mutableStateOf<Long?>(null)
        private set

    // What each engine effect slot last received, so unchanged effects aren't resent.
    // Also declared before init{} (syncEngine() -> syncMixer() reads it).
    private val sentEffects = HashMap<Int, Pair<Int, FloatArray>>()
    // Type and on/off each engine effect slot last received (every channel has a chain, so
    // resending them all on each knob move would be hundreds of calls).
    private val sentSlots = HashMap<Int, Int>()

    /** Mixer track meters, by position in [Project.mixerTracks]. Before init{}: its loop writes it. */
    var trackLevels by mutableStateOf(FloatArray(NativeEngine.MAX_INSERTS))
        private set
    private val sampleCache = object : LinkedHashMap<String, WavDecoder.Decoded>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WavDecoder.Decoded>?) = size > 48
    }

    // Audio clips pitched with Stretch / Vocal play a rendered copy (see stretchedSample). Before
    // init{}: syncEngine() reads these.
    private val stretchPending = HashSet<String>()
    private val stretchFailed = HashSet<String>()

    /** Clip sounds being rendered at a new pitch right now, by [stretchKey]. */
    var stretchingKeys by mutableStateOf(emptySet<String>())
        private set

    // Declared before init {} below, which syncs the engine and needs them.
    /** SoundFonts, SFZ, synth engine presets, online libraries and credits. */
    val sounds = com.mobiledaw.sound.SoundSources(app)

    /** Which SFZ each engine slot holds. */
    private val loadedSources = arrayOfNulls<String>(NativeEngine.MAX_CHANNELS)

    /** Slice edges each engine slot was last given (sample chop), so unchanged ones aren't resent. */
    private val sentSlices = arrayOfNulls<List<Float>>(NativeEngine.MAX_CHANNELS)
    private val sentRegions = arrayOfNulls<List<Float>>(NativeEngine.MAX_CHANNELS)

    /** Where each sound sits inside a shared clip slot's sample (in frames), and its rate. */
    private class ClipPack(val key: String, val starts: IntArray, val lengths: IntArray, val rates: FloatArray)

    /**
     * Must stay above init {}: init calls syncEngine(), which reads this for any project with
     * audio clips. Declared below init it was still null there, and the app crashed on launch.
     */
    private val clipPacks = arrayOfNulls<ClipPack>(NativeEngine.MAX_CHANNELS)
    private val pendingFontLoads = mutableSetOf<String>()

    /** True while a SoundFont is being read into memory (takes a second or two). */
    var loadingSoundFont by mutableStateOf(false)
        private set

    /** Bumped after an import so the kit browser refreshes. */
    var kitsVersion by mutableStateOf(0)
        private set
    var importing by mutableStateOf(false)
        private set
    var importMessage by mutableStateOf<String?>(null)

    /** Every playlist edit (clips, audio clips, rows) is one step; see [com.mobiledaw.model.PlaylistHistory]. */
    private val playlistHistory = com.mobiledaw.model.PlaylistHistory()
    private var playlistHistoryVersion by mutableIntStateOf(0)
    private var restoringPlaylist = false

    var project by mutableStateOf(loadInitial())
        private set
    var tab by mutableStateOf(Tab.RACK)

    /**
     * Wide screens (tablet in landscape) show two screens side by side: Playlist + Rack on the
     * Playlist tab, Rack + Piano roll on the Rack tab. Set by the UI from the window width.
     */
    var wideLayout by mutableStateOf(false)

    /** Phone turning to/from landscape: the 3, 2, 1 countdown that blocks the screen first. */
    var turnCountdown by mutableStateOf<TurnCountdown?>(null)

    /**
     * Wide-screen split view, per tab: how much of the width the left pane takes (dragged with the
     * divider), and which pane, if any, the user closed. Kept for the session only.
     */
    val splitShare = androidx.compose.runtime.mutableStateMapOf<Tab, Float>()
    val splitHidden = androidx.compose.runtime.mutableStateMapOf<Tab, PaneSide>()

    /**
     * Mixer strips the user opened (keys like "master", "track-3", "ch-12"). Every strip starts
     * compact; a tap opens it to show its sliders and effects. Kept for the session only.
     */
    val mixerOpen = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    fun toggleMixerStrip(key: String) {
        if (mixerOpen[key] == true) mixerOpen.remove(key) else mixerOpen[key] = true
    }

    /** The second screen of a tab's split view is showing (wide layout and not closed). */
    private fun rightPaneShown(t: Tab) = wideLayout && tab == t && splitHidden[t] != PaneSide.RIGHT

    /** The piano roll is on screen: its own tab, or beside the rack on a wide screen. */
    val pianoVisible: Boolean get() = tab == Tab.PIANO || rightPaneShown(Tab.RACK)

    /** Go to the piano roll, unless it is (or can be) showing beside the rack. */
    fun showPianoRoll() {
        if (wideLayout && tab == Tab.RACK) splitHidden.remove(Tab.RACK) else tab = Tab.PIANO
    }

    /** Go to the channel rack, unless it is (or can be) showing beside the playlist. */
    fun showRack() {
        when {
            wideLayout && tab == Tab.PLAYLIST -> splitHidden.remove(Tab.PLAYLIST)
            wideLayout && tab == Tab.RACK -> splitHidden.remove(Tab.RACK)
            else -> tab = Tab.RACK
        }
    }
    var settingsOpen by mutableStateOf(false)

    private val prefs = app.getSharedPreferences("daw", android.content.Context.MODE_PRIVATE)

    /** Hear a sound when placing a step or note. Never while playing, so beats don't double up. */
    var previewOnEdit by mutableStateOf(prefs.getBoolean("preview_on_edit", true))
        private set

    fun changePreviewOnEdit(on: Boolean) {
        previewOnEdit = on
        prefs.edit().putBoolean("preview_on_edit", on).apply()
    }

    /** How many bars the channel rack shows side by side (pinch to change), 1..4. */
    var rackBars by mutableIntStateOf(prefs.getInt("rack_bars", 1).coerceIn(1, 4))
        private set

    fun changeRackBars(n: Int) {
        rackBars = n.coerceIn(1, 4)
        prefs.edit().putInt("rack_bars", rackBars).apply()
    }

    /**
     * Channel rack: hide channels that have notes in other patterns but none in the selected one,
     * so the rack only lists what the pattern being edited uses (plus unused channels).
     */
    var rackHideOtherPatterns by mutableStateOf(prefs.getBoolean("rack_hide_other_patterns", false))
        private set

    fun changeRackHideOtherPatterns(hide: Boolean) {
        rackHideOtherPatterns = hide
        prefs.edit().putBoolean("rack_hide_other_patterns", hide).apply()
    }

    /** Piano roll row labels: every note, or only notes in the project's key. */
    var labelAllNotes by mutableStateOf(prefs.getBoolean("label_all_notes", false))
        private set

    fun changeLabelAllNotes(all: Boolean) {
        labelAllNotes = all
        prefs.edit().putBoolean("label_all_notes", all).apply()
    }

    /**
     * Piano roll Play/Pause: off (default) = every press of Play starts from the beginning, and
     * Pause goes back there. On = Pause holds the spot and Play carries on from it (the "Resume" chip).
     */
    var pianoResume by mutableStateOf(prefs.getBoolean("piano_resume", false))
        private set

    fun changePianoResume(on: Boolean) {
        pianoResume = on
        prefs.edit().putBoolean("piano_resume", on).apply()
    }

    /** The moving soundwave above the play bar (piano roll). Off by default so the note grid gets the room; the "Wave" chip shows it. */
    var showWaveform by mutableStateOf(prefs.getBoolean("show_waveform", false))
        private set

    fun changeShowWaveform(on: Boolean) {
        showWaveform = on
        prefs.edit().putBoolean("show_waveform", on).apply()
    }

    // ---------------------------------------------------------------- output latency (Bluetooth sync)
    // Declared before init{}: the engine polling loop reads them.

    private val visualDelay = com.mobiledaw.audio.VisualDelay()
    private val latencyMeter = com.mobiledaw.audio.LatencyMeter()

    // ---------------------------------------------------------------- audio devices
    // Settings → Audio devices: which output the engine plays to and which mic takes record from.
    // Null = Automatic (the system decides). Remembered as device keys, see AudioDevices.

    var audioOutputs by mutableStateOf<List<com.mobiledaw.audio.AudioPort>>(emptyList())
        private set
    var audioInputs by mutableStateOf<List<com.mobiledaw.audio.AudioPort>>(emptyList())
        private set
    var chosenOutputKey by mutableStateOf(prefs.getString("audio_output", null)?.ifEmpty { null })
        private set
    var chosenInputKey by mutableStateOf(prefs.getString("audio_input", null)?.ifEmpty { null })
        private set

    /** Re-reads the device lists (the Settings section calls this when it opens). */
    fun refreshAudioDevices() {
        com.mobiledaw.audio.AudioDevices.list(getApplication<Application>()) { outs, ins ->
            audioOutputs = outs
            audioInputs = ins
            // On the web the output's name only arrives with the list.
            refreshOutputDevice()
        }
    }

    fun chooseOutput(key: String?) {
        chosenOutputKey = key
        prefs.edit().putString("audio_output", key.orEmpty()).apply()
        com.mobiledaw.audio.AudioDevices.useOutput(getApplication<Application>(), key)
        // Audio sync follows the new output right away (its delay and settings are per output).
        refreshOutputDevice()
    }

    fun chooseInput(key: String?) {
        chosenInputKey = key
        prefs.edit().putString("audio_input", key.orEmpty()).apply()
        com.mobiledaw.audio.AudioDevices.useInput(getApplication<Application>(), key)
    }

    /** Web: lets the browser show device names (it hides them until the mic is allowed). */
    fun allowAudioDeviceNames() = com.mobiledaw.audio.AudioDevices.askForNames { refreshAudioDevices() }

    private fun startAudioDevices() {
        val ctx = getApplication<Application>()
        com.mobiledaw.audio.AudioDevices.useOutput(ctx, chosenOutputKey)
        com.mobiledaw.audio.AudioDevices.useInput(ctx, chosenInputKey)
        com.mobiledaw.audio.AudioDevices.watch(ctx) { refreshAudioDevices() }
        refreshAudioDevices()
    }

    /** What the app is playing through right now (speaker, wired, or the earbuds' name). */
    var outputDevice by mutableStateOf(com.mobiledaw.audio.OutputDevice("speaker", com.mobiledaw.audio.AudioDevices.builtInSpeakerName, false))
        private set
    /** Delay the phone reports for that output, in ms; null until it has been measured. */
    var measuredLatencyMs by mutableStateOf<Int?>(null)
        private set
    /** Auto: follow the measured delay. Off: only [latencyOffsetMs]. Remembered per output. */
    var latencyAuto by mutableStateOf(true)
        private set
    /** Manual ms added to the measured delay (Auto), or the whole delay (Auto off). Per output. */
    var latencyOffsetMs by mutableIntStateOf(0)
        private set

    /**
     * Extra nudge for new recordings on this output, in ms: positive puts takes later, negative
     * earlier. For when the automatic line-up is off for a phone / earbuds pair. Per output.
     */
    var recordTimingMs by mutableIntStateOf(0)
        private set

    fun changeRecordTiming(ms: Int) {
        recordTimingMs = ms.coerceIn(-RECORD_TIMING_RANGE, RECORD_TIMING_RANGE)
        saveLatency()
    }

    /** Nudges an audio clip's sound earlier (negative) or later (positive) by [ms], clip stays put. */
    fun nudgeAudioTiming(id: Long, ms: Int) = updateAudioClip(id) { com.mobiledaw.model.ClipEdit.shiftTiming(it, ms, project.bpm) }

    /** Makes a recording's total timing fix the default for new takes on the current output. */
    fun useTimingForNewTakes(clip: AudioClip) = changeRecordTiming(clip.takeTimingMs + clip.timingMs)

    /** True when Auto is on but the phone gave no reading, so [estimatedLatencyMs] stands in. */
    val latencyEstimated: Boolean get() = latencyAuto && measuredLatencyMs == null

    private val estimatedLatencyMs: Int get() = if (outputDevice.wireless) 200 else 30

    /** How far the screen runs behind the engine, in ms: what you hear vs. what is drawn. */
    val uiDelayMs: Int
        get() = ((if (latencyAuto) measuredLatencyMs ?: estimatedLatencyMs else 0) + latencyOffsetMs)
            .coerceIn(0, com.mobiledaw.audio.VisualDelay.MAX_DELAY_MS)

    fun changeLatencyAuto(on: Boolean) {
        latencyAuto = on
        // Keep the total where it was when switching, so the slider doesn't jump the playhead.
        val measured = measuredLatencyMs ?: estimatedLatencyMs
        latencyOffsetMs = if (on) (latencyOffsetMs - measured).coerceIn(LATENCY_OFFSET_MIN, LATENCY_OFFSET_MAX)
        else (latencyOffsetMs + measured).coerceIn(0, com.mobiledaw.audio.VisualDelay.MAX_DELAY_MS)
        saveLatency()
    }

    fun changeLatencyOffset(ms: Int) {
        latencyOffsetMs = if (latencyAuto) ms.coerceIn(LATENCY_OFFSET_MIN, LATENCY_OFFSET_MAX)
        else ms.coerceIn(0, com.mobiledaw.audio.VisualDelay.MAX_DELAY_MS)
        saveLatency()
    }

    /** The Audio sync test tune that is looping, with when its current loop was started. */
    class LatencyTest(val notes: List<com.mobiledaw.model.LatencyTestTune.TestNote>) {
        /** uptimeMillis when the engine was told to play this loop; 0 before the first one. */
        var loopStartedAt by mutableLongStateOf(0L)
        /** The loop before, for the moments just after a restart that you haven't heard yet. */
        var previousLoopAt by mutableLongStateOf(0L)
    }

    var latencyTest by mutableStateOf<LatencyTest?>(null)
        private set
    private var latencyTestJob: Job? = null

    /**
     * Loops random notes in the preview slot so you can line the screen up with your earbuds.
     * [fresh] false keeps the notes playing now (for Play after Stop); true picks new ones.
     */
    fun startLatencyTest(fresh: Boolean = true) {
        if (playing || takeState != TakeState.IDLE) stopAllSound()
        stopAudition()
        val notes = latencyTest?.notes?.takeIf { !fresh }
            ?: com.mobiledaw.model.LatencyTestTune.randomNotes()
        val test = LatencyTest(notes)
        val pcm = com.mobiledaw.model.LatencyTestTune.render(notes)
        NativeEngine.setSample(NativeEngine.AUDITION_SLOT, pcm, null, com.mobiledaw.model.LatencyTestTune.SAMPLE_RATE.toFloat())
        latencyTest = test
        latencyTestJob?.cancel()
        latencyTestJob = viewModelScope.launch {
            val loop = com.mobiledaw.model.LatencyTestTune.LOOP_MS.toLong()
            var next = android.os.SystemClock.uptimeMillis()
            while (isActive && latencyTest === test) {
                NativeEngine.audition()
                // The real moment it was asked to play, so a late wake-up doesn't skew the screen.
                test.previousLoopAt = test.loopStartedAt
                test.loopStartedAt = android.os.SystemClock.uptimeMillis()
                next += loop
                delay((next - android.os.SystemClock.uptimeMillis()).coerceAtLeast(1))
            }
        }
    }

    fun stopLatencyTest() {
        if (latencyTest == null) return
        latencyTestJob?.cancel()
        latencyTestJob = null
        latencyTest = null
        NativeEngine.stopAudition()
    }

    private fun saveLatency() {
        val key = outputDevice.key
        prefs.edit()
            .putBoolean("latency_auto:$key", latencyAuto)
            .putInt("latency_offset:$key", latencyOffsetMs)
            .putInt("record_timing:$key", recordTimingMs)
            .apply()
    }

    private fun loadLatency() {
        val key = outputDevice.key
        latencyAuto = prefs.getBoolean("latency_auto:$key", true)
        latencyOffsetMs = prefs.getInt("latency_offset:$key", 0)
        recordTimingMs = prefs.getInt("record_timing:$key", 0)
    }

    /** Re-reads which output is in use and how late it is. Called about once a second. */
    private fun refreshOutputLatency() {
        refreshOutputDevice()
        // Never report less than the buffer alone adds.
        val floor = NativeEngine.bufferLatencyMs()
        val reading = NativeEngine.outputLatencyMs().let { if (it > 0 && floor > 0) maxOf(it, floor) else it }
        latencyMeter.add(reading)?.let { if (it != measuredLatencyMs) measuredLatencyMs = it }
    }

    /** Re-reads which output Audio sync is for: the one in use / picked in Settings → Audio devices. */
    private fun refreshOutputDevice() {
        val device = com.mobiledaw.audio.AudioDevices.current(getApplication<Application>(), chosenOutputKey, NativeEngine.outputDeviceId())
        if (device.key != outputDevice.key) {
            outputDevice = device
            latencyMeter.reset()
            measuredLatencyMs = null
            loadLatency()
        } else if (device != outputDevice) {
            outputDevice = device
        }
    }

    /** Shows the engine's state right away (no delay), e.g. after a jump while stopped. */
    private fun showLive(tick: Long) {
        visualDelay.clear()
        positionTicks = tick
    }
    var mode by mutableStateOf(PlayMode.PATTERN)
        private set
    var playing by mutableStateOf(false)
        private set
    var selectedPatternId by mutableLongStateOf(project.patterns.first().id)
        private set
    var selectedChannelId by mutableLongStateOf(project.channels.firstOrNull()?.id ?: 0L)
        private set

    /** Piano roll grid in ticks: the lines drawn and where notes snap. New notes use [newNoteLength]. */
    var drawLength by mutableStateOf(TICKS_PER_STEP * 2)

    /**
     * FL Studio-style "last note": clicking, moving or resizing a note in the piano roll makes it
     * the template, so the next new note gets its length and velocity. Null length = one grid step.
     * Kept for this session only; picking a grid in the dropdown goes back to the grid length.
     */
    var lastNoteLength by mutableStateOf<Int?>(null)
        private set
    var lastNoteVelocity by mutableIntStateOf(100)
        private set

    fun rememberNote(note: Note) {
        lastNoteLength = note.length.coerceAtLeast(1)
        lastNoteVelocity = note.velocity
    }

    /** Chooses a grid from the dropdown; new notes go back to one grid step long. */
    fun chooseGrid(ticks: Int) {
        drawLength = ticks
        lastNoteLength = null
        lastNoteVelocity = 100
    }

    /** Length for a new note: the last clicked/resized note's, else one grid step. */
    val newNoteLength: Int get() = lastNoteLength ?: drawLength

    /** A new piano-roll note at [start], shaped like the last note (length clipped to the pattern). */
    fun newNote(start: Int, pitch: Int, patternLength: Int): Note =
        Note(start, newNoteLength.coerceAtMost(patternLength - start).coerceAtLeast(1), pitch, lastNoteVelocity)

    // Live engine readings, refreshed ~30 times a second.
    var positionTicks by mutableLongStateOf(0L)
        private set
    /** Length of what is playing (the pattern or the whole song), in ticks. */
    var loopTicks by mutableIntStateOf(TICKS_PER_BAR)
        private set

    /**
     * The playlist's loop region in song ticks (start until end), or null for none. While it is
     * set, song playback starts at its start and jumps back there at its end, FL-style.
     */
    var loopRegion by mutableStateOf<IntRange?>(null)
        private set
    /** Loop button tapped: the next drag along the playlist's bar numbers picks the loop bars. */
    var loopPicking by mutableStateOf(false)

    var levels by mutableStateOf(FloatArray(NativeEngine.MAX_CHANNELS + 1))
        private set
    var scope by mutableStateOf(FloatArray(SCOPE_BINS))
        private set
    /**
     * Loudness of what has been heard over the last few seconds, oldest first, one value (0..1, on a
     * dB scale) per screen refresh. Drawn as the moving soundwave, so its peaks line up with the
     * kicks, snares and quiet parts of the song as they play.
     */
    var waveHistory by mutableStateOf(FloatArray(WAVE_HISTORY))
        private set

    /** Adds the loudest moment of the newest [SCOPE_BINS] slice (about one refresh's worth) to [waveHistory]. */
    private fun pushWave(scope: FloatArray) {
        val newest = (scope.size * 2 / 5).coerceAtLeast(1)
        var peak = 0f
        for (i in scope.size - newest until scope.size) peak = maxOf(peak, scope[i])
        val db = if (peak <= 1e-5f) -100f else 20f * kotlin.math.log10(peak)
        val v = ((db + WAVE_FLOOR_DB) / WAVE_FLOOR_DB).coerceIn(0f, 1f)
        val old = waveHistory
        val next = FloatArray(old.size)
        old.copyInto(next, 0, 1, old.size)
        next[next.size - 1] = v
        waveHistory = next
    }

    // Recording state. Declared before init{} because syncEngine() reads takeState.
    private val recorder = Recorder()
    private var takeJob: Job? = null

    /** Playlist record mode: the bottom bar turns into big play + record buttons. */
    var recordMode by mutableStateOf(false)
        private set
    var takeState by mutableStateOf(TakeState.IDLE)
        private set
    /** Count-in shown over the playlist: 1..4 while counting, then [COUNT_IN_GO]. Null when hidden. */
    var countIn by mutableStateOf<Int?>(null)
        private set

    /** Metronome click on every beat (accented on beat 1), made in the engine. Never bounced. Remembered. */
    var metronomeOn by mutableStateOf(prefs.getBoolean("metronome", false))
        private set

    fun toggleMetronome() {
        metronomeOn = !metronomeOn
        prefs.edit().putBoolean("metronome", metronomeOn).apply()
        NativeEngine.setMetronome(metronomeOn, BEATS_PER_BAR)
    }
    /** Where the current take starts and which lane it lands on. */
    var takeStartTick by mutableIntStateOf(0)
        private set
    var takeLane by mutableIntStateOf(0)
        private set
    /** Live peaks of the take being recorded, each covering Recorder.PEAK_MS. */
    var takePeaks by mutableStateOf(FloatArray(0))
        private set
    var micLevel by mutableStateOf(0f)
        private set
    var recordMessage by mutableStateOf<String?>(null)

    private var saveJob: Job? = null

    /** Google Drive sync of projects and their sounds (see [com.mobiledaw.cloud.CloudSync]). */
    val cloud = com.mobiledaw.cloud.CloudSync(app, store, viewModelScope).also { c ->
        // A save of unsaved edits first, so the sync sends what's on screen.
        c.beforeSync = { if (saveJob?.isActive == true) saveNow() }
        c.openProjectKey = { store.key(project.name) }
        c.onSynced = { applyCloudChanges(it) }
        store.onChange = { c.syncSoon() }
    }

    val selectedPattern: Pattern
        get() = project.pattern(selectedPatternId) ?: project.patterns.first()

    val selectedChannel: Channel?
        get() = project.channels.firstOrNull { it.id == selectedChannelId }

    // Declared before init {}: syncEngine reads it.
    /**
     * While the Chop panel's Play is on, the chop channel plays alone: every other channel in the
     * pattern is silent (and the playlist doesn't play). Ends on Stop/Pause or any other Play.
     */
    private var chopAudition: Long? = null

    init {
        syncEngine()
        startAudioDevices()
        loadLatency()
        cloud.syncSoon(1_000)
        viewModelScope.launch {
            var polls = 0
            while (isActive) {
                if (polls++ % 30 == 0) refreshOutputLatency()
                val now = System.nanoTime()
                val frame = com.mobiledaw.audio.VisualDelay.Frame(
                    now,
                    NativeEngine.positionTicks(),
                    FloatArray(NativeEngine.MAX_CHANNELS + 1).also { NativeEngine.readLevels(it) },
                    FloatArray(SCOPE_BINS).also { NativeEngine.readScope(it) },
                    FloatArray(NativeEngine.MAX_INSERTS).also { NativeEngine.readInsertLevels(it) },
                )
                // While playing, draw what is being heard now: the engine reading from uiDelayMs ago.
                // Stopped, show it live so taps and jumps answer at once.
                val shown = if (playing && uiDelayMs > 0) {
                    visualDelay.push(frame)
                    visualDelay.at(now, uiDelayMs) ?: frame
                } else {
                    visualDelay.clear()
                    frame
                }
                positionTicks = shown.tick
                levels = shown.levels
                scope = shown.scope
                pushWave(shown.scope)
                trackLevels = shown.trackLevels
                delay(33)
            }
        }
    }

    private fun loadInitial(): Project {
        val last = store.lastOpened()?.let { store.load(it) }
        return last ?: DemoProject.create().also { store.save(it) }
    }

    // ---------------------------------------------------------------- engine sync

    fun onResume() {
        visible = true
        // An export in progress owns the engine; the stream comes back when it is done.
        if (exporting) return
        NativeEngine.start()
        syncEngine()
        cloud.visible = true
        cloud.syncSoon(500)
    }

    fun onPause() {
        visible = false
        if (takeState != TakeState.IDLE) stopTake()
        // Leaving the app doesn't stop an export: it keeps rendering in the background.
        if (!exporting) applyPlaying(false)
        NativeEngine.stop()
        saveNow()
        cloud.visible = false
        cloud.syncSoon(0)
    }

    /** A sync brought new files: reload the open project if it changed, and its sounds. */
    private fun applyCloudChanges(r: com.mobiledaw.cloud.SyncResult) {
        var resync = false
        if (r.newSounds) {
            loadedSamples.fill(null)
            resync = true
        }
        if (store.key(project.name) in r.changedProjects) {
            val loaded = store.load(project.name)
            if (loaded != null && loaded != project) {
                saveJob?.cancel()
                undoSnapshot = null
                clearPianoHistory()
                project = loaded
                if (loaded.pattern(selectedPatternId) == null) selectedPatternId = loaded.patterns.first().id
                if (loaded.channels.none { it.id == selectedChannelId }) selectedChannelId = loaded.channels.firstOrNull()?.id ?: 0L
                resync = true
            }
        }
        if (resync) syncEngine()
    }

    private var visible = true

    private fun syncSlices(slot: Int, edges: List<Float>?) {
        if (sentSlices[slot] == edges) return
        sentSlices[slot] = edges
        NativeEngine.setChannelSlices(slot, edges?.toFloatArray())
    }

    private fun syncRegions(slot: Int, regions: List<Float>?) {
        if (sentRegions[slot] == regions) return
        sentRegions[slot] = regions
        NativeEngine.setChannelRegions(slot, regions?.toFloatArray())
    }

    private fun syncClipSlot(s: com.mobiledaw.model.ClipSlots.Slot) {
        val slot = s.index
        val clip = s.first
        NativeEngine.setChannel(slot, Instrument.SAMPLE.id, clip.gain, 0f, false, false)
        // A clip that keeps its tempo plays a copy rendered at the new pitch, at normal speed.
        val enginePitch = if (clip.keepsTempo) 0 else clip.pitchSemis
        NativeEngine.setChannelSampler(slot, false, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0.005f, 0f, enginePitch, clip.reverse)
        NativeEngine.setChannelBoost(slot, 1f)
        NativeEngine.setChannelClip(slot, true)
        syncSlices(slot, null)
        sentPatches[slot] = null
        // Each sound: its pitch-shifted copy when ready, else the original (in time) meanwhile.
        val sounds = s.sources.map { src ->
            val key = com.mobiledaw.model.ClipSlots.sourceKey(src)
            val stretched = if (key != src.path) stretchedSample(src, key) else null
            if (stretched != null) Triple(key, key, stretched) else Triple(key, src.path, decodeSample(src.path))
        }
        val packKey = sounds.joinToString("\u0000") { it.second }
        if (loadedSamples[slot] != packKey || clipPacks[slot]?.key != packKey) {
            val decoded = sounds.map { it.third }
            val starts = IntArray(decoded.size)
            val lengths = IntArray(decoded.size) { decoded[it]?.frames?.size ?: 0 }
            val rates = FloatArray(decoded.size) { decoded[it]?.sampleRate ?: 0f }
            val baseRate = rates.firstOrNull { it > 0f } ?: 0f
            if (decoded.size == 1) {
                // One sound: send it as it is (no copy).
                val d = decoded[0]
                NativeEngine.setSample(slot, d?.frames, d?.right, d?.sampleRate ?: 0f)
            } else {
                // Several small sounds: one after another, with a short silent gap between them.
                var total = 0
                for (i in decoded.indices) {
                    starts[i] = total
                    total += lengths[i] + PACK_GAP_FRAMES
                }
                val stereo = decoded.any { it?.right != null }
                val left = FloatArray(total)
                val right = if (stereo) FloatArray(total) else null
                decoded.forEachIndexed { i, d ->
                    if (d == null) return@forEachIndexed
                    d.frames.copyInto(left, starts[i])
                    if (right != null) (d.right ?: d.frames).copyInto(right, starts[i])
                }
                NativeEngine.setSample(slot, left, right, baseRate)
            }
            loadedSamples[slot] = packKey
            clipPacks[slot] = ClipPack(packKey, starts, lengths, rates)
        }
        val pack = clipPacks[slot] ?: return
        val index = sounds.withIndex().associate { (i, t) -> t.first to i }
        val regions = ArrayList<Float>(s.regions.size * 3)
        for (r in s.regions) {
            val i = index[r.source] ?: 0
            val n = pack.lengths[i]
            regions += pack.starts[i] + r.from * n
            regions += pack.starts[i] + r.to * n
            regions += pack.rates[i]
        }
        syncRegions(slot, regions)
    }

    private fun syncEngine() {
        val p = project
        NativeEngine.setBpm(p.bpm.toFloat())
        NativeEngine.setMetronome(metronomeOn, BEATS_PER_BAR)
        NativeEngine.setMasterVolume(p.masterVolume)
        val clipLayout = com.mobiledaw.model.ClipSlots.layout(p, NativeEngine.MAX_CHANNELS)
        NativeEngine.setChannelCount((p.channels.size + clipLayout.slots.size).coerceAtMost(NativeEngine.MAX_CHANNELS))
        p.channels.take(NativeEngine.MAX_CHANNELS).forEachIndexed { i, c ->
            // Built-in drums and SoundFont drum hits play a recording of their hit through the
            // sampler, like kit sounds, so every drum has the same channel settings.
            val path = soundPath(c)
            val engineInstrument = if (path != null) Instrument.SAMPLE.id else c.instrument.id
            // Chop panel Play: only the chopped sample sounds.
            val audition = chopAudition
            if (audition != null) NativeEngine.setChannel(i, engineInstrument, c.volume, c.pan, c.id != audition, false)
            else NativeEngine.setChannel(i, engineInstrument, c.volume, c.pan, c.mute, c.solo)
            NativeEngine.setChannelClip(i, false)
            // The sampler plays a recording at its own pitch on C4. A single SoundFont drum hit is
            // recorded on its own key (e.g. 42 for a closed hat), which is also where its steps and
            // piano-roll notes sit, so shift it to sound as recorded there instead of 18 semitones low.
            val rootShift = if (path != null) samplerRootShift(c) else 0
            val transpose = (if (canTranspose(c)) c.pitchSemis else 0) + rootShift
            NativeEngine.setChannelSampler(i, c.cutItself, c.trimStart, c.trimEnd, c.envDelay, c.attack, c.hold, c.decay, c.sustain, c.release, c.tension, transpose, c.reverse)
            NativeEngine.setChannelBoost(i, sampleBoostGain(c))
            syncSlices(i, if (c.isChopped && path != null) c.slices else null)
            syncRegions(i, null)
            syncSynth(i, c)
            if (loadedSamples[i] != path) {
                val decoded = path?.let { decodeSample(it) }
                NativeEngine.setSample(i, decoded?.frames, decoded?.right, decoded?.sampleRate ?: 0f)
                loadedSamples[i] = path
            }
            syncExtraEngine(i, c)
        }
        // Audio clips share hidden sample slots after the channels: each clip is a region of its
        // slot's sound (see ClipSlots), so a song can have far more clips than there are slots.
        clipLayout.slots.forEach { s -> syncClipSlot(s) }
        // While exporting, the engine plays the export's sequence; it gets this one back afterwards.
        if (exporting) {
            syncMixer()
            return
        }
        val compiled = when (mode) {
            PlayMode.PATTERN -> SequenceCompiler.pattern(p, selectedPattern)
            PlayMode.SONG -> SequenceCompiler.song(p)
        }
        // While recording, keep the song from looping back to the start under the take.
        val loop = if (takeState == TakeState.IDLE) compiled.loopTicks
        else maxOf(compiled.loopTicks, takeStartTick + p.bpm * TICKS_PER_BEAT_PER_MINUTE * 5)
        NativeEngine.setSequence(compiled.events, loop)
        loopTicks = loop
        syncLoopRange()
        syncMixer()
    }

    /** Project as it was before the last delete, while that delete can still be undone. */
    var undoSnapshot by mutableStateOf<Project?>(null)
        private set
    var undoLabel by mutableStateOf("")
        private set

    private fun update(transform: (Project) -> Project) {
        undoSnapshot = null
        val old = project
        project = transform(old)
        if (!restoringPlaylist) {
            playlistHistory.record(old, project, System.nanoTime())
            playlistHistoryVersion = playlistHistory.version
        }
        syncEngine()
        scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(800)
            val snapshot = project
            withContext(Dispatchers.IO) { store.save(snapshot) }
        }
    }

    private fun saveNow() {
        saveJob?.cancel()
        store.save(project)
    }

    // ---------------------------------------------------------------- transport

    fun togglePlay() {
        endChopAudition()
        togglePlayNow()
    }

    private fun togglePlayNow() {
        stopLatencyTest()
        when {
            takeState != TakeState.IDLE -> stopTake()
            pianoVisible && !pianoResume -> playFromStart()
            playing -> pause()
            else -> applyPlaying(true)
        }
    }

    /**
     * Piano roll default: Play starts at the start point (the beginning, unless you tapped the
     * ruler to pick a spot); Pause stops and goes back there.
     */
    private fun playFromStart() {
        val start = !playing
        if (playing) applyPlaying(false)
        returnToPlayFrom()
        if (start) applyPlaying(true)
    }

    /** Pause: stops where you are, so the next play carries on from there. Stop goes back instead. */
    private fun pause() {
        val tick = positionTicks.coerceIn(0L, maxOf(0, loopTicks - TICKS_PER_STEP).toLong())
        applyPlaying(false)
        NativeEngine.seek(tick)
        showLive(tick)
    }

    /** The "stop all sound" button: stops playback (and a take in progress) and cuts every sound. */
    fun stopAllSound() {
        if (takeState != TakeState.IDLE) stopTake()
        val wasPlaying = playing
        playing = false
        NativeEngine.panic()
        if (wasPlaying) returnToPlayFrom()
    }

    /**
     * Where play starts: the spot you last scrubbed or tapped to (0 if you haven't). Stopping goes
     * back there, FL-style, so play / stop / play keeps starting from your spot, not the beginning.
     */
    var playFromTick by mutableIntStateOf(0)
        private set

    private fun returnToPlayFrom() {
        val tick = playFromTick.coerceIn(0, maxOf(0, loopTicks - TICKS_PER_STEP))
        NativeEngine.seek(tick.toLong())
        showLive(tick.toLong())
    }

    /** Moves the playhead to a fraction (0..1) of the pattern or song, snapped to a step. */
    fun seekTo(fraction: Float) {
        val raw = (fraction.coerceIn(0f, 1f) * loopTicks).toInt()
        val tick = ((raw / TICKS_PER_STEP) * TICKS_PER_STEP).coerceIn(0, maxOf(0, loopTicks - TICKS_PER_STEP))
        NativeEngine.seek(tick.toLong())
        playFromTick = tick
        // Playing: hold the playhead here while the earbuds finish what was already sent, then go on in sync.
        showLive(tick.toLong())
    }

    /** Moves the song playhead to [tick] (snapped to a step), e.g. from a tap on the playlist ruler. */
    fun seekToTick(tick: Int) {
        if (loopTicks <= 0) return
        seekTo((tick + 0.5f) / loopTicks)
    }

    /**
     * Where [tick] (pattern or song time, whichever is playing) falls inside the pattern open in
     * the piano roll, or null when that pattern isn't playing there (song mode, outside its clips).
     */
    fun pianoTickAt(tick: Long): Int? {
        val pattern = selectedPattern
        val len = pattern.lengthTicks
        if (len <= 0) return null
        if (mode == PlayMode.PATTERN) return (tick % len).toInt()
        val p = project
        val clip = p.clips.firstOrNull {
            it.patternId == pattern.id && tick >= it.startTick && tick < it.startTick + p.clipLength(it)
        } ?: return null
        return (tick - clip.startTick + clip.trim).toInt()
    }

    /**
     * A tap on the piano roll's bar ruler: play starts from [patternTick] of the open pattern
     * (and stop / Pause come back there), like tapping the playlist ruler. In song mode it lands
     * on the first playlist clip of this pattern that shows that spot; a pattern that isn't on
     * the playlist plays on its own from there.
     */
    fun setPianoStart(patternTick: Int) {
        val pattern = selectedPattern
        val t = patternTick.coerceIn(0, maxOf(0, pattern.lengthTicks - 1))
        if (mode == PlayMode.SONG) {
            val p = project
            val clips = p.clips.filter { it.patternId == pattern.id }.sortedBy { it.startTick }
            val clip = clips.firstOrNull { t >= it.trim && t < it.trim + p.clipLength(it) }
            if (clip != null) {
                seekToTick(clip.startTick + t - clip.trim)
                return
            }
            switchMode(PlayMode.PATTERN)
        }
        seekToTick(t)
    }

    /**
     * Selects the bars between [fromTick] and [toTick] (either order, snapped to the playlist's
     * snap setting, at least one snap long) as the loop region, switches to song mode and moves
     * the play start to the region's start.
     */
    fun setLoopRegion(fromTick: Int, toTick: Int) {
        val region = loopRegionFor(fromTick, toTick) ?: return
        switchMode(PlayMode.SONG)
        loopRegion = region
        syncLoopRange()
        seekToTick(region.first)
    }

    /**
     * Loops bars [firstBar] through [lastBar] (1-based, both included, either order), as typed
     * into the Loop chip's panel. Bars are whole, whatever the playlist snap is.
     */
    fun setLoopBars(firstBar: Int, lastBar: Int) {
        val a = minOf(firstBar, lastBar).coerceAtLeast(1)
        val b = maxOf(firstBar, lastBar).coerceAtLeast(1)
        val region = (a - 1) * TICKS_PER_BAR until b * TICKS_PER_BAR
        switchMode(PlayMode.SONG)
        loopRegion = region
        syncLoopRange()
        seekToTick(region.first)
    }

    /** The region a drag from [fromTick] to [toTick] would select (for the preview while dragging). */
    fun loopRegionFor(fromTick: Int, toTick: Int): IntRange? {
        val unit = maxOf(playlistSnap, TICKS_PER_STEP)
        val a = minOf(fromTick, toTick).coerceAtLeast(0)
        val b = maxOf(fromTick, toTick).coerceAtLeast(0)
        val start = (a / unit) * unit
        val end = maxOf(((b + unit - 1) / unit) * unit, start + unit)
        return start until end
    }

    /** Removes the loop region: the song plays through to its end again. */
    fun clearLoopRegion() {
        if (loopRegion == null) return
        loopRegion = null
        loopPicking = false
        syncLoopRange()
    }

    /** Tells the engine about the loop region (only in song mode, and never under a recording take). */
    private fun syncLoopRange() {
        val region = loopRegion
        if (region != null && mode == PlayMode.SONG && takeState == TakeState.IDLE) {
            NativeEngine.setLoopRange(region.first.toLong(), (region.last + 1).toLong())
        } else {
            NativeEngine.setLoopRange(-1, -1)
        }
    }

    private fun applyPlaying(value: Boolean) {
        if (value && !playing && !ensureAudio()) return
        playing = value
        if (!value) endChopAudition()
        NativeEngine.setPlaying(value)
        visualDelay.clear()
        if (value) {
            playStartNanos = System.nanoTime()
            watchAudio()
        } else if (takeState == TakeState.IDLE) {
            audioWatch?.cancel()
        }
    }

    // ---------------------------------------------------------------- audio health

    private var audioWatch: Job? = null

    /**
     * Opens the audio output before Play, or repairs it if it was disconnected (Bluetooth
     * connecting, headphones, another app). False, with a message, when no output will open.
     */
    private fun ensureAudio(): Boolean {
        if (exporting) return true
        if (NativeEngine.start() || NativeEngine.restart()) return true
        showAddedNotice(AUDIO_FAILED, ok = false, durationMs = AUDIO_NOTICE_MS)
        return false
    }

    /**
     * Some phones keep an output stream that says it is running but never asks for audio, so
     * nothing plays and the playhead stands still. If the output pulls no audio for a moment
     * after Play (or a count-in), reopen it once; if it is still dead, stop and say so.
     */
    private fun watchAudio() {
        if (exporting || NativeEngine.renderedFrames() < 0) return
        audioWatch?.cancel()
        audioWatch = viewModelScope.launch {
            repeat(2) { attempt ->
                val before = NativeEngine.renderedFrames()
                delay(AUDIO_STALL_MS)
                if (!visible || exporting || (!playing && takeState == TakeState.IDLE)) return@launch
                if (NativeEngine.renderedFrames() != before) return@launch
                if (attempt == 0) NativeEngine.restart()
            }
            if (takeState != TakeState.IDLE) stopTake()
            if (playing) applyPlaying(false)
            showAddedNotice(AUDIO_STALLED, ok = false, durationMs = AUDIO_NOTICE_MS)
        }
    }

    /** When playback last started (System.nanoTime), for lining recordings up with what was heard. */
    private var playStartNanos = 0L

    fun switchMode(value: PlayMode) {
        if (mode == value) return
        mode = value
        playFromTick = 0
        syncEngine()
        // Back in song mode with a loop region: play starts at the region again.
        val region = loopRegion
        if (value == PlayMode.SONG && region != null) seekToTick(region.first)
    }

    fun setBpm(bpm: Int) = update { it.copy(bpm = bpm.coerceIn(40, 240)) }

    private val tapTempo = com.mobiledaw.model.TapTempo()

    /** Taps in the current tap-tempo run, for the Tap button's hint (0 = not tapping). */
    var tapCount by mutableIntStateOf(0)
        private set

    /** One tap of the tempo: from the second tap on, the project's BPM follows the tapping. */
    fun tapTempo(): Int? {
        val bpm = tapTempo.tap(System.nanoTime() / 1_000_000)
        tapCount = tapTempo.taps
        if (bpm != null && bpm != project.bpm) setBpm(bpm)
        return bpm
    }

    fun resetTapTempo() {
        tapTempo.reset()
        tapCount = 0
    }

    fun setKey(key: Int, minor: Boolean) = update { it.copy(key = key, minor = minor) }

    fun setMasterVolume(v: Float) = update { it.copy(masterVolume = v) }

    // ---------------------------------------------------------------- patterns

    fun selectPattern(id: Long) {
        selectedPatternId = id
        pianoSelection = emptySet()
        syncEngine()
    }

    fun addPattern() {
        val id = project.nextId()
        update { it.copy(patterns = it.patterns + Pattern(id, "Pattern ${it.patterns.size + 1}")) }
        selectPattern(id)
    }

    fun setPatternBars(count: Int) = updatePattern(selectedPatternId) { pat ->
        val bars = count.coerceIn(1, com.mobiledaw.model.MAX_BARS)
        // Notes past the end are kept (just not played), so shortening by accident loses nothing.
        pat.copy(bars = bars)
    }

    /**
     * Replaces a channel's steps with one hit every [every] steps (1 = every step) across all
     * the bars of the selected pattern. Can be undone from the Undo bar.
     */
    fun fillSteps(channel: Channel, every: Int) {
        val before = project
        val pattern = selectedPattern
        val pitch = channel.stepPitch
        val steps = pattern.lengthTicks / TICKS_PER_STEP
        updateNotes(channel.id) { (0 until steps step every.coerceAtLeast(1)).map { Note(it * TICKS_PER_STEP, TICKS_PER_STEP, pitch) } }
        if (project != before) {
            undoSnapshot = before
            undoLabel = if (every <= 1) "Filled every step" else "Filled every $every steps"
        }
    }

    /** Removes all of a channel's steps in the selected pattern. Can be undone from the Undo bar. */
    fun clearSteps(channel: Channel) {
        val before = project
        updateNotes(channel.id) { emptyList() }
        if (project != before) {
            undoSnapshot = before
            undoLabel = "Cleared ${channel.name}"
        }
    }

    /**
     * Copies a channel's steps in bar 1 into every other bar of the selected pattern, in the same
     * spots, without making the pattern longer. Can be undone from the Undo bar.
     */
    fun repeatFirstBar(channel: Channel) {
        val before = project
        val bars = selectedPattern.bars
        updateNotes(channel.id) { com.mobiledaw.model.repeatFirstBar(it, bars) }
        if (project != before) {
            undoSnapshot = before
            undoLabel = "Repeated bar 1 of ${channel.name}"
        }
    }

    /** Doubles the selected pattern by copying its bars after themselves (4 bars -> 8). */
    fun loopPattern() = updatePattern(selectedPatternId) { pat ->
        if (pat.bars * 2 > com.mobiledaw.model.MAX_BARS) return@updatePattern pat
        val len = pat.lengthTicks
        pat.copy(
            bars = pat.bars * 2,
            notes = pat.notes.mapValues { (_, list) ->
                val inside = list.filter { it.start < len }
                inside + inside.map { it.copy(start = it.start + len) }
            },
        )
    }

    /** Saves the selected pattern, with the sounds it uses, as a reusable template. */
    fun saveTemplate(name: String) {
        val clean = name.trim().ifEmpty { selectedPattern.name }
        templateStore.save(com.mobiledaw.model.PatternTemplate.from(clean, project, selectedPattern))
        templates = templateStore.list()
    }

    fun applyTemplate(template: com.mobiledaw.model.PatternTemplate) {
        val (updated, patternId) = template.applyTo(project, NativeEngine.MAX_CHANNELS)
        update { updated }
        selectPattern(patternId)
    }

    fun deleteTemplate(name: String) {
        templateStore.delete(name)
        templates = templateStore.list()
    }

    /** Renames a pattern; blank names are ignored. Its playlist clips show the new name. */
    fun renamePattern(id: Long, name: String) {
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return
        updatePattern(id) { it.copy(name = clean) }
    }

    fun deletePattern(id: Long) {
        if (project.patterns.size <= 1) return
        update { p -> p.copy(patterns = p.patterns.filter { it.id != id }, clips = p.clips.filter { it.patternId != id }) }
        if (selectedPatternId == id) selectPattern(project.patterns.first().id)
    }

    private fun updatePattern(id: Long, transform: (Pattern) -> Pattern) = update { p ->
        p.copy(patterns = p.patterns.map { if (it.id == id) transform(it) else it })
    }

    private fun updateNotes(channelId: Long, transform: (List<Note>) -> List<Note>) =
        updatePattern(selectedPatternId) { pat ->
            pat.copy(notes = pat.notes + (channelId to transform(pat.notesFor(channelId))))
        }

    // ---------------------------------------------------------------- channel rack

    fun selectChannel(id: Long) {
        // Switching channels keeps the chords written so far.
        if (chordGen != null && chordGen?.channelId != id) closeChordGen(keep = true)
        if (chopGen != null && chopGen?.channelId != id) closeChopGen(keep = true, closePanel = false)
        selectedChannelId = id
        pianoSelection = emptySet()
    }

    fun toggleStep(channel: Channel, step: Int) {
        val tick = step * TICKS_PER_STEP
        val existing = selectedPattern.notesFor(channel.id).filter { it.start == tick }
        if (existing.isNotEmpty()) {
            updateNotes(channel.id) { list -> list.filter { it.start != tick } }
        } else {
            val pitch = channel.stepPitch
            updateNotes(channel.id) { it + Note(tick, TICKS_PER_STEP, pitch) }
            editPreview(channel, pitch)
        }
    }

    /** Preview used while editing: skipped during playback (and when switched off in Settings). */
    fun editPreview(channel: Channel, pitch: Int = channel.stepPitch) {
        if (!playing && previewOnEdit) preview(channel, pitch)
    }

    fun preview(channel: Channel, pitch: Int = channel.stepPitch) {
        val index = project.channels.indexOf(channel)
        if (index >= 0) NativeEngine.previewNote(index, pitch, 100)
    }

    fun addChannel(instrument: Instrument) {
        if (rackFull()) return
        val id = project.nextId()
        val sameKind = project.channels.count { it.instrument == instrument }
        val name = if (sameKind == 0) instrument.label else "${instrument.label} ${sameKind + 1}"
        update { it.copy(channels = it.channels + Channel(id, name, instrument)) }
        selectedChannelId = id
        announceAdded(name)
        if (instrument == Instrument.WAVETABLE) openSynth(id)
    }

    /**
     * Clones a channel (same sound and settings) right below it, with its steps/notes in the
     * selected pattern. Can be undone from the Undo bar.
     */
    fun cloneChannel(id: Long) {
        if (rackFull()) return
        val before = project
        val (updated, newId) = com.mobiledaw.model.cloneChannel(before, id, selectedPatternId) ?: return
        update { updated }
        selectedChannelId = newId
        val name = updated.channels.first { it.id == newId }.name
        announceAdded(name)
        undoSnapshot = before
        undoLabel = "Cloned to $name"
    }

    fun deleteChannel(id: Long) {
        val before = project
        val name = before.channels.firstOrNull { it.id == id }?.name ?: "channel"
        update { p ->
            p.copy(
                channels = p.channels.filter { it.id != id },
                patterns = p.patterns.map { it.copy(notes = it.notes - id) },
            )
        }
        if (selectedChannelId == id) selectedChannelId = project.channels.firstOrNull()?.id ?: 0L
        undoSnapshot = before
        undoLabel = "Deleted $name"
    }

    fun undoDelete() {
        val snapshot = undoSnapshot ?: return
        update { snapshot }
    }

    fun dismissUndo() {
        undoSnapshot = null
    }

    fun updateChannel(id: Long, transform: (Channel) -> Channel) = update { p ->
        p.copy(channels = p.channels.map { if (it.id == id) transform(it) else it })
    }

    // ---------------------------------------------------------------- wavetable synth

    val synthPresets = com.mobiledaw.model.SynthPresetLibrary(app)
    var userSynthPresets by mutableStateOf<List<com.mobiledaw.model.SynthPreset>>(emptyList())
        private set

    /** The channel whose synth editor is open, or null. */
    var synthEditorChannelId by mutableStateOf<Long?>(null)
        private set

    private fun syncSynth(slot: Int, c: Channel) {
        if (c.instrument != Instrument.WAVETABLE) {
            sentPatches[slot] = null
            return
        }
        val patch = c.synth ?: com.mobiledaw.model.SynthPatch()
        if (sentPatches[slot] != patch) {
            com.mobiledaw.audio.SynthEngine.setParams(slot, patch.toArray())
            sentPatches[slot] = patch
        }
        if (sentTables[slot] != patch.wavetable) {
            sentTables[slot] = patch.wavetable
            val path = patch.wavetable
            if (path == null) com.mobiledaw.audio.SynthEngine.setChannelTable(slot, null)
            else viewModelScope.launch {
                val ok = withContext(Dispatchers.IO) { loadWavetable(path) }
                if (sentTables[slot] == path) com.mobiledaw.audio.SynthEngine.setChannelTable(slot, if (ok) path else null)
            }
        }
    }

    /** Builds an imported wavetable in the engine (slow, off the main thread). True if it's there. */
    private fun loadWavetable(path: String): Boolean {
        if (com.mobiledaw.audio.SynthEngine.hasUserTable(path)) return true
        val file = java.io.File(ctx.filesDir, path)
        val (samples, cycle) = com.mobiledaw.sound.Wavetables.read(file) ?: return false
        com.mobiledaw.audio.SynthEngine.loadUserTable(path, samples, cycle)
        viewModelScope.launch { wavetablesLoaded++ }
        return com.mobiledaw.audio.SynthEngine.hasUserTable(path)
    }

    /** Imported wavetables (from Import pack), by pack. */
    fun importedWavetables(): Map<String, List<String>> = com.mobiledaw.sound.Wavetables.list(ctx.filesDir)

    /** Makes a synth channel play an imported wavetable on Osc A (or [osc]). */
    fun setSynthWavetable(channelId: Long, path: String, osc: String = "a") {
        val index = project.channels.indexOfFirst { it.id == channelId }
        if (index < 0) return
        val old = project.channels[index].synth ?: com.mobiledaw.model.SynthPatch()
        val patch = old.with("${osc}_table", com.mobiledaw.audio.SynthEngine.USER_TABLE.toFloat()).copy(wavetable = path)
        updateChannel(channelId) { it.copy(synth = patch) }
        if (!playing) auditionSynth(channelId, 60)
    }

    // ---------------------------------------------------------------- Plaits (Macro) synth screen

    fun openPlaits(channelId: Long) {
        selectedChannelId = channelId
        plaitsEditorChannelId = channelId
    }

    fun closePlaits() {
        plaitsEditorChannelId = null
    }

    /** The sound a Macro channel plays now: its own, else its preset's. */
    fun plaitsPatchOf(c: Channel): com.mobiledaw.model.PlaitsPatch =
        c.plaits ?: com.mobiledaw.model.PlaitsPatch.fromArray(NativeEngine.macroPresetPatch(c.variant)) ?: com.mobiledaw.model.PlaitsPatch()

    /** Knob moves go straight to the engine (sounding notes follow), without a full project sync. */
    fun setPlaits(channelId: Long, patch: com.mobiledaw.model.PlaitsPatch?) {
        val index = project.channels.indexOfFirst { it.id == channelId }
        if (index < 0) return
        undoSnapshot = null
        project = project.copy(channels = project.channels.map { if (it.id == channelId) it.copy(plaits = patch) else it })
        if (index < NativeEngine.MAX_CHANNELS) {
            NativeEngine.setMacroPatch(index, patch?.toArray())
            sentPlaits[index] = patch
        }
        scheduleSave()
    }

    fun openSynth(channelId: Long) {
        userSynthPresets = synthPresets.user()
        selectedChannelId = channelId
        synthEditorChannelId = channelId
    }

    fun closeSynth() {
        synthEditorChannelId = null
    }

    /** Knob changes go straight to the engine, without recompiling the whole project. */
    fun setSynthParam(channelId: Long, name: String, value: Float) {
        val info = com.mobiledaw.model.SynthParams.byName(name) ?: return
        val index = project.channels.indexOfFirst { it.id == channelId }
        if (index < 0) return
        val patch = (project.channels[index].synth ?: com.mobiledaw.model.SynthPatch()).with(name, value)
        undoSnapshot = null
        project = project.copy(channels = project.channels.map { if (it.id == channelId) it.copy(synth = patch) else it })
        if (index < NativeEngine.MAX_CHANNELS) {
            com.mobiledaw.audio.SynthEngine.setParam(index, info.index, value)
            sentPatches[index] = patch
        }
        scheduleSave()
    }

    fun loadSynthPreset(channelId: Long, preset: com.mobiledaw.model.SynthPreset) {
        updateChannel(channelId) { c ->
            // Channels still named after their instrument or old preset take the preset's name.
            val oldPreset = c.synth?.preset
            val autoNamed = c.name.startsWith(Instrument.WAVETABLE.label) || c.name == oldPreset
            // Keep the channel's imported wavetable unless the preset brings its own.
            val patch = com.mobiledaw.model.SynthPatch.from(preset).let { if (it.wavetable == null) it.copy(wavetable = c.synth?.wavetable) else it }
            c.copy(synth = patch, name = if (autoNamed) preset.name else c.name)
        }
        val low = preset.category == "808" || preset.category == "Bass"
        auditionSynth(channelId, if (low) 48 else 60)
    }

    /** Plays a short note so a freshly picked preset can be heard. */
    private fun auditionSynth(channelId: Long, pitch: Int) {
        if (playing) return
        synthNote(channelId, pitch, true)
        viewModelScope.launch {
            delay(450)
            synthNote(channelId, pitch, false)
        }
    }

    fun synthNote(channelId: Long, pitch: Int, on: Boolean) {
        val index = project.channels.indexOfFirst { it.id == channelId }
        if (index in 0 until NativeEngine.MAX_CHANNELS) com.mobiledaw.audio.SynthEngine.noteHold(index, pitch, 100, on)
    }

    fun saveSynthPreset(channelId: Long, name: String, category: String) {
        val channel = project.channels.firstOrNull { it.id == channelId } ?: return
        val clean = name.trim().ifEmpty { return }
        val patch = channel.synth ?: com.mobiledaw.model.SynthPatch()
        synthPresets.save(com.mobiledaw.model.SynthPreset(clean, category, patch.params, patch.wavetable))
        userSynthPresets = synthPresets.user()
        updateChannel(channelId) { it.copy(synth = patch.copy(preset = clean, category = category, edited = false)) }
    }

    fun deleteSynthPreset(name: String) {
        synthPresets.delete(name)
        userSynthPresets = synthPresets.user()
    }

    // ---------------------------------------------------------------- kits & samples

    /**
     * The sound a channel plays through the sampler: an imported file, or a recording of a
     * built-in drum (see [builtInDrumPath]). Null for synths and the other engines.
     */
    fun soundPath(c: Channel): String? = when {
        c.instrument == Instrument.SAMPLE -> c.sample
        c.instrument.isBuiltInDrum -> builtInDrumPath(c.instrument)
        c.instrument == Instrument.SOUNDFONT && c.pitch != null -> soundFontHitPath(c)
        else -> null
    }

    /** Semitones that put a recorded hit back on its own key: SoundFont single hits play as recorded on their key. */
    private fun samplerRootShift(c: Channel): Int =
        if (c.instrument == Instrument.SOUNDFONT && c.pitch != null) 60 - c.pitch else 0

    /** A whole SoundFont drum kit on one channel: each piano-roll row plays a different drum. */
    fun isWholeDrumKit(c: Channel): Boolean = !canTranspose(c)

    /**
     * Whether Channel settings' Pitch applies. Everything but a whole SoundFont drum kit, where
     * shifting the notes would swap which drum each key plays.
     */
    fun canTranspose(c: Channel): Boolean {
        if (c.instrument != Instrument.SOUNDFONT || c.pitch != null) return true
        val source = c.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
        return sounds.soundFonts.presets(source).firstOrNull { it.index == c.variant }?.isDrumKit != true
    }

    /**
     * A single drum hit from a SoundFont kit is recorded once (when its SoundFont is loaded) and
     * then played like an imported sound. Null until the SoundFont is ready, or if the hit is silent.
     */
    private fun soundFontHitPath(c: Channel): String? {
        val source = c.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
        val key = c.pitch ?: return null
        val bank = sounds.soundFonts.loadedBank(source) ?: return null
        val path = "$BUILT_IN_PREFIX$source#${c.variant}:$key"
        soundFontHits[path] = Triple(bank, c.variant, key)
        return path.takeIf { decodeSample(it) != null }
    }

    private fun builtInDrumPath(instrument: Instrument) = "$BUILT_IN_PREFIX${instrument.name.lowercase()}"

    private fun decodeSample(path: String): WavDecoder.Decoded? =
        sampleCache[path] ?: run {
            soundFontHits[path]?.let { (bank, variant, key) ->
                val frames = NativeEngine.renderSoundFontHit(bank, variant, key, BUILT_IN_RATE) ?: return null
                return WavDecoder.Decoded(frames, BUILT_IN_RATE).also { sampleCache[path] = it }
            }
            if (path.startsWith(BUILT_IN_PREFIX)) {
                val instrument = Instrument.entries.firstOrNull { builtInDrumPath(it) == path && it.isBuiltInDrum } ?: return null
                return WavDecoder.Decoded(NativeEngine.renderBuiltInDrum(instrument.id, BUILT_IN_RATE), BUILT_IN_RATE)
                    .also { sampleCache[path] = it }
            }
            // Stereo sounds stay stereo all the way to the engine (folding to mono narrows and dulls loops).
            WavDecoder.decode(kits.file(path), maxSecondsFor(path), stereo = true)?.also {
                sampleCache[path] = it
                trimSampleCache()
            }
        }

    /** Which sound an audio clip's engine slot plays: its file, or a pitch-shifted copy of it. */
    private fun stretchKey(clip: AudioClip): String = com.mobiledaw.model.ClipSlots.sourceKey(clip)

    /** True while the clip's new pitch is being rendered (it plays its original sound meanwhile). */
    fun isStretching(clip: AudioClip): Boolean = stretchKey(clip) in stretchingKeys

    /**
     * The clip's sound shifted to its pitch at the same length, or null while it's being made.
     * Rendering runs in the background (a few seconds for a long take) and is kept on disk, so it
     * only happens once per clip and pitch; syncEngine() runs again when it's ready.
     */
    private fun stretchedSample(clip: AudioClip, key: String): WavDecoder.Decoded? {
        sampleCache[key]?.let { return it }
        if (key in stretchPending || key in stretchFailed) return null
        stretchPending += key
        stretchingKeys = stretchPending.toSet()
        val src = kits.file(clip.path)
        val semis = clip.pitchSemis
        val mode = clip.stretch.id
        val maxSeconds = maxSecondsFor(clip.path)
        val cacheDir = java.io.File(getApplication<Application>().cacheDir, "stretched")
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val file = java.io.File(cacheDir, "%08x.f32".format(
                        "${clip.path}|${src.length()}|${src.lastModified()}|$mode|$semis".hashCode()))
                    StretchCache.read(file) ?: WavDecoder.decode(src, maxSeconds)?.let { d ->
                        WavDecoder.Decoded(NativeEngine.shiftKeepLength(d.frames, d.sampleRate, semis.toFloat(), mode), d.sampleRate)
                            .also { StretchCache.write(file, it) }
                    }
                }.getOrNull()
            }
            stretchPending -= key
            stretchingKeys = stretchPending.toSet()
            if (result == null) {
                stretchFailed += key
                return@launch
            }
            sampleCache[key] = result
            trimSampleCache()
            syncEngine()
        }
        return null
    }

    /** Waits until every clip's new pitch has been rendered (before an export). */
    private suspend fun awaitStretches() {
        while (stretchPending.isNotEmpty()) delay(50)
    }

    private fun maxSecondsFor(path: String): Int {
        val long = path.startsWith(RECORDINGS_DIR) || path.startsWith(com.mobiledaw.model.AudioImport.DIR + "/")
        return if (long) WavDecoder.MAX_RECORDING_SECONDS else 60
    }

    /**
     * Keeps decoded sounds under ~24M frames (about 100 MB of floats): a few long imported loops
     * would otherwise fill memory. The engine keeps its own copy, so dropping one here is safe.
     */
    private fun trimSampleCache() {
        var total = sampleCache.values.sumOf { it.frames.size.toLong() * it.channels }
        val iter = sampleCache.entries.iterator()
        while (total > MAX_CACHED_FRAMES && sampleCache.size > 1 && iter.hasNext()) {
            total -= iter.next().value.let { it.frames.size.toLong() * it.channels }
            iter.remove()
        }
    }

    private val noteCache = HashMap<String, com.mobiledaw.model.NoteAnalysis>()

    /**
     * The notes in a sound for the note viewer, as it plays (transposed / sped up / reversed).
     * Detection runs in the background (well under a second for a few minutes of audio on a
     * phone) and is remembered, so reopening the viewer is instant. Null if it can't be read.
     */
    suspend fun analyseNotes(src: com.mobiledaw.model.NoteSource): com.mobiledaw.model.NoteAnalysis? {
        noteCache[src.cacheKey]?.let { return it.asPlayed(src) }
        val decoded = decodeSample(src.path) ?: return null
        val raw = withContext(Dispatchers.Default) {
            runCatching {
                val f = decoded.frames
                val r = decoded.right
                val a = (src.from.coerceIn(0f, 1f) * f.size).toInt()
                val b = (src.to.coerceIn(0f, 1f) * f.size).toInt().coerceIn(a, f.size)
                val mono = FloatArray(b - a) { i -> if (r != null) 0.5f * (f[a + i] + r[a + i]) else f[a + i] }
                com.mobiledaw.model.NoteAnalysis.fromFlat(NativeEngine.detectNotes(mono, decoded.sampleRate))
            }.getOrNull()
        } ?: return null
        if (noteCache.size > 16) noteCache.clear()
        noteCache[src.cacheKey] = raw
        return raw.asPlayed(src)
    }

    /** The note viewer's play-along: which sound, from where in it (s, as played), and when it started. */
    class NotePlayback(val key: String, val fromSec: Float, val totalSec: Float, val startedAt: Long) {
        /** Where the sound is now, [delayMs] behind so the line matches what you hear (Bluetooth). */
        fun secondsNow(delayMs: Int): Float =
            (fromSec + (android.os.SystemClock.uptimeMillis() - startedAt - delayMs).coerceAtLeast(0L) / 1000f).coerceAtMost(totalSec)
    }

    var notePlayback by mutableStateOf<NotePlayback?>(null)
        private set
    private var notePlaybackJob: Job? = null

    /**
     * Plays the sound the note viewer shows, the way it plays in the song (used part, speed,
     * backwards), starting [fromSec] seconds in. Uses the preview slot, so the project is untouched;
     * the song pauses first so the two don't play over each other.
     */
    fun playNoteSource(src: com.mobiledaw.model.NoteSource, fromSec: Float) {
        notePlaybackJob?.cancel()
        if (playing && takeState == TakeState.IDLE) pause()
        notePlaybackJob = viewModelScope.launch {
            val decoded = decodeSample(src.path) ?: return@launch
            val rate = src.rate.coerceIn(0.05f, 20f)
            val part = withContext(Dispatchers.Default) {
                val n = decoded.frames.size
                val a = (src.from.coerceIn(0f, 1f) * n).toInt()
                val b = (src.to.coerceIn(0f, 1f) * n).toInt().coerceIn(a, n)
                val skip = (fromSec.coerceAtLeast(0f) * rate * decoded.sampleRate).toInt().coerceIn(0, b - a)
                val len = b - a - skip
                fun cut(x: FloatArray) = FloatArray(len) { i -> if (src.reverse) x[b - 1 - skip - i] else x[a + skip + i] }
                Triple(cut(decoded.frames), decoded.right?.let { cut(it) }, (b - a) / (rate * decoded.sampleRate))
            }
            if (part.first.isEmpty()) {
                notePlayback = null
                return@launch
            }
            // A faster sample rate plays it faster (and higher), like the clip's turntable pitch.
            NativeEngine.setSample(NativeEngine.AUDITION_SLOT, part.first, part.second, decoded.sampleRate * rate)
            NativeEngine.audition()
            val p = NotePlayback(src.cacheKey, fromSec, part.third, android.os.SystemClock.uptimeMillis())
            libraryPreview = null
            notePlayback = p
            delay((part.first.size * 1000L / (decoded.sampleRate * rate)).toLong() + uiDelayMs + 50)
            if (notePlayback === p) notePlayback = null
        }
    }

    fun stopNotePlayback() {
        notePlaybackJob?.cancel()
        if (notePlayback != null) NativeEngine.stopAudition()
        notePlayback = null
    }

    /**
     * Copies the notes the viewer found as piano-roll notes at the song's tempo (timed from the
     * start of the sound), ready for Paste in the piano roll on any sound, drums included.
     */
    fun copyFoundNotes(title: String, found: List<com.mobiledaw.model.FoundNote>): Int {
        val notes = com.mobiledaw.model.foundNotesToPiano(found, project.bpm)
        if (notes.isNotEmpty()) noteClipboard = NoteClipboard(title, notes, null)
        return notes.size
    }

    /** Peak values (0..1) across a sample, for drawing its waveform. */
    fun samplePeaks(path: String, bins: Int): FloatArray {
        val decoded = decodeSample(path) ?: return FloatArray(0)
        return com.mobiledaw.model.WavePeaks.of(decoded.frames, decoded.right, bins)
    }

    /** A waveform fine enough to line up with the playlist grid at any zoom (5 ms per part). */
    fun sampleTimePeaks(path: String): FloatArray {
        val decoded = decodeSample(path) ?: return FloatArray(0)
        val bins = com.mobiledaw.model.WavePeaks.binsFor(decoded.frames.size, decoded.sampleRate)
        return com.mobiledaw.model.WavePeaks.of(decoded.frames, decoded.right, bins)
    }

    /** The loudest absolute sample value in a sound (0..1+), or 0 if it can't be read. */
    fun samplePeak(path: String): Float = samplePeakCache[path] ?: run {
        val decoded = decodeSample(path) ?: return 0f
        var peak = 0f
        for (x in decoded.frames) peak = maxOf(peak, kotlin.math.abs(x))
        decoded.right?.let { r -> for (x in r) peak = maxOf(peak, kotlin.math.abs(x)) }
        samplePeakCache[path] = peak
        peak
    }

    /**
     * Linear gain from a channel's Boost and Normalize settings (1 = untouched). Normalize needs a
     * recorded sound to measure, so synths only get the Boost part.
     */
    fun sampleBoostGain(c: Channel): Float {
        var g = Math.pow(10.0, c.boostDb.coerceIn(0f, BOOST_MAX_DB) / 20.0).toFloat()
        val path = soundPath(c) ?: return g
        if (c.normalize) {
            val peak = samplePeak(path)
            // Up to +24 dB, so a near-silent file doesn't turn into pure noise.
            if (peak > 0f) g *= (1f / peak).coerceIn(0.1f, 16f)
        }
        return g
    }

    fun sampleSeconds(path: String): Float =
        decodeSample(path)?.let { it.frames.size / it.sampleRate } ?: 0f

    /** Plays a kit sound without adding it to the project. */
    fun audition(path: String, name: String = java.io.File(path).nameWithoutExtension) {
        val decoded = decodeSample(path) ?: return
        auditionDecoded(decoded, name)
    }

    /** The library preview that is playing, for the player bar under the sound lists. */
    class LibraryPreview(val name: String, val durationMs: Long, val startedAt: Long)

    var libraryPreview by mutableStateOf<LibraryPreview?>(null)
        private set
    private var libraryPreviewEnd: Job? = null

    private fun startLibraryPreview(name: String, durationMs: Long) {
        val p = LibraryPreview(name, durationMs.coerceAtLeast(100), android.os.SystemClock.uptimeMillis())
        libraryPreview = p
        libraryPreviewEnd?.cancel()
        libraryPreviewEnd = viewModelScope.launch {
            delay(p.durationMs)
            if (libraryPreview === p) libraryPreview = null
        }
    }

    /** The stop button: silences any library preview at once. */
    fun stopAudition() {
        NativeEngine.stopAudition()
        libraryPreviewEnd?.cancel()
        libraryPreview = null
    }

    fun addSampleChannel(sound: KitLibrary.Sound) {
        if (rackFull()) return
        val id = project.nextId()
        update { it.copy(channels = it.channels + Channel(id, shortName(sound.name), Instrument.SAMPLE, sample = sound.path)) }
        selectedChannelId = id
        announceAdded(sound.name)
    }

    /** A short channel name from a sound's filename, e.g. "808 - Christopher Spinza" -> "808". */
    private fun shortName(full: String): String {
        val head = full.substringBefore(" - ").substringBefore(" (").trim()
        val name = head.ifEmpty { full.trim() }
        return if (name.length > 16) name.take(16).trim() else name
    }

    fun setChannelSound(channelId: Long, sound: KitLibrary.Sound) {
        // The name follows the new sound unless the user gave the channel their own name.
        updateChannel(channelId) {
            it.copy(
                instrument = Instrument.SAMPLE, sample = sound.path,
                name = if (it.customName) it.name else shortName(sound.name),
            )
        }
        project.channels.firstOrNull { it.id == channelId }?.let { preview(it) }
    }

    // ---------------------------------------------------------------- sound library (extra engines)

    private fun syncExtraEngine(i: Int, c: Channel) {
        when (c.instrument) {
            Instrument.SOUNDFONT -> {
                val source = c.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
                val bank = sounds.soundFonts.loadedBank(source)
                if (bank == null) loadSoundFont(source)
                NativeEngine.setChannelEngine(i, c.instrument.id, c.variant, bank ?: -1)
                // A single hit from a drum kit follows the piano roll like a sample does.
                NativeEngine.setChannelDrumKey(i, c.pitch ?: -1)
            }
            Instrument.MACRO -> {
                NativeEngine.setChannelEngine(i, c.instrument.id, c.variant, -1)
                if (sentPlaits[i] != c.plaits) {
                    NativeEngine.setMacroPatch(i, c.plaits?.toArray())
                    sentPlaits[i] = c.plaits
                }
            }
            Instrument.MODELED -> NativeEngine.setChannelEngine(i, c.instrument.id, c.variant, -1)
            Instrument.MULTISAMPLE -> {
                NativeEngine.setChannelEngine(i, c.instrument.id, 0, -1)
                val source = c.source
                if (loadedSources[i] != source) {
                    loadedSources[i] = source
                    viewModelScope.launch {
                        val loaded = withContext(Dispatchers.IO) { source?.let { runCatching { sounds.sfz.load(it) }.getOrNull() } }
                        if (loadedSources[i] == source) sounds.sfz.sendTo(i, loaded)
                    }
                }
            }
            else -> loadedSources[i] = null
        }
    }

    /** Loads a SoundFont off the main thread, then re-syncs the engine and runs [then]. */
    fun loadSoundFont(source: String, then: (() -> Unit)? = null) {
        if (sounds.soundFonts.loadedBank(source) != null) {
            then?.invoke()
            return
        }
        if (!pendingFontLoads.add(source)) return
        loadingSoundFont = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { sounds.soundFonts.load(source) } }
            pendingFontLoads.remove(source)
            loadingSoundFont = pendingFontLoads.isNotEmpty()
            syncEngine()
            sounds.changed()
            then?.invoke()
        }
    }

    /** Plays a sound from the library without changing the project. */
    fun auditionChoice(choice: com.mobiledaw.sound.SoundChoice) {
        stopLatencyTest()
        when (choice) {
            is com.mobiledaw.sound.SoundChoice.Sample -> audition(choice.path, choice.name)
            is com.mobiledaw.sound.SoundChoice.Engine -> {
                val pitch = choice.pitch ?: 60
                // A preset preview is a half-second note plus its tail.
                startLibraryPreview(choice.name, ENGINE_PREVIEW_MS)
                when (choice.instrument) {
                    Instrument.SOUNDFONT -> {
                        val source = choice.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
                        val bank = sounds.soundFonts.loadedBank(source)
                        if (bank == null) loadSoundFont(source) { auditionChoice(choice) }
                        else NativeEngine.auditionEngine(choice.instrument.id, choice.variant, bank, pitch, 100)
                    }
                    Instrument.MULTISAMPLE -> viewModelScope.launch {
                        val loaded = withContext(Dispatchers.IO) { choice.source?.let { runCatching { sounds.sfz.load(it) }.getOrNull() } }
                        sounds.sfz.sendTo(NativeEngine.AUDITION_SLOT, loaded)
                        NativeEngine.auditionEngine(choice.instrument.id, 0, -1, pitch, 100)
                    }
                    else -> NativeEngine.auditionEngine(choice.instrument.id, choice.variant, -1, pitch, 100)
                }
            }
        }
    }

    /** Plays a decoded sound (an online preview) in the audition slot. */
    fun auditionDecoded(decoded: WavDecoder.Decoded, name: String) {
        stopLatencyTest()
        NativeEngine.setSample(NativeEngine.AUDITION_SLOT, decoded.frames, decoded.right, decoded.sampleRate)
        NativeEngine.audition()
        startLibraryPreview(name, (decoded.frames.size * 1000L / decoded.sampleRate.coerceAtLeast(1f)).toLong())
    }

    /** Adds the sound as a new channel ([channelId] null) or gives it to an existing channel. */
    fun applyChoice(channelId: Long?, choice: com.mobiledaw.sound.SoundChoice) {
        when (choice) {
            is com.mobiledaw.sound.SoundChoice.Sample -> {
                val sound = KitLibrary.Sound(choice.path, choice.name, choice.group)
                if (channelId == null) addSampleChannel(sound) else setChannelSound(channelId, sound)
            }
            is com.mobiledaw.sound.SoundChoice.Engine -> {
                if (channelId == null) {
                    if (rackFull()) return
                    val id = project.nextId()
                    update {
                        it.copy(
                            channels = it.channels + Channel(
                                id, choice.name, choice.instrument,
                                variant = choice.variant, source = choice.source, pitch = choice.pitch,
                            ),
                        )
                    }
                    selectedChannelId = id
                    announceAdded(choice.name)
                } else {
                    // The name follows the new sound unless the user gave the channel their own name.
                    updateChannel(channelId) {
                        it.copy(
                            instrument = choice.instrument, variant = choice.variant, source = choice.source, pitch = choice.pitch, sample = null, plaits = null,
                            name = if (it.customName) it.name else choice.name,
                        )
                    }
                    project.channels.firstOrNull { it.id == channelId }?.let { preview(it) }
                }
            }
        }
    }

    /**
     * The name a channel gets from its sound alone (what "Keep the sound's name" shows): the
     * sample's file name, the preset or drum hit, else the instrument.
     */
    fun originalName(c: Channel): String {
        val file = c.sample?.substringAfterLast('/')?.substringBeforeLast('.')
        if (c.instrument == Instrument.SAMPLE && file != null) return shortName(file)
        if (c.instrument == Instrument.SOUNDFONT) {
            c.pitch?.let { com.mobiledaw.sound.SoundFontLibrary.GM_DRUMS[it] }?.let { return it }
            val source = c.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
            sounds.soundFonts.presets(source).firstOrNull { it.index == c.variant }?.name?.let { return it }
        }
        return soundLabelNow(c) ?: c.instrument.label
    }

    /** Renames a channel: [custom] keeps [name] through sound swaps, else it goes back to its sound's name. */
    fun setChannelName(channelId: Long, name: String, custom: Boolean) {
        updateChannel(channelId) {
            if (custom) it.copy(name = name.trim().ifEmpty { it.name }, customName = true)
            else it.copy(name = originalName(it), customName = false)
        }
    }

    /** What an engine channel plays, for labels ("GeneralUser GS · Grand Piano"). */
    fun soundLabel(c: Channel): String? = sounds.version.let { _ -> soundLabelNow(c) }

    private fun soundLabelNow(c: Channel): String? = when (c.instrument) {
        Instrument.SOUNDFONT -> {
            val source = c.source ?: com.mobiledaw.sound.SoundFontLibrary.BUILTIN
            val preset = sounds.soundFonts.presets(source).firstOrNull { it.index == c.variant }
            val drum = c.pitch?.let { com.mobiledaw.sound.SoundFontLibrary.GM_DRUMS[it] }
            listOfNotNull(preset?.name, drum).joinToString(" · ").ifEmpty { sounds.soundFonts.nameOf(source) }
        }
        Instrument.MACRO -> sounds.macroPresets.getOrNull(c.variant)?.name?.let { if (c.plaits != null) "$it (edited)" else it }
        Instrument.MODELED -> sounds.modeledPresets.getOrNull(c.variant)?.name
        Instrument.MULTISAMPLE -> sounds.sfz.nameOf(c.source)
        else -> null
    }

    fun importSoundFont(uri: android.net.Uri) {
        importing = true
        importMessage = null
        viewModelScope.launch {
            val source = withContext(Dispatchers.IO) { runCatching { sounds.soundFonts.import(uri) }.getOrNull() }
            importing = false
            importMessage = if (source == null) "That isn't a .sf2 or .sf3 file." else "Imported \"${sounds.soundFonts.nameOf(source)}\"."
            sounds.changed()
        }
    }

    fun importSfz(uri: android.net.Uri) {
        importing = true
        importMessage = null
        viewModelScope.launch {
            val pack = withContext(Dispatchers.IO) { runCatching { sounds.sfz.importZip(uri) }.getOrNull() }
            importing = false
            importMessage = if (pack == null) "No .sfz instrument found in that .zip." else "Imported \"$pack\"."
            sounds.changed()
        }
    }

    /** After an online sound is saved into a kit. */
    fun onKitsChanged() {
        kitsVersion++
        sounds.changed()
    }

    fun importKit(uri: android.net.Uri, isFolder: Boolean) {
        importing = true
        importMessage = null
        viewModelScope.launch {
            val kit = withContext(Dispatchers.IO) {
                runCatching { if (isFolder) kits.importFolder(uri) else kits.importZip(uri) }.getOrNull()
            }
            importing = false
            importMessage = if (kit == null) "No .wav sounds found there." else "Imported \"$kit\"."
            kitsVersion++
        }
    }

    /** The result of the last Import pack, shown in a summary until dismissed. */
    var packReport by mutableStateOf<com.mobiledaw.sound.PackImporter.Report?>(null)
        private set

    /** Problem message from the last Import pack, if it failed outright. */
    var packError by mutableStateOf<String?>(null)
        private set

    /**
     * Import pack: a .zip (or folder) made for other music software. Drums go to Kits, note-named
     * samples become playable instruments, SoundFonts/SFZ are added, Serum-style wavetables go to
     * the wavetable synth, and preset-only files are listed as skipped.
     */
    fun importPack(uri: android.net.Uri, isFolder: Boolean) {
        importing = true
        importMessage = null
        packError = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val staging = java.io.File(ctx.cacheDir, "pack-import").apply { deleteRecursively(); mkdirs() }
                try {
                    runCatching {
                        val importer = com.mobiledaw.sound.PackImporter(ctx.filesDir) { com.mobiledaw.sound.AudioFiles.decode(it) }
                        val name: String
                        if (isFolder) {
                            val tree = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, uri) ?: error("That folder can't be opened.")
                            name = tree.name ?: "Pack"
                            copyTree(tree, staging)
                        } else {
                            name = displayName(uri)?.substringBeforeLast('.') ?: "Pack"
                            ctx.contentResolver.openInputStream(uri)?.use { importer.unzip(it, staging) } ?: error("That file can't be opened.")
                        }
                        importer.import(staging, name)
                    }
                } finally {
                    staging.deleteRecursively()
                }
            }
            importing = false
            result.onSuccess { packReport = it }
                .onFailure { packError = it.message?.takeIf { m -> m.startsWith("That") } ?: "That pack couldn't be read. Is it a .zip file?" }
            kitsVersion++
            sounds.changed()
        }
    }

    fun closePackReport() {
        packReport = null
        packError = null
    }

    private fun copyTree(doc: androidx.documentfile.provider.DocumentFile, into: java.io.File) {
        into.mkdirs()
        for (child in doc.listFiles()) {
            val name = child.name?.let { com.mobiledaw.sound.PackImporter.cleanName(it) } ?: continue
            if (name.startsWith(".") || name.isEmpty()) continue
            if (child.isDirectory) copyTree(child, java.io.File(into, name))
            else ctx.contentResolver.openInputStream(child.uri)?.use { input ->
                java.io.File(into, name).outputStream().use { input.copyTo(it) }
            }
        }
    }

    private fun displayName(uri: android.net.Uri): String? =
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun deleteKit(kit: String) {
        kits.deleteKit(kit)
        sampleCache.clear()
        kitsVersion++
    }

    // ---------------------------------------------------------------- chord generator

    /** The open Chords panel: which channel/pattern it writes into and what was there before. */
    data class ChordGenSession(
        val channelId: Long,
        val patternId: Long,
        val originalNotes: List<Note>,
        val originalBars: Int,
        val slots: List<com.mobiledaw.model.ChordSlot>,
    )

    var chordGen by mutableStateOf<ChordGenSession?>(null)
        private set

    /** Remembered between openings. */
    var chordSettings by mutableStateOf(com.mobiledaw.model.ChordSettings())
        private set

    private val chordRandom = kotlin.random.Random(System.nanoTime())
    private var chordAudition: Job? = null

    /** Opens the Chords panel on the selected channel and writes a first progression. */
    fun openChordGen() {
        if (chopOpen) closeChopGen(keep = true)
        val channel = selectedChannel ?: return
        val pattern = selectedPattern
        if (chordGen == null) {
            chordGen = ChordGenSession(channel.id, pattern.id, pattern.notesFor(channel.id), pattern.bars, emptyList())
            chordEdit = pianoCheckpoint(channel.id, pattern.id)
        }
        if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
        generateChords()
    }

    /** Keep = leave the chords in the pattern; otherwise put back what was there. */
    fun closeChordGen(keep: Boolean) {
        val s = chordGen ?: return
        chordAudition?.cancel()
        chordGen = null
        val edit = chordEdit
        chordEdit = null
        if (!keep) {
            updatePattern(s.patternId) { pat ->
                pat.copy(bars = s.originalBars, notes = pat.notes + (s.channelId to s.originalNotes))
            }
        }
        // Cancelled (or nothing changed): the chord session leaves no undo step behind.
        val i = if (edit == null) -1 else pianoUndo.indexOfLast { it === edit }
        if (i >= 0 && (!keep || pianoUndo[i].beforeNotes == pianoUndo[i].afterNotes && pianoUndo[i].beforeBars == pianoUndo[i].afterBars)) {
            while (pianoUndo.size > i) pianoUndo.removeAt(pianoUndo.lastIndex)
        }
    }

    fun generateChords() {
        val s = chordGen ?: return
        setChordSlots(com.mobiledaw.model.ChordGen.generate(s.slots, chordSettings, project.minor, chordRandom))
    }

    fun rerollChord(index: Int) {
        val s = chordGen ?: return
        if (index !in s.slots.indices) return
        setChordSlots(com.mobiledaw.model.ChordGen.reroll(s.slots, index, chordSettings, project.minor, chordRandom))
        auditionChord(index)
    }

    fun toggleChordLock(index: Int) {
        val s = chordGen ?: return
        setChordSlots(s.slots.mapIndexed { i, c -> if (i == index) c.copy(locked = !c.locked) else c })
    }

    fun invertChord(index: Int, delta: Int) {
        val s = chordGen ?: return
        setChordSlots(s.slots.mapIndexed { i, c -> if (i == index) c.copy(inversion = (c.inversion + delta).coerceIn(-4, 4)) else c })
        auditionChord(index)
    }

    /** Count, octave, length, bass and rhythm apply right away; the slider applies on the next Generate. */
    fun changeChordSettings(transform: (com.mobiledaw.model.ChordSettings) -> com.mobiledaw.model.ChordSettings) {
        val old = chordSettings
        val new = transform(old).let {
            it.copy(
                count = it.count.coerceIn(com.mobiledaw.model.ChordGen.MIN_COUNT, com.mobiledaw.model.ChordGen.MAX_COUNT),
                octave = it.octave.coerceIn(com.mobiledaw.model.ChordGen.MIN_OCTAVE, com.mobiledaw.model.ChordGen.MAX_OCTAVE),
                adventure = it.adventure.coerceIn(0f, 1f),
            )
        }
        chordSettings = new
        val s = chordGen ?: return
        when {
            new.count > s.slots.size -> {
                // Keep the chords we have and add new ones after them.
                val kept = s.slots.map { it.copy(locked = true) }
                val grown = com.mobiledaw.model.ChordGen.generate(kept, new, project.minor, chordRandom)
                setChordSlots(grown.mapIndexed { i, c -> if (i < s.slots.size) s.slots[i] else c })
            }
            new.count < s.slots.size -> setChordSlots(s.slots.take(new.count))
            new != old -> setChordSlots(s.slots)
        }
    }

    private fun setChordSlots(slots: List<com.mobiledaw.model.ChordSlot>) {
        val s = chordGen ?: return
        chordGen = s.copy(slots = slots)
        val settings = chordSettings
        val span = slots.size * settings.lengthTicks
        val chordNotes = com.mobiledaw.model.ChordGen.notes(slots, settings, project.key)
        val neededBars = ((span + TICKS_PER_BAR - 1) / TICKS_PER_BAR).coerceAtMost(com.mobiledaw.model.MAX_BARS)
        updatePattern(s.patternId) { pat ->
            // The chords replace this channel's notes where they play; anything after them stays.
            val rest = s.originalNotes.filter { it.start >= span }
            val bars = maxOf(s.originalBars, neededBars)
            val limit = bars * TICKS_PER_BAR
            val notes = (chordNotes.filter { it.start < limit }.map { it.copy(length = minOf(it.length, limit - it.start)) } + rest)
            pat.copy(bars = bars, notes = pat.notes + (s.channelId to notes))
        }
        // Keep the chord session's undo step pointing at the chords now in the pattern. Any taps on
        // the grid since were overwritten by the chords, so their steps go too.
        val edit = chordEdit ?: return
        val i = pianoUndo.indexOfLast { it === edit }
        if (i < 0) { chordEdit = null; return }
        while (pianoUndo.size > i + 1) pianoUndo.removeAt(pianoUndo.lastIndex)
        val (now, nowBars) = noteState(edit.patternId, edit.channelId) ?: return
        val sealed = edit.copy(afterNotes = now, afterBars = nowBars)
        pianoUndo[i] = sealed
        chordEdit = sealed
        pianoRedo.clear()
    }

    // ---------------------------------------------------------------- sample chop

    /**
     * The open Chop panel: the chopped channel and pattern it writes into, what was there before
     * (so Cancel can put it back), and the repeat groups' chops.
     */
    data class ChopSession(
        val channelId: Long,
        val patternId: Long,
        val originalNotes: List<Note>,
        val originalBars: Int,
        /** The channel as it was, or null when the panel made it (Cancel then removes it). */
        val originalChannel: Channel?,
        val previousChannelId: Long,
        /** Length of the part being chopped, in seconds. */
        val seconds: Float,
        val groups: List<com.mobiledaw.model.ChopGroup>,
        /** The part of the file that's chopped (0..1), e.g. a playlist clip's used part. */
        val regionStart: Float = 0f,
        val regionEnd: Float = 1f,
        /** The sample's loudness in [CHOP_PEAKS] steps, for the waveform the chop lines sit on. */
        val peaks: List<Float> = emptyList(),
        /** The selection that gets chopped, in whole bars (at the sample tempo) from the region's start. */
        val selStart: Int = 0,
        val selBars: Int = 0,
    )

    /** True while the Chop panel is showing (with or without a sample loaded yet). */
    var chopOpen by mutableStateOf(false)
        private set

    var chopGen by mutableStateOf<ChopSession?>(null)
        private set

    /** Remembered between openings. */
    var chopSettings by mutableStateOf(com.mobiledaw.model.ChopSettings())
        private set

    private val chopRandom = kotlin.random.Random(System.nanoTime() xor 0x5eed)
    private var chopEdit: NoteEdit? = null

    /** The chopped channel the panel works on. */
    val chopChannel: Channel? get() = chopGen?.let { s -> project.channels.firstOrNull { it.id == s.channelId } }

    /** Number of chops the open sample is cut into. */
    val chopSlices: Int get() = maxOf(1, (chopChannel?.slices?.size ?: 2) - 1)

    /** Opens the Chop panel. A chopped or sampler channel that's selected is chopped straight away. */
    fun openChopGen() {
        if (chordGen != null) closeChordGen(keep = true)
        chopOpen = true
        val channel = selectedChannel ?: return
        if (chopGen == null && channel.instrument == Instrument.SAMPLE && channel.sample != null) startChop(channel, created = false)
    }

    /** Chops the selected sampler channel (the panel's "Chop this sound"). */
    fun chopSelectedChannel() {
        val channel = selectedChannel ?: return
        if (channel.instrument != Instrument.SAMPLE || channel.sample == null) return
        if (chopGen != null) closeChopGen(keep = true, closePanel = false)
        startChop(channel, created = false)
    }

    /** Loads an audio file into a new chop channel and chops it. */
    fun loadChopSample(uri: android.net.Uri) {
        if (rackFull()) return
        importAudio(listOf(uri)) { imported ->
            val file = imported.firstOrNull() ?: return@importAudio
            // Loading the same file again makes a copy ("name 2.wav"): find the channel that
            // already chops a file with the same sound, and drop the copy.
            val existing = chopChannelFor(file.path) ?: sameSoundChop(file.path)?.also {
                runCatching { java.io.File(getApplication<Application>().filesDir, file.path).delete() }
            }
            if (existing != null) {
                openExistingChop(existing)
                return@importAudio
            }
            if (rackFull()) return@importAudio
            newChopChannel(file.name, file.path)
        }
    }

    /**
     * The playlist's audio clip menu → Chop: the clip's sound (the part the clip uses) goes on a
     * new chop channel and the Chop panel opens on it in the piano roll.
     */
    fun chopAudioClip(id: Long) {
        val clip = project.audioClips.firstOrNull { it.id == id } ?: return
        if (clip.reverse) {
            chopReversedClip(clip)
            return
        }
        // This sound is already chopped on a channel: go back to that one, with its settings.
        chopChannelFor(clip.path)?.let { existing ->
            if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
            showPianoRoll()
            openExistingChop(existing)
            return
        }
        if (rackFull()) return
        val total = clip.sourceSeconds
        val a = if (total > 0f) (clip.offset / total).coerceIn(0f, 1f) else 0f
        val b = if (total > 0f) ((clip.offset + clip.seconds) / total).coerceIn(a, 1f) else 1f
        if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
        showPianoRoll()
        newChopChannel(clip.name, clip.path, a, if (b - a < 0.001f) 1f else b)
    }

    /**
     * A reversed clip: the chop tool works on a new sound file holding the part the clip plays,
     * backwards, so the waveform, the chops and their order all match what you hear. Chopping the
     * same reversed part again goes back to that channel (matched by the file's bytes).
     */
    private fun chopReversedClip(clip: AudioClip) {
        if (importingAudio) return
        val source = kits.file(clip.path)
        importingAudio = true
        viewModelScope.launch {
            val rel = try {
                withContext(Dispatchers.IO) {
                    val bytes = source.readBytes()
                    val piece = if (clip.offset <= 0f && clip.seconds >= clip.sourceSeconds - 0.001f) bytes
                    else com.mobiledaw.model.WavSlice.cut(bytes, clip.offset, clip.seconds)
                    val back = piece?.let { com.mobiledaw.model.WavSlice.reversed(it) } ?: return@withContext null
                    val base = clip.name.replace(Regex(" \\d+$"), "") + " reversed"
                    val path = com.mobiledaw.export.ClipBounce.freePath(com.mobiledaw.model.AudioImport.DIR, base) { kits.file(it).exists() }
                    kits.file(path).also { it.parentFile?.mkdirs() }.writeBytes(back)
                    path
                }
            } catch (e: Exception) {
                null
            } finally {
                importingAudio = false
            }
            if (rel == null) {
                showAddedNotice("Couldn't chop this clip: its sound file couldn't be read.", ok = false)
                return@launch
            }
            if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
            showPianoRoll()
            val existing = sameSoundChop(rel)
            if (existing != null) {
                runCatching { kits.file(rel).delete() }
                openExistingChop(existing)
            } else {
                if (rackFull()) { runCatching { kits.file(rel).delete() }; return@launch }
                newChopChannel(clip.name, rel)
            }
        }
    }

    /** The newest channel already chopping the sound at [path], if any. */
    private fun chopChannelFor(path: String): Channel? = project.channels.lastOrNull { it.isChopped && it.sample == path }

    /** A chop channel whose sample file holds exactly the same bytes as [path]. */
    private fun sameSoundChop(path: String): Channel? = runCatching {
        val dir = getApplication<Application>().filesDir
        val fresh = java.io.File(dir, path)
        val size = fresh.length()
        if (size <= 0L) return@runCatching null
        val bytes by lazy { fresh.readBytes() }
        project.channels.lastOrNull { ch ->
            val other = ch.sample?.takeIf { ch.isChopped && it != path }?.let { java.io.File(dir, it) }
            other != null && other.exists() && other.length() == size && other.readBytes().contentEquals(bytes)
        }
    }.getOrNull()

    /** All chop channels, for the panel's "Open" list. */
    val chopChannels: List<Channel> get() = project.channels.filter { it.isChopped }

    /** Opens the Chop panel on an existing chop channel, with its saved settings and notes. */
    fun openExistingChop(channel: Channel) {
        if (chordGen != null) closeChordGen(keep = true)
        if (chopGen != null) closeChopGen(keep = true, closePanel = false)
        chopOpen = true
        selectedChannelId = channel.id
        pianoSelection = emptySet()
        startChop(channel, created = false)
    }

    /**
     * "New channel": a second chop channel on the same sound, starting from the same cut and
     * settings, so the first one stays as it is.
     */
    fun chopToNewChannel() {
        val s = chopGen ?: return
        val ch = chopChannel ?: return
        val path = ch.sample ?: return
        if (rackFull()) return
        closeChopGen(keep = true, closePanel = false)
        chopOpen = true
        val same = project.channels.count { it.isChopped && it.sample == path }
        val base = ch.name.replace(Regex(" \\d+$"), "")
        val id = project.nextId()
        val channel = ch.copy(id = id, name = "$base ${same + 1}", chopSettings = chopSettings, effects = emptyList())
        update { it.copy(channels = it.channels + channel) }
        selectedChannelId = id
        announceAdded(channel.name)
        startChop(channel, created = true, previousChannelId = s.channelId)
    }

    private fun newChopChannel(name: String, path: String, regionStart: Float = 0f, regionEnd: Float = 1f) {
        if (chordGen != null) closeChordGen(keep = true)
        if (chopGen != null) closeChopGen(keep = true, closePanel = false)
        chopOpen = true
        val previous = selectedChannelId
        val id = project.nextId()
        val channel = Channel(id, "Chop " + shortName(name), Instrument.SAMPLE, sample = path, cutItself = true)
        update { it.copy(channels = it.channels + channel) }
        selectedChannelId = id
        announceAdded(channel.name)
        startChop(channel, created = true, previousChannelId = previous, regionStart = regionStart, regionEnd = regionEnd)
    }

    private fun startChop(
        channel: Channel,
        created: Boolean,
        previousChannelId: Long = channel.id,
        regionStart: Float = 0f,
        regionEnd: Float = 1f,
    ) {
        val path = channel.sample ?: return
        // A chop channel remembers its own settings.
        channel.chopSettings?.let { chopSettings = com.mobiledaw.model.ChopGen.fix(it) }
        val decoded = decodeSample(path)
        val total = decoded?.let { it.frames.size / it.sampleRate } ?: 0f
        val seconds = total * (regionEnd - regionStart)
        if (seconds <= 0f) {
            showPianoNotice("Couldn't read that sound")
            return
        }
        val pattern = selectedPattern
        chopGen = ChopSession(
            channel.id, pattern.id, pattern.notesFor(channel.id), pattern.bars,
            originalChannel = if (created) null else channel,
            previousChannelId = previousChannelId,
            seconds = seconds,
            groups = emptyList(),
            regionStart = regionStart,
            regionEnd = regionEnd,
            peaks = decoded?.let { chopPeaks(it.frames, regionStart, regionEnd) }.orEmpty(),
        )
        chopEdit = pianoCheckpoint(channel.id, pattern.id)
        if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
        val bpm = if (channel.chopBpm > 0f) channel.chopBpm else com.mobiledaw.model.ChopGen.guessBpm(seconds, project.bpm)
        // Reopening a chopped channel: pick up the selection it was cut from.
        if (channel.isChopped && total > 0f) {
            val bar = 240f / bpm
            val start = ((channel.chopFrom - regionStart) * total / bar).roundToIntSafe()
            val bars = ((channel.chopTo - channel.chopFrom) * total / bar).roundToIntSafe()
            chopGen = chopGen?.copy(selStart = maxOf(0, start), selBars = maxOf(1, bars))
        }
        rechop(bpm)
        // A chopped channel that already has chops in the pattern (maybe edited by hand in the
        // piano roll) keeps them: the cards show what's there, and nothing is rewritten until
        // Generate or a setting changes.
        val existing = pattern.notesFor(channel.id)
        if (!created && channel.isChopped && existing.isNotEmpty()) {
            chopGen = chopGen?.copy(groups = com.mobiledaw.model.ChopGen.groupsFrom(existing, chopSettings, chopSlices))
        } else {
            generateChops()
        }
    }

    /**
     * "Edit in piano roll": keeps the chops and closes the panel, so the whole piano roll is free
     * to draw, move and delete chop notes (chop 1 on C4, chop 2 above it, ...).
     */
    fun editChopsInPianoRoll() {
        if (chopGen == null) return
        closeChopGen(keep = true)
        showPianoRoll()
        showPianoNotice("Chop 1 is on C4, chop 2 above it… Tap a key name to hear a chop")
    }

    private fun chopPeaks(frames: FloatArray, regionStart: Float, regionEnd: Float): List<Float> {
        val n = CHOP_PEAKS
        val first = (regionStart * frames.size).toInt().coerceIn(0, frames.size)
        val size = ((regionEnd * frames.size).toInt().coerceIn(first, frames.size)) - first
        if (size <= 0) return emptyList()
        val out = FloatArray(n)
        val per = maxOf(1, size / n)
        for (b in 0 until n) {
            val from = first + (b.toLong() * size / n).toInt()
            val to = minOf(first + size, from + per)
            var peak = 0f
            var i = from
            while (i < to) { val a = kotlin.math.abs(frames[i]); if (a > peak) peak = a; i += 1 }
            out[b] = peak
        }
        val max = out.maxOrNull()?.takeIf { it > 0f } ?: 1f
        return out.map { it / max }
    }

    private fun Float.roundToIntSafe(): Int = if (isFinite()) kotlin.math.round(this).toInt() else 0

    /** Whole bars in the sample (at the sample tempo), at least one. */
    fun chopRegionBars(bpm: Float = chopChannel?.chopBpm ?: 0f): Int {
        val s = chopGen ?: return 1
        if (bpm <= 0f) return 1
        return maxOf(1, kotlin.math.floor(s.seconds / (240f / bpm) + 0.02f).toInt())
    }

    /** Longest selection that still fits in the chop limit at this chop size (and its shortest). */
    fun chopMaxSelBars(): Int = maxOf(chopMinSelBars(), com.mobiledaw.model.ChopGen.MAX_SLICES * chopSettings.chopTicks / TICKS_PER_BAR)
    fun chopMinSelBars(): Int = com.mobiledaw.model.ChopGen.phraseTicks(chopSettings.chopTicks) / TICKS_PER_BAR

    /**
     * Cuts the selection again (new selection, chop size or sample tempo). The selection snaps to
     * whole bars of the sample, stays inside it and holds at most [ChopGen.MAX_SLICES] chops.
     */
    private fun rechop(bpm: Float) {
        val s0 = chopGen ?: return
        val regionBars = chopRegionBars(bpm)
        val min = chopMinSelBars()
        val wanted = if (s0.selBars <= 0) chopMaxSelBars() else s0.selBars
        val bars = wanted.coerceIn(min, chopMaxSelBars()).coerceAtMost(maxOf(min, regionBars))
        val start = s0.selStart.coerceIn(0, maxOf(0, regionBars - bars))
        val s = s0.copy(selStart = start, selBars = bars)
        chopGen = s
        val span = s.regionEnd - s.regionStart
        val fileSeconds = s.seconds / span
        val bar = 240f / bpm
        val from = (s.regionStart + start * bar / fileSeconds).coerceIn(s.regionStart, s.regionEnd)
        val to = (from + bars * bar / fileSeconds).coerceIn(from, s.regionEnd)
        val selSeconds = (to - from) * fileSeconds
        val edges = com.mobiledaw.model.ChopGen.sliceEdges(selSeconds, bpm, chopSettings.chopTicks)
            .map { from + it * (to - from) }
        updateChannel(s.channelId) {
            it.copy(slices = edges, chopBpm = bpm, chopFrom = from, chopTo = to, trimStart = 0f, trimEnd = 1f)
        }
    }

    /** Moves or resizes the part of the sample that's chopped (whole bars). The groups keep their pattern. */
    fun setChopSelection(startBar: Int, bars: Int) {
        val s = chopGen ?: return
        if (startBar == s.selStart && bars == s.selBars) return
        chopGen = s.copy(selStart = maxOf(0, startBar), selBars = maxOf(1, bars))
        rechop(chopChannel?.chopBpm?.takeIf { it > 0f } ?: project.bpm.toFloat())
        val after = chopGen ?: return
        setChopGroups(com.mobiledaw.model.ChopGen.refit(after.groups, chopSettings, chopSlices))
    }

    /** The tempo the sample is cut at; nudging it moves every chop's start. */
    fun changeChopBpm(bpm: Float) {
        val s = chopGen ?: return
        rechop(bpm.coerceIn(com.mobiledaw.model.ChopGen.MIN_BPM.toFloat(), com.mobiledaw.model.ChopGen.MAX_BPM.toFloat()))
        setChopGroups(com.mobiledaw.model.ChopGen.refit(s.groups, chopSettings, chopSlices))
    }

    /** Keep = leave the chops in the pattern; otherwise put back what was there. */
    fun closeChopGen(keep: Boolean, closePanel: Boolean = true) {
        if (closePanel) chopOpen = false
        endChopAudition()
        val s = chopGen ?: return
        chopGen = null
        val edit = chopEdit
        chopEdit = null
        if (!keep) {
            if (s.originalChannel == null) {
                update { p ->
                    p.copy(
                        channels = p.channels.filter { it.id != s.channelId },
                        patterns = p.patterns.map { it.copy(notes = it.notes - s.channelId) },
                    )
                }
                selectedChannelId = s.previousChannelId.takeIf { id -> project.channels.any { it.id == id } }
                    ?: project.channels.firstOrNull()?.id ?: 0L
            } else {
                updateChannel(s.channelId) { s.originalChannel }
                updatePattern(s.patternId) { pat ->
                    pat.copy(bars = s.originalBars, notes = pat.notes + (s.channelId to s.originalNotes))
                }
            }
        }
        val i = if (edit == null) -1 else pianoUndo.indexOfLast { it === edit }
        if (i >= 0 && (!keep || (pianoUndo[i].beforeNotes == pianoUndo[i].afterNotes && pianoUndo[i].beforeBars == pianoUndo[i].afterBars))) {
            while (pianoUndo.size > i) pianoUndo.removeAt(pianoUndo.lastIndex)
        }
    }

    fun generateChops() {
        val s = chopGen ?: return
        setChopGroups(com.mobiledaw.model.ChopGen.generate(s.groups, chopSettings, chopSlices, chopRandom))
    }

    fun rerollChopGroup(index: Int) {
        val s = chopGen ?: return
        if (index !in s.groups.indices) return
        setChopGroups(com.mobiledaw.model.ChopGen.reroll(s.groups, index, chopSettings, chopSlices, chopRandom))
    }

    fun toggleChopLock(index: Int) {
        val s = chopGen ?: return
        setChopGroups(s.groups.mapIndexed { i, g -> if (i == index) g.copy(locked = !g.locked) else g })
    }

    /** Drag-to-reorder: group [from]'s chops, octave and lock move to position [to]; the others shift over. */
    fun moveChopGroup(from: Int, to: Int) {
        val s = chopGen ?: return
        if (from !in s.groups.indices || to !in s.groups.indices || from == to) return
        val list = s.groups.toMutableList()
        list.add(to, list.removeAt(from))
        setChopGroups(list)
    }

    /** Moves one repeat group up or down an octave (-2..+2). */
    fun shiftChopOctave(index: Int, delta: Int) {
        val s = chopGen ?: return
        setChopGroups(
            s.groups.mapIndexed { i, g ->
                if (i == index) g.copy(octave = (g.octave + delta).coerceIn(com.mobiledaw.model.ChopGen.MIN_OCTAVE, com.mobiledaw.model.ChopGen.MAX_OCTAVE)) else g
            },
        )
    }

    /** Plays the pattern from the start of repeat group [index]. */
    private fun startChopAudition() {
        val id = chopChannel?.id ?: return
        if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
        if (chopAudition != id) {
            chopAudition = id
            syncEngine()
        }
    }

    private fun endChopAudition() {
        if (chopAudition == null) return
        chopAudition = null
        syncEngine()
    }

    /** The Chop panel's Play: plays only the chopped sample's notes, nothing else. */
    fun toggleChopPlay() {
        if (playing) {
            togglePlayNow()
            endChopAudition()
            return
        }
        startChopAudition()
        togglePlayNow()
    }

    fun playChopGroup(index: Int) {
        startChopAudition()
        val start = (index * chopSettings.groupBars * TICKS_PER_BAR)
        seekToTick(start)
        if (!playing) applyPlaying(true)
    }

    /** Chop size, length and repeat groups apply at once; the Tidy/Wild slider on the next Generate. */
    fun changeChopSettings(transform: (com.mobiledaw.model.ChopSettings) -> com.mobiledaw.model.ChopSettings) {
        val old = chopSettings
        val new = com.mobiledaw.model.ChopGen.fix(transform(old))
        chopSettings = new
        val s = chopGen ?: return
        if (new.chopTicks != old.chopTicks) {
            rechop(chopChannel?.chopBpm?.takeIf { it > 0f } ?: project.bpm.toFloat())
            // New chop size: the old chops mean something else now, so make new ones.
            setChopGroups(com.mobiledaw.model.ChopGen.generate(s.groups.map { it.copy(locked = false) }, new, chopSlices, chopRandom))
            return
        }
        if (new.patternBars != old.patternBars || new.groupBars != old.groupBars) {
            val count = com.mobiledaw.model.ChopGen.groupCount(new)
            when {
                // Same groups, more or fewer of them: keep the ones there are, add new ones after.
                new.groupBars == old.groupBars && count > s.groups.size ->
                    setChopGroups(com.mobiledaw.model.ChopGen.generate(s.groups.map { it.copy(locked = true) }, new, chopSlices, chopRandom)
                        .mapIndexed { i, g -> s.groups.getOrNull(i) ?: g })
                new.groupBars == old.groupBars -> setChopGroups(s.groups.take(count))
                else -> setChopGroups(com.mobiledaw.model.ChopGen.generate(s.groups, new, chopSlices, chopRandom))
            }
            return
        }
        if (new.hitRepeat != old.hitRepeat) {
            // New repeat count: new chops for the unlocked groups, picked that way.
            setChopGroups(com.mobiledaw.model.ChopGen.generate(s.groups, new, chopSlices, chopRandom))
            return
        }
        if (new != old) setChopGroups(s.groups)
    }

    private fun setChopGroups(groups: List<com.mobiledaw.model.ChopGroup>) {
        val s = chopGen ?: return
        chopGen = s.copy(groups = groups)
        val settings = chopSettings
        val span = settings.patternBars * TICKS_PER_BAR
        val chopNotes = com.mobiledaw.model.ChopGen.notes(groups, settings)
        update { p ->
            p.copy(
                // The channel keeps the settings, so reopening Chop on it picks up where you left off.
                channels = p.channels.map { if (it.id == s.channelId && it.chopSettings != settings) it.copy(chopSettings = settings) else it },
                patterns = p.patterns.map { pat ->
                    if (pat.id != s.patternId) return@map pat
                    val rest = s.originalNotes.filter { it.start >= span }
                    val bars = maxOf(s.originalBars, settings.patternBars).coerceAtMost(com.mobiledaw.model.MAX_BARS)
                    pat.copy(bars = bars, notes = pat.notes + (s.channelId to (chopNotes + rest)))
                },
            )
        }
        val edit = chopEdit ?: return
        val i = pianoUndo.indexOfLast { it === edit }
        if (i < 0) { chopEdit = null; return }
        while (pianoUndo.size > i + 1) pianoUndo.removeAt(pianoUndo.lastIndex)
        val (now, nowBars) = noteState(edit.patternId, edit.channelId) ?: return
        val sealed = edit.copy(afterNotes = now, afterBars = nowBars)
        pianoUndo[i] = sealed
        chopEdit = sealed
        pianoRedo.clear()
    }

    /** Plays one chord of the progression on its channel (only while stopped). */
    fun auditionChord(index: Int) {
        val s = chordGen ?: return
        if (playing) return
        val pitches = com.mobiledaw.model.ChordGen.voice(s.slots, chordSettings, project.key).getOrNull(index) ?: return
        chordAudition?.cancel()
        chordAudition = viewModelScope.launch {
            pitches.forEach { synthNote(s.channelId, it, true) }
            try {
                delay(700)
            } finally {
                pitches.forEach { synthNote(s.channelId, it, false) }
            }
        }
    }

    // ---------------------------------------------------------------- piano roll

    fun addNote(channelId: Long, note: Note) {
        pianoCheckpoint(channelId)
        updateNotes(channelId) { it + note }
        pianoSealTop()
        project.channels.firstOrNull { it.id == channelId }?.let { editPreview(it, note.pitch) }
    }

    /** Moves/resizes a note. A whole drag is one undo step: call [beginNoteGesture] when it starts. */
    fun replaceNote(channelId: Long, index: Int, note: Note) {
        if (gesturePending) {
            gesturePending = false
            pianoCheckpoint(channelId)
        }
        updateNotes(channelId) { list -> list.mapIndexed { i, n -> if (i == index) note else n } }
        pianoSealTop()
    }

    fun deleteNote(channelId: Long, index: Int) {
        pianoCheckpoint(channelId)
        updateNotes(channelId) { list -> list.filterIndexed { i, _ -> i != index } }
        pianoSealTop()
    }

    /** Piano roll tool (Pencil, Cut, Mute), the same tools and P/C/M keys as the playlist's. */
    var pianoTool by mutableStateOf(PlaylistTool.PENCIL)

    /**
     * Cut tool: splits the note at [index] at [at] (from [com.mobiledaw.model.NoteTools.cutTick]).
     * When that note is part of the selection, every selected note crossing [at] is cut. One undo step.
     */
    fun cutNotes(index: Int, at: Int) {
        val ch = selectedChannel ?: return
        val notes = selectedPattern.notesFor(ch.id)
        val hit = notes.getOrNull(index) ?: return
        val targets = if (hit in pianoSelection) notes.indices.filter { notes[it] in pianoSelection }.toSet() else setOf(index)
        pianoSelection = pianoSelection - targets.map { notes[it] }.toSet()
        editNotes { com.mobiledaw.model.NoteTools.cut(it, targets, at) }
    }

    /** Mute tool: mutes or unmutes the note at [index] (with the selection, when it is selected). */
    fun toggleNoteMute(index: Int) {
        val ch = selectedChannel ?: return
        val notes = selectedPattern.notesFor(ch.id)
        val hit = notes.getOrNull(index) ?: return
        val targets = if (hit in pianoSelection) notes.indices.filter { notes[it] in pianoSelection }.toSet() else setOf(index)
        val after = com.mobiledaw.model.NoteTools.toggleMute(notes, targets)
        if (hit in pianoSelection) pianoSelection = targets.map { after[it] }.toSet()
        editNotes { after }
    }

    // ---------------------------------------------------------------- piano roll tools

    /** A short message shown over the piano roll for a moment ("Copied 12 notes"). */
    var pianoNotice by mutableStateOf<String?>(null)
        private set
    private var noticeJob: Job? = null

    /** "Grand Piano added to the channel rack": shown for a moment after any add, on every screen. */
    var addedNotice by mutableStateOf<String?>(null)
        private set
    /** False when the notice says the add didn't happen (rack full). */
    var addedOk by mutableStateOf(true)
        private set
    private var addedJob: Job? = null

    private fun showAddedNotice(text: String, ok: Boolean, durationMs: Long = 2500) {
        addedNotice = text
        addedOk = ok
        addedJob?.cancel()
        addedJob = viewModelScope.launch {
            delay(durationMs)
            addedNotice = null
        }
    }

    private fun announceAdded(name: String) = showAddedNotice("$name added to the channel rack", ok = true)

    /** True (and says so) when the rack has no room for another channel. */
    private fun rackFull(): Boolean {
        val full = project.channels.size >= NativeEngine.MAX_CHANNELS
        if (full) showAddedNotice("The channel rack is full (${NativeEngine.MAX_CHANNELS} channels)", ok = false)
        return full
    }

    /** A short note at the bottom of the screen (keyboard shortcuts' feedback). */
    fun desktopNotice(text: String) = showPianoNotice(text)

    private fun showPianoNotice(text: String) {
        pianoNotice = text
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(2500)
            pianoNotice = null
        }
    }

    /** Notes copied from one channel's piano roll, ready to paste into another. */
    class NoteClipboard(val fromName: String, val notes: List<Note>, val drumPitch: Int?)

    var noteClipboard by mutableStateOf<NoteClipboard?>(null)
        private set

    /** One-shot drums (kits, built-ins, single SoundFont hits) play their sound as is on [stepPitch]. */
    private fun isOneShotDrum(c: Channel) =
        c.instrument.isDrum || (c.instrument == Instrument.SOUNDFONT && c.pitch != null)

    /** Copies every note of the selected channel in this pattern. */
    fun copyNotes() {
        val ch = selectedChannel ?: return
        val notes = selectedPattern.notesFor(ch.id).filter { it.start < selectedPattern.lengthTicks }
        if (notes.isEmpty()) {
            showPianoNotice("No notes to copy on ${ch.name}")
            return
        }
        noteClipboard = NoteClipboard(ch.name, notes, if (isOneShotDrum(ch)) ch.stepPitch else null)
        showPianoNotice("Copied ${notes.size} note${if (notes.size == 1) "" else "s"} from ${ch.name}")
    }

    /**
     * Pastes the copied notes into the selected channel, on top of what it already has. Drum to
     * drum keeps the beat on the new drum's own note; the pattern grows if the notes need more bars.
     */
    fun pasteNotes() {
        val ch = selectedChannel ?: return
        val clip = noteClipboard ?: return
        val shift = if (clip.drumPitch != null && isOneShotDrum(ch)) ch.stepPitch - clip.drumPitch else 0
        val maxTicks = com.mobiledaw.model.MAX_BARS * TICKS_PER_BAR
        val incoming = clip.notes
            .filter { it.start < maxTicks }
            .map { it.copy(pitch = (it.pitch + shift).coerceIn(0, 127), length = minOf(it.length, maxTicks - it.start)) }
        val existing = selectedPattern.notesFor(ch.id)
        val added = incoming.filter { it !in existing }
        if (added.isEmpty()) {
            showPianoNotice("${ch.name} already has these notes")
            return
        }
        val neededBars = (added.maxOf { it.start + it.length } + TICKS_PER_BAR - 1) / TICKS_PER_BAR
        pianoCheckpoint(ch.id)
        updatePattern(selectedPatternId) { pat ->
            pat.copy(
                bars = maxOf(pat.bars, neededBars.coerceAtMost(com.mobiledaw.model.MAX_BARS)),
                notes = pat.notes + (ch.id to (pat.notesFor(ch.id) + added)),
            )
        }
        pianoSealTop()
        showPianoNotice("Pasted ${added.size} note${if (added.size == 1) "" else "s"} into ${ch.name}")
    }

    /**
     * "Copy to next bars": repeats the bars that hold the channel's notes (bar 1 up to the bar
     * with the last note) into the empty bars after them, up to the pattern's end. Grows the
     * pattern only when the notes already reach its last bar. One undo step.
     */
    fun copyToNextBars() {
        val ch = selectedChannel ?: return
        val pat = selectedPattern
        val result = com.mobiledaw.model.copyToNextBars(pat.notesFor(ch.id), pat.bars)
        if (result == null) {
            showPianoNotice(
                if (pat.notesFor(ch.id).none { it.start < pat.lengthTicks }) "Place some notes first, then copy them to the next bars"
                else "No room: a pattern holds up to ${com.mobiledaw.model.MAX_BARS} bars",
            )
            return
        }
        pianoCheckpoint(ch.id)
        updatePattern(selectedPatternId) { p ->
            p.copy(bars = result.bars, notes = p.notes + (ch.id to result.notes))
        }
        pianoSealTop()
        val used = if (result.usedBars == 1) "Bar 1" else "Bars 1–${result.usedBars}"
        val into = if (result.usedBars + 1 == result.filledTo) "bar ${result.filledTo}" else "bars ${result.usedBars + 1}–${result.filledTo}"
        val grew = if (result.bars > pat.bars) " (pattern is now ${result.bars} bars)" else ""
        showPianoNotice("$used copied into $into$grew")
    }

    /** Piano roll → Photo: the window that reads notes off a picture of a piano roll. */
    var photoNotesOpen by mutableStateOf(false)

    fun openPhotoNotes() {
        if (selectedChannel == null) return
        photoNotesOpen = true
    }

    /**
     * Puts the notes read off a photo into the selected sound's pattern, from bar 1 ([replace]:
     * instead of its notes, otherwise beside them). Grows the pattern to fit. One undo step.
     */
    fun addPhotoNotes(notes: List<Note>, replace: Boolean) {
        val ch = selectedChannel ?: return
        if (notes.isEmpty()) return
        val pat = selectedPattern
        val end = notes.maxOf { it.start + it.length }
        val bars = maxOf(pat.bars, (end + TICKS_PER_BAR - 1) / TICKS_PER_BAR).coerceAtMost(com.mobiledaw.model.MAX_BARS)
        val limit = bars * TICKS_PER_BAR
        val fitted = notes.filter { it.start < limit }.map { it.copy(length = minOf(it.length, limit - it.start)) }
        val kept = if (replace) emptyList() else pat.notesFor(ch.id).filter { old -> fitted.none { it.start == old.start && it.pitch == old.pitch } }
        if (mode != PlayMode.PATTERN) switchMode(PlayMode.PATTERN)
        pianoCheckpoint(ch.id)
        updatePattern(selectedPatternId) { p -> p.copy(bars = bars, notes = p.notes + (ch.id to (kept + fitted).sortedBy { it.start })) }
        pianoSealTop()
        photoNotesOpen = false
        showPianoNotice("${fitted.size} note${if (fitted.size == 1) "" else "s"} added from the photo. Undo takes them back.")
    }

    // ---------------------------------------------------------------- piano roll undo / redo

    /** One piano-roll edit: a channel's notes (and the pattern length) before and after it. */
    data class NoteEdit(
        val patternId: Long,
        val channelId: Long,
        val beforeNotes: List<Note>,
        val beforeBars: Int,
        val afterNotes: List<Note>,
        val afterBars: Int,
    )

    private val pianoUndo = mutableStateListOf<NoteEdit>()
    private val pianoRedo = mutableStateListOf<NoteEdit>()
    private var gesturePending = false
    /** The undo step the open Chords panel keeps up to date (the whole chord session is one step). */
    private var chordEdit: NoteEdit? = null

    private fun noteState(patternId: Long, channelId: Long): Pair<List<Note>, Int>? {
        if (project.channels.none { it.id == channelId }) return null
        val pat = project.patterns.firstOrNull { it.id == patternId } ?: return null
        return pat.notesFor(channelId) to pat.bars
    }

    /** An edit still lines up with the project (nothing else, like the rack, changed those notes since). */
    private fun NoteEdit.isCurrentAfter() = noteState(patternId, channelId) == (afterNotes to afterBars)
    private fun NoteEdit.isCurrentBefore() = noteState(patternId, channelId) == (beforeNotes to beforeBars)

    val canUndo: Boolean
        get() = chordGen != null || chopGen != null || pianoUndo.lastOrNull()?.isCurrentAfter() == true

    val canRedo: Boolean
        get() = chordGen == null && chopGen == null && pianoRedo.lastOrNull()?.isCurrentBefore() == true

    /** Marks the start of a note drag; the first change it makes records one undo step. */
    fun beginNoteGesture() {
        gesturePending = true
    }

    private fun pianoCheckpoint(channelId: Long, patternId: Long = selectedPatternId): NoteEdit? {
        val (notes, bars) = noteState(patternId, channelId) ?: return null
        val edit = NoteEdit(patternId, channelId, notes, bars, notes, bars)
        pianoUndo.add(edit)
        while (pianoUndo.size > MAX_PIANO_UNDO) pianoUndo.removeAt(0)
        pianoRedo.clear()
        return edit
    }

    /** Records where the latest edit ended up. */
    private fun pianoSealTop() {
        val i = pianoUndo.lastIndex
        if (i < 0) return
        val e = pianoUndo[i]
        val (notes, bars) = noteState(e.patternId, e.channelId) ?: return
        pianoUndo[i] = e.copy(afterNotes = notes, afterBars = bars)
    }

    private fun applyNoteState(patternId: Long, channelId: Long, notes: List<Note>, bars: Int) {
        updatePattern(patternId) { pat -> pat.copy(bars = bars, notes = pat.notes + (channelId to notes)) }
        if (selectedPatternId != patternId) selectPattern(patternId)
        if (selectedChannelId != channelId) selectedChannelId = channelId
    }

    /** Undoes the last piano-roll edit. With the Chords panel open, takes the chords back out. */
    fun undoNoteEdit() {
        if (chordGen != null) {
            closeChordGen(keep = false)
            return
        }
        if (chopGen != null) {
            closeChopGen(keep = false, closePanel = false)
            return
        }
        val e = pianoUndo.lastOrNull() ?: return
        if (!e.isCurrentAfter()) {
            // Those notes were changed somewhere else since; the old steps no longer apply.
            pianoUndo.clear()
            pianoRedo.clear()
            return
        }
        pianoUndo.removeAt(pianoUndo.lastIndex)
        applyNoteState(e.patternId, e.channelId, e.beforeNotes, e.beforeBars)
        pianoRedo.add(e)
    }

    /** Puts back the last undone piano-roll edit. */
    fun redoNoteEdit() {
        if (chordGen != null || chopGen != null) return
        val e = pianoRedo.lastOrNull() ?: return
        if (!e.isCurrentBefore()) {
            pianoRedo.clear()
            return
        }
        pianoRedo.removeAt(pianoRedo.lastIndex)
        applyNoteState(e.patternId, e.channelId, e.afterNotes, e.afterBars)
        pianoUndo.add(e)
    }

    // ---------------------------------------------------------------- mouse & keyboard editing

    /** Notes picked with a mouse box/Ctrl+click or Ctrl+A in the piano roll (desktop only). */
    var pianoSelection by mutableStateOf<Set<Note>>(emptySet())

    /**
     * Replaces the selected channel's notes in one go (a mouse or keyboard edit). With [inGesture],
     * the edits of one mouse drag after [beginNoteGesture] make a single undo step. The pattern
     * grows when notes need more bars.
     */
    fun editNotes(inGesture: Boolean = false, transform: (List<Note>) -> List<Note>) {
        val ch = selectedChannel ?: return
        val before = selectedPattern.notesFor(ch.id)
        val after = transform(before)
        if (after == before) return
        if (!inGesture || gesturePending) {
            gesturePending = false
            pianoCheckpoint(ch.id)
        }
        val maxTicks = com.mobiledaw.model.MAX_BARS * TICKS_PER_BAR
        val neededBars = ((after.maxOfOrNull { it.start + it.length } ?: 0).coerceAtMost(maxTicks) + TICKS_PER_BAR - 1) / TICKS_PER_BAR
        updatePattern(selectedPatternId) { pat ->
            pat.copy(bars = maxOf(pat.bars, neededBars), notes = pat.notes + (ch.id to after))
        }
        pianoSealTop()
    }

    /** The selected notes that still exist (an undo or another edit may have changed them). */
    private fun liveSelection(): List<Note> {
        val ch = selectedChannel ?: return emptyList()
        return selectedPattern.notesFor(ch.id).filter { it in pianoSelection }
    }

    fun selectAllNotes() {
        val ch = selectedChannel ?: return
        pianoSelection = selectedPattern.notesFor(ch.id).toSet()
        if (pianoSelection.isNotEmpty()) showPianoNotice("Selected ${countLabel(pianoSelection.size)}")
    }

    fun deleteSelectedNotes(): Boolean {
        val sel = liveSelection()
        if (sel.isEmpty()) return false
        editNotes { list -> list.filter { it !in pianoSelection } }
        pianoSelection = emptySet()
        return true
    }

    /** Ctrl+C: the selected notes, or every note of the channel when nothing is selected. */
    fun copySelectedNotes(cut: Boolean = false) {
        val ch = selectedChannel ?: return
        val sel = liveSelection()
        if (sel.isEmpty()) {
            copyNotes()
            return
        }
        noteClipboard = NoteClipboard(ch.name, sel, if (isOneShotDrum(ch)) ch.stepPitch else null)
        if (cut) {
            editNotes { list -> list.filter { it !in pianoSelection } }
            pianoSelection = emptySet()
        }
        showPianoNotice("${if (cut) "Cut" else "Copied"} ${countLabel(sel.size)}")
    }

    /**
     * Ctrl+V: pastes where the notes came from; when they're still there (a copy), right after
     * them instead. The pasted notes stay selected, ready to drag.
     */
    fun pasteSelectedNotes() {
        val ch = selectedChannel ?: return
        val clip = noteClipboard ?: return
        val shift = if (clip.drumPitch != null && isOneShotDrum(ch)) ch.stepPitch - clip.drumPitch else 0
        var incoming = clip.notes.map { it.copy(pitch = (it.pitch + shift).coerceIn(0, 127)) }
        val existing = selectedPattern.notesFor(ch.id)
        if (incoming.isNotEmpty() && incoming.all { it in existing }) incoming = shiftedAfter(incoming)
        placeNotes(incoming, "Pasted")
    }

    /** Ctrl+B: copies the selected notes right after themselves. */
    fun duplicateSelectedNotes() {
        val sel = liveSelection()
        if (sel.isEmpty()) {
            showPianoNotice("Select notes first: Ctrl+drag, or Ctrl+A for all")
            return
        }
        placeNotes(shiftedAfter(sel), "Duplicated")
    }

    private fun shiftedAfter(notes: List<Note>): List<Note> {
        val from = notes.minOf { it.start }
        val to = notes.maxOf { it.start + it.length }
        val span = ((to - from + TICKS_PER_BEAT - 1) / TICKS_PER_BEAT).coerceAtLeast(1) * TICKS_PER_BEAT
        return notes.map { it.copy(start = it.start + span) }
    }

    private fun placeNotes(notes: List<Note>, verb: String) {
        val maxTicks = com.mobiledaw.model.MAX_BARS * TICKS_PER_BAR
        val fit = notes.filter { it.start < maxTicks }.map { it.copy(length = minOf(it.length, maxTicks - it.start)) }
        if (fit.isEmpty()) {
            showPianoNotice("No room: a pattern holds up to ${com.mobiledaw.model.MAX_BARS} bars")
            return
        }
        editNotes { list -> list + fit.filter { it !in list } }
        pianoSelection = fit.toSet()
        showPianoNotice("$verb ${countLabel(fit.size)}")
    }

    /** Arrow keys: moves the selected notes by [ticks] and [semis]. */
    fun nudgeSelectedNotes(ticks: Int, semis: Int): Boolean {
        val sel = liveSelection()
        if (sel.isEmpty()) return false
        val maxTicks = com.mobiledaw.model.MAX_BARS * TICKS_PER_BAR
        val dt = ticks.coerceIn(-sel.minOf { it.start }, maxTicks - sel.maxOf { it.start + it.length })
        val ds = semis.coerceIn(12 - sel.minOf { it.pitch }, 108 - sel.maxOf { it.pitch })
        if (dt == 0 && ds == 0) return true
        val moved = HashSet<Note>()
        editNotes { list ->
            list.map { n ->
                if (n in pianoSelection) n.copy(start = n.start + dt, pitch = n.pitch + ds).also { moved += it } else n
            }
        }
        pianoSelection = moved
        if (ds != 0) selectedChannel?.let { ch -> editPreview(ch, moved.maxOf { it.pitch }) }
        return true
    }

    private fun countLabel(n: Int) = "$n note${if (n == 1) "" else "s"}"

    /** Ctrl+S: saves right away (the app also saves by itself after every change). */
    fun saveRightAway() {
        saveNow()
        showPianoNotice("Saved \"${project.name}\"")
    }

    /** Several deletes in one mouse drag: one Undo brings them all back. */
    fun markUndo(before: Project, label: String) {
        undoSnapshot = before
        undoLabel = label
    }

    private fun clearPianoHistory() {
        playlistHistory.clear()
        playlistHistoryVersion = playlistHistory.version
        pianoUndo.clear()
        pianoRedo.clear()
        chordEdit = null
        gesturePending = false
    }

    // ---------------------------------------------------------------- playlist

    /** The audio clip under a point on the playlist, if any. */
    fun audioClipAt(lane: Int, tick: Int): AudioClip? =
        project.audioClips.lastOrNull { it.lane == lane && tick >= it.startTick && tick < it.endTick(project.bpm) }

    fun deleteAudioClip(id: Long) {
        val before = project
        update { p -> p.copy(audioClips = p.audioClips.filter { it.id != id }) }
        undoSnapshot = before
        undoLabel = "Deleted audio clip"
    }

    // ---------------------------------------------------------------- playlist undo / redo

    val canUndoPlaylist: Boolean
        get() {
            playlistHistoryVersion
            return playlistHistory.canUndo(project)
        }

    val canRedoPlaylist: Boolean
        get() {
            playlistHistoryVersion
            return playlistHistory.canRedo(project)
        }

    /** Undoes the last playlist edit (place, move, resize, cut, mute, delete, rows, clip settings...). */
    fun undoPlaylistEdit() = restorePlaylist(playlistHistory.undo(project))

    /** Puts back the last undone playlist edit. */
    fun redoPlaylistEdit() = restorePlaylist(playlistHistory.redo(project))

    private fun restorePlaylist(p: Project?) {
        playlistHistoryVersion = playlistHistory.version
        if (p == null) return
        restoringPlaylist = true
        try {
            update { p }
        } finally {
            restoringPlaylist = false
        }
        if (p.pattern(selectedPatternId) == null) p.patterns.firstOrNull()?.let { selectedPatternId = it.id }
        if (p.channels.none { it.id == selectedChannelId }) selectedChannelId = p.channels.firstOrNull()?.id ?: 0L
    }

    // ---------------------------------------------------------------- playlist editing

    /** Playlist tool, like FL's pencil / slice / mute tools. */
    var playlistTool by mutableStateOf(PlaylistTool.PENCIL)

    /** Grid that moving, resizing, cutting and placing snap to, in ticks (0 = no snap). */
    var playlistSnap by mutableIntStateOf(TICKS_PER_BEAT)

    fun snapTick(tick: Int): Int {
        val g = playlistSnap
        if (g <= 1) return tick.coerceAtLeast(0)
        return (Math.round(tick.toFloat() / g) * g).coerceAtLeast(0)
    }

    /** Index of the pattern clip at [tick] on [lane], topmost (last drawn) first. */
    fun patternClipAt(lane: Int, tick: Int): Int =
        project.clips.indexOfLast { it.lane == lane && tick >= it.startTick && tick < project.clipEnd(it) }

    /** Pencil on an empty spot: places the selected pattern there, on the snap grid. */
    fun addPatternClip(lane: Int, tick: Int) {
        val g = playlistSnap.coerceAtLeast(1)
        val start = (tick / g) * g
        update { it.copy(clips = it.clips + Clip(lane, 0, selectedPatternId).movedTo(lane, start)) }
    }

    fun deletePatternClip(index: Int) {
        if (index !in project.clips.indices) return
        val before = project
        update { p -> p.copy(clips = p.clips.filterIndexed { i, _ -> i != index }) }
        undoSnapshot = before
        undoLabel = "Deleted pattern clip"
    }

    fun setPatternClip(index: Int, clip: Clip) {
        if (index !in project.clips.indices) return
        update { p -> p.copy(clips = p.clips.mapIndexed { i, c -> if (i == index) clip else c }) }
    }

    fun updateAudioClip(id: Long, transform: (AudioClip) -> AudioClip) {
        update { p -> p.copy(audioClips = p.audioClips.map { if (it.id == id) transform(it) else it }) }
    }

    /**
     * Where the Cut tool would split the clip under [tick] on [lane], or null when nothing would be cut.
     * Matches [cutAt]: the snapped tick when it lands inside the clip, else the exact tick.
     */
    fun cutPreviewTick(lane: Int, tick: Int): Int? {
        val p = project
        val at = snapTick(tick)
        val audio = audioClipAt(lane, tick)
        if (audio != null) {
            val split = com.mobiledaw.model.ClipEdit.split(audio, at, p.bpm, p.nextId())
                ?: com.mobiledaw.model.ClipEdit.split(audio, tick, p.bpm, p.nextId())
            return split?.second?.startTick
        }
        val index = patternClipAt(lane, tick)
        if (index < 0) return null
        val clip = p.clips[index]
        val split = com.mobiledaw.model.ClipEdit.split(p, clip, at)
            ?: com.mobiledaw.model.ClipEdit.split(p, clip, tick)
        return split?.second?.startTick
    }

    /** Cut tool: splits the clip under [tick] (snapped) in two. Returns false when nothing was cut. */
    fun cutAt(lane: Int, tick: Int): Boolean {
        val p = project
        val at = snapTick(tick)
        val audio = audioClipAt(lane, tick)
        if (audio != null) {
            val (a, b) = com.mobiledaw.model.ClipEdit.split(audio, at, p.bpm, p.nextId())
                ?: com.mobiledaw.model.ClipEdit.split(audio, tick, p.bpm, p.nextId())
                ?: return false
            update { q -> q.copy(audioClips = q.audioClips.flatMap { if (it.id == audio.id) listOf(a, b) else listOf(it) }) }
            return true
        }
        val index = patternClipAt(lane, tick)
        if (index < 0) return false
        val clip = p.clips[index]
        val (a, b) = com.mobiledaw.model.ClipEdit.split(p, clip, at)
            ?: com.mobiledaw.model.ClipEdit.split(p, clip, tick)
            ?: return false
        update { q -> q.copy(clips = q.clips.flatMapIndexed { i, c -> if (i == index) listOf(a, b) else listOf(c) }) }
        return true
    }

    // ---------------------------------------------------------------- playlist rows, zoom, follow

    /** Adds an empty row at the bottom of the playlist. */
    fun addPlaylistRow() = update { p ->
        p.copy(playlistRows = (p.rowCount + 1).coerceAtMost(com.mobiledaw.model.MAX_PLAYLIST_ROWS))
    }

    /** Mutes or unmutes a whole playlist row: everything on it stays put but is silent. Undoable. */
    fun togglePlaylistRowMute(lane: Int) = update { p ->
        p.copy(mutedRows = if (lane in p.mutedRows) p.mutedRows - lane else (p.mutedRows + lane).sorted())
    }

    /** Puts an empty row above [lane]; everything from that row down moves one row lower. */
    fun insertPlaylistRow(lane: Int) = update { p ->
        if (p.rowCount >= com.mobiledaw.model.MAX_PLAYLIST_ROWS) return@update p
        p.copy(
            playlistRows = p.rowCount + 1,
            mutedRows = p.mutedRows.map { if (it >= lane) it + 1 else it },
            clips = p.clips.map { if (it.lane >= lane) it.copy(lane = it.lane + 1) else it },
            audioClips = p.audioClips.map { if (it.lane >= lane) it.copy(lane = it.lane + 1) else it },
        )
    }

    /** Removes row [lane] and what is on it (can be undone); the rows below move up. */
    fun deletePlaylistRow(lane: Int) {
        if (project.rowCount <= 1) return
        val before = project
        val hadClips = project.clips.any { it.lane == lane } || project.audioClips.any { it.lane == lane }
        update { p ->
            p.copy(
                playlistRows = p.rowCount - 1,
                mutedRows = p.mutedRows.filter { it != lane }.map { if (it > lane) it - 1 else it },
                clips = p.clips.filter { it.lane != lane }.map { if (it.lane > lane) it.copy(lane = it.lane - 1) else it },
                audioClips = p.audioClips.filter { it.lane != lane }.map { if (it.lane > lane) it.copy(lane = it.lane - 1) else it },
            )
        }
        if (hadClips) {
            undoSnapshot = before
            undoLabel = "Deleted row ${lane + 1}"
        }
    }

    /** Width of one bar on the playlist, in dp (pinch or the − / + buttons). Remembered. */
    var playlistBarDp by mutableFloatStateOf(prefs.getFloat("playlist_bar_dp", PLAYLIST_BAR_DP).coerceIn(PLAYLIST_BAR_MIN_DP, PLAYLIST_BAR_MAX_DP))
        private set

    fun changePlaylistZoom(barDp: Float) {
        playlistBarDp = barDp.coerceIn(PLAYLIST_BAR_MIN_DP, PLAYLIST_BAR_MAX_DP)
        prefs.edit().putFloat("playlist_bar_dp", playlistBarDp).apply()
    }

    /** The playlist pages along with the song playhead while playing (paused while you edit). Remembered. */
    var playlistFollow by mutableStateOf(prefs.getBoolean("playlist_follow", true))
        private set

    fun changePlaylistFollow(on: Boolean) {
        playlistFollow = on
        prefs.edit().putBoolean("playlist_follow", on).apply()
    }

    // ---------------------------------------------------------------- copy, clone, split

    /**
     * Copy: another clip of the same pattern, right after this one on the same row (or the first row
     * below with room). Editing the pattern changes both. Returns the new clip's index.
     */
    fun duplicatePatternClip(index: Int): Int? {
        val p = project
        val clip = p.clips.getOrNull(index) ?: return null
        val len = p.clipLength(clip)
        val start = clip.startTick + len
        val lane = freeLane(p, clip.lane, start, start + len)
        val copy = clip.movedTo(lane, start)
        update { q -> q.copy(clips = q.clips + copy, playlistRows = maxOf(q.rowCount, lane + 1)) }
        return project.clips.lastIndex
    }

    /**
     * Clone an audio clip: an identical copy (same sound, trim, pitch, volume...) right after it,
     * on the same row when there is room there, else the first free row below. Returns its id.
     */
    fun cloneAudioClip(id: Long): Long? {
        val p = project
        val clip = p.audioClips.firstOrNull { it.id == id } ?: return null
        val len = clip.lengthTicks(p.bpm)
        val start = clip.startTick + len
        val lane = freeLane(p, clip.lane, start, start + len)
        val copy = clip.copy(id = p.nextId(), lane = lane, startTick = start)
        update { q -> q.copy(audioClips = q.audioClips + copy, playlistRows = maxOf(q.rowCount, lane + 1)) }
        return copy.id
    }

    /** How many playlist audio clips play the same sound file as [id] (including it). */
    fun clipsSharingSound(id: Long): Int {
        val path = project.audioClips.firstOrNull { it.id == id }?.path ?: return 0
        return project.audioClips.count { it.path == path }
    }

    /** True while "Make unique" is writing the new sound files. */
    var makingUnique by mutableStateOf(false)
        private set

    /**
     * FL-style "Make unique": the clip gets its own sound file holding only the part it plays, so
     * it no longer shares (or can be stretched back out into) the big original. The original file
     * stays as it is for every other clip. With [allPieces], every clip cut from the same sound
     * gets its own file at once. One undo step.
     */
    fun makeAudioClipUnique(id: Long, allPieces: Boolean = false) {
        if (makingUnique) return
        val clip = project.audioClips.firstOrNull { it.id == id } ?: return
        val targets = if (allPieces) project.audioClips.filter { it.path == clip.path } else listOf(clip)
        val source = kits.file(clip.path)
        makingUnique = true
        viewModelScope.launch {
            val made = HashMap<Long, AudioClip>()
            var failed = false
            try {
                withContext(Dispatchers.Default) {
                    val bytes = source.readBytes()
                    val taken = HashSet<String>()
                    for (c in targets) {
                        val piece = com.mobiledaw.model.WavSlice.cut(bytes, c.offset, c.seconds)
                        val fmt = piece?.let { com.mobiledaw.model.WavSlice.format(it) }
                        if (piece == null || fmt == null) { failed = true; continue }
                        val base = c.name.replace(Regex(" \\d+$"), "")
                        val rel = com.mobiledaw.export.ClipBounce.freePath(com.mobiledaw.model.AudioImport.DIR, base) {
                            it in taken || kits.file(it).exists()
                        }
                        taken += rel
                        val file = kits.file(rel)
                        file.parentFile?.mkdirs()
                        file.writeBytes(piece)
                        made[c.id] = c.copy(path = rel, offset = 0f, seconds = fmt.seconds, fileSeconds = fmt.seconds)
                    }
                }
            } catch (e: Exception) {
                failed = true
            } finally {
                makingUnique = false
            }
            if (made.isNotEmpty()) {
                // Names "guitar 2", "guitar 3"... left to right, so the pieces can be told apart.
                val base = clip.name.replace(Regex(" \\d+$"), "")
                val used = project.audioClips.filter { it.id !in made }.map { it.name }.toMutableSet()
                var n = 2
                val named = made.values.sortedWith(compareBy({ it.startTick }, { it.lane })).associate { c ->
                    while ("$base $n" in used) n++
                    used += "$base $n"
                    c.id to c.copy(name = "$base $n")
                }
                val before = targets.associateBy { it.id }
                update { p ->
                    p.copy(audioClips = p.audioClips.map { now ->
                        val done = named[now.id]
                        val was = before[now.id]
                        // Only if the clip still plays the same part (it could have been trimmed meanwhile).
                        if (done != null && was != null && now.path == was.path && now.offset == was.offset && now.seconds == was.seconds) {
                            now.copy(path = done.path, offset = 0f, seconds = done.seconds, fileSeconds = done.fileSeconds, name = done.name)
                        } else now
                    })
                }
                showAddedNotice(
                    if (named.size == 1) "${named.values.first().name} is now its own sound."
                    else "${named.size} pieces are now their own sounds.",
                    ok = true,
                )
            }
            if (failed) showAddedNotice("Couldn't make ${if (made.isEmpty()) "this clip" else "every piece"} unique: its sound file couldn't be read.", ok = false)
        }
    }

    /** A new pattern with the same notes and length, named "Name 2" (then 3, ...). */
    private fun clonedPattern(p: Project, source: Pattern, id: Long): Pattern {
        val base = source.name.replace(Regex(" \\d+$"), "")
        var n = 2
        while (p.patterns.any { it.name == "$base $n" }) n++
        return source.copy(id = id, name = "$base $n")
    }

    /** Clone: a new, independent copy of a pattern (FL's "Make unique" / "Clone"). Selects it. */
    fun clonePattern(id: Long) {
        val source = project.pattern(id) ?: return
        val newId = project.nextId()
        update { p ->
            val i = p.patterns.indexOfFirst { it.id == id }
            val list = p.patterns.toMutableList().apply { add(i + 1, clonedPattern(p, source, newId)) }
            p.copy(patterns = list)
        }
        selectPattern(newId)
    }

    /** Clone for one playlist clip: it gets its own copy of the pattern, so edits only change it. */
    fun makeClipUnique(index: Int) {
        val clip = project.clips.getOrNull(index) ?: return
        val source = project.pattern(clip.patternId) ?: return
        val newId = project.nextId()
        update { p ->
            val i = p.patterns.indexOfFirst { it.id == source.id }
            val list = p.patterns.toMutableList().apply { add(i + 1, clonedPattern(p, source, newId)) }
            p.copy(patterns = list, clips = p.clips.mapIndexed { j, c -> if (j == index) c.copy(patternId = newId) else c })
        }
        selectPattern(newId)
    }

    /** Channels that have notes in [pattern], in rack order. */
    fun channelsIn(pattern: Pattern): List<Channel> =
        project.channels.filter { c -> pattern.notesFor(c.id).any { it.start < pattern.lengthTicks } }

    /**
     * Split by channel, like FL: one new pattern per channel that has notes, each placed where
     * the clip was, on its own row (this row first, then free rows below; rows are added if needed).
     * The original pattern stays in the list. Can be undone.
     */
    fun splitClipByChannel(index: Int) {
        val p = project
        val clip = p.clips.getOrNull(index) ?: return
        val source = p.pattern(clip.patternId) ?: return
        val channels = channelsIn(source)
        if (channels.size < 2) return
        val before = project
        var next = p.nextId()
        var q = p.copy(clips = p.clips.filterIndexed { i, _ -> i != index })
        val start = clip.startTick
        val end = p.clipEnd(clip)
        var lane = clip.lane
        val newPatterns = ArrayList<Pattern>()
        channels.forEach { c ->
            val pat = Pattern(next++, "${source.name} - ${c.name}".take(40), source.bars, mapOf(c.id to source.notesFor(c.id)))
            newPatterns += pat
            lane = freeLane(q, lane, start, end)
            q = q.copy(
                clips = q.clips + clip.copy(lane = lane, patternId = pat.id),
                playlistRows = maxOf(q.rowCount, lane + 1),
            )
            lane++
        }
        val i = q.patterns.indexOfFirst { it.id == source.id }
        q = q.copy(patterns = q.patterns.toMutableList().apply { addAll(i + 1, newPatterns) })
        update { q }
        undoSnapshot = before
        undoLabel = "Split ${source.name} into ${channels.size}"
    }

    /** True while a pattern clip is being rendered to audio. */
    var clipRendering by mutableStateOf(false)
        private set

    /**
     * Render as audio clip, like FL: bounces the pattern clip at [index] (as it sounds in the song,
     * through its channels' effects and mixer tracks, not the master) to a WAV and puts an audio
     * clip in its place, on its own new mixer track. Notes that ring past the clip's end are kept
     * when the row has room after it (the rest stays in the file: drag the handle to show it).
     * Can be undone.
     */
    fun renderClipToAudio(index: Int) {
        if (exporting || clipRendering) return
        val p = project
        val clip = p.clips.getOrNull(index) ?: return
        val pattern = p.pattern(clip.patternId) ?: return
        if (channelsIn(pattern).isEmpty()) {
            showAddedNotice("${pattern.name} has no notes to render.", ok = false)
            return
        }
        if (takeState != TakeState.IDLE) stopTake()
        applyPlaying(false)
        val compiled = com.mobiledaw.export.ClipBounce.compile(p, clip)
        val rel = com.mobiledaw.export.ClipBounce.freePath(com.mobiledaw.model.AudioImport.DIR, "${pattern.name} audio") { kits.file(it).exists() }
        val file = kits.file(rel)
        exporting = true
        clipRendering = true
        showAddedNotice("Rendering ${pattern.name} to audio…", ok = true, durationMs = 60_000)
        viewModelScope.launch {
            var result: com.mobiledaw.export.ClipBounce.Result? = null
            try {
                result = withContext(Dispatchers.Default) {
                    file.parentFile?.mkdirs()
                    val rate = NativeEngine.offlineBegin()
                    try {
                        var last = System.nanoTime()
                        com.mobiledaw.export.ClipBounce.render(compiled, p.bpm, rate, file) {
                            // Gives the UI a moment every ~30 ms (the browser renders on its only thread).
                            if (System.nanoTime() - last > 30_000_000L) {
                                delay(1)
                                last = System.nanoTime()
                            }
                        }
                    } finally {
                        NativeEngine.offlineEnd()
                    }
                }
            } catch (e: Exception) {
                file.delete()
                showAddedNotice("Couldn't render ${pattern.name}: ${e.message ?: e.javaClass.simpleName}", ok = false)
            } finally {
                exporting = false
                clipRendering = false
                if (visible) NativeEngine.start()
            }
            val r = result
            if (r != null) placeRenderedClip(clip, pattern, rel, r)
            syncEngine()
        }
    }

    private fun placeRenderedClip(clip: Clip, pattern: Pattern, path: String, r: com.mobiledaw.export.ClipBounce.Result) {
        val now = project
        val at = now.clips.indexOf(clip)
        if (r.peak < 1e-4f) {
            kits.file(path).delete()
            showAddedNotice("${pattern.name} renders as silence (are its channels muted?), so nothing was changed.", ok = false, durationMs = 4000)
            return
        }
        if (at < 0) {
            kits.file(path).delete()
            showAddedNotice("The clip changed while rendering, so nothing was replaced. Try again.", ok = false)
            return
        }
        val before = now
        val rest = now.copy(clips = now.clips.filterIndexed { i, _ -> i != at })
        // Keep the tail where the row is free after the clip.
        val ticksPerSecond = now.bpm / 60f * TICKS_PER_BEAT
        val nextStart = (rest.clips.filter { it.lane == clip.lane && it.startTick >= clip.startTick }.map { it.startTick } +
            rest.audioClips.filter { it.lane == clip.lane && it.startTick >= clip.startTick }.map { it.startTick }).minOrNull()
        val roomSeconds = nextStart?.let { (it - clip.startTick) / ticksPerSecond } ?: Float.MAX_VALUE
        val seconds = minOf(r.fileSeconds, maxOf(r.clipSeconds, roomSeconds))
        val full = now.mixerTracks.size >= MAX_MIXER_TRACKS
        val trackId = if (full) null else now.nextMixerTrackId()
        val name = pattern.name.take(40)
        update {
            rest.copy(
                mixerTracks = if (trackId != null) rest.mixerTracks + MixerTrack(trackId, name.take(24)) else rest.mixerTracks,
                audioClips = rest.audioClips + AudioClip(
                    rest.nextId(), clip.lane, clip.startTick, path, seconds, name, trackId,
                    fileSeconds = r.fileSeconds, muted = clip.muted,
                ),
            )
        }
        sentEffects.clear()
        sentSlots.clear()
        undoSnapshot = before
        undoLabel = "Rendered ${pattern.name} to audio"
        showAddedNotice(
            if (full) "Rendered ${pattern.name} to audio. The mixer is full, so it plays through the recordings track."
            else "Rendered ${pattern.name} to audio on its own mixer track.",
            ok = true,
        )
    }

    /** First row from [from] down that has nothing between the two ticks (may be past the last row). */
    private fun freeLane(p: Project, from: Int, startTick: Int, endTick: Int): Int {
        var lane = from.coerceAtLeast(0)
        while (!p.laneFree(lane, startTick, endTick) && lane < com.mobiledaw.model.MAX_PLAYLIST_ROWS * 2) lane++
        return lane
    }

    /** Mute tool: mutes or unmutes the clip under [tick]. */
    fun toggleMuteAt(lane: Int, tick: Int) {
        val audio = audioClipAt(lane, tick)
        if (audio != null) {
            updateAudioClip(audio.id) { it.copy(muted = !it.muted) }
            return
        }
        val index = patternClipAt(lane, tick)
        if (index >= 0) setPatternClip(index, project.clips[index].let { it.copy(muted = !it.muted) })
    }

    // ---------------------------------------------------------------- recording


    fun enterRecordMode() {
        recordMode = true
        tab = Tab.PLAYLIST
        switchMode(PlayMode.SONG)
    }

    fun exitRecordMode() {
        if (takeState != TakeState.IDLE) stopTake()
        recordMode = false
    }

    /** The big record button: starts a count-in and take, or stops the take. */
    fun toggleTake() {
        if (takeState == TakeState.IDLE) startTake() else stopTake()
    }

    private fun startTake() {
        if (playing) applyPlaying(false)
        switchMode(PlayMode.SONG)
        val start = (positionTicks.toInt()).coerceAtLeast(0)
        takeStartTick = start
        takeLane = (0 until project.rowCount).firstOrNull { project.laneFree(it, start, Int.MAX_VALUE) }
            ?: (0 until project.rowCount).firstOrNull { project.laneFree(it, start, start + TICKS_PER_BAR) }
            ?: 0
        takePeaks = FloatArray(0)
        takeState = TakeState.COUNTING
        recordMessage = null
        takeJob = viewModelScope.launch {
            // Open the mic first, so it is already listening when the count-in ends.
            val file = recordingFile("take-${System.currentTimeMillis()}.wav")
            val ok = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { recorder.start(file) }
            if (!isActive) {
                // Stopped while the mic was opening.
                recorder.stop()?.file?.delete()
                return@launch
            }
            if (!ok) {
                countIn = null
                takeState = TakeState.IDLE
                recordMessage = "Couldn't open the microphone."
                return@launch
            }
            syncEngine() // longer loop so the song doesn't wrap under the take
            NativeEngine.seek(start.toLong())
            // The engine clicks one bar in and starts the song on the exact sample after it,
            // so the count-in and the take are sample-accurate (no UI timers involved).
            val beats = BEATS_PER_BAR
            val beatNanos = 60_000_000_000L / project.bpm.coerceAtLeast(1)
            val expectedStart = System.nanoTime() + beats * beatNanos
            playStartNanos = expectedStart // so the lead-in trim skips the count-in from the first peak
            if (!ensureAudio()) {
                recorder.stop()?.file?.delete()
                countIn = null
                takeState = TakeState.IDLE
                return@launch
            }
            NativeEngine.startCountIn(beats)
            watchAudio() // a dead stream would leave the count-in waiting forever
            while (isActive && !NativeEngine.isPlaying()) {
                countIn = NativeEngine.countInBeat().takeIf { it > 0 }
                micLevel = recorder.level
                delay(10)
            }
            if (!isActive) return@launch
            takeState = TakeState.RECORDING
            countIn = COUNT_IN_GO
            applyPlaying(true) // the engine is already playing; this just catches the UI up
            playStartNanos = expectedStart
            launch {
                delay((beatNanos / 1_000_000L).coerceAtMost(700))
                if (countIn == COUNT_IN_GO) countIn = null
            }
            while (isActive && recorder.isRunning) {
                // Drop the lead-in the take will lose when it's lined up (see takeLeadInFrames).
                val peaks = recorder.peaksSnapshot()
                val skip = (takeLeadInFrames() / maxOf(1, recorder.sampleRate * Recorder.PEAK_MS / 1000)).toInt()
                takePeaks = if (skip <= 0) peaks else if (skip >= peaks.size) FloatArray(0) else peaks.copyOfRange(skip, peaks.size)
                micLevel = recorder.level
                delay(50)
            }
            // The recorder stopped by itself (time limit): finish the take.
            if (takeState == TakeState.RECORDING) stopTake()
        }
    }

    fun stopTake() {
        val state = takeState
        takeJob?.cancel()
        takeJob = null
        countIn = null
        micLevel = 0f
        takeState = TakeState.IDLE
        applyPlaying(false)
        if (state != TakeState.RECORDING) {
            // Stopped during the count-in: the mic was already open, so throw that audio away.
            if (state == TakeState.COUNTING) recorder.stop()?.file?.delete()
            syncEngine()
            return
        }
        val leadIn = takeLeadInFrames()
        val rate = recorder.sampleRate
        val take = recorder.stop()
        takePeaks = FloatArray(0)
        val start = takeStartTick
        if (take == null) {
            syncEngine()
            return
        }
        // Keep the whole file (count-in included) and start playing it at the lead-in, so the
        // take's Timing control can slide it later as well as earlier.
        val lead = (leadIn.toFloat() / rate).coerceIn(0f, (take.seconds - 0.2f).coerceAtLeast(0f))
        placeRecording(take.file, take.seconds, takeLane, start, lead)
        // Park the playhead at the start of the take so play replays it.
        NativeEngine.seek(start.toLong())
        positionTicks = start.toLong()
    }

    /**
     * Mic frames to cut from the front of the take so it lines up with the song. The mic opens
     * before playback starts, and you sing along to what you hear, which arrives [uiDelayMs] after
     * the engine plays it: the moment the first beat reached your ears is where the take begins.
     * The recorder's timestamps also take out the mic's own delay.
     */
    private fun takeLeadInFrames(): Long {
        if (playStartNanos == 0L) return 0L
        val heard = playStartNanos + (uiDelayMs - recordTimingMs) * 1_000_000L
        return recorder.frameAt(heard).coerceAtLeast(0L)
    }

    /** Puts a finished recording (a WAV in the app's files folder) on the playlist. */
    fun placeRecording(file: java.io.File, seconds: Float, lane: Int, startTick: Int, leadIn: Float = 0f) {
        val path = file.relativeTo(getApplication<Application>().filesDir).path
        val number = project.audioClips.size + 1
        update { p ->
            p.copy(
                audioClips = p.audioClips + AudioClip(
                    p.nextId(), lane, startTick, path, seconds - leadIn, "Take $number",
                    offset = leadIn, fileSeconds = seconds, takeTimingMs = recordTimingMs, recorded = true,
                ),
            )
        }
    }

    // ---------------------------------------------------------------- imported audio files

    private val audioImport = com.mobiledaw.model.AudioImport(app)

    /** True while an audio file is being copied and converted. */
    var importingAudio by mutableStateOf(false)
        private set

    /** A short note after an import ("Added …", or why it failed). */
    var audioImportMessage by mutableStateOf<String?>(null)

    /** Files that came in through Share / Open with, waiting for the user to pick a playlist row. */
    var sharedAudio by mutableStateOf<List<com.mobiledaw.model.AudioImport.Imported>>(emptyList())
        private set

    /** Imports audio files and puts them on playlist row [lane], each on its own new mixer track. */
    fun importAudioToLane(uris: List<android.net.Uri>, lane: Int) {
        if (uris.isEmpty()) return
        importAudio(uris) { placeImported(it, lane) }
    }

    /**
     * Called with every intent the activity receives; ignores ones that carry no files. Audio goes
     * to the playlist; a .zip is opened as a shared project (or added as a drum kit if it isn't one).
     */
    fun receiveShared(intent: android.content.Intent?) {
        intent?.data?.toString()?.takeIf { it.startsWith("mobiledaw:") }?.let { openQrLink(it); return }
        val uris = audioImport.urisFrom(intent)
        if (uris.isEmpty()) {
            // A link shared as text, e.g. Instagram → Share → Mobile DAW on a reel.
            val text = intent?.takeIf { it.action == android.content.Intent.ACTION_SEND && it.type?.startsWith("text/") == true }
                ?.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
            tab = Tab.PLAYLIST
            val link = com.mobiledaw.sound.LinkImport.findLink(text)
            if (link == null) audioImportMessage = "That share had no link in it." else importFromLink(link, lane = null)
            return
        }
        // Copy straight away: the permission to read a shared file doesn't last.
        viewModelScope.launch {
            val zip = withContext(Dispatchers.IO) { uris.map { isZip(it) } }
            val audio = uris.filterIndexed { i, _ -> !zip[i] }
            if (audio.isNotEmpty()) importAudio(audio) { sharedAudio = it }
            uris.filterIndexed { i, _ -> zip[i] }.firstOrNull()?.let { importProject(it, kitIfNotProject = true) }
        }
    }

    /** A .zip starts with "PK" and two bytes no audio format starts with. */
    private fun isZip(uri: android.net.Uri): Boolean = runCatching {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
            val head = ByteArray(4)
            var n = 0
            while (n < 4) {
                val r = input.read(head, n, 4 - n)
                if (r < 0) break
                n += r
            }
            n == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()
        } ?: false
    }.getOrDefault(false)

    private fun importAudio(uris: List<android.net.Uri>, then: (List<com.mobiledaw.model.AudioImport.Imported>) -> Unit) {
        importingAudio = true
        audioImportMessage = null
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                uris.take(MAX_MIXER_TRACKS).mapNotNull { runCatching { audioImport.import(it) }.getOrNull() }
            }
            importingAudio = false
            if (imported.isEmpty()) {
                audioImportMessage = "Couldn't read that file as audio."
                return@launch
            }
            if (imported.size < uris.size) audioImportMessage = "Skipped ${uris.size - imported.size} file(s) that weren't readable audio."
            then(imported)
        }
    }

    // ---------------------------------------------------------------- audio from a link (Instagram reels)

    private val linkImport = com.mobiledaw.sound.LinkImport(java.io.File(app.cacheDir, "links"))

    /** What the playlist says while an import runs. */
    var importingLabel by mutableStateOf("Importing audio…")
        private set

    /** The user's own downloader (Settings → Link downloads); empty = built in only. */
    var linkService by mutableStateOf(
        com.mobiledaw.sound.LinkImport.Service(prefs.getString("link_service_url", null).orEmpty(), prefs.getString("link_service_key", null).orEmpty()),
    )
        private set

    fun changeLinkService(url: String, key: String) {
        linkService = com.mobiledaw.sound.LinkImport.Service(url.trim(), key.trim())
        prefs.edit().putString("link_service_url", url.trim()).putString("link_service_key", key.trim()).apply()
    }

    /** Playlist row the "Add audio from a link" box is open for, or null when it is closed. */
    var linkDialogLane by mutableStateOf<Int?>(null)

    /**
     * Downloads the video or audio behind [link] (an Instagram reel), keeps its sound and puts it on
     * playlist row [lane] with its own mixer track. With no [lane] (a link shared to the app) the
     * row picker opens, like for a shared file. Only runs when the user pastes or shares a link.
     */
    fun importFromLink(link: String, lane: Int?) {
        if (importingAudio) return
        importingAudio = true
        importingLabel = "Getting the audio from the link…"
        audioImportMessage = null
        viewModelScope.launch {
            var fetched = withContext(Dispatchers.IO) { runCatching { linkImport.fetch(link, linkService) } }
            val code = com.mobiledaw.sound.LinkImport.shortcode(link)
            var why = fetched.exceptionOrNull()?.let { it.message ?: "unknown error" }.orEmpty()
            // Instagram often turns away plain requests: open the reel like a browser would.
            if (fetched.isFailure && code != null && com.mobiledaw.sound.ReelBrowser.available) {
                importingLabel = "Opening the reel like a browser…"
                val (url, note) = com.mobiledaw.sound.ReelBrowser.find(getApplication<Application>(), code)
                if (url != null) {
                    fetched = withContext(Dispatchers.IO) { runCatching { linkImport.fetchUrl(url, "Reel $code") } }
                    fetched.exceptionOrNull()?.let { why += " Browser: found the video, but ${it.message ?: "the download failed."}" }
                } else {
                    why += " Browser: $note"
                }
            }
            val media = fetched.getOrElse {
                importingAudio = false
                importingLabel = "Importing audio…"
                val hint = when {
                    code == null -> ""
                    linkService.isSet -> " Check the reel is public, or try another downloader in Settings → Link downloads."
                    else -> " Check the reel is public. If it keeps failing, add a downloader in Settings → Link downloads."
                }
                audioImportMessage = if (code == null && !linkService.isSet) why else "Couldn't get the audio. $why$hint"
                return@launch
            }
            importingLabel = "Converting the audio…"
            com.mobiledaw.sound.MediaPrep.prepare(media.file)
            val imported = withContext(Dispatchers.IO) {
                runCatching { audioImport.importFile(media.file, media.name) }.getOrNull().also { media.file.delete() }
            }
            importingAudio = false
            importingLabel = "Importing audio…"
            when {
                imported == null -> audioImportMessage = "Downloaded it, but couldn't find any sound in it."
                lane == null -> sharedAudio = listOf(imported)
                else -> placeImported(listOf(imported), lane)
            }
        }
    }

    /** Puts the files waiting from a share on playlist row [lane]. */
    fun placeShared(lane: Int) {
        val files = sharedAudio
        sharedAudio = emptyList()
        if (files.isNotEmpty()) placeImported(files, lane)
    }

    fun dismissShared() {
        sharedAudio = emptyList()
    }

    /**
     * Each file goes on [lane] after whatever is already on that row (or at bar 1 if it is empty),
     * with a new mixer track named after it. Nothing is added to the channel rack.
     */
    private fun placeImported(files: List<com.mobiledaw.model.AudioImport.Imported>, lane: Int) {
        var full = false
        update { start ->
            var p = start
            files.forEach { f ->
                val trackId = if (p.mixerTracks.size < MAX_MIXER_TRACKS) p.nextMixerTrackId() else null
                if (trackId == null) full = true
                val laneEnd = maxOf(
                    p.clips.filter { it.lane == lane }.maxOfOrNull { p.clipEnd(it) } ?: 0,
                    p.audioClips.filter { it.lane == lane }.maxOfOrNull { it.endTick(p.bpm) } ?: 0,
                )
                // Start on a bar line.
                val startTick = (laneEnd + TICKS_PER_BAR - 1) / TICKS_PER_BAR * TICKS_PER_BAR
                p = p.copy(
                    mixerTracks = if (trackId != null) p.mixerTracks + MixerTrack(trackId, f.name.take(24)) else p.mixerTracks,
                    audioClips = p.audioClips + AudioClip(p.nextId(), lane, startTick, f.path, f.seconds, f.name, trackId, fileSeconds = f.seconds),
                )
            }
            p
        }
        sentEffects.clear()
        sentSlots.clear()
        tab = Tab.PLAYLIST
        // Audio clips play in song mode.
        if (mode != PlayMode.SONG) switchMode(PlayMode.SONG)
        val what = if (files.size == 1) "\"${files[0].name}\"" else "${files.size} files"
        audioImportMessage = when {
            full -> "Added $what to row ${lane + 1}. The mixer is full ($MAX_MIXER_TRACKS tracks), so it plays through the recordings track."
            else -> "Added $what to row ${lane + 1} with its own mixer track."
        }
    }

    /** Where recordings are saved. */
    fun recordingFile(name: String): java.io.File = kits.file("$RECORDINGS_DIR/$name")

    // ---------------------------------------------------------------- projects

    fun savedProjects(): List<String> = store.list()

    fun openProject(name: String) {
        saveNow()
        closeChordGen(keep = true)
        clearPianoHistory()
        val loaded = store.load(name) ?: return
        showProject(loaded)
    }

    private fun showProject(loaded: Project) {
        applyPlaying(false)
        playFromTick = 0
        loopRegion = null
        loopPicking = false
        project = loaded
        selectedPatternId = loaded.patterns.first().id
        selectedChannelId = loaded.channels.firstOrNull()?.id ?: 0L
        syncEngine()
        store.save(loaded)
    }

    fun isCurrentProject(name: String): Boolean = store.sameFile(name, project.name)

    /**
     * Deletes a saved project for good. Deleting the open one opens the most recent other
     * project, or a new empty one when it was the last. Recordings and kits stay in the library.
     */
    fun deleteProject(name: String) {
        if (!isCurrentProject(name)) {
            store.delete(name)
            return
        }
        // Don't let a pending save bring the deleted project back.
        saveJob?.cancel()
        closeChordGen(keep = false)
        saveJob?.cancel()
        clearPianoHistory()
        store.delete(name)
        val next = store.list().firstNotNullOfOrNull { store.load(it) }
        if (next != null) showProject(next) else newProject(saveCurrent = false)
    }

    fun newProject(saveCurrent: Boolean = true) {
        if (saveCurrent) saveNow()
        closeChordGen(keep = true)
        clearPianoHistory()
        applyPlaying(false)
        playFromTick = 0
        loopRegion = null
        loopPicking = false
        val p = DemoProject.empty(store.uniqueName("New project"))
        project = p
        selectedPatternId = p.patterns.first().id
        selectedChannelId = p.channels.firstOrNull()?.id ?: 0L
        mode = PlayMode.PATTERN
        syncEngine()
        store.save(p)
    }

    fun renameProject(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean == project.name || store.exists(clean)) return
        saveJob?.cancel()
        store.rename(project.name, clean)
        project = project.copy(name = clean)
        store.save(project)
    }

    // ---------------------------------------------------------------- sharing projects with friends

    /** The "Share project" / "Import project" sheet: what it shows right now (null = closed). */
    sealed interface ProjectShareState {
        data class Busy(val text: String) : ProjectShareState
        data class Ready(val name: String, val file: java.io.File, val sounds: Int, val missing: Int, val savedTo: String? = null) : ProjectShareState
        data class Done(val title: String, val text: String) : ProjectShareState
    }

    var projectShare by mutableStateOf<ProjectShareState?>(null)
        private set

    private val shareIo = com.mobiledaw.model.ProjectShare(app.filesDir, store)

    /** Packs a saved project and its sounds into one .zip, ready to send to a friend. */
    fun shareProject(name: String) {
        val current = isCurrentProject(name)
        if (current) saveNow()
        val p = (if (current) project else store.load(name)) ?: run {
            projectShare = ProjectShareState.Done("Couldn't share", "\"$name\" couldn't be opened.")
            return
        }
        projectShare = ProjectShareState.Busy("Packing \"${p.name}\" and its sounds…")
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(com.mobiledaw.export.ExportStorage.workDir(ctx), "project").apply { deleteRecursively(); mkdirs() }
                    shareIo.pack(p, java.io.File(dir, com.mobiledaw.model.ProjectShare.fileName(p.name)))
                }
            }
            if (projectShare !is ProjectShareState.Busy) return@launch
            projectShare = result.fold(
                { ProjectShareState.Ready(p.name, it.file, it.sounds, it.missing) },
                { ProjectShareState.Done("Couldn't share", "Packing \"${p.name}\" failed: ${it.message ?: "unknown error"}.") },
            )
        }
    }

    /** Opens the share sheet (or, in a browser without one, downloads the file). */
    fun sendSharedProject() {
        val ready = projectShare as? ProjectShareState.Ready ?: return
        runCatching { com.mobiledaw.export.ExportStorage.share(getApplication(), listOf(ready.file)) }
    }

    /** Saves the packed project to Download/Mobile DAW/Projects. */
    fun saveSharedProject() {
        val ready = projectShare as? ProjectShareState.Ready ?: return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { com.mobiledaw.export.ExportStorage.saveToDownloads(ctx, ready.file, SHARED_PROJECTS_FOLDER, null) }.isSuccess
            }
            val now = projectShare as? ProjectShareState.Ready ?: return@launch
            projectShare = now.copy(savedTo = if (ok) com.mobiledaw.export.ExportStorage.folderLabel(ctx, SHARED_PROJECTS_FOLDER) else "")
        }
    }

    /**
     * Imports a project .zip a friend sent and opens it. It is saved under a new name if one of
     * your projects already has that name, so nothing of yours is overwritten. With
     * [kitIfNotProject] (files shared to the app), a .zip that isn't a project becomes a drum kit.
     */
    fun importProject(uri: android.net.Uri, kitIfNotProject: Boolean = false) {
        saveNow()
        projectShare = ProjectShareState.Busy("Importing project…")
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { shareIo.import(it) }
                }
            }
            val imported = result.getOrNull()
            when {
                imported != null -> {
                    closeChordGen(keep = true)
                    clearPianoHistory()
                    showProject(imported.project)
                    val sounds = when (imported.sounds) {
                        0 -> ""
                        1 -> " with its sound"
                        else -> " with its ${imported.sounds} sounds"
                    }
                    projectShare = ProjectShareState.Done("Project imported", "\"${imported.project.name}\" was added to your projects$sounds and is open now.")
                }
                result.isFailure -> projectShare = ProjectShareState.Done(
                    "Couldn't import",
                    result.exceptionOrNull()?.message?.takeIf { it.startsWith("This project") } ?: "That file couldn't be read as a project.",
                )
                kitIfNotProject -> {
                    // Not a project: treat it as a sample pack (drums, instruments, wavetables).
                    projectShare = null
                    importPack(uri, isFolder = false)
                }
                shareIo.lastAudioFiles > 0 -> projectShare = ProjectShareState.Done(
                    "That's an audio export",
                    "That .zip holds exported audio (WAV, MP3, stems or MIDI), not a project, so there's nothing to open. " +
                        "To move a project with all its sounds, use Projects → Export project (or Share on a project), then Import project on the other device.",
                )
                else -> projectShare = ProjectShareState.Done(
                    "Not a project",
                    "That file isn't a project from Mobile DAW. Make one with Projects → Export project. To add drum sounds from a .zip, use Settings → Drum kits.",
                )
            }
        }
    }

    fun closeProjectShare() {
        projectShare = null
    }

    // ---------------------------------------------------------------- transfer by QR

    /**
     * Transfer by QR: one device shows a QR code, the other scans it, and the project .zip (the
     * same one Export project makes, so every sound and setting comes along) goes straight from
     * one to the other. See transfer/QrLink.kt and assets/qr/qr-transfer.js.
     */
    sealed interface QrState {
        /**
         * Pick a project to send, or Receive. [forCode]: a scanned code waiting for a project.
         * [friend]: "Send to a friend" (phone to phone): the picked project shows a code for the
         * friend's phone to scan.
         */
        data class Menu(
            val showCode: Boolean = false,
            val forCode: String? = null,
            val picking: Boolean = false,
            val fl: Boolean = false,
            val friend: Boolean = false,
        ) : QrState
        /** This device shows [code] and waits. [role] is what this device does: "send" or "receive". */
        data class Showing(val code: String, val role: String, val project: String?) : QrState {
            val link: String get() = com.mobiledaw.transfer.qrLink(code, role)
        }
        data class Working(val title: String, val text: String, val progress: Float? = null) : QrState
        data class Done(val title: String, val text: String, val ok: Boolean) : QrState
    }

    var qr by mutableStateOf<QrState?>(null)
        private set

    private var qrIo: com.mobiledaw.transfer.QrLink? = null
    private var qrRole = "receive"
    private var qrProject: String? = null
    private var qrSession = 0

    /** True on the phone: it scans codes. The web app shows them. */
    val qrCanScan: Boolean get() = qrLinkIo().canScan

    private fun qrLinkIo(): com.mobiledaw.transfer.QrLink =
        qrIo ?: com.mobiledaw.transfer.QrLink(getApplication()) { json -> onQrEvent(json) }.also { qrIo = it }

    /** The hidden connection for the open QR dialog (a WebView on the phone, nothing on the web). */
    @androidx.compose.runtime.Composable
    fun QrEngine() = qrLinkIo().Engine()

    private fun qrDir() = java.io.File(com.mobiledaw.export.ExportStorage.workDir(getApplication()), "qr")
    private fun qrIncoming() = java.io.File(qrDir(), "incoming.zip")

    fun openQr() {
        saveNow()
        qrStop()
        qr = QrState.Menu()
    }

    /** "Which way?" answered with send (true: pick a project next) or back to the choice. */
    fun setQrPicking(picking: Boolean) {
        val m = qr as? QrState.Menu ?: return
        qr = m.copy(picking = picking)
    }

    /** "Send to a friend": pick a project, then this phone shows a code for theirs to scan. */
    fun qrToFriend() {
        val m = qr as? QrState.Menu ?: QrState.Menu()
        qr = m.copy(picking = true, showCode = true, friend = true)
    }

    fun setQrShowCode(show: Boolean) {
        val m = qr as? QrState.Menu ?: return
        qr = m.copy(showCode = show)
    }

    /**
     * Sends a saved project: packs it, then scans the other device's code (phone) or shows a
     * code for it to scan (web, or "Show a code instead").
     */
    fun qrSend(name: String, activity: android.content.Context, showCode: Boolean? = null) {
        val menu = qr as? QrState.Menu
        val forCode = menu?.forCode
        val show = showCode ?: (menu?.showCode == true) || !qrCanScan
        val current = isCurrentProject(name)
        if (current) saveNow()
        val p = (if (current) project else store.load(name)) ?: run {
            qr = QrState.Done("Couldn't send", "\"$name\" couldn't be opened.", false)
            return
        }
        val session = ++qrSession
        qr = QrState.Working("One moment", "Packing \"${p.name}\" and its sounds…")
        viewModelScope.launch {
            val packed = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = qrDir().apply { deleteRecursively(); mkdirs() }
                    shareIo.pack(p, java.io.File(dir, com.mobiledaw.model.ProjectShare.fileName(p.name)))
                }
            }
            if (session != qrSession) return@launch
            val pack = packed.getOrElse {
                qr = QrState.Done("Couldn't send", "Packing \"${p.name}\" failed: ${it.message ?: "unknown error"}.", false)
                return@launch
            }
            qrRole = "send"
            qrProject = p.name
            val start = { code: String? ->
                qrLinkIo().start(code, "send", pack.file, p.name, pack.sounds, qrIncoming())
                qr = if (code == null) QrState.Working("One moment", "Making a QR code…")
                else QrState.Working("Connecting", "Linking up with the other device…")
            }
            when {
                forCode != null -> start(forCode)
                show -> start(null)
                else -> qrScanThen(activity, "send") { code -> start(code) }
            }
        }
    }

    /** "This phone → FL Studio": scans the Mobile DAW Link plugin's code, then sends the open song. */
    fun qrToFl() {
        val m = qr as? QrState.Menu ?: QrState.Menu()
        qr = m.copy(fl = true, picking = false)
    }

    /** "This phone → FL Studio" page: Send (a code was already scanned) or scan the plugin's code. */
    fun qrFlGo(activity: android.content.Context) {
        val code = (qr as? QrState.Menu)?.forCode
        saveNow()
        if (code != null) qrSendToFl(code)
        else {
            ++qrSession
            qrScanThen(activity, "fl") { }
        }
    }

    /**
     * "Drums" on the FL Studio page: true sends drum channels as audio stems too, false as MIDI
     * notes (plus their samples) only. Audio clips on the playlist are always sent as audio.
     */
    var flDrumAudio by mutableStateOf(prefs.getBoolean("fl_drum_audio", true))
        private set

    fun chooseFlDrumAudio(on: Boolean) {
        flDrumAudio = on
        prefs.edit().putBoolean("fl_drum_audio", on).apply()
    }

    /**
     * Each FL Studio render gets its own folder, so nothing else (closing the QR window, another
     * transfer) can empty it halfway: "open failed: ENOENT" on a stem, marc 2026-12-21.
     */
    private fun flWorkRoot() = java.io.File(getApplication<Application>().cacheDir, "fl-link")

    /**
     * Sends the open song to the Mobile DAW Link plugin in FL Studio ([code] from its window):
     * renders the stems (same bounce as Export), writes the MIDI, packs it with the channels'
     * samples (export/FlPackage.kt) and sends that over the same link as a project.
     */
    private fun qrSendToFl(code: String) {
        if (exporting) {
            qr = QrState.Done("Busy exporting", "Wait for the export to finish, then scan the code in FL Studio again.", false)
            return
        }
        saveNow()
        if (takeState != TakeState.IDLE) stopTake()
        applyPlaying(false)
        val p = project
        val session = ++qrSession
        val ctx = getApplication<Application>()
        val drumAudio = flDrumAudio
        exporting = true
        exportBusy = true
        qr = QrState.Working("Getting \"${p.name}\" ready for FL Studio", "Rendering the stems…", 0f)
        viewModelScope.launch {
            val built = try {
                if (stretchPending.isNotEmpty()) awaitStretches()
                withContext(Dispatchers.Default) {
                    // Earlier renders' folders (nothing else renders while exporting is set).
                    flWorkRoot().listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                    com.mobiledaw.export.FlPackage.build(
                        p, ctx.filesDir, java.io.File(flWorkRoot(), "send-$session"),
                        NativeEngine.MAX_CHANNELS, com.mobiledaw.AppInfo.version, drumAudio,
                        progress = { f, label ->
                            mainHandler.post {
                                if (session == qrSession && qr is QrState.Working) {
                                    qr = QrState.Working("Getting \"${p.name}\" ready for FL Studio", label, f)
                                }
                            }
                        },
                        cancelled = { session != qrSession },
                    )
                }
            } catch (e: com.mobiledaw.export.ExportCancelled) {
                null
            } catch (e: Exception) {
                if (session == qrSession) {
                    qr = QrState.Done("Couldn't get it ready", "Rendering \"${p.name}\" failed: ${e.message ?: e.javaClass.simpleName}.", false)
                }
                null
            } finally {
                exporting = false
                exportBusy = false
                if (visible) NativeEngine.start()
                syncEngine()
            }
            if (built == null || session != qrSession) return@launch
            qrRole = "send"
            qrProject = p.name
            qrLinkIo().start(code, "send", built.file, p.name, built.stems, qrIncoming())
            qr = QrState.Working("Connecting", "Linking up with FL Studio…")
        }
    }

    /**
     * Receives a project: scans the sender's code (phone) or shows a code (web). [showCode]
     * overrides the menu's "Show a code instead" ("Get from a friend" always scans).
     */
    fun qrReceive(activity: android.content.Context, showCode: Boolean? = null) {
        val show = showCode ?: ((qr as? QrState.Menu)?.showCode == true) || !qrCanScan
        qrRole = "receive"
        qrProject = null
        ++qrSession
        val start = { code: String? ->
            qrLinkIo().start(code, "receive", null, "", 0, qrIncoming())
            qr = if (code == null) QrState.Working("One moment", "Making a QR code…")
            else QrState.Working("Connecting", "Linking up with the other device…")
        }
        if (show) start(null) else qrScanThen(activity, "receive") { code -> start(code) }
    }

    private fun qrScanThen(activity: android.content.Context, role: String, go: (String) -> Unit) {
        val session = qrSession
        qrLinkIo().scan(activity) { result ->
            if (session != qrSession) return@scan
            result.fold(
                { text ->
                    when (val link = text?.let { com.mobiledaw.transfer.parseQrLink(it) }) {
                        null -> qr = if (text == null) QrState.Menu() else QrState.Done(
                            "Not a Mobile DAW code",
                            "That QR code isn't from Mobile DAW. On the other device open Projects → Transfer by QR to get one.",
                            false,
                        )
                        else -> {
                            val (code, theirRole) = link
                            if (theirRole == "fl") {
                                // The FL Studio plugin only ever receives: send it the open song,
                                // straight away when "This phone → FL Studio" was picked (its
                                // options were just shown), else after showing them.
                                if (role == "fl") qrSendToFl(code) else qr = QrState.Menu(forCode = code, fl = true)
                            } else if (role == "fl" && theirRole == "send") {
                                qr = QrState.Done(
                                    "That code sends to this phone",
                                    "That code is waiting to send a project here (from FL Studio or another device). " +
                                        "Choose \"FL Studio → this phone\" and scan it again.",
                                    false,
                                )
                            } else if (role == "fl") {
                                qr = QrState.Done(
                                    "That's not the FL Studio plugin",
                                    "That code is from Mobile DAW on another device. In FL Studio, add Mobile DAW Link " +
                                        "to the Channel rack, open it and scan the code in its window.",
                                    false,
                                )
                            } else if (theirRole == role) {
                                qr = QrState.Done(
                                    "Both devices want to ${if (role == "send") "send" else "receive"}",
                                    if (role == "send") "The other device is set to send too. To get its project, choose \"Get from a friend\" (or \"Computer → this phone\") here and scan again."
                                    else "The other device is waiting for a project too. On the phone with the project, choose \"Send to a friend\" and pick it, then scan that code here.",
                                    false,
                                )
                            } else go(code)
                        }
                    }
                },
                {
                    qr = QrState.Done(
                        "Couldn't open the scanner",
                        "The QR scanner needs Google Play services (${it.message ?: "not available"}). " +
                            "You can scan the code with your camera app instead, or choose Show a code instead.",
                        false,
                    )
                },
            )
        }
    }

    /** A Mobile DAW code scanned with the phone's own camera app (mobiledaw://qr/...). */
    fun openQrLink(text: String) {
        val (code, theirRole) = com.mobiledaw.transfer.parseQrLink(text) ?: return
        saveNow()
        qrStop()
        if (theirRole == "fl") {
            qr = QrState.Menu(forCode = code, fl = true)
        } else if (theirRole == "send") {
            qr = QrState.Menu()
            qrRole = "receive"
            qrProject = null
            ++qrSession
            qrLinkIo().start(code, "receive", null, "", 0, qrIncoming())
            qr = QrState.Working("Connecting", "Linking up with the other device…")
        } else {
            // The other device waits for a project: pick which one.
            qr = QrState.Menu(forCode = code, picking = true)
        }
    }

    private fun onQrEvent(json: String) {
        val m = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return
        fun str(k: String) = (m[k] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
        fun num(k: String) = str(k).toDoubleOrNull() ?: 0.0
        if (qr == null) return
        val sending = qrRole == "send"
        val name = qrProject ?: "the project"
        when (str("t")) {
            "code" -> qr = QrState.Showing(str("code"), qrRole, qrProject)
            "connecting" -> qr = QrState.Working("Connecting", "Found the other device, linking up…")
            "connected" -> qr = if (sending) QrState.Working("Sending \"$name\"", "Connected. Sending the project and its sounds…", 0f)
            else QrState.Working("Connected", "Waiting for the project…")
            "incoming" -> {
                qrProject = str("name")
                val sounds = num("sounds").toInt()
                qr = QrState.Working(
                    "Receiving \"${str("name")}\"",
                    "${mb(num("size"))} with ${if (sounds == 1) "1 sound" else "$sounds sounds"}. Keep both screens on.",
                    0f,
                )
            }
            "progress" -> {
                val total = num("total")
                val w = qr as? QrState.Working ?: return
                qr = w.copy(progress = if (total > 0) (num("done") / total).toFloat() else null)
            }
            "sent" -> qr = QrState.Working("Sent", "Waiting for the other device to open it…", 1f)
            "received" -> qr = QrState.Working("Opening", "All there. Opening the project…", 1f)
            "file" -> qrImport()
            "saved" -> qr = if (str("ok") == "true") QrState.Done("Project sent", str("text").ifEmpty { "\"$name\" arrived on the other device." }, true)
            else QrState.Done("Couldn't open it there", str("text").ifEmpty { "The other device couldn't open the project." }, false)
            "failed" -> qr = QrState.Done("Transfer stopped", str("text"), false)
        }
    }

    private fun mb(bytes: Double): String {
        val tenths = (bytes * 10 / (1024 * 1024)).toLong().coerceAtLeast(1)
        return "${tenths / 10}.${tenths % 10} MB"
    }

    private fun qrImport() {
        val file = qrIncoming()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { file.inputStream().use { shareIo.import(it) } } }
            runCatching { file.delete() }
            val imported = result.getOrNull()
            if (imported != null) {
                closeChordGen(keep = true)
                clearPianoHistory()
                showProject(imported.project)
                val sounds = when (imported.sounds) {
                    0 -> ""
                    1 -> " with its sound"
                    else -> " with its ${imported.sounds} sounds"
                }
                qr = QrState.Done("Project received", "\"${imported.project.name}\" was added to your projects$sounds and is open now.", true)
                qrIo?.reply(true, "\"${imported.project.name}\" arrived$sounds and is open on the other device.")
            } else {
                val why = result.exceptionOrNull()?.message?.takeIf { it.startsWith("This project") } ?: "The project that arrived couldn't be read."
                qr = QrState.Done("Couldn't open it", why, false)
                qrIo?.reply(false, why)
            }
        }
    }

    private fun qrStop() {
        ++qrSession
        qrIo?.stop()
    }

    fun closeQr() {
        qrStop()
        qr = null
        val dir = qrDir()
        viewModelScope.launch(Dispatchers.IO) { runCatching { dir.deleteRecursively() } }
    }

    // ---------------------------------------------------------------- mixer tracks & effects

    /** The effect whose editor is open: (mixer track id, effect id). */
    var openEffect by mutableStateOf<Pair<Long, Long>?>(null)
        private set

    /** Engine insert index of a mixer track, or -1 (master) when it doesn't exist. */
    fun insertIndex(trackId: Long?): Int {
        if (trackId == null) return -1
        val i = project.mixerTracks.indexOfFirst { it.id == trackId }
        return if (i in 0 until NativeEngine.MAX_INSERTS) i else -1
    }

    /** Engine insert index whose effects chain belongs to [trackId], including the master's; -1 if none. */
    private fun fxIndex(trackId: Long): Int = when {
        trackId == MASTER_TRACK_ID -> NativeEngine.MASTER_INSERT
        trackId < 0 -> {
            val i = project.channels.indexOfFirst { channelFxId(it.id) == trackId }
            if (i in 0 until NativeEngine.MAX_CHANNELS) NativeEngine.CHANNEL_INSERT_BASE + i else -1
        }
        else -> insertIndex(trackId)
    }

    private fun syncEffects(t: Int, effects: List<Effect>, p: Project) {
        for (slot in 0 until NativeEngine.MAX_SLOTS) {
            val fx = effects.getOrNull(slot)
            val key = t * NativeEngine.MAX_SLOTS + slot
            val type = fx?.type?.id ?: 0
            val state = type * 2 + if (fx?.bypass == true) 1 else 0
            if (sentSlots[key] != state) {
                NativeEngine.setInsertEffect(t, slot, type, fx?.bypass ?: false)
                sentSlots[key] = state
            }
            if (fx == null) {
                sentEffects.remove(key)
                continue
            }
            val params = fx.params(p)
            val last = sentEffects[key]
            if (last == null || last.first != type || !last.second.contentEquals(params)) {
                NativeEngine.setEffectParams(t, slot, params)
                sentEffects[key] = type to params
            }
        }
    }

    private fun syncMixer() {
        val p = project
        val tracks = p.mixerTracks.take(NativeEngine.MAX_INSERTS)
        NativeEngine.setInsertCount(tracks.size)
        tracks.forEachIndexed { t, track ->
            NativeEngine.setInsert(t, track.volume, track.pan, track.mute)
            syncEffects(t, track.effects, p)
        }
        // Tracks past the end get an empty chain, so a deleted track's effects stop running.
        for (t in tracks.size until NativeEngine.MAX_INSERTS) syncEffects(t, emptyList(), p)
        syncEffects(NativeEngine.MASTER_INSERT, p.masterEffects, p)
        // Each channel's own chain; slots past the channels (audio clips, unused) stay empty.
        for (i in 0 until NativeEngine.MAX_CHANNELS) {
            syncEffects(NativeEngine.CHANNEL_INSERT_BASE + i, p.channels.getOrNull(i)?.effects.orEmpty(), p)
        }
        p.channels.take(NativeEngine.MAX_CHANNELS).forEachIndexed { i, c ->
            NativeEngine.setChannelInsert(i, insertIndex(c.mixerTrack))
        }
        // Recordings play through the recording track (the Vocals track by default);
        // imported audio files through the mixer track made for them.
        com.mobiledaw.model.ClipSlots.layout(p, NativeEngine.MAX_CHANNELS).slots.forEach { s ->
            NativeEngine.setChannelInsert(s.index, insertIndex(s.first.trackId ?: p.recordingTrackId))
        }
    }

    /** Mixer-only edits (knobs, EQ drags) skip recompiling the song. */
    private fun updateMixer(transform: (Project) -> Project) {
        undoSnapshot = null
        project = transform(project)
        syncMixer()
        scheduleSave()
    }

    fun updateMixerTrack(id: Long, transform: (MixerTrack) -> MixerTrack) = updateMixer { p ->
        if (id == MASTER_TRACK_ID) {
            p.copy(masterEffects = transform(p.masterTrack).effects)
        } else if (id < 0) {
            // A channel's own chain: only its effects live here (volume and pan are the channel's).
            val effects = p.mixerTrack(id)?.let(transform)?.effects
            if (effects == null) p else p.copy(channels = p.channels.map { if (channelFxId(it.id) == id) it.copy(effects = effects) else it })
        } else {
            p.copy(mixerTracks = p.mixerTracks.map { if (it.id == id) transform(it) else it })
        }
    }

    fun addMixerTrack(): Long? {
        if (project.mixerTracks.size >= MAX_MIXER_TRACKS) return null
        val id = project.nextMixerTrackId()
        val name = "Track ${project.mixerTracks.size + 1}"
        updateMixer { it.copy(mixerTracks = it.mixerTracks + MixerTrack(id, name)) }
        return id
    }

    fun deleteMixerTrack(id: Long) {
        val before = project
        val name = before.mixerTrack(id)?.name ?: "track"
        update { p ->
            p.copy(
                mixerTracks = p.mixerTracks.filter { it.id != id },
                channels = p.channels.map { if (it.mixerTrack == id) it.copy(mixerTrack = null) else it },
                // Takes go back to following the recordings track; imported audio straight to the master.
                audioClips = p.audioClips.map {
                    if (it.trackId == id) it.copy(trackId = if (it.recorded) null else MASTER_TRACK_ID) else it
                },
                recordingTrackId = p.recordingTrackId.takeIf { it != id },
            )
        }
        sentEffects.clear()
        sentSlots.clear()
        undoSnapshot = before
        undoLabel = "Deleted $name"
    }

    fun renameMixerTrack(id: Long, name: String) {
        val clean = name.trim().ifEmpty { return }
        updateMixerTrack(id) { it.copy(name = clean) }
    }

    fun routeChannel(channelId: Long, trackId: Long?) = updateMixer { p ->
        p.copy(channels = p.channels.map { if (it.id == channelId) it.copy(mixerTrack = trackId) else it })
    }

    /**
     * Sends playlist audio clips through a mixer track ([MASTER_TRACK_ID] = straight to the master),
     * so that track's effects, volume and pan apply to them. Undoable like any playlist edit.
     */
    fun routeAudioClips(clipIds: Collection<Long>, trackId: Long) {
        val ids = clipIds.toSet()
        if (ids.isEmpty()) return
        update { p -> p.copy(audioClips = p.audioClips.map { if (it.id in ids) it.copy(trackId = trackId) else it }) }
    }

    /** A new mixer track named after [name], with [clipIds] sent to it; false when the mixer is full. */
    fun routeAudioClipsToNewTrack(clipIds: Collection<Long>, name: String): Boolean {
        val id = addMixerTrack() ?: return false
        renameMixerTrack(id, name.take(24))
        routeAudioClips(clipIds, id)
        return true
    }

    /** Where recorded audio plays through: a mixer track, or null for straight to the master. */
    fun setRecordingTrack(trackId: Long?) = update { it.copy(recordingTrackId = trackId) }

    fun addEffect(trackId: Long, type: EffectType) {
        val track = project.mixerTrack(trackId) ?: return
        if (track.effects.size >= MAX_EFFECTS) return
        val id = project.nextEffectId()
        val fx = when (type) {
            EffectType.EQ -> Effect(id, type, eq = EqSettings.flat())
            EffectType.PITCH -> Effect(id, type, pitch = PitchSettings())
            EffectType.CLIP -> Effect(id, type, clip = ClipSettings())
            EffectType.KEY -> Effect(id, type, key = com.mobiledaw.model.KeySettings())
            EffectType.DELAY -> Effect(id, type, delay = com.mobiledaw.model.DelaySettings())
            EffectType.REVERB -> Effect(id, type, reverb = com.mobiledaw.model.ReverbSettings())
            EffectType.TAPE -> Effect(id, type, tape = com.mobiledaw.model.TapeSettings())
            EffectType.CONSOLE -> Effect(id, type, console = com.mobiledaw.model.ConsoleSettings())
            EffectType.COMP -> Effect(id, type, comp = com.mobiledaw.model.CompSettings())
        }
        updateMixerTrack(trackId) { it.copy(effects = it.effects + fx) }
        openEffect = trackId to id
    }

    fun removeEffect(trackId: Long, effectId: Long) {
        if (openEffect == trackId to effectId) openEffect = null
        updateMixerTrack(trackId) { t -> t.copy(effects = t.effects.filter { it.id != effectId }) }
    }

    /** Moves an effect one place earlier (-1) or later (+1) in the chain. */
    fun moveEffect(trackId: Long, effectId: Long, by: Int) = updateMixerTrack(trackId) { t ->
        val i = t.effects.indexOfFirst { it.id == effectId }
        val j = i + by
        if (i < 0 || j !in t.effects.indices) return@updateMixerTrack t
        val list = t.effects.toMutableList()
        list.add(j, list.removeAt(i))
        t.copy(effects = list)
    }

    fun updateEffect(trackId: Long, effectId: Long, transform: (Effect) -> Effect) = updateMixerTrack(trackId) { t ->
        t.copy(effects = t.effects.map { if (it.id == effectId) transform(it) else it })
    }

    fun openEffect(trackId: Long, effectId: Long) {
        openEffect = trackId to effectId
    }

    fun closeEffect() {
        openEffect = null
    }

    /** Fills [out] with the newest output of a mixer track, for the EQ's spectrum. */
    fun readTrackSignal(trackId: Long, out: FloatArray) {
        val i = fxIndex(trackId)
        if (i >= 0) NativeEngine.readInsertSignal(i, out) else out.fill(0f)
    }

    /** Detected and corrected pitch (Hz) of a pitch corrector, 0 when nothing is sung. */
    fun readPitch(trackId: Long, effectId: Long, out: FloatArray) {
        val i = fxIndex(trackId)
        val slot = project.mixerTrack(trackId)?.effects?.indexOfFirst { it.id == effectId } ?: -1
        if (i >= 0 && slot in 0 until NativeEngine.MAX_SLOTS) NativeEngine.readPitch(i, slot, out) else out.fill(0f)
    }

    /** Live Key Detector readout (see [com.mobiledaw.model.KeyReading]). */
    fun readKey(trackId: Long, effectId: Long, out: FloatArray) {
        val i = fxIndex(trackId)
        val slot = project.mixerTrack(trackId)?.effects?.indexOfFirst { it.id == effectId } ?: -1
        if (i >= 0 && slot in 0 until NativeEngine.MAX_SLOTS) NativeEngine.readKey(i, slot, out) else {
            out.fill(0f)
            out[0] = -1f
            out[2] = -1f
        }
    }

    /** Live Compressor meter: out[0] = gain reduction dB, out[1] = input level dBFS. */
    fun readComp(trackId: Long, effectId: Long, out: FloatArray) {
        val i = fxIndex(trackId)
        val slot = project.mixerTrack(trackId)?.effects?.indexOfFirst { it.id == effectId } ?: -1
        if (i >= 0 && slot in 0 until NativeEngine.MAX_SLOTS) NativeEngine.readComp(i, slot, out) else {
            out.fill(0f)
            if (out.size > 1) out[1] = -120f
        }
    }

    // ---------------------------------------------------------------- export

    var exportOpen by mutableStateOf(false)
        private set
    var exportOptions by mutableStateOf(com.mobiledaw.export.ExportOptions())
    var exportState by mutableStateOf<com.mobiledaw.export.ExportState>(com.mobiledaw.export.ExportState.Idle)
        private set
    @Volatile private var exporting = false
    @Volatile private var exportCancel = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** True when the playlist has something to play (otherwise export defaults to the pattern). */
    val hasArrangement: Boolean
        get() = project.clips.any { !project.silent(it) } || project.audioClips.any { !project.silent(it) }

    fun openExport() {
        if (!exporting) {
            exportState = com.mobiledaw.export.ExportState.Idle
            exportOptions = exportOptions.copy(song = hasArrangement)
        }
        settingsOpen = false
        exportOpen = true
    }

    fun closeExport() {
        if (exporting) return
        exportOpen = false
        if (exportState !is com.mobiledaw.export.ExportState.Running) exportState = com.mobiledaw.export.ExportState.Idle
    }

    /** True while an export is rendering or saving (Cancel is the only way out then). */
    var exportBusy by mutableStateOf(false)
        private set

    fun cancelExport() {
        exportCancel = true
        // Nothing left to stop (it finished a moment ago): just go back to the options.
        if (!exporting) {
            exportState = com.mobiledaw.export.ExportState.Idle
            return
        }
        if (exportState is com.mobiledaw.export.ExportState.Running) {
            exportState = com.mobiledaw.export.ExportState.Running((exportState as com.mobiledaw.export.ExportState.Running).progress, "Cancelling…")
        }
    }

    /**
     * Shows export progress on the main thread. A late update (queued before the export ended)
     * is dropped, so it can't put the finished screen back to "Saving…" with no way out.
     */
    private fun postExportProgress(job: Int, f: Float, label: String) {
        mainHandler.post {
            if (exporting && job == exportJob && !exportCancel && exportState is com.mobiledaw.export.ExportState.Running) {
                exportState = com.mobiledaw.export.ExportState.Running(f, label)
            }
        }
    }
    private var exportJob = 0

    /** Stems the current options would make (rack channels that play, plus audio clips per mixer track). */
    fun exportStemNames(): List<String> {
        val compiled = if (exportOptions.song) SequenceCompiler.song(project) else SequenceCompiler.pattern(project, selectedPattern)
        return com.mobiledaw.export.Exporter.stemsFor(project, compiled, NativeEngine.MAX_CHANNELS).map { it.name }
    }

    /**
     * Renders the song (or the selected pattern) offline into the chosen formats, saves them to
     * Download/Mobile DAW/<name>/ and keeps them in the cache for sharing.
     */
    fun startExport(name: String) {
        if (exporting) return
        val opts = exportOptions
        if (!opts.any) return
        if (takeState != TakeState.IDLE) stopTake()
        applyPlaying(false)
        val p = project
        val compiled = if (opts.song) SequenceCompiler.song(p) else SequenceCompiler.pattern(p, selectedPattern)
        val stems = com.mobiledaw.export.Exporter.stemsFor(p, compiled, NativeEngine.MAX_CHANNELS)
        val base = com.mobiledaw.export.Exporter.safeName(name)
        val ctx = getApplication<Application>()
        exporting = true
        exportBusy = true
        exportCancel = false
        val job = ++exportJob
        exportState = com.mobiledaw.export.ExportState.Running(0f, "Starting")
        viewModelScope.launch {
            try {
                // Clips pitched with Stretch / Vocal must have their shifted sound ready first.
                if (stretchPending.isNotEmpty()) {
                    exportState = com.mobiledaw.export.ExportState.Running(0f, "Preparing pitched clips")
                    awaitStretches()
                }
                val done = withContext(Dispatchers.Default) {
                    com.mobiledaw.export.ExportStorage.clearWork(ctx)
                    val dir = com.mobiledaw.export.ExportStorage.workDir(ctx)
                    val files = com.mobiledaw.export.Exporter(
                        p, compiled, stems, opts, dir, base,
                        progress = { f, label -> postExportProgress(job, f, label) },
                        cancelled = { exportCancel },
                    ).run()
                    // Stems come as many WAVs: with them, everything also goes out as one .zip.
                    val midi = files.filter { it.extension == "mid" }
                    val zip = if (opts.stems && files.size > 1) {
                        java.io.File(dir, "$base.zip").also { out ->
                            com.mobiledaw.export.ExportStorage.zip(
                                files, dir, base, out,
                                onProgress = { f -> postExportProgress(job, f, "Packing everything into one .zip") },
                                cancelled = { exportCancel },
                            )
                        }
                    } else null
                    if (exportCancel) throw com.mobiledaw.export.ExportCancelled()
                    postExportProgress(job, 1f, "Saving to Downloads")
                    // MIDI files are always saved loose too, ready to drag into FL Studio.
                    val loose = if (zip != null) listOf(zip) + midi else files
                    loose.forEach { f ->
                        val sub = f.parentFile?.takeIf { it != dir }?.name
                        com.mobiledaw.export.ExportStorage.saveToDownloads(ctx, f, base, sub)
                    }
                    com.mobiledaw.export.ExportState.Done(
                        folder = com.mobiledaw.export.ExportStorage.folderLabel(ctx, base),
                        mix = files.filter { it.parentFile == dir && it.extension != "mid" },
                        stems = files.filter { it.parentFile != dir && it.extension != "mid" },
                        midi = midi,
                        zip = zip,
                    )
                }
                exportState = done
            } catch (e: com.mobiledaw.export.ExportCancelled) {
                exportState = com.mobiledaw.export.ExportState.Idle
            } catch (e: Exception) {
                exportState = com.mobiledaw.export.ExportState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                exporting = false
                exportBusy = false
                if (visible) NativeEngine.start()
                syncEngine()
            }
        }
    }

    fun shareExport(files: List<java.io.File>) {
        runCatching { com.mobiledaw.export.ExportStorage.share(getApplication<Application>(), files) }
    }

    override fun onCleared() {
        if (recorder.isRunning) recorder.stop()
        saveNow()
    }

    companion object {
        /** How long the output may pull no audio after Play before we call it stuck. */
        private const val AUDIO_STALL_MS = 1200L
        private const val AUDIO_NOTICE_MS = 6000L
        private const val AUDIO_FAILED =
            "Couldn't start the sound. Close other music apps or check Settings → Audio devices, then press Play again."
        private const val AUDIO_STALLED =
            "The sound output stopped responding. Check Settings → Audio devices, then press Play again."

        /** How long a preset preview is shown in the library player bar. */
        const val ENGINE_PREVIEW_MS = 1500L
        const val SCOPE_BINS = 96
        /** Soundwave length: 90 refreshes of ~33 ms, about 3 seconds. */
        const val WAVE_HISTORY = 90
        /** Anything this many dB below full scale draws as silence. */
        const val WAVE_FLOOR_DB = 48f
        private const val MAX_PIANO_UNDO = 100
        private const val CHOP_PEAKS = 240
        const val RECORDINGS_DIR = "recordings"
        /** Download/Mobile DAW/<this>: where "Save to Downloads" puts a shared project. */
        const val SHARED_PROJECTS_FOLDER = "Shared projects"
        /** Playlist zoom: default, narrowest and widest bar, in dp. */
        const val PLAYLIST_BAR_DP = 56f
        const val PLAYLIST_BAR_MIN_DP = 14f
        const val PLAYLIST_BAR_MAX_DP = 220f
        /** Most a sample channel can be boosted, in dB. */
        const val BOOST_MAX_DB = 18f
        /** Pseudo sample path for a built-in drum's recorded hit, e.g. "builtin:hat". */
        private const val BUILT_IN_PREFIX = "builtin:"
        private const val BUILT_IN_RATE = 48000f

        /** Silent frames between the sounds packed into one shared clip slot. */
        private const val PACK_GAP_FRAMES = 64
        /** The app is in 4/4: metronome accents and the record count-in use this. */
        const val BEATS_PER_BAR = com.mobiledaw.model.TICKS_PER_BAR / com.mobiledaw.model.TICKS_PER_BEAT
        /** [countIn] value for the "GO" shown as the take starts. */
        const val COUNT_IN_GO = 0
        /** Fine-tune range around the measured delay (Auto), in ms. */
        const val LATENCY_OFFSET_MIN = -300
        const val LATENCY_OFFSET_MAX = 500
        /** Recording timing range (each way), in ms. */
        const val RECORD_TIMING_RANGE = 500
        private const val MAX_CACHED_FRAMES = 24_000_000L
        /** Ticks per minute per BPM, i.e. TICKS_PER_BEAT. Used to size the loop while recording. */
        private const val TICKS_PER_BEAT_PER_MINUTE = com.mobiledaw.model.TICKS_PER_BEAT
    }
}

/** Playlist tools: pencil adds, moves and resizes clips; cut slices them; mute silences them. */
enum class PlaylistTool { PENCIL, CUT, MUTE }
