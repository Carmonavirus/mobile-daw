// TimeStretch: right length, right pitch, hits stay in time, stereo stays put.
#include "TimeStretch.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

namespace {
constexpr double kSr = 44100.0, kPi = 3.14159265358979;
int failures = 0;
void check(bool ok, const char* what, double value) {
    std::printf("%s: %s (%.4f)\n", ok ? "ok" : "FAIL", what, value);
    if (!ok) ++failures;
}

std::vector<float> tone(double hz, size_t n, double level = 0.4) {
    std::vector<float> x(n);
    for (size_t i = 0; i < n; ++i) x[i] = static_cast<float>(level * std::sin(2 * kPi * hz * static_cast<double>(i) / kSr));
    return x;
}

double rms(const std::vector<float>& x, size_t from, size_t to) {
    double s = 0;
    for (size_t i = from; i < to; ++i) s += double(x[i]) * x[i];
    return std::sqrt(s / static_cast<double>(to - from));
}

// Average frequency over the middle half, from upward zero crossings.
double frequency(const std::vector<float>& x) {
    double first = -1, last = -1;
    int count = 0;
    for (size_t i = x.size() / 4; i + 1 < x.size() * 3 / 4; ++i)
        if (x[i] < 0 && x[i + 1] >= 0) {
            const double at = static_cast<double>(i) + x[i] / double(x[i] - x[i + 1]);
            if (first < 0) first = at; else ++count;
            last = at;
        }
    return count > 0 ? count * kSr / (last - first) : 0;
}

double cents(double hz, double want) { return 1200 * std::log2(std::max(1e-6, hz) / want); }
double db(double ratio) { return 20 * std::log10(std::max(1e-9, ratio)); }
} // namespace

int main() {
    using mdl::audio::stretch;
    const size_t n = static_cast<size_t>(kSr * 4);

    for (double factor : {0.5, 0.9296, 1.0, 1.25, 1.8595}) {
        for (double shift : {0.0, -600.0, 300.0}) {
            const auto in = tone(440, n);
            const auto out = stretch({in}, kSr, factor, shift)[0];
            std::printf("-- x%.4f, %+.0f cents\n", factor, shift);
            check(std::abs(double(out.size()) - double(n) * factor) <= 1, "length (samples)", double(out.size()));
            check(std::abs(cents(frequency(out), 440 * std::pow(2.0, shift / 1200))) < 5, "pitch (cents off)",
                  cents(frequency(out), 440 * std::pow(2.0, shift / 1200)));
            const double level = db(rms(out, out.size() / 4, out.size() * 3 / 4) / rms(in, n / 4, n * 3 / 4));
            check(std::abs(level) < 1, "level (dB)", level);
        }
    }

    // Decaying noise-like hits every half second, the first one right at the start: they land at
    // [factor] times their old places.
    for (double factor : {0.9296, 1.25}) {
        std::vector<float> in(n, 0.0f);
        const size_t every = static_cast<size_t>(kSr / 2);
        unsigned seed = 1;
        for (size_t i = 0; i < n; ++i) {
            seed = seed * 1664525u + 1013904223u;
            in[i] = static_cast<float>((double(seed >> 8) / 8388608.0 - 1.0) * 0.5 * std::exp(-double(i % every) / (kSr * 0.03)));
        }
        const auto out = stretch({in}, kSr, factor, 0)[0];
        double worst = 0;
        for (int hit = 1; hit < 8; ++hit) {
            const double want = hit * double(every) * factor;
            // Loudest 5 ms around where it should be.
            double best = 0, at = 0;
            const size_t w = static_cast<size_t>(kSr * 0.005);
            for (size_t s = static_cast<size_t>(want - kSr * 0.08); s < static_cast<size_t>(want + kSr * 0.08); s += w / 4)
                if (const double r = rms(out, s, s + w); r > best) { best = r; at = double(s); }
            worst = std::max(worst, std::abs(at - want) / kSr * 1000);
        }
        check(worst < 20, "hits stay in time (worst ms)", worst);
        const double first = db(rms(out, 0, static_cast<size_t>(kSr * 0.05)) / rms(in, 0, static_cast<size_t>(kSr * 0.05)));
        check(std::abs(first) < 6, "the first hit is still there (dB)", first);
    }

    // Stereo: the same in both sides stays the same; a side 6 dB down stays 6 dB down.
    {
        auto left = tone(330, n);
        for (size_t i = 0; i < n; ++i) left[i] += 0.2f * static_cast<float>(std::sin(2 * kPi * 1234.5 * double(i) / kSr));
        auto right = left;
        auto out = stretch({left, right}, kSr, 0.93, -600);
        double diff = 0;
        for (size_t i = 0; i < out[0].size(); ++i) diff = std::max(diff, double(std::abs(out[0][i] - out[1][i])));
        check(diff < 1e-3, "same in both sides stays the same (difference)", diff);
        for (auto& s : right) s *= 0.5f;
        out = stretch({left, right}, kSr, 0.93, 0);
        const double balance = db(rms(out[1], 1000, out[1].size() - 1000) / rms(out[0], 1000, out[0].size() - 1000));
        check(std::abs(balance + 6.02) < 0.3, "balance kept (dB)", balance);
    }

    // Short and empty sounds.
    check(stretch({tone(440, 300)}, kSr, 1.5, 0)[0].size() == 450, "a 7 ms sound", 450);
    check(stretch({{}}, kSr, 1.5, 0)[0].empty(), "an empty sound", 0);

    std::printf(failures ? "TIME STRETCH TEST FAILED (%d)\n" : "time stretch test passed\n", failures);
    return failures ? 1 : 0;
}
