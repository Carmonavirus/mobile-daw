// What the Airwindows effects (Tape, Console) and the Plaits synth screen are for, checked by
// ear-proxies: Tape's head bump lifts the lows and its Input adds harmonics, Flutter really
// moves the pitch, Console's Drive adds harmonics and Output trims, every Plaits model plays
// through a channel's own patch, and dropping the patch gives the preset back.
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "MacroVoice.h"
#include "SoundEngines.h"
#include "fx/AirConsole.h"
#include "fx/AirTape.h"

using namespace daw;
using namespace daw::fx;

namespace {
int failures = 0;
void check(bool ok, const std::string& what, double value) {
    std::printf("%s %-64s %9.2f\n", ok ? "ok  " : "FAIL", what.c_str(), value);
    if (!ok) ++failures;
}
constexpr double kPi = 3.14159265358979323846;
constexpr float kRate = 48000.0f;

double db(double x) { return 20.0 * std::log10(std::max(x, 1e-12)); }

std::vector<float> sine(double hz, double amp, int n) {
    std::vector<float> x(static_cast<size_t>(n));
    for (int i = 0; i < n; ++i) x[static_cast<size_t>(i)] = static_cast<float>(amp * std::sin(2 * kPi * hz * i / kRate));
    return x;
}

// Amplitude of `hz` in the second half of x (single-bin DFT).
double level(const std::vector<float>& x, double hz) {
    const size_t from = x.size() / 2;
    double re = 0, im = 0;
    for (size_t i = from; i < x.size(); ++i) {
        re += x[i] * std::cos(2 * kPi * hz * double(i) / kRate);
        im += x[i] * std::sin(2 * kPi * hz * double(i) / kRate);
    }
    return 2.0 * std::sqrt(re * re + im * im) / double(x.size() - from);
}

// Harmonics 2..8 relative to the fundamental, dB.
double thd(const std::vector<float>& x, double hz) {
    double h = 0;
    for (int k = 2; k <= 8; ++k) h += std::pow(level(x, hz * k), 2);
    return db(std::sqrt(h) / level(x, hz));
}

template <class Fx>
std::vector<float> run(std::vector<float> in, std::vector<float> params) {
    params.resize(64, 0.0f);
    Fx fx;
    fx.prepare(kRate);
    fx.reset();
    std::vector<float> r = in;
    for (size_t at = 0; at < in.size(); at += 256) {
        const int n = static_cast<int>(std::min<size_t>(256, in.size() - at));
        fx.process(in.data() + at, r.data() + at, n, params.data());
    }
    return in;
}

void tape() {
    const std::vector<float> d = {0, 0.5f, 0.3f, 0.5f, -4, 1};  // the app's defaults
    const int n = 48000;
    const double k1 = db(level(run<AirTape>(sine(1000, 0.25, n), d), 1000) / 0.25);
    check(std::fabs(k1) < 1.5, "tape: defaults within 1.5 dB of bypass at 1 kHz (dB)", k1);
    auto flat = d;
    flat[kTapeBump] = 0;
    const double lift = db(level(run<AirTape>(sine(60, 0.25, n), d), 60)) - db(level(run<AirTape>(sine(60, 0.25, n), flat), 60));
    check(lift > 1.5, "tape: head bump 30% lifts 60 Hz over bump 0 (dB)", lift);
    auto steady = d;
    steady[kTapeFlutter] = 0;
    auto hot = steady;
    hot[kTapeInput] = 9;
    const double clean = thd(run<AirTape>(sine(200, 0.25, n), steady), 200);
    const double driven = thd(run<AirTape>(sine(200, 0.25, n), hot), 200);
    check(driven > clean + 6, "tape: +9 dB input adds harmonics (THD rise, dB)", driven - clean);
    // Flutter: compare the phase of a 1 kHz tone at its start and end; with flutter it drifts.
    auto wobble = steady;
    wobble[kTapeFlutter] = 1;
    const auto a = run<AirTape>(sine(1000, 0.25, n * 2), steady);
    const auto b = run<AirTape>(sine(1000, 0.25, n * 2), wobble);
    double diff = 0;
    for (size_t i = size_t(n); i < a.size(); ++i) diff += std::pow(a[i] - b[i], 2);
    const double moved = db(std::sqrt(diff / n) / 0.25);
    check(moved > -30, "tape: flutter 100% moves the pitch (difference vs. none, dB)", moved);
    const auto mix0 = run<AirTape>(sine(1000, 0.25, n), {0, 0.5f, 0.3f, 0.5f, -4, 0});
    const double dry = db(level(mix0, 1000) / 0.25);
    check(std::fabs(dry) < 0.1, "tape: mix 0 is the dry sound (dB)", dry);
}

void console() {
    const int n = 48000;
    const double t0 = thd(run<AirConsole>(sine(200, 0.4, n), {0, 0, 1}), 200);
    const double t1 = thd(run<AirConsole>(sine(200, 0.4, n), {0, 1, 1}), 200);
    check(t1 > t0 + 6, "console: drive 200% adds harmonics over 0% (THD rise, dB)", t1 - t0);
    const double g = db(level(run<AirConsole>(sine(1000, 0.1, n), {0, 0.25f, 1}), 1000) / 0.1);
    check(std::fabs(g) < 1.5, "console: defaults within 1.5 dB of bypass at 1 kHz (dB)", g);
    const double half = db(level(run<AirConsole>(sine(1000, 0.1, n), {0, 0.25f, 0.5f}), 1000) / 0.1) - g;
    check(std::fabs(half + 6.02) < 0.3, "console: output 0.5 trims 6 dB (dB)", half);
    // Each voicing sounds different from the warm one on a bright, loud tone.
    const auto warm = run<AirConsole>(sine(6000, 0.6, n), {0, 0.5f, 1});
    for (int v = 1; v < kConsoleTypes; ++v) {
        const auto other = run<AirConsole>(sine(6000, 0.6, n), {float(v), 0.5f, 1});
        double diff = 0;
        for (size_t i = size_t(n / 2); i < warm.size(); ++i) diff += std::pow(warm[i] - other[i], 2);
        const double d = db(std::sqrt(diff / (n / 2)) / 0.6);
        check(d > -60, "console: voicing " + std::to_string(v) + " differs from warm (dB)", d);
    }
}

std::vector<float> playMacro(SoundEngines& e, int slot, int pitch, int frames) {
    e.noteOn(slot, pitch, 0.9f, frames / 2);
    std::vector<float> out(static_cast<size_t>(frames));
    for (auto& v : out) v = e.tick(slot);
    return out;
}

void plaits() {
    for (int m = 0; m < kMacroModelCount; ++m) {
        SoundEngines e;
        e.setSampleRate(48000);
        e.setChannel(0, kMacro, 0, -1);
        MacroPatch p;
        p.model = m;
        float v[kMacroPatchSize];
        p.toFloats(v);
        e.setMacroPatch(0, v, kMacroPatchSize);
        const bool drum = m >= 17;
        const auto out = playMacro(e, 0, drum ? 40 : 60, 48000);
        double peak = 0, rms = 0;
        bool finite = true;
        for (float s : out) {
            finite = finite && std::isfinite(s);
            peak = std::max(peak, double(std::fabs(s)));
            rms += double(s) * s;
        }
        rms = std::sqrt(rms / out.size());
        // Level 1 is trimmed per model to about -6 dBFS a note, so switching models never jumps.
        check(finite && rms > 1e-3 && db(peak) > -15 && db(peak) < -1, "plaits: model " + std::to_string(m) + " plays through a channel patch (peak dBFS)", db(peak));
    }
    // The patch really is used, and clearing it gives the preset back.
    auto render = [](const float* patch) {
        SoundEngines e;
        e.setSampleRate(48000);
        e.setChannel(0, kMacro, 0, -1);
        if (patch) e.setMacroPatch(0, patch, kMacroPatchSize);
        return playMacro(e, 0, 60, 24000);
    };
    float preset[kMacroPatchSize];
    MacroVoice::presetPatch(0).toFloats(preset);
    const auto a = render(nullptr);
    const auto b = render(preset);
    float other[kMacroPatchSize];
    std::copy(preset, preset + kMacroPatchSize, other);
    other[1] = preset[1] < 0.5f ? 0.95f : 0.05f;  // harmonics far away
    const auto c = render(other);
    double same = 0, changed = 0;
    for (size_t i = 0; i < a.size(); ++i) {
        same += std::pow(a[i] - b[i], 2);
        changed += std::pow(a[i] - c[i], 2);
    }
    check(same == 0.0, "plaits: the preset's own patch sounds exactly like the preset", same);
    check(changed > 1e-3, "plaits: turning Harmonics changes the sound (energy of the difference)", changed);
    // Knob moves reach a note that is already sounding.
    SoundEngines e;
    e.setSampleRate(48000);
    e.setChannel(0, kMacro, 0, -1);
    e.setMacroPatch(0, preset, kMacroPatchSize);
    e.noteOn(0, 60, 0.9f, 48000);
    std::vector<float> held(24000), moved(24000);
    for (auto& s : held) s = e.tick(0);
    float quiet[kMacroPatchSize];
    std::copy(preset, preset + kMacroPatchSize, quiet);
    quiet[7] = 0.1f;  // level down 20 dB
    e.setMacroPatch(0, quiet, kMacroPatchSize);
    for (auto& s : moved) s = e.tick(0);
    double r1 = 0, r2 = 0;
    for (size_t i = 12000; i < 24000; ++i) {
        r1 += double(held[i]) * held[i];
        r2 += double(moved[i]) * moved[i];
    }
    const double drop = 10 * std::log10(std::max(r2, 1e-30) / std::max(r1, 1e-30));
    check(drop < -12, "plaits: a held note follows the Level knob (dB)", drop);
}
}  // namespace

int main() {
    tape();
    console();
    plaits();
    std::printf("\n%s: %d failure(s)\n", failures ? "FAILED" : "PASSED", failures);
    return failures ? 1 : 0;
}
