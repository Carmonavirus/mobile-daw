// Tape: a tape-machine saturation effect, ported from Airwindows ToTape6 by Chris Johnson
// (MIT licence, https://github.com/airwindows/airwindows, see THIRD_PARTY_NOTICES.md).
//
// The sound is ToTape6's own processing: flutter (a slowly wandering pitch wobble), the mid
// "roller" that splits off the highs for Soften, the head-bump resonance that fattens the low
// end, the "mojo" saturation curve, UnBox and the ADClip soft ceiling at -0.09 dBFS.
//
// What changed for this app, per docs/audio-engineering.md:
//  - it runs at 4x the host rate (Oversampler) so the curves don't fold harsh aliasing back
//    down (2x measured -43 dBc at hot input, 4x -65 dBc or better); ToTape6 scales its filters and flutter by the sample rate, so it sounds the same;
//  - the trig curves run in float (state stays double), which keeps 4x affordable;
//  - the head bump gets a slow leak (~5 Hz) so it dies away to silence after the music;
//  - every knob glides (10 ms) instead of jumping once per block;
//  - the 32-bit floating point dither and the tiny noise used against denormals are left out
//    (we flush denormals instead), so silence stays silent and both sides match exactly;
//  - flutter uses a fixed-seed random generator, so reset() really starts over;
//  - the flutter delay line is longer, so 192 kHz internal rates can't read past its end.
// Parameter values and ranges match the original plugin's knobs.
#pragma once

#include <array>
#include <cstdint>

#include "Oversampler.h"

namespace daw::fx {

// Parameter slots: 0 input (dB, -12..+12), 1 soften (0..1), 2 head bump (0..1),
// 3 flutter (0..1), 4 output (dB, -12..+12), 5 mix (0..1).
enum TapeParam : int {
    kTapeInput = 0,
    kTapeSoften = 1,
    kTapeBump = 2,
    kTapeFlutter = 3,
    kTapeOutput = 4,
    kTapeMix = 5,
    kTapeParamCount = 6,
};

class AirTape {
public:
    static constexpr int kFactor = 4;
    void prepare(float sampleRate);
    void reset();
    void process(float* left, float* right, int frames, const float* params);

private:
    static constexpr int kRing = 2048;  // flutter delay line (power of two)
    struct Biquad {
        double b0 = 0, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    };
    struct Side {
        std::array<double, kRing> d{};
        double midRollerA = 0, midRollerB = 0, headBumpA = 0, headBumpB = 0;
        double bqA[2] = {0, 0}, bqB[2] = {0, 0}, bqC[2] = {0, 0}, bqD[2] = {0, 0};
        double lastSample = 0;
    };
    void tick(double* io, double dryL, double dryR);
    void design();

    Oversampler<kFactor, 96> os_;
    Side side_[2];
    int gcount_ = 0;
    double rateof_ = 0.5, sweep_ = 3.14159265358979323846, nextmax_ = 0.5;
    bool flip_ = false;
    uint32_t rng_ = 0x9E3779B9u;
    Biquad bump_, sat_;

    // Smoothed knobs (host rate) and the values derived from them.
    float sampleRate_ = 0.0f;
    double overallscale_ = 1.0;
    double leak_ = 1.0;
    bool primed_ = false;
    float gIn_ = 1, soften_ = 0.5f, bump_k_ = 0.5f, flutter_ = 0.5f, gOut_ = 1, mix_ = 1;
    double inputgain_ = 1, rollAmount_ = 0, headBumpControl_ = 0, headBumpFreq_ = 0, depth_ = 0,
           fluttertrim_ = 0, outputgain_ = 1, wet_ = 1;
};

}  // namespace daw::fx
