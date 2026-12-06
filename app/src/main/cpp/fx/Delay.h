// Delay: a tape-style echo. Each repeat goes back through the Low cut / High cut filters and
// the Drive saturation, so repeats get thinner, darker and warmer as they fade, like tape
// copies of copies. Time changes crossfade to the new spot (no clicks or pitch zips), Wow adds
// a slow tape wobble, Ducking dips the echoes while the dry sound plays and lets them swell up
// in the gaps, and three modes cover stereo, ping-pong and mono. Portable C++, no latency.
//
// The tempo-synced note values (1/4, 1/8 dotted, 1/8 triplet...) are worked out in Kotlin from
// the project BPM and arrive here as seconds.
//
// Allocates about 4 MB in the constructor (4 s per side at 96 kHz), so the mixer makes it lazily.
#pragma once

#include "SpaceDsp.h"

namespace daw::fx {

enum DelayMode : int { kDelayStereo = 0, kDelayPingPong = 1, kDelayMono = 2 };

// Parameter slots. Ranges are what process() clamps to.
enum DelayParam : int {
    kDlyTimeL = 0,     // s, 0.001..4: left (or only) echo time
    kDlyTimeR = 1,     // s, 0.001..4: right echo time (ignored in mono)
    kDlyFeedback = 2,  // 0..1: how much of each echo comes back (repeats)
    kDlyMode = 3,      // DelayMode
    kDlyLowCut = 4,    // Hz, 20..2000: high-pass on every repeat
    kDlyHighCut = 5,   // Hz, 500..20000: low-pass on every repeat
    kDlyDrive = 6,     // 0..1: tape saturation on the repeats
    kDlyWow = 7,       // 0..1: slow tape pitch wobble
    kDlyDuck = 8,      // 0..1: how far the echoes dip while the input plays
    kDlyWidth = 9,     // 0..1: stereo width of the echoes
    kDlyMix = 10,      // 0..1: dry/wet (dry stays at full level up to 0.5)
    kDlyParamCount = 11
};

class Delay {
public:
    static constexpr float kMaxSeconds = 4.0f;
    static constexpr int kGrid = 16;

    Delay();
    void prepare(float sampleRate);
    void reset();
    void process(float* left, float* right, int frames, const float* params);

    // The saturation curve used on the repeats (unity slope at 0, flat ceiling of 1 at 1.5).
    static float saturate(float x, float drive);

private:
    struct Side {
        space::Ring ring;
        float a = 0.0f, b = 0.0f;  // read heads (samples); b is the one being faded to
        float fade = 0.0f;
        bool fading = false;
        space::Svf lowCut, highCut;
        double uPrev = 0.0, xPrev = 0.0;  // saturation history (antiderivative anti-aliasing)
    };
    static float saturateAdaa(Side& s, float x, float drive);

    float sampleRate_ = 48000.0f;
    bool primed_ = false;
    int grid_ = 0;
    Side side_[2];
    double wowC_ = 1.0, wowS_ = 0.0, wowRc_ = 1.0, wowRs_ = 0.0;
    double flC_ = 1.0, flS_ = 0.0, flRc_ = 1.0, flRs_ = 0.0;
    float env_ = 0.0f;
    float attack_ = 0.0f, release_ = 0.0f, fadeStep_ = 0.0f;
    space::Glide feedback_, drive_, wow_, duck_, width_, dry_, wet_, lowHz_, highHz_;
};

}  // namespace daw::fx
