// Console: analog mixing-desk colour, ported from Airwindows Channel9 by Chris Johnson
// (MIT licence, https://github.com/airwindows/airwindows, see THIRD_PARTY_NOTICES.md).
//
// Channel9's sound: a desk-style high-pass whose corner moves with the signal ("dielectric"),
// the Spiral/Density saturation that Drive fades in (past 100% the fatter Density curve takes
// over), a slew clamp that softens the fastest edges like real console electronics, and
// gentle low-passes either side. Five desk voicings set the high-pass, slew limit and
// low-pass together. We name them by their character, not by brand.
//
// What changed for this app, per docs/audio-engineering.md:
//  - it runs at 8x the host rate (Oversampler) so the curves don't fold aliasing back down
//    (the slew clamp is a hard corner: 4x still measured -55 dBc, 8x -70 dBc or better);
//    the slew clamp's limit is divided by 8 to match, so it softens the same edges in time as
//    the original does at the base rate, and the low-passes, which the original skips at 44.1 and
//    48 kHz because their corner is above Nyquist there, now run (above 18 kHz);
//  - knobs glide (10 ms) and a voicing change glides between the two desks (20 ms);
//  - no 32-bit dither or anti-denormal noise (denormals are flushed instead), so it is
//    exactly repeatable and both sides of a mono sound match.
#pragma once

#include "Oversampler.h"

namespace daw::fx {

// Parameter slots: 0 voicing (0..4), 1 drive (0..1, shown as 0..200%), 2 output (0..1 gain).
enum ConsoleParam : int { kConsoleType = 0, kConsoleDrive = 1, kConsoleOutput = 2, kConsoleParamCount = 3 };
constexpr int kConsoleTypes = 5;

class AirConsole {
public:
    static constexpr int kFactor = 8;
    void prepare(float sampleRate);
    void reset();
    void process(float* left, float* right, int frames, const float* params);

private:
    struct Side {
        double iirA = 0, iirB = 0;
        double lastA = 0, lastB = 0, lastC = 0;
        double lpA[4] = {0, 0, 0, 0};  // DF1: x1, x2, y1, y2
        double lpB[4] = {0, 0, 0, 0};
    };
    void design(double cutoff);
    double run(Side& s, double x);

    Oversampler<kFactor, 128> os_;
    Side side_[2];
    bool flip_ = false;
    float sampleRate_ = 0.0f;
    double overallscale_ = 1.0;
    bool primed_ = false;
    // Gliding desk values and knobs.
    double iirAmount_ = 0, threshold_ = 0, cutoff_ = 0, designedCutoff_ = -1;
    float drive_ = 0, output_ = 1;
    int gridCount_ = 0;
    // Per-sample derived values.
    double localIir_ = 0, localThreshold_ = 0, density_ = 0, phattity_ = 0, nonLin_ = 5;
    double coA_[5] = {}, coB_[5] = {};  // b0 b1 b2 a1 a2
};

}  // namespace daw::fx
