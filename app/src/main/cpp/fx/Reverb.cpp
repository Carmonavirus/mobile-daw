#include "Reverb.h"

#include <algorithm>
#include <cmath>

namespace daw::fx {

namespace {

constexpr float kMaxRate = 96000.0f;
// Line lengths at Size 0.5 (scale 0.9), chosen so no two share a common period.
constexpr float kLineMs[Reverb::kLines] = {31.3f, 37.1f, 41.9f, 47.3f, 53.7f, 59.3f, 67.1f, 73.9f};
// Slightly different LFO rates per line so the wobble never lines up (Hz).
constexpr float kLfoHz[Reverb::kLines] = {0.31f, 0.43f, 0.53f, 0.67f, 0.73f, 0.89f, 0.97f, 1.11f};
// How each side's input enters the lines (sign pattern keeps L and R distinct in the tank).
constexpr float kInject[Reverb::kLines] = {1.f, 1.f, -1.f, 1.f, 1.f, -1.f, -1.f, -1.f};
// Early reflections (ms at scale 1) and their gains, a different pattern for each ear.
constexpr float kErMs[2][Reverb::kTaps] = {{4.3f, 9.7f, 15.1f, 21.7f, 29.3f, 37.9f},
                                           {5.9f, 11.3f, 17.9f, 24.1f, 32.3f, 41.3f}};
constexpr float kErGain[2][Reverb::kTaps] = {{0.62f, -0.50f, 0.42f, -0.35f, 0.29f, -0.24f},
                                             {-0.58f, 0.49f, -0.40f, 0.34f, -0.27f, 0.22f}};
// Input diffuser allpasses (ms).
constexpr float kApMs[2][Reverb::kDiffusers] = {{4.71f, 3.53f, 12.61f, 9.29f}, {4.93f, 3.71f, 12.13f, 8.87f}};
constexpr float kMaxScale = 1.5f;
constexpr float kMaxPredelayMs = 250.0f;
constexpr float kMaxModMs = 1.0f;
// Overall level of the tail, set so a typical setting at 100% wet is about as loud as the dry.
constexpr float kLateGain = 0.36f;
constexpr float kXoverHz = 250.0f;  // bass/mid split for the Bass decay control

inline float sizeToScale(float size) { return 0.3f + 1.2f * size; }

}  // namespace

Reverb::Reverb() {
    const auto samples = [](float ms) { return static_cast<int>(ms * 0.001f * kMaxRate) + 8; };
    for (int s = 0; s < 2; ++s) {
        pre_[s].allocate(samples(kMaxPredelayMs + kErMs[1][kTaps - 1] * kMaxScale + 2.0f));
        for (int a = 0; a < kDiffusers; ++a) diff_[s][a].ring.allocate(samples(kApMs[s][a]));
    }
    for (int i = 0; i < kLines; ++i) lines_[static_cast<size_t>(i)].ring.allocate(samples(kLineMs[i] * kMaxScale + 2 * kMaxModMs + 1.0f));
    reset();
    prepare(48000.0f);
}

void Reverb::prepare(float sampleRate) {
    if (sampleRate == sampleRate_ && primed_) return;
    sampleRate_ = std::clamp(sampleRate, 8000.0f, 192000.0f);
    const float sr = sampleRate_;
    dry_.setTime(0.01f, sr);
    wet_.setTime(0.01f, sr);
    width_.setTime(0.01f, sr);
    early_.setTime(0.01f, sr);
    pdFadeStep_ = 1.0f / (0.05f * sr);
    size_.setTime(0.1f, sr);
    decay_.setTime(0.05f, sr);
    bass_.setTime(0.05f, sr);
    damping_.setTime(0.02f, sr);
    diffusion_.setTime(0.02f, sr);
    mod_.setTime(0.02f, sr);
    lowHz_.setTime(0.02f, sr);
    highHz_.setTime(0.02f, sr);
    for (int s = 0; s < 2; ++s)
        for (int a = 0; a < kDiffusers; ++a) {
            Allpass& ap = diff_[s][a];
            ap.delay = std::clamp(static_cast<int>(kApMs[s][a] * 0.001f * sr), 1, ap.ring.size() - 1);
        }
    for (int i = 0; i < kLines; ++i) {
        Line& l = lines_[static_cast<size_t>(i)];
        const float w = 2.0f * space::kPi * kLfoHz[i] / sr;
        l.rotC = std::cos(w);
        l.rotS = std::sin(w);
    }
    xoverCoef_ = 1.0f - std::exp(-2.0f * space::kPi * kXoverHz / sr);
}

void Reverb::reset() {
    for (int s = 0; s < 2; ++s) {
        pre_[s].clear();
        for (auto& ap : diff_[s]) ap.ring.clear();
        lowCut_[s].clear();
        highCut_[s].clear();
    }
    for (int i = 0; i < kLines; ++i) {
        Line& l = lines_[static_cast<size_t>(i)];
        l.ring.clear();
        l.lo = l.damp = 0.0f;
        // Spread the LFO start phases so the lines never move together.
        const float ph = 2.0f * space::kPi * static_cast<float>(i) / kLines;
        l.lfoC = std::cos(ph);
        l.lfoS = std::sin(ph);
    }
    grid_ = 0;
    primed_ = false;
    primedGrid_ = false;
    modDepth_ = modStep_ = 0.0f;
}

// Advances the grid glides by kGrid samples and derives every coefficient from them.
void Reverb::updateControls(const float* t) {
    const float sr = sampleRate_;
    const float size = size_.stepN(t[kRevSize], kGrid);
    const float decay = decay_.stepN(t[kRevDecay], kGrid);
    const float bass = bass_.stepN(t[kRevBass], kGrid);
    const float damp = std::exp2(damping_.stepN(t[kRevDamping], kGrid));
    const float diffusion = diffusion_.stepN(t[kRevDiffusion], kGrid);
    const float mod = mod_.stepN(t[kRevMod], kGrid);
    const float lowHz = std::exp2(lowHz_.stepN(t[kRevLowCut], kGrid));
    const float highHz = std::exp2(highHz_.stepN(t[kRevHighCut], kGrid));

    sizeScale_ = sizeToScale(size);
    // Lengths, tap times and the wobble depth ramp sample by sample to their new values over
    // the next grid step; jumping them would step the read position and click.
    const float modDepth = mod * kMaxModMs * 0.001f * sr;
    modStep_ = primedGrid_ ? (modDepth - modDepth_) / kGrid : 0.0f;
    if (!primedGrid_) modDepth_ = modDepth;
    apGain_ = 0.72f * diffusion;
    dampCoef_ = damp >= 19900.0f ? 1.0f : 1.0f - std::exp(-2.0f * space::kPi * damp / sr);
    for (int i = 0; i < kLines; ++i) {
        Line& l = lines_[static_cast<size_t>(i)];
        const float maxLen = static_cast<float>(l.ring.size()) - 2.0f * modDepth - 4.0f;
        const float len = std::min(kLineMs[i] * sizeScale_ * 0.001f * sr, maxLen);
        if (primedGrid_) {
            l.lengthStep = (len - l.length) / kGrid;
        } else {
            l.length = len;
            l.lengthStep = 0.0f;
        }
        // Feedback gain for the line's length so the level falls 60 dB in `decay` seconds.
        const float seconds = (len + modDepth) / sr;
        l.gMid = std::pow(10.0f, -3.0f * seconds / decay);
        l.gLow = std::pow(10.0f, -3.0f * seconds / (decay * bass));
        // Keep the quadrature LFO on the unit circle.
        const float r = 1.0f / std::sqrt(l.lfoC * l.lfoC + l.lfoS * l.lfoS);
        l.lfoC *= r;
        l.lfoS *= r;
    }
    for (int s = 0; s < 2; ++s) {
        const float maxTap = static_cast<float>(pre_[s].size()) - kMaxPredelayMs * 0.001f * sr - 8.0f;
        for (int k = 0; k < kTaps; ++k) {
            const float tap = std::min(kErMs[s][k] * sizeScale_ * 0.001f * sr, maxTap);
            if (primedGrid_) {
                erStep_[s][k] = (tap - erTap_[s][k]) / kGrid;
            } else {
                erTap_[s][k] = tap;
                erStep_[s][k] = 0.0f;
            }
        }
        lowCut_[s].set(lowHz, sr);
        highCut_[s].set(highHz, sr);
    }
    primedGrid_ = true;
}

void Reverb::process(float* left, float* right, int frames, const float* params) {
    const float sr = sampleRate_;
    // Clamped targets. Frequencies glide in octaves (log2 Hz).
    float t[kRevParamCount];
    const float predelayMs = std::clamp(params[kRevPredelay], 0.0f, kMaxPredelayMs);
    t[kRevSize] = std::clamp(params[kRevSize], 0.0f, 1.0f);
    t[kRevDecay] = std::clamp(params[kRevDecay], 0.2f, 20.0f);
    t[kRevDamping] = std::log2(std::clamp(params[kRevDamping], 1000.0f, 20000.0f));
    t[kRevBass] = std::clamp(params[kRevBass], 0.5f, 2.0f);
    t[kRevDiffusion] = std::clamp(params[kRevDiffusion], 0.0f, 1.0f);
    t[kRevMod] = std::clamp(params[kRevMod], 0.0f, 1.0f);
    t[kRevLowCut] = std::log2(std::clamp(params[kRevLowCut], 20.0f, 1000.0f));
    t[kRevHighCut] = std::log2(std::clamp(params[kRevHighCut], 1000.0f, 20000.0f));
    const float early = std::clamp(params[kRevEarly], 0.0f, 1.0f);
    const float width = std::clamp(params[kRevWidth], 0.0f, 1.5f);
    const float mix = std::clamp(params[kRevMix], 0.0f, 1.0f);
    for (float* v : {&t[kRevDecay], &t[kRevBass], &t[kRevDiffusion], &t[kRevMod]})
        if (!std::isfinite(*v)) *v = 0.5f;
    const float predelayT = (std::isfinite(predelayMs) ? predelayMs : 0.0f) * 0.001f * sr;
    const float dryT = space::dryGain(std::isfinite(mix) ? mix : 0.0f);
    const float wetT = space::wetGain(std::isfinite(mix) ? mix : 0.0f);

    if (!primed_) {
        size_.value = t[kRevSize];
        decay_.value = t[kRevDecay];
        bass_.value = t[kRevBass];
        damping_.value = t[kRevDamping];
        diffusion_.value = t[kRevDiffusion];
        mod_.value = t[kRevMod];
        lowHz_.value = t[kRevLowCut];
        highHz_.value = t[kRevHighCut];
        dry_.value = dryT;
        wet_.value = wetT;
        width_.value = width;
        early_.value = early;
        pdA_ = predelayT + 2.0f;
        pdFading_ = false;
        primed_ = true;
    }

    constexpr float kHad = 0.35355339f;  // 1/sqrt(8): keeps the Hadamard mix energy-preserving
    float o[kLines], v[kLines];
    for (int n = 0; n < frames; ++n) {
        if (grid_ == 0) updateControls(t);
        grid_ = (grid_ + 1) % kGrid;
        const float dry = dry_.step(dryT);
        const float wet = wet_.step(wetT);
        const float wd = width_.step(width);
        const float er = early_.step(early);
        if (!pdFading_ && std::fabs(predelayT + 2.0f - pdA_) > 0.5f) {
            pdB_ = predelayT + 2.0f;
            pdFading_ = true;
            pdFade_ = 0.0f;
        }
        float blend = 0.0f;
        if (pdFading_) {
            blend = pdFade_ * pdFade_ * (3.0f - 2.0f * pdFade_);
            pdFade_ += pdFadeStep_;
        }

        const float xl = left[n], xr = right[n];
        pre_[0].push(xl);
        pre_[1].push(xr);

        float in[2], erOut[2];
        for (int s = 0; s < 2; ++s) {
            float d = pre_[s].read(pdA_);
            float e = 0.0f;
            for (int k = 0; k < kTaps; ++k) e += kErGain[s][k] * pre_[s].read(pdA_ + erTap_[s][k]);
            if (pdFading_) {
                float e2 = 0.0f;
                for (int k = 0; k < kTaps; ++k) e2 += kErGain[s][k] * pre_[s].read(pdB_ + erTap_[s][k]);
                d += (pre_[s].read(pdB_) - d) * blend;
                e += (e2 - e) * blend;
            }
            for (int k = 0; k < kTaps; ++k) erTap_[s][k] += erStep_[s][k];
            in[s] = d;
            erOut[s] = e;
            // Diffuse what enters the tank: the direct sound plus a little of the reflections.
            float x = in[s] + 0.5f * e;
            for (auto& ap : diff_[s]) {
                const float d = ap.ring.tap(ap.delay);
                const float w = x + apGain_ * d;
                ap.ring.push(w);
                x = d - apGain_ * w;
            }
            in[s] = x;
        }

        for (int i = 0; i < kLines; ++i) {
            Line& l = lines_[static_cast<size_t>(i)];
            o[i] = l.ring.read(l.length + modDepth_ * (1.0f + l.lfoS));
            l.length += l.lengthStep;
            const float c = l.lfoC * l.rotC - l.lfoS * l.rotS;
            l.lfoS = l.lfoS * l.rotC + l.lfoC * l.rotS;
            l.lfoC = c;
            // Bass and mids decay at their own rates, then the walls soak up the highs.
            l.lo += xoverCoef_ * (o[i] - l.lo);
            const float y = l.gMid * (o[i] - l.lo) + l.gLow * l.lo;
            l.damp += dampCoef_ * (y - l.damp);
            v[i] = l.damp;
        }
        modDepth_ += modStep_;
        if (pdFading_ && pdFade_ >= 1.0f) {
            pdA_ = pdB_;
            pdFading_ = false;
        }
        // 8x8 Hadamard: every line feeds every other, so echoes multiply into a dense tail.
        for (int h = 1; h < kLines; h <<= 1)
            for (int i = 0; i < kLines; i += h << 1)
                for (int j = i; j < i + h; ++j) {
                    const float a = v[j], b = v[j + h];
                    v[j] = a + b;
                    v[j + h] = a - b;
                }
        for (int i = 0; i < kLines; ++i)
            lines_[static_cast<size_t>(i)].ring.push(v[i] * kHad + kInject[i] * in[i & 1]);

        float wl = kLateGain * (o[0] - o[2] + o[4] - o[6]) + er * erOut[0];
        float wr = kLateGain * (o[1] - o[3] + o[5] - o[7]) + er * erOut[1];
        wl = highCut_[0].low(lowCut_[0].highPass(wl));
        wr = highCut_[1].low(lowCut_[1].highPass(wr));
        const float mid = 0.5f * (wl + wr), side = 0.5f * (wl - wr) * wd;
        left[n] = dry * xl + wet * (mid + side);
        right[n] = dry * xr + wet * (mid - side);
    }
    for (auto& l : lines_) {
        flushDenormal(l.lo);
        flushDenormal(l.damp);
    }
    for (int s = 0; s < 2; ++s) {
        lowCut_[s].flush();
        highCut_[s].flush();
    }
}

}  // namespace daw::fx
