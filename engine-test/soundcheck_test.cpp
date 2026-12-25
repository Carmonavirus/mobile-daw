// Runs the sound check bench (soundcheck.h) on every mixer effect. A new effect type in
// fx/Mixer.h makes this test fail until it has a Spec here. How to write one, and what the
// numbers mean: docs/audio-engineering.md, "Sound check".
#include <cstdio>
#include <set>

#include "fx/AirConsole.h"
#include "fx/AirTape.h"
#include "fx/Compressor.h"
#include "fx/Delay.h"
#include "fx/KeyDetector.h"
#include "fx/Mixer.h"
#include "fx/ParametricEq.h"
#include "fx/PitchCorrector.h"
#include "fx/Reverb.h"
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

// Reverb parameters in ReverbParam order.
std::vector<float> reverb(float predelayMs, float size, float decay, float damping, float bass, float diffusion,
                          float early, float mod, float lowCut, float highCut, float width, float mix) {
    return {predelayMs, size, decay, damping, bass, diffusion, early, mod, lowCut, highCut, width, mix};
}

Spec reverbSpec() {
    Spec s;
    s.name = "Reverb";
    s.type = kFxReverb;
    s.make = soundcheck::make<Reverb>();
    // A vocal hall on an insert: 20 ms pre-delay, 1.8 s, 200 Hz / 9 kHz cuts, 25% mix.
    s.typical = reverb(20, 0.5f, 1.8f, 6000, 1, 0.8f, 0.5f, 0.3f, 200, 9000, 1, 0.25f);
    // Longest, biggest, brightest, widest, all wet.
    s.extreme = reverb(250, 1, 20, 20000, 2, 1, 1, 1, 20, 20000, 1.5f, 1);
    s.neutral = reverb(20, 0.5f, 1.8f, 6000, 1, 0.8f, 0.5f, 0.3f, 200, 9000, 1, 0);  // mix 0: dry only
    s.nullDb = -300;  // bit exact
    // On noise or music a 100% wet tail is about as loud as the dry sound (-2..+2 dB across
    // sizes and decays). A slow sine sweep is the worst case: a steady tone keeps feeding the
    // room's resonances for the whole 1.8 s decay and piles up (measured ~10 dB at 25%).
    s.maxGainDb = 11.0;
    // RT60 1.8 s reaches -60 dB at 1.8 s; -120 dB from a -6 dBFS input needs ~3.3 s more, plus pre-delay.
    s.tailSeconds = 4.0;
    // Left and right tails are decorrelated on purpose (that is the stereo width of a room),
    // so mono in does not give identical sides. Width 0 gives mono; see fx_test.
    s.stereoTolDb = 0;
    s.jumps = {{kRevMix, 0.25f, 0.6f, "mix jumps 25% -> 60%"},
               {kRevSize, 0.5f, 1.0f, "size jumps 50% -> 100%"},
               {kRevDecay, 1.8f, 8.0f, "decay jumps 1.8 -> 8 s"},
               {kRevPredelay, 20, 150, "pre-delay jumps 20 -> 150 ms"},
               {kRevDamping, 6000, 1500, "damping jumps 6 -> 1.5 kHz"},
               {kRevHighCut, 9000, 2000, "high cut jumps 9 -> 2 kHz"},
               {kRevLowCut, 200, 800, "low cut jumps 200 -> 800 Hz"},
               {kRevWidth, 1, 0, "width jumps 100% -> 0%"},
               {kRevEarly, 0.5f, 1, "early jumps 50% -> 100%"}};
    s.printResponse = false;
    s.cpuPct = 6.0;  // FDN reverb budget (playbook section 8)
    return s;
}

// Delay parameters in DelayParam order.
std::vector<float> delay(float timeL, float timeR, float feedback, float mode, float lowCut, float highCut,
                         float drive, float wow, float duck, float width, float mix) {
    return {timeL, timeR, feedback, mode, lowCut, highCut, drive, wow, duck, width, mix};
}

