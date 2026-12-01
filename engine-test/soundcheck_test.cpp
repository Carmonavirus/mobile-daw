// Runs the sound check bench (soundcheck.h) on every mixer effect. A new effect type in
// fx/Mixer.h makes this test fail until it has a Spec here. How to write one, and what the
// numbers mean: docs/audio-engineering.md, "Sound check".
#include <cstdio>
#include <set>

#include "fx/KeyDetector.h"
#include "fx/Mixer.h"
#include "fx/ParametricEq.h"
#include "fx/PitchCorrector.h"
#include "fx/SoftClipper.h"
#include "soundcheck.h"

using namespace daw::fx;
using soundcheck::Spec;

namespace {

// EQ helpers: band b = {on, type, freq, gain dB, Q, slope}.
void band(std::vector<float>& p, int b, BandType t, float hz, float gain, float q, float slope = 1) {
    p.resize(kEqParamCount, 0.0f);
    const float v[kEqBandParams] = {1, float(int(t)), hz, gain, q, slope};
    for (int i = 0; i < kEqBandParams; ++i) p[size_t(b * kEqBandParams + i)] = v[i];
}

Spec eqSpec() {
    Spec s;
    s.name = "Parametric EQ";
    s.type = kFxEq;
    s.make = soundcheck::make<ParametricEq>();
    // A typical vocal/mix curve: 80 Hz low cut, a 250 Hz dip, presence lift, air shelf.
    band(s.typical, 0, BandType::LowCut, 80, 0, 0.7071f, 2);
    band(s.typical, 1, BandType::Bell, 250, -3, 1.0f);
    band(s.typical, 2, BandType::Bell, 3000, 4, 1.2f);
    band(s.typical, 3, BandType::HighShelf, 10000, 3, 0.7071f);
    // Every band at its limits, including filters right at the top of the range.
    const BandType types[] = {BandType::Bell, BandType::LowShelf, BandType::HighShelf, BandType::LowCut,
                              BandType::HighCut, BandType::Notch, BandType::Bell, BandType::Bell};
    const float freqs[] = {10, 20, 22000, 20, 22000, 1000, 21000, 15};
    for (int b = 0; b < kEqBands; ++b) band(s.extreme, b, types[b], freqs[b], b % 2 ? -30 : 30, b % 3 ? 30 : 0.1f, 4);
    s.extreme[kEqOutputParam] = 24;
    s.neutral.assign(kEqParamCount, 0.0f);  // every band off, output 0 dB
    s.nullDb = -300;                        // bit exact
    s.maxGainDb = 6.0;
    s.tailSeconds = 1.0;
    s.jumps = {{kEqOutputParam, 0, 12, "output jumps 0 -> +12 dB"},
               {2 * kEqBandParams + 3, 0, 12, "a bell jumps 0 -> +12 dB"},
               {2 * kEqBandParams + 2, 3000, 300, "a bell's frequency jumps 3 kHz -> 300 Hz"}};
    s.cpuPct = 1.0;
    return s;
}

Spec clipSpec() {
    Spec s;
    s.name = "Soft Clipper";
    s.type = kFxClip;
    s.make = soundcheck::make<SoftClipper>();
    s.typical = {6, -6, 0};
    s.extreme = {36, -36, 12};
    // Threshold at 0 dB with no drive: the curve does nothing, only the 4x resampling remains.
    s.neutral = {0, 0, 0};
    s.nullDb = -80;  // the 4x resampling filter alone: measured -88 dB at 48 kHz
    s.maxGainDb = 6.5;  // +6 dB drive below the threshold is plain gain
    // No ceiling check: after 4x oversampling the anti-alias filter rings past the curve's
    // ceiling on hard-driven material (measured +2.4 dBFS for music at +12 dB drive). Clamping
    // it would double the aliasing, so a ceiling needs a true-peak limiter after the clipper.
    s.blockTolDb = -120;
    s.jumps = {{kClipGain, 0, 18, "gain jumps 0 -> +18 dB"},
               {kClipThreshold, 0, -24, "threshold jumps 0 -> -24 dB"},
               {kClipPost, 0, -12, "post jumps 0 -> -12 dB"}};
    // Heavy but realistic master clipping. At +24 dB drive it measures about -50 dBc: the next
    // step up would be antiderivative anti-aliasing (see the playbook), not more oversampling.
    s.aliasParams = {12, -6, 0};
    s.aliasDb = -60;
    s.printResponse = false;
    s.cpuPct = 4.0;  // measured ~1.3% (4x oversampled FIRs); room for slow CI runners
    return s;
}

Spec pitchSpec() {
    Spec s;
    s.name = "Pitch Correct";
    s.type = kFxPitch;
    s.make = soundcheck::make<PitchCorrector>();
    // mask, retune ms, amount, humanize, transpose, mix, range, voices, voices level
    s.typical = {4095, 50, 1, 0.2f, 0, 1, 1, 0, 0.5f};
    s.extreme = {4095, 0, 1, 0, 12, 1, 2, kVoicesChord, 1};
    s.neutral = {4095, 50, 1, 0.2f, 0, 0, 1, 0, 0};  // mix 0: the dry voice, delayed
    s.nullDb = -120;
    s.maxGainDb = 6.0;
    s.tailSeconds = 1.0;
    // Grains are placed at the pitch period, not at block edges; small float differences
    // across block sizes are fine, big ones would mean the block size changes the sound.
    s.blockTolDb = -60;
    s.jumps = {{kPitchMix, 0, 1, "mix jumps dry -> wet"}, {kPitchTranspose, 0, 7, "transpose jumps 0 -> +7"}};
    s.clickRatio = 6.0;
    s.printResponse = false;
    s.cpuPct = 6.0;  // measured ~1.8%
    return s;
}

Spec keySpec() {
    Spec s;
    s.name = "Key Detector";
    s.type = kFxKey;
    s.make = soundcheck::make<KeyDetector>();
    s.typical = {0, 20};
    s.extreme = {0, 0};
    s.neutral = s.typical;  // listens only: the sound passes through untouched
    s.nullDb = -300;
    s.maxGainDb = 0.01;
    s.printResponse = false;
    s.cpuPct = 3.0;
    return s;
}

}  // namespace

int main() {
    const std::vector<Spec> specs = {eqSpec(), clipSpec(), pitchSpec(), keySpec()};
    soundcheck::Bench bench;
    std::set<int> covered;
    for (const auto& s : specs) {
        covered.insert(s.type);
        bench.run(s);
    }
    std::printf("\n");
    for (int t = kFxNone + 1; t < kFxCount; ++t)
        bench.check(covered.count(t) == 1, "effect type " + std::to_string(t) + " has a sound check spec", t);
    std::printf("\n%s: %d failure(s)\n", bench.failures ? "FAILED" : "PASSED", bench.failures);
    return bench.failures ? 1 : 0;
}
