// Reverb: an algorithmic room in the style of modern studio reverbs. The sound goes through a
// pre-delay, a set of early reflections (the first echoes off nearby walls), an input
// diffuser (allpasses that smear clicks into a wash), and then an 8-line feedback delay
// network (FDN) that makes the dense tail. Each line has its own frequency-dependent decay
// (bass, mids and highs fade at different rates, like a real room) and a slow, tiny pitch
// wobble that stops the metallic ringing cheap reverbs have. Filters and width shape the
// reverb only, and Mix keeps the dry sound at full level up to 50%. Portable C++, no latency.
//
// Allocates about 1 MB in the constructor (sized for 96 kHz), so the mixer makes it lazily.
#pragma once

#include <array>

#include "SpaceDsp.h"

namespace daw::fx {

// Parameter slots. Ranges are what process() clamps to.
enum ReverbParam : int {
    kRevPredelay = 0,   // ms, 0..250: gap before the room answers (keeps the dry sound upfront)
    kRevSize = 1,       // 0..1: room size (echo spacing and how far apart the walls are)
    kRevDecay = 2,      // s, 0.2..20: RT60 of the mids (time to fall 60 dB)
    kRevDamping = 3,    // Hz, 1000..20000: highs above this die away faster (walls absorb them)
    kRevBass = 4,       // x, 0.5..2: bass decay relative to the mids (warm > 1, tight < 1)
    kRevDiffusion = 5,  // 0..1: separate echoes (0) to a smooth wash (1)
    kRevEarly = 6,      // 0..1: level of the early reflections (closeness / room character)
    kRevMod = 7,        // 0..1: slow pitch movement of the tail (0 = static, can ring)
    kRevLowCut = 8,     // Hz, 20..1000: high-pass on the reverb only (no mud)
    kRevHighCut = 9,    // Hz, 1000..20000: low-pass on the reverb only (no harsh "s")
    kRevWidth = 10,     // 0..1.5: stereo width of the reverb (0 = mono, 1 = natural)
    kRevMix = 11,       // 0..1: dry/wet (dry stays at full level up to 0.5)
    kRevParamCount = 12
};

class Reverb {
public:
    static constexpr int kLines = 8;
    static constexpr int kTaps = 6;      // early reflections per side
    static constexpr int kDiffusers = 4; // input allpasses per side
    static constexpr int kGrid = 16;     // coefficients are recomputed every 16 samples

    Reverb();
    void prepare(float sampleRate);
    void reset();
    void process(float* left, float* right, int frames, const float* params);

private:
    struct Allpass {
        space::Ring ring;
        int delay = 1;
    };
    struct Line {
        space::Ring ring;
        float length = 100.0f;  // current delay in samples (glides with Size)
        float lengthStep = 0.0f;  // per-sample ramp toward the next grid value (no steps)
        float gMid = 0.0f, gLow = 0.0f;
        float lo = 0.0f;        // bass/mid crossover state
        float damp = 0.0f;      // high-frequency damping state
        float lfoC = 1.0f, lfoS = 0.0f, rotC = 1.0f, rotS = 0.0f;  // quadrature LFO
    };

    void updateControls(const float* target);

    float sampleRate_ = 48000.0f;
    bool primed_ = false;
    bool primedGrid_ = false;
    int grid_ = 0;

    space::Ring pre_[2];
    Allpass diff_[2][kDiffusers];
    std::array<Line, kLines> lines_;
    space::Svf lowCut_[2], highCut_[2];

    // Glides. Per-sample ones (gains, pre-delay) and grid ones (everything that makes coefficients).
    space::Glide dry_, wet_, width_, early_;
    // Pre-delay changes crossfade between two read heads (a glide would bend the pitch).
    float pdA_ = 2.0f, pdB_ = 2.0f, pdFade_ = 0.0f, pdFadeStep_ = 0.0f;
    bool pdFading_ = false;
    space::Glide size_, decay_, damping_, bass_, diffusion_, mod_, lowHz_, highHz_;

    // Control values derived on the grid.
    float sizeScale_ = 1.0f;
    float apGain_ = 0.5f;
    float dampCoef_ = 0.5f, xoverCoef_ = 0.03f;
    float modDepth_ = 0.0f;  // samples
    float erTap_[2][kTaps] = {};  // early reflection times in samples (after the pre-delay)
    float erStep_[2][kTaps] = {};
    float modStep_ = 0.0f;
};

}  // namespace daw::fx