Spec delaySpec() {
    Spec s;
    s.name = "Delay";
    s.type = kFxDelay;
    s.make = soundcheck::make<Delay>();
    // 1/8 dotted at 120 BPM (0.375 s), 35% feedback, 150 Hz / 6 kHz in the loop, 25% mix.
    s.typical = delay(0.375f, 0.375f, 0.35f, kDelayStereo, 150, 6000, 0.2f, 0.2f, 0, 1, 0.25f);
    s.extreme = delay(4, 0.001f, 1, kDelayPingPong, 20, 20000, 1, 1, 1, 1, 1);
    s.neutral = delay(0.375f, 0.375f, 0.35f, kDelayStereo, 150, 6000, 0.2f, 0.2f, 0, 1, 0);
    s.nullDb = -300;
    // A steady tone adds up with its own repeats (1 + 0.5 x (1 + 0.35 + 0.35^2 ...) = +4.6 dB).
    s.maxGainDb = 5.5;
    // Each repeat is -9 dB plus the loop filters: about 13 repeats of 0.375 s to reach -120 dB.
    s.tailSeconds = 6.0;
    s.jumps = {{kDlyTimeL, 0.375f, 0.25f, "left time jumps 1/8 dotted -> 1/8"},
               {kDlyFeedback, 0.35f, 0.8f, "feedback jumps 35% -> 80%"},
               {kDlyMix, 0.25f, 0.6f, "mix jumps 25% -> 60%"},
               {kDlyHighCut, 6000, 1500, "high cut jumps 6 -> 1.5 kHz"},
               {kDlyLowCut, 150, 800, "low cut jumps 150 -> 800 Hz"},
               {kDlyDrive, 0.2f, 1, "drive jumps 20% -> 100%"},
               {kDlyWow, 0.2f, 1, "wow jumps 20% -> 100%"},
               {kDlyDuck, 0, 1, "ducking jumps 0 -> 100%"},
               {kDlyWidth, 1, 0, "width jumps 100% -> 0%"}};
    // Full drive with a bright loop: the curve has no corner, so folding stays far down.
    s.aliasParams = delay(0.1f, 0.1f, 0.5f, kDelayStereo, 20, 12000, 1, 0, 0, 1, 1);
    s.aliasDb = -60;
    s.printResponse = false;
    s.cpuPct = 1.5;  // simple delay budget is 1%; Hermite reads, two filters and wow per side
    return s;
}

// Tape (Airwindows ToTape6): {input dB, soften, head bump, flutter, output dB, mix}.
Spec tapeSpec() {
    Spec s;
    s.name = "Tape (Airwindows ToTape6)";
    s.type = kFxTape;
    s.make = soundcheck::make<AirTape>();
    // Our defaults: the original's, but head bump 30% and output -4 dB. ToTape6's curve has a
    // small-signal gain of pi/2 (+3.9 dB), so at its own defaults it is ~4 dB louder than
    // bypass (+8 dB in the lows); the playbook wants defaults within a dB or two.
    s.typical = {0, 0.5f, 0.3f, 0.5f, -4, 1};
    s.extreme = {12, 1, 1, 1, 12, 1};
    s.neutral = {0, 0.5f, 0.3f, 0.5f, -4, 0};  // mix 0: only the 4x resampling remains
    s.nullDb = -80;  // same resampling filter as the Soft Clipper
    s.maxGainDb = 3.5;  // the head bump: about +3 dB below 150 Hz is what it is for
    // The head bump settles slowly (our leak has a 30 ms time constant).
    s.tailSeconds = 2.0;
    s.jumps = {{kTapeInput, 0, 9, "input jumps 0 -> +9 dB"},
               {kTapeSoften, 0.5f, 1, "soften jumps 50% -> 100%"},
               {kTapeBump, 0.5f, 1, "head bump jumps 50% -> 100%"},
               {kTapeFlutter, 0, 1, "flutter jumps 0 -> 100%"},
               {kTapeOutput, 0, -9, "output jumps 0 -> -9 dB"},
               {kTapeMix, 1, 0.3f, "mix jumps 100% -> 30%"}};
    // Hot tape: +9 dB into the curve, no flutter so the tone stays clean for the measurement.
    s.aliasParams = {9, 0.5f, 0.3f, 0, -4, 1};
    s.aliasDb = -60;
    s.printResponse = false;
    s.cpuPct = 6.0;  // 4x saturation (budget 4%): measured 3.2% typical, 3.9% extreme; room for slow CI
    return s;
}

