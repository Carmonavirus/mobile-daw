#include "Compressor.h"

#include <algorithm>
#include <cmath>

#include "Denormal.h"

namespace daw::fx {

namespace {
constexpr float kDbToLn = 0.11512925465f;  // ln(10) / 20
constexpr float kFloorDb = -120.0f;
constexpr float kHoldSeconds = 0.005f;  // peak hold before release (covers tones down to ~200 Hz)

float scTarget(float hz) { return hz < 20.0f ? 10.0f : std::clamp(hz, 20.0f, 500.0f); }
}  // namespace

void Compressor::prepare(float sampleRate) {
    if (sampleRate == sampleRate_ && threshold_.k > 0.0f) return;
    sampleRate_ = sampleRate;
    threshold_.setTime(0.010f, sampleRate);
    slope_.setTime(0.010f, sampleRate);
    knee_.setTime(0.010f, sampleRate);
    makeup_.setTime(0.005f, sampleRate);
    auto_.setTime(0.005f, sampleRate);
    mix_.setTime(0.005f, sampleRate);
    rmsBlend_.setTime(0.010f, sampleRate);
    scL_.set(scHz_, sampleRate);
    scR_.set(scHz_, sampleRate);
}

void Compressor::reset() {
    primed_ = false;
    scL_.clear();
    scR_.clear();
    ms_ = y1_ = yL_ = 0.0f;
    holdLeft_ = 0;
    grDb_.store(0.0f, std::memory_order_relaxed);
    inDb_.store(kFloorDb, std::memory_order_relaxed);
}

float Compressor::gainComputer(float x, float threshold, float slope, float knee) {
    // slope = 1/ratio - 1 (0 at 1:1, -0.95 at 20:1). Soft knee: quadratic from T - W/2 to T + W/2.
    const float over = x - threshold;
    if (knee > 0.0f && 2.0f * std::fabs(over) <= knee) {
        const float d = over + 0.5f * knee;
        return slope * d * d / (2.0f * knee);
    }
    return over > 0.0f ? slope * over : 0.0f;
}

void Compressor::process(float* left, float* right, int frames, const float* params) {
    const float threshold = std::clamp(params[kCompThreshold], -60.0f, 0.0f);
    const float ratio = std::clamp(params[kCompRatio], 1.0f, 20.0f);
    const float slope = 1.0f / ratio - 1.0f;
    const float attackMs = std::clamp(params[kCompAttack], 0.1f, 100.0f);
    const float releaseMs = std::clamp(params[kCompRelease], 10.0f, 1000.0f);
    const float knee = std::clamp(params[kCompKnee], 0.0f, 24.0f);
    const float makeup = std::clamp(params[kCompMakeup], 0.0f, 24.0f);
    const float autoOn = params[kCompAuto] >= 0.5f ? 1.0f : 0.0f;
    const float mix = std::clamp(params[kCompMix], 0.0f, 1.0f);
    const float rms = params[kCompDetector] >= 0.5f ? 1.0f : 0.0f;
    const float scHz = scTarget(std::isfinite(params[kCompScHpf]) ? params[kCompScHpf] : 0.0f);

    if (!primed_) {
        primed_ = true;
        threshold_.value = threshold;
        slope_.value = slope;
        knee_.value = knee;
        makeup_.value = makeup;
        auto_.value = autoOn;
        mix_.value = mix;
        rmsBlend_.value = rms;
        scHz_ = scHz;
        scL_.set(scHz_, sampleRate_);
        scR_.set(scHz_, sampleRate_);
    }
    // The sidechain cutoff glides per block in octaves (~20 ms); it only steers the detector.
    if (scHz_ != scHz) {
        const float k = 1.0f - std::exp(-static_cast<float>(frames) / (0.020f * sampleRate_));
        scHz_ *= std::pow(scHz / scHz_, k);
        if (std::fabs(scHz_ / scHz - 1.0f) < 1e-3f) scHz_ = scHz;
        scL_.set(scHz_, sampleRate_);
        scR_.set(scHz_, sampleRate_);
    }

    const float aA = std::exp(-1.0f / (attackMs * 0.001f * sampleRate_));
    const float aR = std::exp(-1.0f / (releaseMs * 0.001f * sampleRate_));
    const int holdN = static_cast<int>(kHoldSeconds * sampleRate_);
    const float kRms = 1.0f - std::exp(-1.0f / (0.010f * sampleRate_));

    float grMax = 0.0f;
    float inMax = kFloorDb;
    for (int i = 0; i < frames; ++i) {
        const float l = left[i];
        const float r = right[i];
        const float t = threshold_.step(threshold);
        const float s = slope_.step(slope);
        const float w = knee_.step(knee);
        const float mk = makeup_.step(makeup);
        const float au = auto_.step(autoOn);
        const float m = mix_.step(mix);
        const float rb = rmsBlend_.step(rms);

        // Detector: linked stereo, through the sidechain low cut.
        const float hl = scL_.highPass(l);
        const float hr = scR_.highPass(r);
        const float peak = std::max(std::fabs(hl), std::fabs(hr));
        ms_ += (0.5f * (hl * hl + hr * hr) - ms_) * kRms;
        float level = 20.0f * std::log10(std::max(peak, 1e-6f));
        if (rb > 0.0f) {
            const float rmsDb = 10.0f * std::log10(std::max(ms_, 1e-12f));
            level += (rmsDb - level) * rb;
        }
        inMax = std::max(inMax, level);

        // Gain reduction (positive dB) through a smooth decoupled peak detector: release on
        // the inner stage, attack on the outer, so it neither pumps nor lags on a new peak.
        // The inner stage holds each peak for a few ms before releasing, so the gain doesn't
        // ripple between the peaks of a steady tone (that ripple is audible as distortion).
        const float c = -gainComputer(level, t, s, w);
        if (c >= y1_) {
            y1_ = c;
            holdLeft_ = holdN;
        } else if (holdLeft_ > 0) {
            --holdLeft_;
        } else {
            y1_ = aR * y1_ + (1.0f - aR) * c;
        }
        yL_ = aA * yL_ + (1.0f - aA) * y1_;
        grMax = std::max(grMax, yL_);

        float gainDb = mk - yL_;
        if (au > 0.0f) gainDb -= au * 0.5f * gainComputer(0.0f, t, s, w);
        const float g = gainDb == 0.0f ? 1.0f : std::exp(gainDb * kDbToLn);
        if (m >= 1.0f) {
            left[i] = l * g;
            right[i] = r * g;
        } else {
            const float wet = m * g + (1.0f - m);
            left[i] = l * wet;
            right[i] = r * wet;
        }
    }
    flushDenormal(ms_);
    flushDenormal(y1_);
    flushDenormal(yL_);
    scL_.flush();
    scR_.flush();
    grDb_.store(grMax, std::memory_order_relaxed);
    inDb_.store(inMax, std::memory_order_relaxed);
}

}  // namespace daw::fx
