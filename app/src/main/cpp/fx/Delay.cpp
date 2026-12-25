#include "Delay.h"

#include <algorithm>
#include <cmath>

namespace daw::fx {

namespace {
constexpr float kMaxRate = 96000.0f;
constexpr float kMaxWowMs = 2.5f;     // slow wobble depth at Wow 100% (about 15 cents)
constexpr float kFlutterShare = 0.04f;
constexpr float kWowHz = 0.6f, kFlutterHz = 5.3f;
constexpr float kFadeSeconds = 0.05f; // crossfade when the time changes
constexpr float kMaxFeedback = 0.98f; // 100% on the knob: very long, but it still dies away
}  // namespace

Delay::Delay() {
    for (auto& s : side_) s.ring.allocate(static_cast<int>((kMaxSeconds + 2.0f * kMaxWowMs * 0.001f) * kMaxRate) + 16);
    reset();
    prepare(48000.0f);
}

float Delay::saturate(float x, float drive) {
    // Off, or far below hearing (the cube would underflow into subnormals): untouched.
    if (drive <= 0.0f || std::fabs(x) < 1e-9f) return x;
    // Cubic soft clip: u - 4/27 u^3 reaches its flat top (1) at u = 1.5 with zero slope, so
    // there is no corner. Pre-gain scales with Drive and the result is scaled back, so quiet
    // repeats stay at their level and only loud ones round off.
    const float a = 1.0f + 2.0f * drive;
    const float u = std::clamp(a * x, -1.5f, 1.5f);
    const float y = (u - (4.0f / 27.0f) * u * u * u) / a;
    return x + drive * (y - x);
}

namespace {
// The curve and its antiderivative, for first-order antiderivative anti-aliasing (ADAA).
inline double curve(double u) {
    u = std::clamp(u, -1.5, 1.5);
    return u - (4.0 / 27.0) * u * u * u;
}
inline double curveIntegral(double u) {
    const double a = std::fabs(u);
    if (a <= 1.5) return 0.5 * u * u - u * u * u * u / 27.0;
    return a - 1.5 + 0.9375;  // the flat top integrates to a straight line
}
}  // namespace

// Saturation inside the loop. The curve is evaluated with ADAA: the average of the curve
// between this sample and the last (from its antiderivative), which removes most of the folded
// overtones a plain curve would make, without oversampling. That average lags half a sample,
// so only the distortion it adds (curve minus the same half-sample average of the input) is
// added to the untouched repeat: the clean part of the sound keeps its full brightness.
float Delay::saturateAdaa(Side& s, float x, float drive) {
    const double a = 1.0 + 2.0 * drive;
    const double u = a * x;
    double y = x;
    if (drive > 0.0f) {
        const double du = u - s.uPrev;
        const double f = std::fabs(du) > 1e-6 ? (curveIntegral(u) - curveIntegral(s.uPrev)) / du : curve(0.5 * (u + s.uPrev));
        const double residual = f / a - 0.5 * (x + s.xPrev);
        y = x + drive * residual;
        if (std::fabs(y) < 1e-15) y = 0.0;
    }
    s.uPrev = u;
    s.xPrev = x;
    return static_cast<float>(y);
}

void Delay::prepare(float sampleRate) {
    if (sampleRate == sampleRate_ && primed_) return;
    sampleRate_ = std::clamp(sampleRate, 8000.0f, 192000.0f);
    const float sr = sampleRate_;
    feedback_.setTime(0.02f, sr);
    drive_.setTime(0.02f, sr);
    wow_.setTime(0.05f, sr);
    duck_.setTime(0.02f, sr);
    width_.setTime(0.01f, sr);
    dry_.setTime(0.01f, sr);
    wet_.setTime(0.01f, sr);
    lowHz_.setTime(0.02f, sr);
    highHz_.setTime(0.02f, sr);
    wowRc_ = std::cos(2.0 * 3.141592653589793 * kWowHz / sr);
    wowRs_ = std::sin(2.0 * 3.141592653589793 * kWowHz / sr);
    flRc_ = std::cos(2.0 * 3.141592653589793 * kFlutterHz / sr);
    flRs_ = std::sin(2.0 * 3.141592653589793 * kFlutterHz / sr);
    attack_ = 1.0f - std::exp(-1.0f / (0.005f * sr));
    release_ = 1.0f - std::exp(-1.0f / (0.25f * sr));
    fadeStep_ = 1.0f / (kFadeSeconds * sr);
}

void Delay::reset() {
    for (auto& s : side_) {
        s.ring.clear();
        s.fading = false;
        s.fade = 0.0f;
        s.lowCut.clear();
        s.highCut.clear();
        s.uPrev = s.xPrev = 0.0;
    }
    wowC_ = flC_ = 1.0;
    wowS_ = flS_ = 0.0;
    env_ = 0.0f;
    grid_ = 0;
    primed_ = false;
}

void Delay::process(float* left, float* right, int frames, const float* params) {
    const float sr = sampleRate_;
    auto finite = [](float v, float fallback) { return std::isfinite(v) ? v : fallback; };
    const int mode = std::clamp(static_cast<int>(finite(params[kDlyMode], 0.0f)), 0, 2);
    const float maxWow = kMaxWowMs * 0.001f * sr;
    const float maxDelay = static_cast<float>(side_[0].ring.size()) - 2.0f * maxWow - 8.0f;
    auto toSamples = [&](float s) { return std::clamp(finite(s, 0.25f) * sr, 2.0f, maxDelay); };
    float target[2] = {toSamples(params[kDlyTimeL]), toSamples(params[kDlyTimeR])};
    if (mode == kDelayMono) target[1] = target[0];
    const float fb = std::clamp(finite(params[kDlyFeedback], 0.0f), 0.0f, 1.0f) * kMaxFeedback;
    const float lowT = std::log2(std::clamp(finite(params[kDlyLowCut], 20.0f), 20.0f, 2000.0f));
    const float highT = std::log2(std::clamp(finite(params[kDlyHighCut], 20000.0f), 500.0f, 20000.0f));
    const float drive = std::clamp(finite(params[kDlyDrive], 0.0f), 0.0f, 1.0f);
    const float wow = std::clamp(finite(params[kDlyWow], 0.0f), 0.0f, 1.0f);
    const float duck = std::clamp(finite(params[kDlyDuck], 0.0f), 0.0f, 1.0f);
    const float width = std::clamp(finite(params[kDlyWidth], 1.0f), 0.0f, 1.0f);
    const float mix = std::clamp(finite(params[kDlyMix], 0.0f), 0.0f, 1.0f);
    const float dryT = space::dryGain(mix), wetT = space::wetGain(mix);

    if (!primed_) {
        for (int s = 0; s < 2; ++s) side_[s].a = target[s];
        feedback_.value = fb;
        drive_.value = drive;
        wow_.value = wow;
        duck_.value = duck;
        width_.value = width;
        dry_.value = dryT;
        wet_.value = wetT;
        lowHz_.value = lowT;
        highHz_.value = highT;
        primed_ = true;
    }

    for (int n = 0; n < frames; ++n) {
        if (grid_ == 0) {
            const float lo = std::exp2(lowHz_.stepN(lowT, kGrid));
            const float hi = std::exp2(highHz_.stepN(highT, kGrid));
            for (auto& s : side_) {
                s.lowCut.set(lo, sr);
                s.highCut.set(hi, sr);
            }
            const double rw = 1.0 / std::sqrt(wowC_ * wowC_ + wowS_ * wowS_);
            wowC_ *= rw;
            wowS_ *= rw;
            const double rf = 1.0 / std::sqrt(flC_ * flC_ + flS_ * flS_);
            flC_ *= rf;
            flS_ *= rf;
        }
        grid_ = (grid_ + 1) % kGrid;

        const float g = feedback_.step(fb);
        const float dr = drive_.step(drive);
        const float wd = wow_.step(wow);
        const float dk = duck_.step(duck);
        const float wdth = width_.step(width);
        const float dry = dry_.step(dryT), wet = wet_.step(wetT);

        // Tape wobble: a slow wow plus a little flutter, the same on both sides (one tape).
        double c = wowC_ * wowRc_ - wowS_ * wowRs_;
        wowS_ = wowS_ * wowRc_ + wowC_ * wowRs_;
        wowC_ = c;
        c = flC_ * flRc_ - flS_ * flRs_;
        flS_ = flS_ * flRc_ + flC_ * flRs_;
        flC_ = c;
        const float wobble = wd * maxWow *
                             (1.0f + (1.0f - kFlutterShare) * static_cast<float>(wowS_) + kFlutterShare * static_cast<float>(flS_));

        const float xl = left[n], xr = right[n];
        float echo[2];
        for (int si = 0; si < 2; ++si) {
            Side& s = side_[si];
            if (!s.fading && std::fabs(target[si] - s.a) > 0.5f) {
                s.b = target[si];
                s.fading = true;
                s.fade = 0.0f;
            }
            float r = s.ring.read(s.a + wobble);
            if (s.fading) {
                const float rb = s.ring.read(s.b + wobble);
                const float f = s.fade * s.fade * (3.0f - 2.0f * s.fade);  // smoothstep
                r += (rb - r) * f;
                s.fade += fadeStep_;
                if (s.fade >= 1.0f) {
                    s.a = s.b;
                    s.fading = false;
                }
            }
            // Every repeat is filtered and saturated again, so the trail darkens like tape.
            r = s.highCut.low(s.lowCut.highPass(r));
            echo[si] = saturateAdaa(s, r, dr);
        }

        float inL = xl, inR = xr;
        if (mode != kDelayStereo) inL = inR = 0.5f * (xl + xr);
        if (mode == kDelayPingPong) {
            // The first echo starts on the left, then every repeat crosses to the other side.
            side_[0].ring.push(inL + g * echo[1]);
            side_[1].ring.push(g * echo[0]);
        } else {
            side_[0].ring.push(inL + g * echo[0]);
            side_[1].ring.push(inR + g * echo[1]);
        }

        // Ducking: follow the input level and dip the echoes under it.
        const float level = std::max(std::fabs(xl), std::fabs(xr));
        env_ += (level > env_ ? attack_ : release_) * (level - env_);
        const float duckGain = 1.0f / (1.0f + 8.0f * dk * std::min(env_, 2.0f));

        const float mid = 0.5f * (echo[0] + echo[1]) * duckGain;
        const float side = 0.5f * (echo[0] - echo[1]) * duckGain * wdth;
        left[n] = dry * xl + wet * (mid + side);
        right[n] = dry * xr + wet * (mid - side);
    }
    flushDenormal(env_);
    for (auto& s : side_) {
        s.lowCut.flush();
        s.highCut.flush();
    }
}

}  // namespace daw::fx
