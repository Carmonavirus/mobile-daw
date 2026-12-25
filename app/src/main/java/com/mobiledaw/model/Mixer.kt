package com.mobiledaw.model

import kotlinx.serialization.Serializable

/** Most mixer tracks a project can have; matches fx::kMaxInserts in app/src/main/cpp/fx/Mixer.h. */
const val MAX_MIXER_TRACKS = 8

/** Most effects on one mixer track; matches fx::kMaxSlots. */
const val MAX_EFFECTS = 8

/** Id of the "Vocals" track every project starts with; recordings play through it. */
const val VOCALS_TRACK_ID = 1L

/** Pseudo track id for the master's own effects chain (real mixer track ids start at 1). */
const val MASTER_TRACK_ID = 0L

/**
 * Pseudo track id for a channel's own effects chain. Negative, so it never clashes with the
 * master (0) or a mixer track (1 and up); [Project.mixerTrack] turns it into a track-shaped view.
 */
fun channelFxId(channelId: Long): Long = -channelId

/** Effect plugins. The id must match fx::EffectType in app/src/main/cpp/fx/Mixer.h. */
enum class EffectType(val id: Int, val label: String, val blurb: String) {
    EQ(1, "Parametric EQ", "Shape the tone with up to 8 bands"),
    PITCH(2, "Pitch Correct", "Pull the voice to the notes of a key"),
    CLIP(3, "Soft Clipper", "Drive it in and round off the peaks"),
    KEY(4, "Key Detector", "Listens and tells you which key the sound is in"),
    DELAY(5, "Delay", "Tape echoes in time with the song"),
    REVERB(6, "Reverb", "Put the sound in a room, plate or hall"),
    TAPE(7, "Tape", "Warm tape saturation, head bump and flutter (Airwindows ToTape6)"),
    CONSOLE(8, "Console", "Analog mixing desk colour and drive (Airwindows Channel9)"),
    COMP(9, "Compressor", "Evens out the loud and quiet parts, adds punch and glue"),
}

/** Band shapes. The id must match fx::BandType in app/src/main/cpp/fx/ParametricEq.h. */
enum class EqBandType(val id: Int, val label: String, val hasGain: Boolean) {
    BELL(0, "Bell", true),
    LOW_SHELF(1, "Low shelf", true),
    HIGH_SHELF(2, "High shelf", true),
    LOW_CUT(3, "Low cut", false),
    HIGH_CUT(4, "High cut", false),
    NOTCH(5, "Notch", false),
}

@Serializable
data class EqBand(
    val type: EqBandType = EqBandType.BELL,
    val freq: Float = 1000f,
    val gain: Float = 0f,
    val q: Float = 1f,
    /** Cuts only: 1 = 12 dB/oct, 2 = 24, 4 = 48. */
    val slope: Int = 2,
    val on: Boolean = true,
)

@Serializable
data class EqSettings(
    val bands: List<EqBand> = emptyList(),
    /** Output gain in dB. */
    val output: Float = 0f,
) {
    fun toParams(): FloatArray {
        val p = FloatArray(EQ_PARAM_COUNT)
        bands.take(EQ_BANDS).forEachIndexed { i, b ->
            val o = i * EQ_BAND_PARAMS
            p[o] = if (b.on) 1f else 0f
            p[o + 1] = b.type.id.toFloat()
            p[o + 2] = b.freq
            p[o + 3] = b.gain
            p[o + 4] = b.q
            p[o + 5] = b.slope.toFloat()
        }
        p[EQ_BANDS * EQ_BAND_PARAMS] = output
        return p
    }

    companion object {
        const val EQ_BANDS = 8
        const val EQ_BAND_PARAMS = 6
        const val EQ_PARAM_COUNT = EQ_BANDS * EQ_BAND_PARAMS + 1

        /** A gentle vocal starting point: rumble cut, a little body and air, all easy to undo. */
        fun vocalDefault() = EqSettings(
            listOf(
                EqBand(EqBandType.LOW_CUT, 80f, 0f, 0.71f, slope = 2),
                EqBand(EqBandType.BELL, 300f, 0f, 1.0f),
                EqBand(EqBandType.BELL, 3000f, 0f, 1.0f),
                EqBand(EqBandType.HIGH_SHELF, 10000f, 0f, 0.71f),
            ),
        )

        fun flat() = EqSettings(
            listOf(
                EqBand(EqBandType.LOW_SHELF, 100f, 0f, 0.71f),
                EqBand(EqBandType.BELL, 1000f, 0f, 1.0f),
                EqBand(EqBandType.HIGH_SHELF, 8000f, 0f, 0.71f),
            ),
        )
    }
}

