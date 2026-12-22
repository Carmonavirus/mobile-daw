package com.mobiledaw.model

import kotlinx.serialization.Serializable

/**
 * A channel's own Macro (Plaits) sound, edited with the Plaits synth screen. Null on the channel
 * means "play the preset in [Channel.variant] as it is". Matches daw::MacroPatch
 * (app/src/main/cpp/MacroVoice.h), sent as kMacroPatchSize floats in this order.
 */
@Serializable
data class PlaitsPatch(
    /** Index into [PlaitsModel] (the C++ Model enum order). */
    val model: Int = PlaitsModel.VIRTUAL_ANALOG.ordinal,
    val harmonics: Float = 0.5f,
    val timbre: Float = 0.5f,
    val morph: Float = 0.5f,
    /** How long the sound rings after the note (models that don't decay by themselves). */
    val decay: Float = 0.5f,
    /** Low-pass gate colour: 0 dark, 1 bright and open. */
    val colour: Float = 0.5f,
    /** Play the model's second output (each model has a variation there). */
    val aux: Boolean = false,
    /** Output level, 0..4 (1 = as the model comes). */
    val level: Float = 1f,
) {
    val engine: PlaitsModel get() = PlaitsModel.entries.getOrElse(model) { PlaitsModel.VIRTUAL_ANALOG }

    fun toArray(): FloatArray = floatArrayOf(model.toFloat(), harmonics, timbre, morph, decay, colour, if (aux) 1f else 0f, level)

    companion object {
        const val SIZE = 8

        fun fromArray(v: FloatArray): PlaitsPatch? = if (v.size < SIZE) null else PlaitsPatch(
            v[0].toInt().coerceIn(0, PlaitsModel.entries.size - 1), v[1], v[2], v[3], v[4], v[5], v[6] > 0.5f, v[7],
        )
    }
}

/**
 * Plaits' synthesis models in the engine's order (MacroVoice.cpp, enum Model): never reorder,
 * the index is saved in projects. Each names what its three macro knobs do, from the Plaits manual.
 * [selfDecaying] models (strings, mallets, drums) ring out by themselves, so Decay/Colour don't apply.
 */
enum class PlaitsModel(
    val label: String,
    val group: String,
    val harmonics: String,
    val timbre: String,
    val morph: String,
    val aux: String,
    val selfDecaying: Boolean = false,
) {
    VA_FILTER("Filtered analog", "Synth", "Filter character", "Cutoff", "Waveform", "Low-pass vs. high-pass out"),
    PHASE_DISTORTION("Phase distortion", "Synth", "Distortion pitch", "Distortion amount", "Asymmetry", "Synced version"),
    WAVE_TERRAIN("Wave terrain", "Synth", "Terrain", "Path size", "Path offset", "Second terrain reading"),
    STRING_MACHINE("String machine", "Pads", "Chord", "Chorus and filter", "Registration", "Raw, no chorus"),
    CHIPTUNE("Chiptune", "Synth", "Chord", "Arpeggio", "Pulse width", "Triangle bass"),
    VIRTUAL_ANALOG("Virtual analog", "Synth", "Detune", "Pulse width", "Saw shape", "Hard-synced version"),
    WAVESHAPING("Waveshaping", "Synth", "Shaper waveform", "Fold amount", "Asymmetry", "Another shaper"),
    FM("2-op FM", "Synth", "Ratio", "FM amount", "Feedback", "Sub-oscillator"),
    FORMANT("Formant / grain", "Synth", "Formant ratio", "Formant", "Width and shape", "Filtered waveform"),
    ADDITIVE("Additive", "Keys", "Bumps", "Loudest harmonic", "Bump shape", "Organ-like drawbars"),
    WAVETABLE("Wavetable", "Synth", "Bank", "Row", "Column", "Lo-fi 5-bit"),
    CHORDS("Chords", "Pads", "Chord type", "Inversion", "Waveform", "Root note only"),
    SWARM("Swarm", "Textures", "Pitch spread", "Grain density", "Grain length", "Sub-oscillator"),
    NOISE("Filtered noise", "Textures", "LP / BP / HP", "Clock", "Resonance", "Two band-passes"),
    PARTICLES("Particles", "Textures", "Pitch spread", "Density", "Filter / reverb", "Raw dust"),
    STRING("Plucked string", "Physical", "Inharmonicity", "Brightness", "Decay", "Raw excitation", selfDecaying = true),
    MODAL("Mallet / bell", "Physical", "Material", "Mallet", "Decay", "Raw excitation", selfDecaying = true),
    BASS_DRUM("Bass drum", "Drums", "Punch", "Tone", "Decay", "808-style", selfDecaying = true),
    SNARE("Snare drum", "Drums", "Body vs. snares", "Tone", "Decay", "Synthetic snare", selfDecaying = true),
    HI_HAT("Hi-hat", "Drums", "Metal vs. noise", "Brightness", "Decay", "Ring-modulated", selfDecaying = true),
}
