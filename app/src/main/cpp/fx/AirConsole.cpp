// Port of Airwindows Channel9 (c) 2016 airwindows / Chris Johnson, MIT licence.
// See AirConsole.h for what was changed and why. Comments marked "AW:" are the original's.
#include "AirConsole.h"

#include <algorithm>
#include <cmath>

#include "Denormal.h"

namespace daw::fx {

namespace {
constexpr double kPi = 3.14159265358979323846;

struct Desk {
    double iirAmount, threshold, cutoff;
};
// AW: the five console voicings, in the original's order.
constexpr Desk kDesks[kConsoleTypes] = {
    {0.005832, 0.33362176, 28811.0},
    {0.004096, 0.59969536, 27216.0},
    {0.004913, 0.84934656, 23011.0},
    {0.009216, 0.149, 18544.0},
    {0.011449, 0.092, 19748.0},
};

inline double df1(double x, const double* c, double* s) {
    double y = c[0] * x + c[1] * s[0] + c[2] * s[1] - c[3] * s[2] - c[4] * s[3];
    if (std::fabs(y) < 1.18e-37) y = 0.0;
    s[1] = s[0];
    s[0] = x;
    s[3] = s[2];
    s[2] = y;
    return y;
}
}  // namespace

void AirConsole::prepare(float sampleRate) {
    if (sampleRate == sampleRate_) return;
    sampleRate_ = sampleRate;
    overallscale_ = static_cast<double>(sampleRate) * kFactor / 44100.0;
    designedCutoff_ = -1;
    primed_ = false;
}

void AirConsole::reset() {
    os_.reset();
    side_[0] = Side{};
    side_[1] = Side{};
    flip_ = false;
    primed_ = false;
    designedCutoff_ = -1;
}

void AirConsole::design(double cutoff) {
    designedCutoff_ = cutoff;
    const double osRate = static_cast<double>(sampleRate_) * kFactor;
    const double f = std::min(cutoff / osRate, 0.49);
    // AW: two low-passes with golden-ratio Qs, one before the console and one after.
    auto lowpass = [f](double q, double* c) {
        const double K = std::tan(kPi * f);
        const double norm = 1.0 / (1.0 + K / q + K * K);
        c[0] = K * K * norm;
        c[1] = 2.0 * c[0];
        c[2] = c[0];
        c[3] = 2.0 * (K * K - 1.0) * norm;
        c[4] = (1.0 - K / q + K * K) * norm;
    };
    lowpass(1.618033988749894848204586, coA_);
    lowpass(0.618033988749894848204586, coB_);
}

double AirConsole::run(Side& s, double x) {
    x = df1(x, coA_, s.lpA);

    const double dielectricScale = std::fabs(2.0 - ((x + nonLin_) / nonLin_));
    double& iir = flip_ ? s.iirA : s.iirB;
    iir = (iir * (1.0 - (localIir_ * dielectricScale))) + (x * localIir_ * dielectricScale);
    x = x - iir;  // AW: highpass section
    const double dry = x;

    x = std::clamp(x, -1.0, 1.0);
    const double phat = std::sin(x * 1.57079633);
    x *= 1.2533141373155;
    // AW: clip to 1.2533141373155 to reach maximum output, or 1.57079633 for pure sine 'phat' version
    const double ax = std::fabs(x);
    const double dist = ax == 0.0 ? 0.0 : std::sin(x * ax) / ax;
    x = dist;  // AW: purest form is full Spiral
    if (density_ < 1.0) x = (dry * (1 - density_)) + (dist * density_);  // AW: fade Spiral aspect
    if (phattity_ > 0.0) x = (x * (1 - phattity_)) + (phat * phattity_);  // AW: apply original Density on top

    double clamp = (s.lastB - s.lastC) * 0.381966011250105;
    clamp -= (s.lastA - s.lastB) * 0.6180339887498948482045;
    clamp += x - s.lastA;  // AW: regular slew clamping added
    s.lastC = s.lastB;
    s.lastB = s.lastA;
    s.lastA = x;
    if (clamp > localThreshold_) x = s.lastB + localThreshold_;
    if (-clamp > localThreshold_) x = s.lastB - localThreshold_;
    s.lastA = (s.lastA * 0.381966011250105) + (x * 0.6180339887498948482045);
    // AW: split the difference between raw and smoothed for buffer

    x *= output_;
    return df1(x, coB_, s.lpB);
}

void AirConsole::process(float* left, float* right, int frames, const float* params) {
    if (sampleRate_ <= 0.0f) prepare(48000.0f);
    const int type = std::clamp(static_cast<int>(std::lround(params[kConsoleType])), 0, kConsoleTypes - 1);
    const Desk& desk = kDesks[type];
    const float drive = std::clamp(params[kConsoleDrive], 0.0f, 1.0f);
    const float output = std::clamp(params[kConsoleOutput], 0.0f, 1.0f);
    if (!primed_) {
        iirAmount_ = desk.iirAmount;
        threshold_ = desk.threshold;
        cutoff_ = desk.cutoff;
        drive_ = drive;
        output_ = output;
        primed_ = true;
    }
    const float k = 1.0f - std::exp(-1.0f / (0.01f * sampleRate_));       // knobs, ~10 ms
    const double kd = 1.0 - std::exp(-1.0 / (0.02 * sampleRate_));        // desk change, ~20 ms
    auto glide = [](auto& v, auto target, auto kk) {
        v += (target - v) * kk;
        if (std::fabs(target - v) < 1e-7 * (1.0 + std::fabs(target))) v = target;
    };
    float up[2][kFactor];
    for (int i = 0; i < frames; ++i) {
        glide(drive_, drive, k);
        glide(output_, output, k);
        glide(iirAmount_, desk.iirAmount, kd);
        glide(threshold_, desk.threshold, kd);
        glide(cutoff_, desk.cutoff, kd);
        // Low-pass corners are redesigned on a 16-sample grid while a desk change glides.
        if (cutoff_ != designedCutoff_ && (designedCutoff_ < 0 || ++gridCount_ >= 16 || cutoff_ == desk.cutoff)) {
            gridCount_ = 0;
            design(cutoff_);
        }
        localIir_ = iirAmount_ / overallscale_;
        // AW: "we've learned not to try and adjust threshold for sample rate" - but at 8x
        // every slope is 8 times less steep per sample, so scale the limit to keep the sound.
        localThreshold_ = threshold_ / kFactor;
        const double d2 = static_cast<double>(drive_) * 2.0;  // AW: 0-2
        density_ = std::min(d2, 1.0);  // AW: max out at full wet for Spiral aspect
        phattity_ = std::max(d2 - 1.0, 0.0);
        nonLin_ = 5.0 - density_;  // AW: number is smaller for more intense, larger for more subtle

        os_.up(0, left[i], up[0]);
        os_.up(1, right[i], up[1]);
        for (int p = 0; p < kFactor; ++p) {
            up[0][p] = static_cast<float>(run(side_[0], up[0][p]));
            up[1][p] = static_cast<float>(run(side_[1], up[1][p]));
            flip_ = !flip_;
        }
        // A decaying tail through the down-sampling filter can land in float's subnormal range.
        const float l = os_.down(0, up[0]), r = os_.down(1, up[1]);
        left[i] = std::fabs(l) < 1e-30f ? 0.0f : l;
        right[i] = std::fabs(r) < 1e-30f ? 0.0f : r;
    }
    for (Side& s : side_) {
        flushDenormal(s.iirA);
        flushDenormal(s.iirB);
        flushDenormal(s.lastA);
        flushDenormal(s.lastB);
        flushDenormal(s.lastC);
        for (double& v : s.lpA) flushDenormal(v);
        for (double& v : s.lpB) flushDenormal(v);
    }
}

}  // namespace daw::fx