/** Scales the pitch corrector can target. [steps] are semitones above the key. */
enum class PitchScale(val label: String, val steps: Set<Int>) {
    MAJOR("Major", setOf(0, 2, 4, 5, 7, 9, 11)),
    MINOR("Minor", setOf(0, 2, 3, 5, 7, 8, 10)),
    CHROMATIC("Chromatic", (0..11).toSet()),
    PENTA_MAJOR("Major penta", setOf(0, 2, 4, 7, 9)),
    PENTA_MINOR("Minor penta", setOf(0, 3, 5, 7, 10)),
    BLUES("Blues", setOf(0, 3, 5, 6, 7, 10)),
}

/** Extra voices the pitch corrector sings along. The ordinal must match fx::PitchVoices. */
enum class PitchVoices(val label: String) {
    OFF("Off"),
    DOUBLE("Double"),
    OCTAVE_DOWN("Octave down"),
    THIRD("3rd above"),
    CHORD("Chord"),
}

/**
 * One-tap sounds for Pitch Correct. Each sets how hard and fast the voice is tuned and which
 * extra voices sing along; key and scale are left alone.
 */
enum class PitchStyle(
    val label: String,
    val hint: String,
    val retuneMs: Float,
    val humanize: Float,
    val voices: PitchVoices = PitchVoices.OFF,
    val voicesLevel: Float = 0.6f,
) {
    NATURAL("Natural", "Gentle, keeps your vibrato", 70f, 0.5f),
    CLASSIC("Classic", "Fast, tight pop tuning", 8f, 0f),
    ROBOT("Hard tune", "Instant snap, flat robotic notes", 0f, 0f),
    DOUBLE("Double", "Tight tune, two stacked takes", 8f, 0f, PitchVoices.DOUBLE, 0.6f),
    DEEP("Deep duet", "Adds the octave below", 8f, 0f, PitchVoices.OCTAVE_DOWN, 0.55f),
    HARMONY("Harmony", "Adds a third above, in key", 12f, 0f, PitchVoices.THIRD, 0.55f),
    CHOIR("Choir", "Third and fifth above, in key", 12f, 0f, PitchVoices.CHORD, 0.5f),
    ;

    fun matches(s: PitchSettings) =
        s.retuneMs == retuneMs && s.humanize == humanize && s.voices == voices && s.amount == 1f &&
            (voices == PitchVoices.OFF || s.voicesLevel == voicesLevel)

    fun applyTo(s: PitchSettings) = s.copy(retuneMs = retuneMs, humanize = humanize, amount = 1f, voices = voices, voicesLevel = voicesLevel)
}

@Serializable
data class PitchSettings(
    /** Null follows the project's key and major/minor. */
    val key: Int? = null,
    val scale: PitchScale? = null,
    /** Pitch classes (0 = C) switched off by hand on the keyboard. */
    val disabledNotes: Set<Int> = emptySet(),
    /** 0 = instant, the hard robotic effect; around 50-100 ms sounds natural. Defaults to Classic. */
    val retuneMs: Float = 8f,
    val amount: Float = 1f,
    val humanize: Float = 0f,
    val transpose: Int = 0,
    val mix: Float = 1f,
    /** 0 low voice, 1 mid, 2 high. */
    val range: Int = 1,
    val voices: PitchVoices = PitchVoices.OFF,
    val voicesLevel: Float = 0.6f,
) {
    fun keyFor(project: Project) = key ?: project.key
    fun scaleFor(project: Project) = scale ?: if (project.minor) PitchScale.MINOR else PitchScale.MAJOR

    /** Pitch classes the voice can land on. */
    fun allowedNotes(project: Project): Set<Int> {
        val k = keyFor(project)
        return scaleFor(project).steps.map { (it + k).mod(12) }.toSet() - disabledNotes
    }

    fun toParams(project: Project): FloatArray {
        val mask = allowedNotes(project).fold(0) { m, n -> m or (1 shl n) }
        return floatArrayOf(
            mask.toFloat(), retuneMs, amount, humanize, transpose.toFloat(), mix, range.toFloat(),
            voices.ordinal.toFloat(), voicesLevel,
        )
    }
}

