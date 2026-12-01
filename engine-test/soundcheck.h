// Sound check: a reusable offline test bench for mixer effects (and anything else with the
// same prepare / reset / process(left, right, frames, params) shape).
//
// Every effect gets the same battery, at 44.1 kHz and 48 kHz:
//   finite      sweeps, noise, impulses and silence never produce NaN, Inf or subnormals
//   bounded     typical settings never boost the peak more than the effect says they may
//   ceiling     effects that promise a ceiling (clippers, limiters) never pass it
//   null        "neutral" settings give back the input exactly (after its latency)
//   tail        after the input stops the output dies away to silence (no stuck DC or ringing)
//   denormal    the silent tail costs no more CPU than the loud part (subnormal stalls)
//   blocks      the result does not depend on how the host chops the stream into blocks
//   stereo      the same sound in left and right comes out the same in both
//   reset       reset() really forgets: a reset unit matches a brand-new one
//   clicks      jumping a parameter mid-note does not click (zipper noise)
//   aliasing    nonlinear effects do not fold overtones back below the fundamental
//   cpu         stays inside its real-time budget (percent of one core, desktop CI)
// And a frequency response printout for the log.
//
// How to use: describe the effect with a Spec (see soundcheck_test.cpp) and pass it to run().
// See docs/audio-engineering.md, "Sound check", for what each check means and how to pick
// the numbers.
#pragma once

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <memory>
#include <random>
#include <string>
#include <vector>

namespace soundcheck {

constexpr double kPi = 3.14159265358979323846;
constexpr int kParamSlots = 64;  // the mixer hands every effect a 64-value snapshot

// Type-erased effect, so one bench runs any effect class.
struct Unit {
    virtual ~Unit() = default;
    virtual void prepare(float sampleRate) = 0;
    virtual void reset() = 0;
    virtual void process(float* l, float* r, int frames, const float* params) = 0;
};

template <class T>
struct Wrap final : Unit {
    std::unique_ptr<T> fx = std::make_unique<T>();
    void prepare(float sr) override { fx->prepare(sr); }
    void reset() override { fx->reset(); }
    void process(float* l, float* r, int n, const float* p) override { fx->process(l, r, n, p); }
};

template <class T>
std::function<std::unique_ptr<Unit>()> make() {
    return [] { return std::unique_ptr<Unit>(new Wrap<T>()); };
}

struct Jump {
    int param;
    float from, to;
    const char* what;
};

struct Spec {
    std::string name;
    int type = 0;  // daw::fx::EffectType id, so the test can tell when an effect has no spec
    std::function<std::unique_ptr<Unit>()> make;

    // Musically typical settings: used for most checks and for the CPU figure.
    std::vector<float> typical;
    // Everything turned up as far as the UI allows: must stay finite and stable.
    std::vector<float> extreme;
    // Settings that should leave the sound untouched. Empty = no null test.
    std::vector<float> neutral;
    double nullDb = -120.0;  // the residual must be at least this far below the input

    // Peak out / peak in with `typical`, at most (dB). Catches runaway gain and instability.
    double maxGainDb = 12.0;
    // If set, these settings must never let a peak pass `ceilingDb` (dBFS), however hot the input.
    std::vector<float> ceilingParams;
    double ceilingDb = 0.0;

    // Seconds the tail may ring after the input stops before it must be below -120 dBFS.
    double tailSeconds = 1.0;

    // Different block sizes must agree to this level (dB below the signal). 0 = skip.
    double blockTolDb = -120.0;
    // Same sound in both sides must come out the same in both (to this level). 0 = skip.
    double stereoTolDb = -120.0;
    // reset() then the same input must match a fresh unit (to this level). 0 = skip.
    double resetTolDb = -120.0;

    std::vector<Jump> jumps;  // each must not click (see clicks below)
    double clickRatio = 4.0;  // allowed rise of the normalised second difference after a jump

    // Nonlinear effects: settings that drive the curve hard, and the worst alias allowed (dBc).
    std::vector<float> aliasParams;
    double aliasHz = 4987.0;  // test tone; a little off round numbers so aliases miss the overtones
    double aliasDb = -60.0;