// Console (Airwindows Channel9): {voicing 0..4, drive 0..1, output gain 0..1}.
Spec consoleSpec() {
    Spec s;
    s.name = "Console (Airwindows Channel9)";
    s.type = kFxConsole;
    s.make = soundcheck::make<AirConsole>();
    s.typical = {0, 0.5f, 1};
    s.extreme = {4, 1, 1};
    // No neutral setting: like a real desk, the high-pass and slew limit are always there
    // (use the slot's bypass to compare).
    s.maxGainDb = 3.5;  // Drive 100% is the full Spiral curve, which has +2 dB small-signal gain
    s.tailSeconds = 1.0;
    s.jumps = {{kConsoleDrive, 0.2f, 1, "drive jumps 40% -> 200%"},
               {kConsoleOutput, 1, 0.3f, "output jumps 1 -> 0.3"},
               {kConsoleType, 0, 4, "voicing jumps warm -> small desk"}};
    // The hardest-edged desk (lowest slew limit) at full drive.
    s.aliasParams = {4, 1, 1};
    s.aliasDb = -60;
    s.printResponse = false;
    s.cpuPct = 5.0;  // 8x for the slew clamp's corner: measured ~3.5%
    return s;
}

// Compressor: {threshold dB, ratio, attack ms, release ms, knee dB, makeup dB, auto, mix, sc Hz, rms}.
Spec compSpec() {
    Spec s;
    s.name = "Compressor";
    s.type = kFxComp;
    s.make = soundcheck::make<Compressor>();
    s.typical = {-18, 4, 10, 100, 6, 0, 0, 1, 0, 0};  // our defaults
    s.extreme = {-60, 20, 0.1f, 10, 0, 24, 1, 1, 500, 1};
    s.neutral = {-18, 1, 10, 100, 6, 0, 0, 1, 0, 0};  // 1:1, no makeup: gain is exactly 1
    s.nullDb = -300;
    s.maxGainDb = 0.5;  // no makeup at the defaults: it can only turn the sound down
    // Everything that does not click must be a plain gain change: the GR glides through the
    // attack/release, the curve's controls glide 10 ms, makeup and mix 5 ms.
    s.jumps = {{kCompThreshold, -6, -30, "threshold jumps -6 -> -30 dB"},
               {kCompRatio, 1.5f, 20, "ratio jumps 1.5:1 -> 20:1"},
               {kCompKnee, 0, 24, "knee jumps 0 -> 24 dB"},
               {kCompAttack, 100, 0.1f, "attack jumps 100 -> 0.1 ms"},
               {kCompRelease, 1000, 10, "release jumps 1 s -> 10 ms"},
               {kCompMakeup, 0, 12, "makeup jumps 0 -> +12 dB"},
               {kCompAuto, 0, 1, "auto makeup turns on"},
               {kCompMix, 1, 0.3f, "mix jumps 100% -> 30%"},
               {kCompScHpf, 0, 300, "sidechain low cut jumps off -> 300 Hz"},
               {kCompDetector, 0, 1, "detector switches peak -> RMS"}};
    // Hard and fast: 20:1 from -30 dB with 0.1 ms attack and 10 ms release still only moves the
    // gain at the speed of the envelope, so it must stay clean.
    s.aliasParams = {-30, 20, 0.1f, 10, 0, 0, 0, 1, 0, 0};
    s.aliasDb = -60;
    s.printResponse = false;
    s.cpuPct = 2.0;  // playbook budget for a compressor
    return s;
}

}  // namespace

int main() {
    const std::vector<Spec> specs = {eqSpec(), clipSpec(), pitchSpec(), keySpec(), delaySpec(), reverbSpec(), tapeSpec(), consoleSpec(), compSpec()};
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