/** Soft Clipper settings, all in dB. Matches fx::SoftClipParam in app/src/main/cpp/fx/SoftClipper.h. */
@Serializable
data class ClipSettings(
    /** How hard the sound is pushed into the clipper. */
    val gain: Float = 0f,
    /** Where the curve starts to bend; peaks never pass 0 dB. */
    val threshold: Float = -6f,
    /** Level coming out. */
    val post: Float = 0f,
) {
    fun toParams() = floatArrayOf(gain, threshold, post)

    companion object {
        const val GAIN_MIN = -24f
        const val GAIN_MAX = 36f
        const val THRESHOLD_MIN = -36f
        const val POST_MIN = -36f
        const val POST_MAX = 12f
    }
}

/**
 * Tape settings (Airwindows ToTape6). Matches fx::TapeParam in app/src/main/cpp/fx/AirTape.h.
 * Defaults are the original plugin's, except Head bump 30% and Output -4 dB: ToTape6's curve
 * alone is about 4 dB louder than bypass, and the bump adds a few more in the lows.
 */
@Serializable
data class TapeSettings(
    /** dB into the tape, -12..+12: more = more saturation. */
    val input: Float = 0f,
    /** 0..1: rounds off harsh highs the way tape does. */
    val soften: Float = 0.5f,
    /** 0..1: the low-end lift tape heads give around 50-150 Hz. */
    val headBump: Float = 0.3f,
    /** 0..1: wandering pitch wobble of the tape transport. */
    val flutter: Float = 0.5f,
    /** dB out, -12..+12. */
    val output: Float = -4f,
    /** 0..1 dry/wet. */
    val mix: Float = 1f,
) {
    fun toParams() = floatArrayOf(input, soften, headBump, flutter, output, mix)
}

/** Starting points for Tape, each a full setting. */
enum class TapePreset(val label: String, val blurb: String, val settings: TapeSettings) {
    SUBTLE("Subtle", "A touch of tape on anything: softer highs, a little weight", TapeSettings()),
    WARM("Warm bus", "Rounder low end for drums or the whole mix", TapeSettings(input = 3f, soften = 0.6f, headBump = 0.45f, flutter = 0.3f, output = -6.5f)),
    HOT("Hot tape", "Pushed hard: thick, compressed, saturated", TapeSettings(input = 9f, soften = 0.5f, headBump = 0.35f, flutter = 0.4f, output = -9f)),
    WOBBLE("Lo-fi wobble", "Worn cassette: dark and drifting pitch", TapeSettings(input = 2f, soften = 1f, headBump = 0.5f, flutter = 1f, output = -6f)),
    STEADY("No flutter", "Saturation and head bump without any pitch movement", TapeSettings(flutter = 0f)),
}