    // Budget, percent of one desktop core at 48 kHz stereo with 192-frame blocks.
    // Phones are roughly 3-6x slower per core; see the playbook's CPU table.
    double cpuPct = 1.0;
    bool printResponse = true;  // print the response of `typical` (linear effects)
};

// ---- helpers -------------------------------------------------------------------------------

inline std::vector<float> padded(std::vector<float> p) {
    p.resize(kParamSlots, 0.0f);
    return p;
}

inline double db(double x) { return 20.0 * std::log10(std::max(x, 1e-30)); }

struct Stereo {
    std::vector<float> l, r;
    explicit Stereo(size_t n = 0) : l(n), r(n) {}
    size_t size() const { return l.size(); }
};

inline Stereo mono(const std::vector<float>& x) {
    Stereo s(x.size());
    s.l = x;
    s.r = x;
    return s;
}

inline std::vector<float> noise(size_t n, double amp, uint32_t seed = 1) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<float> u(-1.0f, 1.0f);
    std::vector<float> x(n);
    for (auto& v : x) v = static_cast<float>(amp) * u(rng);
    return x;
}

inline std::vector<float> sine(size_t n, double hz, double amp, double sr) {
    std::vector<float> x(n);
    for (size_t i = 0; i < n; ++i) x[i] = static_cast<float>(amp * std::sin(2 * kPi * hz * double(i) / sr));
    return x;
}

// Exponential sine sweep from f0 to f1 (Farina).
inline std::vector<float> sweep(size_t n, double f0, double f1, double amp, double sr) {
    std::vector<float> x(n);
    const double T = double(n) / sr, k = std::log(f1 / f0);
    for (size_t i = 0; i < n; ++i) {
        const double t = double(i) / sr;
        x[i] = static_cast<float>(amp * std::sin(2 * kPi * f0 * T / k * (std::exp(t / T * k) - 1.0)));
    }
    return x;
}

// Sum of log-spaced sines (40 Hz - 12 kHz), random phases, scaled to `peak`. A music-like,
// band-limited test signal for null tests.
inline std::vector<float> multisine(size_t n, double peak, double sr, uint32_t seed = 7) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> ph(0, 2 * kPi);
    std::vector<double> acc(n, 0.0);
    for (int k = 0; k < 24; ++k) {
        const double f = 40.0 * std::pow(12000.0 / 40.0, k / 23.0), p = ph(rng);
        for (size_t i = 0; i < n; ++i) acc[i] += std::sin(2 * kPi * f * double(i) / sr + p);
    }
    double m = 0;
    for (double v : acc) m = std::max(m, std::fabs(v));
    std::vector<float> x(n);
    for (size_t i = 0; i < n; ++i) x[i] = static_cast<float>(acc[i] / m * peak);
    return x;
}

// Runs `in` through a fresh (or given) unit in blocks. `blocks` cycles through block sizes.
inline Stereo render(Unit& u, const Stereo& in, const std::vector<float>& params,
                     const std::vector<int>& blocks = {192}) {
    Stereo out = in;
    const auto p = padded(params);
    size_t i = 0, b = 0;
    while (i < out.size()) {
        const int n = static_cast<int>(std::min<size_t>(size_t(blocks[b++ % blocks.size()]), out.size() - i));
        u.process(&out.l[i], &out.r[i], n, p.data());
        i += size_t(n);
    }
    return out;
}

inline double peak(const std::vector<float>& x, size_t from = 0, size_t to = SIZE_MAX) {
    double m = 0;
    for (size_t i = from; i < std::min(to, x.size()); ++i) m = std::max(m, double(std::fabs(x[i])));
    return m;
}

inline double rms(const std::vector<float>& x, size_t from = 0, size_t to = SIZE_MAX) {
    double s = 0;
    size_t n = 0;
    for (size_t i = from; i < std::min(to, x.size()); ++i, ++n) s += double(x[i]) * x[i];
    return n ? std::sqrt(s / double(n)) : 0.0;
}

// Residual of a against b (aligned), in dB below b's level.
inline double residualDb(const std::vector<float>& a, const std::vector<float>& b, size_t from, size_t to,
                         int lagA = 0) {
    double e = 0, s = 0;
    for (size_t i = from; i < to; ++i) {
        const double d = double(a[i + size_t(lagA)]) - b[i];
        e += d * d;
        s += double(b[i]) * b[i];
    }
    if (e == 0) return -400.0;
    return 10.0 * std::log10(e / std::max(s, 1e-30));
}

// Lag (0..maxLag) at which `y` best lines up with `x`.
inline int bestLag(const std::vector<float>& y, const std::vector<float>& x, int maxLag, size_t from, size_t len) {
    int best = 0;
    double bestC = -1e300;
    for (int lag = 0; lag <= maxLag; ++lag) {
        double c = 0;
        for (size_t i = from; i < from + len; ++i) c += double(y[i + size_t(lag)]) * x[i];
        if (c > bestC) { bestC = c; best = lag; }
    }
    return best;
}

