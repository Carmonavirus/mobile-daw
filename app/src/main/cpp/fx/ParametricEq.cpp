#include "ParametricEq.h"

#include <algorithm>
#include <cmath>

#include "Denormal.h"

namespace daw::fx {

namespace {
constexpr double kPi = 3.14159265358979323846;
}

Biquad Biquad::design(BandType type, double freq, double gainDb, double q, double sampleRate) {
    Biquad f;
    freq = std::clamp(freq, 10.0, sampleRate * 0.49);
    q = std::clamp(q, 0.1, 30.0);
    const double w0 = 2.0 * kPi * freq / sampleRate;
    const double cw = std::cos(w0);
    const double sw = std::sin(w0);
    const double alpha = sw / (2.0 * q);
    const double A = std::pow(10.0, gainDb / 40.0);
    double b0 = 1, b1 = 0, b2 = 0, a0 = 1, a1 = 0, a2 = 0;
    switch (type) {
        case BandType::Bell:
            b0 = 1 + alpha * A; b1 = -2 * cw; b2 = 1 - alpha * A;
            a0 = 1 + alpha / A; a1 = -2 * cw; a2 = 1 - alpha / A;
            break;
        case BandType::LowShelf: {
            const double s = 2 * std::sqrt(A) * alpha;
            b0 = A * ((A + 1) - (A - 1) * cw + s);
            b1 = 2 * A * ((A - 1) - (A + 1) * cw);
            b2 = A * ((A + 1) - (A - 1) * cw - s);
            a0 = (A + 1) + (A - 1) * cw + s;
            a1 = -2 * ((A - 1) + (A + 1) * cw);
            a2 = (A + 1) + (A - 1) * cw - s;
            break;
        }
        case BandType::HighShelf: {
            const double s = 2 * std::sqrt(A) * alpha;
            b0 = A * ((A + 1) + (A - 1) * cw + s);
            b1 = -2 * A * ((A - 1) + (A + 1) * cw);
            b2 = A * ((A + 1) + (A - 1) * cw - s);
            a0 = (A + 1) - (A - 1) * cw + s;
            a1 = 2 * ((A - 1) - (A + 1) * cw);
            a2 = (A + 1) - (A - 1) * cw - s;
            break;
        }
        case BandType::LowCut:
            b0 = (1 + cw) / 2; b1 = -(1 + cw); b2 = (1 + cw) / 2;
            a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha;
            break;
        case BandType::HighCut:
            b0 = (1 - cw) / 2; b1 = 1 - cw; b2 = (1 - cw) / 2;
            a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha;
            break;
        case BandType::Notch:
            b0 = 1; b1 = -2 * cw; b2 = 1;
            a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha;
            break;
    }
    f.b0 = b0 / a0; f.b1 = b1 / a0; f.b2 = b2 / a0; f.a1 = a1 / a0; f.a2 = a2 / a0;
    return f;
}

namespace {
// Bands whose gain is part of the sound (they can fade in and out from 0 dB).
bool hasGain(BandType t) { return t == BandType::Bell || t == BandType::LowShelf || t == BandType::HighShelf; }
}  // namespace

void ParametricEq::prepare(float sampleRate) {
    if (sampleRate == sampleRate_) return;
    sampleRate_ = sampleRate;
    for (auto& b : bands_)
        if (b.stageCount > 0) design(b);
}

void ParametricEq::reset() {
    for (auto& b : bands_) {
        for (auto& s : b.stages) s.reset();
        b.stageCount = 0;
        b.gliding = b.fadingOut = false;
        b.last = {};
    }
    lastOutput_ = 0.0f;
    outputGain_ = outputNow_ = 1.0f;
    grid_ = 0;
}

void ParametricEq::design(Band& band) const {
    for (int s = 0; s < band.stageCount; ++s) {
        // Extra cut stages are plain Butterworth so only the first carries the resonance.
        Biquad next = Biquad::design(band.type, band.freq, band.gain, s == 0 ? band.q : 0.7071, sampleRate_);
        auto& st = band.stages[static_cast<size_t>(s)];
        // Keep the filter state so moving a band doesn't click.
        st.b0 = next.b0; st.b1 = next.b1; st.b2 = next.b2; st.a1 = next.a1; st.a2 = next.a2;
    }
}

void ParametricEq::updateBand(int index, const float* p) {
    Band& band = bands_[static_cast<size_t>(index)];
    bool same = true;
    for (int i = 0; i < kEqBandParams; ++i) same &= band.last[static_cast<size_t>(i)] == p[i];
    if (same) return;
    std::copy(p, p + kEqBandParams, band.last.begin());
    const bool wasOn = band.stageCount > 0 && !band.fadingOut;
    if (p[0] < 0.5f) {
        // Off: a gain band fades back to flat first; a cut just stops.
        if (band.stageCount > 0 && hasGain(band.type)) {
            band.fadingOut = band.gliding = true;
            band.toGain = 0.0;
        } else {
            band.stageCount = 0;
        }
        return;
    }
    const auto type = static_cast<BandType>(std::clamp(static_cast<int>(std::lround(p[1])), 0, 5));
    int stages = 1;
    if (type == BandType::LowCut || type == BandType::HighCut)
        stages = std::clamp(static_cast<int>(std::lround(p[5])), 1, kMaxStages);
    band.toFreq = std::clamp(static_cast<double>(p[2]), 10.0, 30000.0);
    band.toGain = std::clamp(p[3], -30.0f, 30.0f);
    band.toQ = std::clamp(static_cast<double>(p[4]), 0.1, 30.0);
    band.fadingOut = false;
    if (!wasOn && band.stageCount > 0 && band.type == type && stages == band.stageCount) {
        // Switched back on while still fading out: glide from where it is.
        band.gliding = true;
        return;
    }
    if (!wasOn || type != band.type || stages != band.stageCount) {
        // A new filter shape can't glide from the old one. Gain bands fade in from 0 dB;
        // the rest start where they are told to.
        const int before = band.stageCount;
        band.type = type;
        band.stageCount = stages;
        band.freq = band.toFreq;
        band.q = band.toQ;
        band.gain = hasGain(type) && !wasOn ? 0.0 : band.toGain;
        band.gliding = band.gain != band.toGain;
        design(band);
        for (int s = 0; s < stages; ++s)
            if (!wasOn || s >= before) band.stages[static_cast<size_t>(s)].reset();
        return;
    }
    band.gliding = true;
}

void ParametricEq::glide(Band& band, int frames) {
    // One-pole glide, ~15 ms time constant; frequency glides in octaves, Q as a ratio.
    const double k = 1.0 - std::exp(-frames / (0.015 * sampleRate_));
    const double lf = std::log(band.freq), lt = std::log(band.toFreq);
    const double lq = std::log(band.q), lqt = std::log(band.toQ);
    band.freq = std::exp(lf + (lt - lf) * k);
    band.q = std::exp(lq + (lqt - lq) * k);
    band.gain += (band.toGain - band.gain) * k;
    if (std::fabs(lt - std::log(band.freq)) < 1e-4 && std::fabs(lqt - std::log(band.q)) < 1e-4 &&
        std::fabs(band.toGain - band.gain) < 0.01) {
        band.freq = band.toFreq;
        band.q = band.toQ;
        band.gain = band.toGain;
        band.gliding = false;
        if (band.fadingOut) {
            band.fadingOut = false;
            band.stageCount = 0;
            return;
        }
    }
    design(band);
}

void ParametricEq::process(float* left, float* right, int frames, const float* params) {
    for (int b = 0; b < kEqBands; ++b) updateBand(b, params + b * kEqBandParams);
    if (params[kEqOutputParam] != lastOutput_) {
        lastOutput_ = params[kEqOutputParam];
        outputGain_ = std::pow(10.0f, std::clamp(lastOutput_, -24.0f, 24.0f) / 20.0f);
    }
    for (int done = 0; done < frames;) {
        // While any band glides, work in short chunks on a fixed grid (so the result doesn't
        // depend on the host's block size) and redesign the filters at each grid point.
        bool gliding = false;
        for (const auto& band : bands_) gliding |= band.gliding;
        if (gliding && grid_ == 0)
            for (auto& band : bands_)
                if (band.gliding) glide(band, kChunk);
        const int n = gliding ? std::min(kChunk - grid_, frames - done) : frames - done;
        grid_ = (grid_ + n) % kChunk;
        float* l = left + done;
        float* r = right + done;
        for (auto& band : bands_) {
            for (int s = 0; s < band.stageCount; ++s) {
                auto& st = band.stages[static_cast<size_t>(s)];
                for (int i = 0; i < n; ++i) {
                    l[i] = st.process(l[i], 0);
                    r[i] = st.process(r[i], 1);
                }
            }
        }
        done += n;
    }
    for (auto& band : bands_)
        for (auto& st : band.stages)
            for (int c = 0; c < 2; ++c) {
                flushDenormal(st.z1[c]);
                flushDenormal(st.z2[c]);
            }
    if (outputGain_ != 1.0f || outputNow_ != 1.0f) {
        const float k = 1.0f - std::exp(-1.0f / (0.01f * sampleRate_));  // ~10 ms glide
        for (int i = 0; i < frames; ++i) {
            outputNow_ += (outputGain_ - outputNow_) * k;
            left[i] *= outputNow_;
            right[i] *= outputNow_;
        }
        if (std::fabs(outputNow_ - outputGain_) < 1e-6f) outputNow_ = outputGain_;
    }
}

}  // namespace daw::fx