/** Compressor settings. Matches fx::CompParam in app/src/main/cpp/fx/Compressor.h. */
@Serializable
data class CompSettings(
    /** dB, -60..0: where it starts turning the sound down. */
    val threshold: Float = -18f,
    /** 1..20 (x:1): every `ratio` dB over the threshold comes out as 1 dB. */
    val ratio: Float = 4f,
    /** ms, 0.1..100: how fast it grabs a peak. */
    val attack: Float = 10f,
    /** ms, 10..1000: how fast it lets go. */
    val release: Float = 100f,
    /** dB, 0..24: how gently it eases in around the threshold. */
    val knee: Float = 6f,
    /** dB, 0..24: level back up after compressing. */
    val makeup: Float = 0f,
    /** Adds makeup automatically (half the reduction a full-scale sound gets). */
    val autoMakeup: Boolean = false,
    /** 0..1 dry/wet: below 100% is parallel ("New York") compression. */
    val mix: Float = 1f,
    /** Hz, sidechain low cut so the bass doesn't pump everything; 0 = off. */
    val scLowCut: Float = 0f,
    /** Reacts to the average level (smooth, for vocals and buses) instead of every peak. */
    val rms: Boolean = false,
) {
    fun toParams() = floatArrayOf(
        threshold, ratio, attack, release, knee, makeup,
        if (autoMakeup) 1f else 0f, mix, scLowCut, if (rms) 1f else 0f,
    )

    companion object {
        const val THRESHOLD_MIN = -60f
        const val RATIO_MAX = 20f
        const val SC_MIN = 20f
        const val SC_MAX = 500f
    }
}

/** Starting points for the Compressor, each a full setting. */
enum class CompPreset(val label: String, val blurb: String, val settings: CompSettings) {
    ALL_ROUND("All-round", "4:1 from -18 dB: a safe start on anything", CompSettings()),
    VOCAL("Vocal", "Smooth and upfront: evens out loud and quiet words", CompSettings(threshold = -22f, ratio = 3f, attack = 5f, release = 80f, knee = 6f, makeup = 5f, scLowCut = 100f, rms = true)),
    PUNCH("Drum punch", "Slow attack lets the hit through, then tightens the tail", CompSettings(threshold = -16f, ratio = 4f, attack = 25f, release = 120f, knee = 3f, makeup = 3f)),
    SMASH("Drum smash", "Parallel: squashed hard and blended under the dry drums", CompSettings(threshold = -35f, ratio = 10f, attack = 1f, release = 80f, knee = 0f, makeup = 12f, mix = 0.35f)),
    BASS("808 / bass", "Holds the low end at a steady level", CompSettings(threshold = -18f, ratio = 4f, attack = 10f, release = 150f, knee = 6f, makeup = 3f)),
    GLUE("Mix glue", "Gentle 2:1 for a bus or the master: sounds more together", CompSettings(threshold = -12f, ratio = 2f, attack = 30f, release = 200f, knee = 6f, makeup = 1.5f, scLowCut = 100f)),
    PEAKS("Peak catcher", "Only touches the loudest peaks, very fast", CompSettings(threshold = -6f, ratio = 20f, attack = 0.1f, release = 60f, knee = 0f)),
}

/** Channel9's five desk voicings, named by character. The order matches the C++ table. */
enum class ConsoleVoice(val label: String, val blurb: String) {
    WARM("Warm", "Thick, rich British-style desk"),
    PUNCHY("Punchy", "Forward American-style desk"),
    CLEAN("Clean", "Bright, open large-format desk"),
    LOFI("Lo-fi", "Small tape portastudio, soft top end"),
    GRITTY("Gritty", "Budget mixer, the most edge"),
}

/** Console settings (Airwindows Channel9). Matches fx::ConsoleParam in app/src/main/cpp/fx/AirConsole.h. */
@Serializable
data class ConsoleSettings(
    val voice: ConsoleVoice = ConsoleVoice.WARM,
    /** 0..1, shown as 0..200%: up to 100% fades in the saturation, past it the fatter curve. */
    val drive: Float = 0.25f,
    /** 0..1 output gain (1 = 0 dB). */
    val output: Float = 1f,
) {
    fun toParams() = floatArrayOf(voice.ordinal.toFloat(), drive, output)
}

/** How much of the past the Key Detector listens to. */
enum class KeyMemory(val label: String, val seconds: Float) {
    SHORT("Last 5 s", 5f),
    MEDIUM("Last 20 s", 20f),
    ALL("Everything", 0f),
}

