// Functional tests for the Reverb and the Delay: that each knob does what it says (RT60 really
// is the Decay time, echoes land exactly on time, ping-pong alternates, ducking dips...). The
// sound check bench (soundcheck_test.cpp) covers the generic safety checks. Writes
// out/reverb_*.wav and out/delay_*.wav so the result can be heard.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <random>
#include <vector>

#include "fx/Delay.h"
#include "fx/Reverb.h"

using namespace daw::fx;

static int failures = 0;
static void check(bool ok, const char* what, double value) {
    std::printf("%s %-62s %.3f\n", ok ? "ok  " : "FAIL", what, value);
    if (!ok) ++failures;
}

constexpr float kSr = 48000.0f;
constexpr double kPi = 3.14159265358979;

static void writeWav(const char* path, const std::vector<float>& l, const std::vector<float>& r) {
    FILE* f = std::fopen(path, "wb");
    if (!f) return;
    auto w32 = [&](uint32_t v) { std::fwrite(&v, 4, 1, f); };
    auto w16 = [&](uint16_t v) { std::fwrite(&v, 2, 1, f); };
    const uint32_t bytes = static_cast<uint32_t>(l.size() * 4);
    std::fwrite("RIFF", 1, 4, f); w32(36 + bytes); std::fwrite("WAVEfmt ", 1, 8, f);
    w32(16); w16(1); w16(2); w32(48000); w32(48000 * 4); w16(4); w16(16);
    std::fwrite("data", 1, 4, f); w32(bytes);
    for (size_t i = 0; i < l.size(); ++i)
        for (float s : {l[i], r[i]}) w16(static_cast<uint16_t>(static_cast<int16_t>(std::clamp(s, -1.f, 1.f) * 32767)));
    std::fclose(f);
}

struct Stereo {
    std::vector<float> l, r;
    explicit Stereo(size_t n) : l(n), r(n) {}
};

template <class Fx>
static void run(Fx& fx, Stereo& x, const std::vector<float>& p) {
    std::vector<float> params(64, 0.0f);
    std::copy(p.begin(), p.end(), params.begin());
    for (size_t i = 0; i < x.l.size(); i += 256) {
        const int n = int(std::min<size_t>(256, x.l.size() - i));
        fx.process(&x.l[i], &x.r[i], n, params.data());
    }
}

// Reverb params in ReverbParam order.
static std::vector<float> rev(float predelay, float size, float decay, float damping, float bass, float diffusion,
                              float early, float mod, float lowCut, float highCut, float width, float mix) {
    return {predelay, size, decay, damping, bass, diffusion, early, mod, lowCut, highCut, width, mix};
}
static std::vector<float> dly(float tl, float tr, float fb, float mode, float lo, float hi, float drive, float wow,
                              float duck, float width, float mix) {
    return {tl, tr, fb, float(mode), lo, hi, drive, wow, duck, width, mix};
}

// RT60 from an impulse response by Schroeder backward integration (T20: -5 to -25 dB, x3).
static double rt60(const std::vector<float>& l, const std::vector<float>& r) {
    std::vector<double> e(l.size());
    double acc = 0;
    for (size_t i = l.size(); i-- > 0;) {
        acc += double(l[i]) * l[i] + double(r[i]) * r[i];
        e[i] = acc;
    }
    const double total = e[0];
    double t5 = -1, t25 = -1;
    for (size_t i = 0; i < e.size(); ++i) {
        const double d = 10 * std::log10(std::max(e[i] / total, 1e-30));
        if (t5 < 0 && d <= -5) t5 = double(i) / kSr;
        if (t25 < 0 && d <= -25) { t25 = double(i) / kSr; break; }
    }
    return (t25 - t5) * 3.0;
}

// Energy above `hz` (crude one-pole high-pass) in [from, to).
static double highEnergy(const std::vector<float>& x, size_t from, size_t to, double hz) {
    const double a = std::exp(-2 * kPi * hz / kSr);
    double lp = 0, e = 0;
    for (size_t i = 0; i < to; ++i) {
        lp = (1 - a) * x[i] + a * lp;
        if (i >= from) e += (x[i] - lp) * (x[i] - lp);
    }
    return e;
}