// Hann-windowed single-bin DFT magnitude (Goertzel), as amplitude of a sine at `hz`.
inline double tone(const std::vector<float>& x, size_t from, size_t n, double hz, double sr) {
    const double w = 2 * kPi * hz / sr, c = 2 * std::cos(w);
    double s1 = 0, s2 = 0, wsum = 0;
    for (size_t i = 0; i < n; ++i) {
        const double win = 0.5 - 0.5 * std::cos(2 * kPi * double(i) / double(n - 1));
        wsum += win;
        const double s0 = x[from + i] * win + c * s1 - s2;
        s2 = s1;
        s1 = s0;
    }
    const double re = s1 - s2 * std::cos(w), im = s2 * std::sin(w);
    return 2.0 * std::sqrt(re * re + im * im) / wsum;
}

// ---- the bench -----------------------------------------------------------------------------

class Bench {
public:
    int failures = 0;

    void check(bool ok, const std::string& what, double value, const char* unit = "") {
        std::printf("%s %-64s %10.2f %s\n", ok ? "ok  " : "FAIL", what.c_str(), value, unit);
        if (!ok) ++failures;
    }
    void info(const std::string& what) { std::printf("     %s\n", what.c_str()); }

    void run(const Spec& s) {
        std::printf("\n== %s ==\n", s.name.c_str());
        for (double sr : {44100.0, 48000.0}) runAt(s, sr);
        // A high rate too, for effects that hard-code 48 kHz numbers somewhere.
        finiteAt(s, 96000.0);
        cpu(s);
    }

private:
    std::string tag(const Spec& s, double sr, const char* what) {
        char b[160];
        std::snprintf(b, sizeof b, "%s @%gk %s", s.name.c_str(), sr / 1000.0, what);
        return b;
    }

    // True when every sample is finite and none is subnormal.
    static bool clean(const Stereo& y, int* subnormals = nullptr) {
        int sub = 0;
        bool finite = true;
        for (const auto* ch : {&y.l, &y.r})
            for (float v : *ch) {
                if (!std::isfinite(v)) finite = false;
                if (std::fpclassify(v) == FP_SUBNORMAL) ++sub;
            }
        if (subnormals) *subnormals = sub;
        return finite && sub == 0;
    }

    void finiteAt(const Spec& s, double sr) {
        const size_t n = size_t(sr * 2);
        std::vector<std::pair<const char*, Stereo>> inputs;
        inputs.push_back({"full-scale sweep", mono(sweep(n, 20, std::min(20000.0, sr * 0.45), 1.0, sr))});
        inputs.push_back({"full-scale noise", Stereo{}});
        inputs.back().second.l = noise(n, 1.0, 3);
        inputs.back().second.r = noise(n, 1.0, 4);
        Stereo imp(n);
        imp.l[100] = imp.r[100] = 1.0f;
        inputs.push_back({"impulse", imp});
        inputs.push_back({"silence", Stereo(n)});
        // A DC step: catches filters and detectors that misbehave on offsets.
        Stereo dc(n);
        for (size_t i = n / 4; i < n; ++i) dc.l[i] = dc.r[i] = 0.5f;
        inputs.push_back({"DC step", dc});
        for (const auto* p : {&s.typical, &s.extreme}) {
            if (p->empty()) continue;
            for (const auto& [name, x] : inputs) {
                auto u = s.make();
                u->prepare(float(sr));
                int sub = 0;
                const bool ok = clean(render(*u, x, *p), &sub);
                check(ok, tag(s, sr, (std::string(p == &s.typical ? "typical " : "extreme ") + name +
                                      ": finite, no subnormals").c_str()), sub, "subnormals");
            }
        }
    }