/** Key Detector settings. Matches fx::KeyParam in app/src/main/cpp/fx/KeyDetector.h. */
@Serializable
data class KeySettings(
    val memory: KeyMemory = KeyMemory.MEDIUM,
    /** Bumped by "Start over"; any change makes the detector forget what it heard. */
    val restarts: Int = 0,
) {
    fun toParams() = floatArrayOf(restarts.toFloat(), memory.seconds)
}

/** A key as the engine numbers it: 0..11 = C..B major, 12..23 = C..B minor. */
data class DetectedKey(val root: Int, val minor: Boolean) {
    val label: String get() = NOTE_NAMES[root] + if (minor) " minor" else " major"

    /** The major/minor key with the same notes (A minor <-> C major). */
    val relative: DetectedKey get() = if (minor) DetectedKey((root + 3) % 12, false) else DetectedKey((root + 9) % 12, true)

    /** Pitch classes of the key's scale. */
    val notes: Set<Int> get() = (if (minor) PitchScale.MINOR else PitchScale.MAJOR).steps.map { (it + root) % 12 }.toSet()

    companion object {
        fun of(index: Int): DetectedKey? = if (index in 0 until 24) DetectedKey(index % 12, index >= 12) else null
    }
}

/** Live Key Detector readout; see fx::KeyReadout. */
class KeyReading(raw: FloatArray) {
    val key: DetectedKey? = DetectedKey.of(raw.getOrElse(0) { -1f }.toInt())
    val confidence: Float = raw.getOrElse(1) { 0f }
    val second: DetectedKey? = DetectedKey.of(raw.getOrElse(2) { -1f }.toInt())
    val heardSeconds: Float = raw.getOrElse(5) { 0f }
    val chroma: FloatArray = FloatArray(12) { raw.getOrElse(6 + it) { 0f } }

    companion object {
        const val SIZE = 18
    }
}

/** Note lengths a synced Delay can use, in beats (quarter notes). */
enum class DelayNote(val label: String, val beats: Float) {
    N32("1/32", 0.125f),
    N16("1/16", 0.25f),
    N8("1/8", 0.5f),
    N4("1/4", 1f),
    N2("1/2", 2f),
    BAR("1 bar", 4f),
}

/** Straight, dotted (x1.5, swings against the beat) or triplet (x2/3). */
enum class DelayFeel(val label: String, val factor: Float, val suffix: String) {
    STRAIGHT("Straight", 1f, ""),
    DOTTED("Dotted", 1.5f, " dotted"),
    TRIPLET("Triplet", 2f / 3f, " triplet"),
}

/** Matches fx::DelayMode in app/src/main/cpp/fx/Delay.h. */
enum class DelayMode(val label: String) {
    STEREO("Stereo"),
    PING_PONG("Ping-pong"),
    MONO("Mono"),
}

/**
 * Delay settings. Matches fx::DelayParam in app/src/main/cpp/fx/Delay.h; the synced note
 * becomes seconds here, from the project tempo, so the echoes follow tempo changes.
 */