static size_t firstAbove(const std::vector<float>& x, float level, size_t from = 0) {
    for (size_t i = from; i < x.size(); ++i)
        if (std::fabs(x[i]) > level) return i;
    return x.size();
}

static size_t peakIndex(const std::vector<float>& x, size_t from, size_t to) {
    size_t best = from;
    for (size_t i = from; i < to; ++i)
        if (std::fabs(x[i]) > std::fabs(x[best])) best = i;
    return best;
}

int main() {
    // ---- Reverb
    for (float decay : {1.0f, 4.0f}) {
        Reverb rv;
        rv.prepare(kSr);
        Stereo x(size_t(kSr * (decay + 2)));
        x.l[0] = x.r[0] = 1.0f;
        // Wet only, no early reflections, flat filters and no damping: the tail alone.
        run(rv, x, rev(0, 0.5f, decay, 20000, 1, 0.8f, 0, 0, 20, 20000, 1, 1));
        const double t = rt60(x.l, x.r);
        char b[96];
        std::snprintf(b, sizeof b, "reverb: measured RT60 matches Decay %.0f s (within 20%%)", decay);
        check(std::fabs(t - decay) <= 0.2 * decay, b, t);
    }
    {
        // Damping: a low setting leaves much less treble late in the tail.
        auto tailHighs = [](float damping) {
            Reverb rv;
            rv.prepare(kSr);
            Stereo x(size_t(kSr * 2));
            x.l[0] = x.r[0] = 1.0f;
            run(rv, x, rev(0, 0.5f, 2.0f, damping, 1, 0.8f, 0, 0, 20, 20000, 1, 1));
            return highEnergy(x.l, size_t(kSr * 0.6), size_t(kSr * 1.2), 4000);
        };
        const double ratio = 10 * std::log10(tailHighs(2000) / tailHighs(20000));
        check(ratio < -10, "reverb: Damping 2 kHz darkens the tail (dB of highs vs off)", ratio);
    }
    {
        // Bass decay x2: lows ring longer than with x0.5.
        auto lateLows = [](float bass) {
            Reverb rv;
            rv.prepare(kSr);
            Stereo x(size_t(kSr * 3));
            x.l[0] = x.r[0] = 1.0f;
            run(rv, x, rev(0, 0.5f, 1.5f, 20000, bass, 0.8f, 0, 0, 20, 20000, 1, 1));
            const double all = highEnergy(x.l, size_t(kSr * 1.5), size_t(kSr * 2.5), 1);
            return all - highEnergy(x.l, size_t(kSr * 1.5), size_t(kSr * 2.5), 300);
        };
        const double ratio = 10 * std::log10(lateLows(2.0f) / lateLows(0.5f));
        check(ratio > 10, "reverb: Bass x2 keeps more low end late in the tail than x0.5 (dB)", ratio);
    }
    {
        Reverb rv;
        rv.prepare(kSr);
        Stereo x(static_cast<size_t>(kSr));
        x.l[0] = x.r[0] = 1.0f;
        run(rv, x, rev(80, 0.5f, 1.5f, 8000, 1, 0.8f, 1, 0.3f, 20, 20000, 1, 1));
        const double ms = 1000.0 * double(std::min(firstAbove(x.l, 1e-4f), firstAbove(x.r, 1e-4f))) / kSr;
        check(ms >= 79 && ms <= 90, "reverb: nothing comes back before the 80 ms pre-delay (ms)", ms);
    }
    {
        Reverb rv;
        rv.prepare(kSr);
        Stereo x(static_cast<size_t>(kSr));
        std::mt19937 rng(3);
        std::uniform_real_distribution<float> u(-0.5f, 0.5f);
        for (size_t i = 0; i < x.l.size() / 4; ++i) { x.l[i] = u(rng); x.r[i] = u(rng); }
        run(rv, x, rev(20, 0.7f, 2, 8000, 1, 0.8f, 0.5f, 0.5f, 100, 12000, 0, 1));
        double diff = 0;
        for (size_t i = 0; i < x.l.size(); ++i) diff = std::max(diff, double(std::fabs(x.l[i] - x.r[i])));
        check(diff < 1e-6, "reverb: Width 0 gives a mono reverb", diff);
    }
    {
        // A snare-like burst through a vocal-plate-ish setting, to listen to.
        Reverb rv;
        rv.prepare(kSr);
        Stereo x(size_t(kSr * 4));
        std::mt19937 rng(9);
        std::uniform_real_distribution<float> u(-1.f, 1.f);
        for (int hit = 0; hit < 4; ++hit)
            for (size_t i = 0; i < 4000; ++i) {
                const float env = std::exp(-float(i) / 900.0f) * 0.5f;
                const size_t at = size_t(hit) * size_t(kSr / 2) + i;
                x.l[at] = x.r[at] = env * (u(rng) + float(std::sin(2 * kPi * 190 * double(i) / kSr)));
            }
        run(rv, x, rev(20, 0.6f, 2.2f, 7000, 1, 0.85f, 0.5f, 0.3f, 200, 10000, 1, 0.35f));
        bool finite = true;
        for (size_t i = 0; i < x.l.size(); ++i) finite &= std::isfinite(x.l[i]) && std::isfinite(x.r[i]);
        check(finite, "reverb: snare loop stays finite", finite);
        writeWav("out/reverb_snare.wav", x.l, x.r);
    }

    // ---- Delay
    {
        Delay d;
        d.prepare(kSr);
        Stereo x(static_cast<size_t>(kSr));
        x.l[0] = x.r[0] = 1.0f;
        run(d, x, dly(0.25f, 0.25f, 0.5f, kDelayStereo, 20, 20000, 0, 0, 0, 1, 1));
        const size_t first = peakIndex(x.l, 1, size_t(kSr * 0.4));
        check(first == size_t(kSr * 0.25f), "delay: first echo lands exactly on 250 ms (samples)", double(first));
        const size_t second = peakIndex(x.l, size_t(kSr * 0.4), size_t(kSr * 0.6));
        // Within a sample: each pass goes through the loop's (wide open) filters again.
        check(second >= size_t(kSr * 0.5f) && second <= size_t(kSr * 0.5f) + 1, "delay: second echo on 500 ms (samples)", double(second));
        const double ratio = std::fabs(x.l[second]) / std::fabs(x.l[first]);
        check(std::fabs(ratio - 0.5 * 0.98) < 0.03, "delay: second echo is Feedback x the first", ratio);
    }
    {
        Delay d;
        d.prepare(kSr);
        Stereo x(static_cast<size_t>(kSr));
        x.l[0] = x.r[0] = 1.0f;
        run(d, x, dly(0.2f, 0.2f, 0.6f, kDelayPingPong, 20, 20000, 0, 0, 0, 1, 1));
        const size_t e1 = size_t(kSr * 0.2f), e2 = size_t(kSr * 0.4f);
        const bool ok = std::fabs(x.l[e1]) > 0.4f && std::fabs(x.r[e1]) < 1e-4f && std::fabs(x.r[e2]) > 0.2f &&
                        std::fabs(x.l[e2]) < 1e-4f;
        check(ok, "delay: ping-pong goes left, then right", x.r[e2]);
    }
    {
        Delay d;
        d.prepare(kSr);
        Stereo x(static_cast<size_t>(kSr));
        x.l[0] = 1.0f;  // left only in
        run(d, x, dly(0.1f, 0.3f, 0.5f, kDelayMono, 150, 8000, 0.3f, 0.3f, 0, 1, 1));
        double diff = 0;
        for (size_t i = 0; i < x.l.size(); ++i) diff = std::max(diff, double(std::fabs(x.l[i] - x.r[i])));
        check(diff < 1e-6, "delay: mono mode puts the same echo in both sides", diff);
    }
    {
        // Ducking: with a steady tone playing, the echoes are much quieter; they return in the gap.
        auto echoLevel = [](float duck, bool inGap) {
            Delay d;
            d.prepare(kSr);
            Stereo x(size_t(kSr * 2));
            for (size_t i = 0; i < size_t(kSr); ++i) x.l[i] = x.r[i] = 0.3f * float(std::sin(2 * kPi * 440 * double(i) / kSr));
            run(d, x, dly(0.15f, 0.15f, 0.5f, kDelayStereo, 20, 20000, 0, 0, duck, 1, 1));  // wet only
            const size_t from = inGap ? size_t(kSr * 1.6) : size_t(kSr * 0.5), to = from + size_t(kSr * 0.2);
            double e = 0;
            for (size_t i = from; i < to; ++i) e += double(x.l[i]) * x.l[i];
            return 10 * std::log10(e + 1e-30);
        };
        const double dip = echoLevel(1, false) - echoLevel(0, false);
        check(dip < -9, "delay: Ducking 100% dips the echoes under the input (dB)", dip);
        const double gap = echoLevel(1, true) - echoLevel(0, true);
        check(gap > -2, "delay: ...and they swell back up in the gap (dB)", gap);
    }
    {
        // Feedback at 100% with full drive and a loud burst: long, but bounded and finite.
        Delay d;
        d.prepare(kSr);
        Stereo x(size_t(kSr * 20));
        std::mt19937 rng(5);
        std::uniform_real_distribution<float> u(-1.f, 1.f);
        for (size_t i = 0; i < size_t(kSr); ++i) { x.l[i] = u(rng); x.r[i] = u(rng); }
        run(d, x, dly(0.05f, 0.07f, 1, kDelayStereo, 20, 20000, 1, 1, 0, 1, 1));
        double peak = 0;
        bool finite = true;
        for (size_t i = 0; i < x.l.size(); ++i) {
            finite &= std::isfinite(x.l[i]) && std::isfinite(x.r[i]);
            peak = std::max(peak, double(std::max(std::fabs(x.l[i]), std::fabs(x.r[i]))));
        }
        check(finite && peak < 4.0, "delay: 100% feedback + full drive never runs away (peak)", peak);
        double late = 0;
        for (size_t i = size_t(kSr * 19); i < x.l.size(); ++i) late = std::max(late, double(std::fabs(x.l[i])));
        check(late < peak * 0.5, "delay: ...and it still fades (peak in the last second)", late);
    }
    {
        // Time change while repeats ring: crossfades, so no sample jumps more than the music does.
        Delay d;
        d.prepare(kSr);
        Stereo x(size_t(kSr * 3));
        for (size_t i = 0; i < size_t(kSr); ++i) x.l[i] = x.r[i] = 0.3f * float(std::sin(2 * kPi * 330 * double(i) / kSr));
        std::vector<float> p(64, 0.0f);
        const auto a = dly(0.375f, 0.375f, 0.5f, kDelayStereo, 150, 6000, 0.2f, 0, 0, 1, 1);
        std::copy(a.begin(), a.end(), p.begin());
        double worst = 0;
        float prev = 0;
        for (size_t i = 0; i < x.l.size(); i += 128) {
            if (i == size_t(kSr * 1.5)) p[kDlyTimeL] = p[kDlyTimeR] = 0.25f;
            d.process(&x.l[i], &x.r[i], 128, p.data());
            for (size_t k = i; k < i + 128; ++k) {
                worst = std::max(worst, double(std::fabs(x.l[k] - prev)));
                prev = x.l[k];
            }
        }
        // A 330 Hz sine at <= ~0.6 moves at most ~0.026 per sample.
        check(worst < 0.05, "delay: changing the time while echoing doesn't jump (max step)", worst);
    }
    {
        // A vocal-ish phrase through a 1/8 dotted tape echo, to listen to.
        Delay d;
        d.prepare(kSr);
        Stereo x(size_t(kSr * 4));
        const float notes[] = {220, 247, 262, 294};
        for (int k = 0; k < 4; ++k)
            for (size_t i = 0; i < size_t(kSr * 0.25); ++i) {
                const size_t at = size_t(k) * size_t(kSr * 0.5) + i;
                const float env = std::min(1.0f, float(i) / 400.0f) * std::exp(-float(i) / 6000.0f);
                x.l[at] = x.r[at] = 0.4f * env * float(std::sin(2 * kPi * notes[k] * double(i) / kSr));
            }
        run(d, x, dly(0.375f, 0.39f, 0.45f, kDelayPingPong, 200, 5000, 0.4f, 0.3f, 0.5f, 1, 0.35f));
        writeWav("out/delay_tape.wav", x.l, x.r);
    }

    std::printf(failures ? "\n%d check(s) failed\n" : "\nall reverb/delay checks passed\n", failures);
    return failures ? 1 : 0;
}
