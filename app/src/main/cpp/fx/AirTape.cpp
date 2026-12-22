// Port of Airwindows ToTape6 (c) 2016 airwindows / Chris Johnson, MIT licence.
// See AirTape.h for what was changed and why. Comments marked "AW:" are the original's.
#include "AirTape.h"

#include <algorithm>
#include <cmath>

#include "Denormal.h"

namespace daw::fx {

namespace {
constexpr double kPi = 3.14159265358979323846;
float dbToGain(float db) { return std::pow(10.0f, db / 20.0f); }

// AW: "interleaved biquad", run through sin() / asin() so it saturates gently.
inline double runBiquad(double x, const double* c, double* s) {
    // c = {b0, b1, b2, a1, a2} transposed direct form II.
    const double y = x * c[0] + s[0];
    s[0] = x * c[1] - y * c[3] + s[1];
    s[1] = x * c[2] - y * c[4];
    return y;
}
}  // namespace

void AirTape::prepare(float sampleRate) {
    if (sampleRate == sampleRate_) return;
    sampleRate_ = sampleRate;
    // ToTape6 scales its time constants against 44.1 kHz; here the curve runs oversampled.
    overallscale_ = static_cast<double>(sampleRate) * kFactor / 44100.0;
    design();
    primed_ = false;
}

void AirTape::design() {
    // AW: [0] is frequency, [1] is resonance. Band-passes: head bump and the saturating stage.
    auto bandpass = [](double freq, double reso) {
        Biquad b;
        const double K = std::tan(kPi * freq);
        const double norm = 1.0 / (1.0 + K / reso + K * K);
        b.b0 = K / reso * norm;
        b.b1 = 0.0;
        b.b2 = -b.b0;
        b.a1 = 2.0 * (K * K - 1.0) * norm;
        b.a2 = (1.0 - K / reso + K * K) * norm;
        return b;
    };
    bump_ = bandpass(0.007 / overallscale_, 0.0009);
    sat_ = bandpass(0.032 / overallscale_, 0.0007);
    headBumpFreq_ = 0.12 / overallscale_;
    leak_ = std::exp(-1.0 / (0.03 * sampleRate_ * kFactor));
}

void AirTape::reset() {
    os_.reset();
    side_[0] = Side{};
    side_[1] = Side{};
    gcount_ = 0;
    rateof_ = 0.5;
    sweep_ = kPi;
    nextmax_ = 0.5;
    flip_ = false;
    rng_ = 0x9E3779B9u;
    primed_ = false;
}

// One oversampled stereo sample. io = {L, R} in and out; dry = the same input before the tape.
void AirTape::tick(double* io, double dryL, double dryR) {
    const double refclip = 0.99;
    const double softness = 0.618033988749894848204586;
    // A fresh random number every sample, as the original's dither generator gave it.
    rng_ ^= rng_ << 13;
    rng_ ^= rng_ >> 17;
    rng_ ^= rng_ << 5;
    const double flutterrandy = static_cast<double>(rng_) / 4294967295.0;

    double in[2] = {io[0], io[1]};
    if (inputgain_ < 1.0) {
        in[0] *= inputgain_;
        in[1] *= inputgain_;
    }  // AW: gain cut before plugin

    gcount_ = (gcount_ - 1) & (kRing - 1);
    side_[0].d[static_cast<size_t>(gcount_)] = in[0];
    side_[1].d[static_cast<size_t>(gcount_)] = in[1];
    if (depth_ != 0.0) {
        // AW: a random flutter, messing with the pitch before tape effects go on.
        const double offset = depth_ + (depth_ * rateof_ * rateof_ * std::sin(sweep_));
        const double fl = std::floor(offset);
        const double frac = offset - fl;
        const int count = gcount_ + static_cast<int>(fl);
        for (int c = 0; c < 2; ++c) {
            const auto& d = side_[c].d;
            in[c] = d[static_cast<size_t>(count & (kRing - 1))] * (1.0 - frac) +
                    d[static_cast<size_t>((count + 1) & (kRing - 1))] * frac;
        }
        rateof_ = (rateof_ * (1.0 - fluttertrim_)) + (nextmax_ * fluttertrim_);
        sweep_ += rateof_ * fluttertrim_;
        if (sweep_ >= (kPi * 2.0)) {
            sweep_ -= kPi;
            nextmax_ = 0.24 + (flutterrandy * 0.74);
        }
    }

    const double bump[5] = {bump_.b0, bump_.b1, bump_.b2, bump_.a1, bump_.a2};
    const double sat[5] = {sat_.b0, sat_.b1, sat_.b2, sat_.a1, sat_.a2};
    for (int c = 0; c < 2; ++c) {
        Side& s = side_[c];
        double x = in[c];
        const double vibDry = x;
        double highs;
        double& roller = flip_ ? s.midRollerA : s.midRollerB;
        double& head = flip_ ? s.headBumpA : s.headBumpB;
        // The curves run in float (sinf/asinf...): the same sound, far cheaper; state stays double.
        roller = (roller * (1.0 - rollAmount_)) + (x * rollAmount_);
        highs = x - roller;

        head += (x * 0.05);
        head -= (head * head * head * headBumpFreq_);
        head = std::sin(static_cast<float>(head));
        head = runBiquad(head, bump, flip_ ? s.bqA : s.bqB);
        head = std::asin(static_cast<float>(std::clamp(head, -1.0, 1.0)));

        x = std::sin(static_cast<float>(x));
        x = runBiquad(x, sat, flip_ ? s.bqC : s.bqD);
        x = std::asin(static_cast<float>(std::clamp(x, -1.0, 1.0)));

        const double ground = vibDry - x;  // AW: set up UnBox on fluttered audio
        if (inputgain_ > 1.0) x *= inputgain_;

        double applySoften = std::min(std::fabs(highs) * 1.57079633, 1.57079633);
        applySoften = 1.0 - std::cos(static_cast<float>(applySoften));
        if (highs > 0) x -= applySoften;
        if (highs < 0) x += applySoften;  // AW: apply Soften depending on polarity

        const double suppress = (1.0 - std::fabs(x)) * 0.00013;
        for (double* h : {&s.headBumpA, &s.headBumpB}) {
            if (*h > suppress) *h -= suppress;
            if (*h < -suppress) *h += suppress;
        }  // AW: restrain resonant quality of head bump algorithm
        // Ours: the restraint above stops short of zero, so after the music the bump can sit at
        // about -90 dBFS for a long time. A slow leak (time constant ~30 ms, a corner near 5 Hz)
        // lets it die away without touching the sound.
        s.headBumpA *= leak_;
        s.headBumpB *= leak_;

        x += ((s.headBumpA + s.headBumpB) * headBumpControl_);  // AW: apply Fatten.

        x = std::clamp(x, -1.0, 1.0);
        const double mojo = std::sqrt(std::sqrt(std::fabs(x)));  // |x|^0.25
        if (mojo > 0.0) x = (std::sin(static_cast<float>(x * mojo * kPi * 0.5)) / mojo);
        // AW: mojo is the one that flattens WAAAAY out very softly before wavefolding

        x += ground;  // AW: apply UnBox processing
        x *= outputgain_;

        // AW: ADClip
        double& last = s.lastSample;
        if (last >= refclip) last = x < refclip ? (refclip * softness) + (x * (1.0 - softness)) : refclip;
        if (last <= -refclip) last = x > -refclip ? (-refclip * softness) + (x * (1.0 - softness)) : -refclip;
        if (x > refclip) x = last < refclip ? (refclip * softness) + (last * (1.0 - softness)) : refclip;
        if (x < -refclip) x = last > -refclip ? (-refclip * softness) + (last * (1.0 - softness)) : -refclip;
        last = x;
        x = std::clamp(x, -refclip, refclip);  // AW: final iron bar

        const double dry = c == 0 ? dryL : dryR;
        io[c] = (x * wet_) + (dry * (1.0 - wet_));
    }
    flip_ = !flip_;
}

void AirTape::process(float* left, float* right, int frames, const float* params) {
    if (sampleRate_ <= 0.0f) prepare(48000.0f);
    const float gIn = dbToGain(std::clamp(params[kTapeInput], -12.0f, 12.0f));
    const float soften = std::clamp(params[kTapeSoften], 0.0f, 1.0f);
    const float bump = std::clamp(params[kTapeBump], 0.0f, 1.0f);
    const float flutter = std::clamp(params[kTapeFlutter], 0.0f, 1.0f);
    const float gOut = dbToGain(std::clamp(params[kTapeOutput], -12.0f, 12.0f));
    const float mix = std::clamp(params[kTapeMix], 0.0f, 1.0f);
    if (!primed_) {
        gIn_ = gIn, soften_ = soften, bump_k_ = bump, flutter_ = flutter, gOut_ = gOut, mix_ = mix;
        primed_ = true;
    }
    const float k = 1.0f - std::exp(-1.0f / (0.01f * sampleRate_));  // ~10 ms glide
    auto glide = [k](float& v, float target) {
        v += (target - v) * k;
        if (std::fabs(target - v) < 1e-6f) v = target;
    };
    float up[2][kFactor];
    for (int i = 0; i < frames; ++i) {
        glide(gIn_, gIn);
        glide(soften_, soften);
        glide(bump_k_, bump);
        glide(flutter_, flutter);
        glide(gOut_, gOut);
        glide(mix_, mix);
        inputgain_ = gIn_;
        rollAmount_ = (1.0 - (static_cast<double>(soften_) * soften_ * 0.45)) / overallscale_;
        headBumpControl_ = bump_k_ * 0.25 * inputgain_;
        const double f2 = static_cast<double>(flutter_) * flutter_;
        depth_ = f2 * overallscale_ * 70.0;
        fluttertrim_ = (0.0024 * f2) / overallscale_;
        outputgain_ = gOut_;
        wet_ = mix_;

        os_.up(0, left[i], up[0]);
        os_.up(1, right[i], up[1]);
        for (int p = 0; p < kFactor; ++p) {
            double io[2] = {up[0][p], up[1][p]};
            tick(io, up[0][p], up[1][p]);
            up[0][p] = static_cast<float>(io[0]);
            up[1][p] = static_cast<float>(io[1]);
        }
        // A decaying tail through the down-sampling filter can land in float's subnormal range.
        const float l = os_.down(0, up[0]), r = os_.down(1, up[1]);
        left[i] = std::fabs(l) < 1e-30f ? 0.0f : l;
        right[i] = std::fabs(r) < 1e-30f ? 0.0f : r;
    }
    for (Side& s : side_) {
        flushDenormal(s.midRollerA);
        flushDenormal(s.midRollerB);
        flushDenormal(s.headBumpA);
        flushDenormal(s.headBumpB);
        for (double* st : {s.bqA, s.bqB, s.bqC, s.bqD}) {
            flushDenormal(st[0]);
            flushDenormal(st[1]);
        }
        flushDenormal(s.lastSample);
    }
}

}  // namespace daw::fx