@Serializable
data class DelaySettings(
    /** Follow the song tempo (note values) or a free time in ms. */
    val sync: Boolean = true,
    val note: DelayNote = DelayNote.N8,
    val feel: DelayFeel = DelayFeel.DOTTED,
    val ms: Float = 375f,
    /** Right side time relative to the left, -0.5..0.5 (0 = same; a little = wide). */
    val offset: Float = 0f,
    /** 0..1: how many repeats. */
    val feedback: Float = 0.35f,
    val mode: DelayMode = DelayMode.STEREO,
    /** Hz: every repeat loses lows below this. */
    val lowCut: Float = 150f,
    /** Hz: every repeat loses highs above this (darker trail). */
    val highCut: Float = 6000f,
    /** 0..1: tape saturation on the repeats. */
    val drive: Float = 0.15f,
    /** 0..1: slow tape pitch wobble. */
    val wow: Float = 0.1f,
    /** 0..1: echoes dip while the sound plays, swell in the gaps. */
    val duck: Float = 0f,
    /** 0..1: stereo width of the echoes. */
    val width: Float = 1f,
    val mix: Float = 0.25f,
) {
    /** Echo time in seconds at [bpm]. */
    fun seconds(bpm: Int): Float =
        (if (sync) note.beats * feel.factor * 60f / bpm.coerceAtLeast(1) else ms / 1000f).coerceIn(MIN_SECONDS, MAX_SECONDS)

    fun timeLabel(bpm: Int): String = if (sync) note.label + feel.suffix else "${ms.toInt()} ms"

    fun toParams(bpm: Int): FloatArray {
        val left = seconds(bpm)
        val right = (left * (1f + offset)).coerceIn(MIN_SECONDS, MAX_SECONDS)
        return floatArrayOf(left, right, feedback, mode.ordinal.toFloat(), lowCut, highCut, drive, wow, duck, width, mix)
    }

    companion object {
        const val MIN_SECONDS = 0.001f
        /** fx::Delay::kMaxSeconds. */
        const val MAX_SECONDS = 4f
    }
}

/** Starting points for the Delay, each a full setting. */
enum class DelayPreset(val label: String, val blurb: String, val settings: DelaySettings) {
    DOTTED("1/8 dotted", "The classic pop/trap vocal echo", DelaySettings()),
    SLAPBACK("Slapback", "One quick tape bounce, rockabilly and rap vocals", DelaySettings(sync = false, ms = 110f, feedback = 0.08f, mode = DelayMode.MONO, lowCut = 200f, highCut = 5000f, drive = 0.3f, wow = 0.1f, mix = 0.3f)),
    PING_PONG("Ping-pong", "Quarter-note echoes bouncing left and right", DelaySettings(note = DelayNote.N4, feel = DelayFeel.STRAIGHT, feedback = 0.4f, mode = DelayMode.PING_PONG, lowCut = 200f, highCut = 7000f, mix = 0.25f)),
    THROW("Vocal throw", "Echoes duck under the voice and bloom in the gaps", DelaySettings(note = DelayNote.N4, feel = DelayFeel.STRAIGHT, feedback = 0.45f, lowCut = 300f, highCut = 5500f, drive = 0.2f, duck = 0.7f, mix = 0.35f)),
    DUB("Dub echo", "Long dark repeats that saturate as they build", DelaySettings(note = DelayNote.N4, feel = DelayFeel.DOTTED, feedback = 0.68f, lowCut = 300f, highCut = 2500f, drive = 0.55f, wow = 0.3f, mix = 0.35f)),
    WIDE("Wide double", "Short offset echoes that widen a mono sound", DelaySettings(sync = false, ms = 18f, offset = 0.45f, feedback = 0f, lowCut = 150f, highCut = 9000f, drive = 0f, wow = 0.25f, mix = 0.3f)),
}

/** Reverb settings. Matches fx::ReverbParam in app/src/main/cpp/fx/Reverb.h. */
@Serializable
data class ReverbSettings(
    /** ms before the room answers. */
    val predelay: Float = 20f,
    /** 0..1 room size. */
    val size: Float = 0.5f,
    /** s, RT60 of the mids. */
    val decay: Float = 1.8f,
    /** Hz above which the tail fades faster. */
    val damping: Float = 6000f,
    /** Bass decay relative to the mids, 0.5..2. */
    val bass: Float = 1f,
    /** 0..1: separate echoes to smooth wash. */
    val diffusion: Float = 0.8f,
    /** 0..1: early reflections level. */
    val early: Float = 0.5f,
    /** 0..1: slow movement in the tail. */
    val mod: Float = 0.3f,
    val lowCut: Float = 200f,
    val highCut: Float = 9000f,
    /** 0..1.5 */
    val width: Float = 1f,
    val mix: Float = 0.2f,
) {
    fun toParams() = floatArrayOf(predelay, size, decay, damping, bass, diffusion, early, mod, lowCut, highCut, width, mix)
}

