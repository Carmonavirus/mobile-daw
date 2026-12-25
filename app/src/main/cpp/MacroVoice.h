// One polyphonic voice of the "Macro" instrument: synthesis models from Plaits (MIT, Emilie Gillet),
// driven by our own note/gate handling. See MacroVoice.cpp for which models are included.
#pragma once

#include <cstdint>
#include <memory>

namespace daw {

// The sound of a Macro note: which Plaits model, its three macro controls and the voice's
// decay / low-pass-gate colour. Presets are fixed patches; a channel can also carry its own.
// Values as floats in this order (kMacroPatchSize): model, harmonics, timbre, morph, decay,
// colour, aux (0/1: the model's second output), level.
constexpr int kMacroPatchSize = 8;
constexpr int kMacroModelCount = 20;

struct MacroPatch {
    int model = 0;
    float harmonics = 0.5f, timbre = 0.5f, morph = 0.5f, decay = 0.5f, colour = 0.5f;
    bool aux = false;
    float level = 1.0f;

    static MacroPatch fromFloats(const float* v);
    void toFloats(float* v) const;
};

class MacroVoice {
public:
    MacroVoice();
    ~MacroVoice();

    // Presets: "Name|Group|drum(0/1)|suggested pitch".
    static int presetCount();
    static const char* presetInfo(int index);
    // A preset's patch (index clamped to the table).
    static MacroPatch presetPatch(int index);

    void setSampleRate(int sampleRate);
    void start(int slot, int preset, int pitch, float velocity, int64_t gateSamples);
    void start(int slot, const MacroPatch& patch, int pitch, float velocity, int64_t gateSamples);
    // Knob moves while a note sounds: everything but the model (that needs a new note).
    void updatePatch(const MacroPatch& patch);
    void release();
    // Adds `frames` (<= 24) samples to out.
    void render(float* out, int frames);

    bool active = false;
    int slot = -1;
    int pitch = 0;
    int64_t age = 0;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace daw