    void runAt(const Spec& s, double sr) {
        finiteAt(s, sr);
        const size_t n = size_t(sr * 2);
        const auto music = multisine(n, 0.5, sr);

        // bounded
        {
            auto u = s.make();
            u->prepare(float(sr));
            const auto sw = sweep(n, 20, 20000, 0.25, sr);
            const auto y = render(*u, mono(sw), s.typical);
            const double g = db(std::max(peak(y.l), peak(y.r)) / 0.25);
            check(g <= s.maxGainDb, tag(s, sr, "typical sweep peak gain <= limit"), g, "dB");
        }
        // ceiling
        if (!s.ceilingParams.empty()) {
            auto u = s.make();
            u->prepare(float(sr));
            Stereo hot;
            hot.l = noise(n, 4.0, 11);  // +12 dBFS noise
            hot.r = sweep(n, 20, 20000, 4.0, sr);
            const auto y = render(*u, hot, s.ceilingParams);
            const double p = db(std::max(peak(y.l), peak(y.r)));
            check(p <= s.ceilingDb + 1e-6, tag(s, sr, "+12 dBFS in, peak stays under ceiling"), p, "dBFS");
        }
        // null
        if (!s.neutral.empty()) {
            auto u = s.make();
            u->prepare(float(sr));
            const auto y = render(*u, mono(music), s.neutral);
            const size_t from = n / 4, len = n / 2;
            const int lag = bestLag(y.l, music, int(sr * 0.1), from, 4096);
            const double r = residualDb(y.l, music, from, from + len, lag);
            char b[96];
            std::snprintf(b, sizeof b, "neutral settings null (latency %d samples)", lag);
            check(r <= s.nullDb, tag(s, sr, b), r, "dB");
        }
        // tail + denormal timing
        {
            auto u = s.make();
            u->prepare(float(sr));
            const size_t loud = size_t(sr), quiet = size_t(sr * (s.tailSeconds + 3.0));
            Stereo x(loud + quiet);
            const auto nz = noise(loud, 0.5, 21);
            for (size_t i = 0; i < loud; ++i) x.l[i] = x.r[i] = nz[i];
            Stereo y = x;
            const auto p = padded(s.typical);
            std::vector<double> tLoud, tQuiet;
            for (size_t i = 0; i < y.size(); i += 192) {
                const int k = int(std::min<size_t>(192, y.size() - i));
                const auto t0 = std::chrono::steady_clock::now();
                u->process(&y.l[i], &y.r[i], k, p.data());
                const double us = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - t0).count();
                (i < loud ? tLoud : tQuiet).push_back(us);
            }
            const size_t settle = loud + size_t(sr * s.tailSeconds);
            const double rest = db(std::max(peak(y.l, settle), peak(y.r, settle)));
            check(rest <= -120.0, tag(s, sr, "tail dies away to silence"), rest, "dBFS");
            auto median = [](std::vector<double> v) {
                std::nth_element(v.begin(), v.begin() + long(v.size() / 2), v.end());
                return v[v.size() / 2];
            };
            // Only the part well after the tail counts: by then any decaying state is tiny.
            std::vector<double> late(tQuiet.begin() + long(tQuiet.size() / 2), tQuiet.end());
            const double ratio = median(late) / std::max(median(tLoud), 0.05);
            check(ratio <= 3.0, tag(s, sr, "silent tail costs no more CPU (denormals)"), ratio, "x");
        }
        // blocks
        if (s.blockTolDb != 0) {
            auto a = s.make(), b = s.make();
            a->prepare(float(sr));
            b->prepare(float(sr));
            const auto ya = render(*a, mono(music), s.typical, {192});
            const auto yb = render(*b, mono(music), s.typical, {1, 7, 64, 333, 512, 31, 2048});
            const double r = residualDb(yb.l, ya.l, 0, n);
            check(r <= s.blockTolDb, tag(s, sr, "same result whatever the block size"), r, "dB");
        }
        // stereo
        if (s.stereoTolDb != 0) {
            auto u = s.make();
            u->prepare(float(sr));
            const auto y = render(*u, mono(music), s.typical);
            const double r = residualDb(y.r, y.l, 0, n);
            check(r <= s.stereoTolDb, tag(s, sr, "same in both sides -> same out"), r, "dB");
        }
        // reset
        if (s.resetTolDb != 0) {
            auto used = s.make(), fresh = s.make();
            used->prepare(float(sr));
            fresh->prepare(float(sr));
            Stereo junk;
            junk.l = noise(n / 2, 0.8, 5);
            junk.r = noise(n / 2, 0.8, 6);
            render(*used, junk, s.extreme.empty() ? s.typical : s.extreme);
            used->reset();
            const auto ya = render(*used, mono(music), s.typical);
            const auto yb = render(*fresh, mono(music), s.typical);
            const double r = residualDb(ya.l, yb.l, 0, n);
            check(r <= s.resetTolDb, tag(s, sr, "reset() forgets everything"), r, "dB");
        }
        // clicks
        for (const auto& j : s.jumps) clicks(s, sr, j);
        // aliasing
        if (!s.aliasParams.empty()) aliasing(s, sr);
        if (s.printResponse && sr == 48000.0) response(s, sr);
    }

    // A 220 Hz sine; partway through, one parameter jumps. A click shows up as a spike in the
    // second difference (a "corner" in the waveform), measured relative to the local level.
    // The spike after the jump is compared with the same window rendered with the new value
    // all along, so distortion the new setting is meant to add does not count, only the jump.
    // Tried at four points of the cycle, since a jump at a zero crossing hides a step.
    void clicks(const Spec& s, double sr, const Jump& j) {
        const size_t n = size_t(sr), w = size_t(sr * 0.05);
        const auto x = sine(n, 220, 0.25, sr);
        auto renderJump = [&](size_t at, bool jump) {
            auto u = s.make();
            u->prepare(float(sr));
            auto p = padded(s.typical);
            p[size_t(j.param)] = jump ? j.from : j.to;
            Stereo y = mono(x);
            for (size_t i = 0; i < n;) {
                if (i == at) p[size_t(j.param)] = j.to;
                const size_t end = i < at ? std::min(at, i + 192) : std::min(n, i + 192);
                u->process(&y.l[i], &y.r[i], int(end - i), p.data());
                i = end;
            }
            return y.l;
        };
        auto spike = [&](const std::vector<float>& y, size_t from, size_t to) {
            double d = 0;
            for (size_t i = from + 2; i < to; ++i) d = std::max(d, double(std::fabs(y[i] - 2 * y[i - 1] + y[i - 2])));
            return d / std::max(peak(y, from, to), 1e-9);
        };
        double worst = 0;
        for (int q = 0; q < 4; ++q) {
            const size_t at = n / 2 + 37 + size_t(q) * size_t(sr / 220 / 4);  // off block edges
            const auto y = renderJump(at, true), ref = renderJump(at, false);
            const double base = std::max(spike(y, at - w, at), spike(ref, at, at + w));
            worst = std::max(worst, spike(y, at, at + w) / std::max(base, 1e-12));
        }
        check(worst <= s.clickRatio, tag(s, sr, (std::string("no click when ") + j.what).c_str()), worst, "x");
    }

    // Drives a sine at aliasHz through the effect and looks at every frequency where one of its
    // overtones (up to the 60th) would land after folding around the sample rate. Real
    // overtones (multiples of the fundamental below Nyquist) are fine; folded ones are not
    // musically related to the note and sound harsh and out of tune.
    void aliasing(const Spec& s, double sr) {
        const double f0 = s.aliasHz;
        const size_t n = size_t(sr), from = n / 2, len = 16384;
        auto u = s.make();
        u->prepare(float(sr));
        const auto y = render(*u, mono(sine(n, f0, 0.5, sr)), s.aliasParams);
        const double fund = tone(y.l, from, len, f0, sr);
        double worst = -400, at = 0;
        for (int h = 2; h <= 60; ++h) {
            double f = std::fmod(h * f0, sr);
            if (f > sr / 2) f = sr - f;
            if (h * f0 < sr / 2 || f < 20) continue;  // a real overtone, or below hearing
            bool nearHarmonic = false;
            for (int k = 1; k * f0 < sr / 2; ++k) nearHarmonic |= std::fabs(f - k * f0) < 30;
            if (nearHarmonic) continue;
            const double d = db(tone(y.l, from, len, f, sr) / std::max(fund, 1e-12));
            if (d > worst) { worst = d; at = f; }
        }
        char b[96];
        std::snprintf(b, sizeof b, "aliasing of a %g Hz tone (worst at %.0f Hz)", f0, at);
        check(worst <= s.aliasDb, tag(s, sr, b), worst, "dBc");
    }

    void response(const Spec& s, double sr) {
        std::string line = "response:";
        for (double f : {31.5, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0}) {
            auto u = s.make();
            u->prepare(float(sr));
            const size_t n = size_t(sr / 2);
            const auto y = render(*u, mono(sine(n, f, 0.1, sr)), s.typical);
            char b[32];
            std::snprintf(b, sizeof b, " %g%s:%+.1f", f >= 1000 ? f / 1000 : f, f >= 1000 ? "k" : "",
                          db(rms(y.l, n / 2) / (0.1 / std::sqrt(2.0))));
            line += b;
        }
        info(line + " dB");
    }

    void cpu(const Spec& s) {
        const double sr = 48000.0, seconds = 10.0;
        for (const auto* p : {&s.typical, &s.extreme}) {
            if (p->empty()) continue;
            auto u = s.make();
            u->prepare(float(sr));
            Stereo x;
            x.l = noise(size_t(sr * seconds), 0.5, 31);
            x.r = noise(size_t(sr * seconds), 0.5, 32);
            render(*u, x, *p);  // warm up
            const auto t0 = std::chrono::steady_clock::now();
            render(*u, x, *p);
            const double sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
            const double pct = 100.0 * sec / seconds;
            check(pct <= s.cpuPct, s.name + (p == &s.typical ? " cpu, typical" : " cpu, extreme") +
                                       " (% of one core, real time)", pct, "%");
        }
    }
};

}  // namespace soundcheck