/** Starting points for the Reverb, each a full setting. */
enum class ReverbPreset(val label: String, val blurb: String, val settings: ReverbSettings) {
    ROOM("Room", "A natural small room: close, short, real", ReverbSettings(predelay = 5f, size = 0.3f, decay = 0.7f, damping = 7000f, diffusion = 0.7f, early = 0.8f, mod = 0.2f, lowCut = 150f, highCut = 10000f, mix = 0.2f)),
    PLATE("Vocal plate", "Bright, smooth and dense; sits behind a voice", ReverbSettings(predelay = 25f, size = 0.45f, decay = 1.6f, damping = 9000f, bass = 0.8f, diffusion = 0.95f, early = 0.2f, mod = 0.4f, lowCut = 250f, highCut = 11000f, mix = 0.2f)),
    HALL("Hall", "A big concert hall with a warm tail", ReverbSettings(predelay = 30f, size = 0.8f, decay = 2.8f, damping = 5000f, bass = 1.3f, diffusion = 0.85f, early = 0.4f, mod = 0.35f, lowCut = 150f, highCut = 8000f, width = 1.1f, mix = 0.22f)),
    DRUMS("Drum room", "Short punchy ambience for kicks and snares", ReverbSettings(predelay = 0f, size = 0.25f, decay = 0.5f, damping = 6000f, bass = 0.7f, diffusion = 0.6f, early = 1f, mod = 0.1f, lowCut = 120f, highCut = 9000f, mix = 0.18f)),
    AMBIENT("Big ambient", "Huge, slow, wide wash for pads and fx", ReverbSettings(predelay = 60f, size = 1f, decay = 8f, damping = 4000f, bass = 1.4f, diffusion = 1f, early = 0.3f, mod = 0.6f, lowCut = 200f, highCut = 7000f, width = 1.3f, mix = 0.35f)),
    GLUE("Mix glue", "A touch of shared space for the whole master", ReverbSettings(predelay = 10f, size = 0.4f, decay = 1f, damping = 6000f, bass = 0.8f, diffusion = 0.9f, early = 0.5f, mod = 0.3f, lowCut = 300f, highCut = 8000f, mix = 0.08f)),
}

@Serializable
data class Effect(
    val id: Long,
    val type: EffectType,
    val bypass: Boolean = false,
    val eq: EqSettings? = null,
    val pitch: PitchSettings? = null,
    val clip: ClipSettings? = null,
    val key: KeySettings? = null,
    val delay: DelaySettings? = null,
    val reverb: ReverbSettings? = null,
    val tape: TapeSettings? = null,
    val console: ConsoleSettings? = null,
    val comp: CompSettings? = null,
) {
    fun params(project: Project): FloatArray = when (type) {
        EffectType.EQ -> (eq ?: EqSettings.flat()).toParams()
        EffectType.PITCH -> (pitch ?: PitchSettings()).toParams(project)
        EffectType.CLIP -> (clip ?: ClipSettings()).toParams()
        EffectType.KEY -> (key ?: KeySettings()).toParams()
        EffectType.DELAY -> (delay ?: DelaySettings()).toParams(project.bpm)
        EffectType.REVERB -> (reverb ?: ReverbSettings()).toParams()
        EffectType.TAPE -> (tape ?: TapeSettings()).toParams()
        EffectType.CONSOLE -> (console ?: ConsoleSettings()).toParams()
        EffectType.COMP -> (comp ?: CompSettings()).toParams()
    }
}

/** A mixer track: channels and recordings routed here run through its effects into the master. */
@Serializable
data class MixerTrack(
    val id: Long,
    val name: String,
    val volume: Float = 1f,
    val pan: Float = 0f,
    val mute: Boolean = false,
    val effects: List<Effect> = emptyList(),
) {
    companion object {
        fun vocals() = MixerTrack(
            id = VOCALS_TRACK_ID,
            name = "Vocals",
            effects = listOf(
                Effect(1, EffectType.PITCH, pitch = PitchSettings()),
                Effect(2, EffectType.EQ, eq = EqSettings.vocalDefault()),
            ),
        )
    }
}
