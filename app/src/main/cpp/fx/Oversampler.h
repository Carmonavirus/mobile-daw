// Polyphase oversampler: runs a per-sample nonlinear process at kFactor x the host rate, so
// the overtones a curve makes are filtered out before they fold back below Nyquist. The same
// Kaiser-windowed sinc as the Soft Clipper (see the playbook, "Nonlinearities and aliasing").
// Header only, portable C++, no allocation.
//
//   Oversampler<2, 64> os;
//   float up[2];
//   os.up(ch, x, up);           // one host sample -> kFactor samples
//   ... process up[0..F-1] ...
//   y = os.down(ch, up);        // kFactor samples -> one host sample
//
// Latency: (kTaps - 1) / kFactor host samples, the same for every channel.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>

namespace daw::fx {

template <int kFactor, int kTaps, int kChannels = 2>
class Oversampler {
public:
    static constexpr int kPhaseTaps = kTaps / kFactor;
    static_assert(kTaps % kFactor == 0, "taps must split evenly into phases");

    Oversampler() {
        constexpr double kPi = 3.14159265358979323846;
        // Low-pass at the host Nyquist, pulled in a little so the transition band ends there.
        const double cutoff = 0.5 / kFactor * 0.9;
        const double beta = 7.0;  // about 70 dB stop band
        const double mid = (kTaps - 1) / 2.0;
        std::array<double, kTaps> h{};
        double sum = 0.0;
        for (int i = 0; i < kTaps; ++i) {
            const double t = i - mid;
            const double sinc = t == 0.0 ? 2.0 * cutoff : std::sin(2.0 * kPi * cutoff * t) / (kPi * t);
            const double r = t / mid;
            const double w = besselI0(beta * std::sqrt(std::max(0.0, 1.0 - r * r))) / besselI0(beta);
            h[static_cast<size_t>(i)] = sinc * w;
            sum += h[static_cast<size_t>(i)];
        }
        for (int i = 0; i < kTaps; ++i) fir_[static_cast<size_t>(i)] = static_cast<float>(h[static_cast<size_t>(i)] / sum);
    }

    void reset() {
        for (auto& c : ch_) c = Channel{};
    }

    static constexpr float latency() { return (kTaps - 1) / static_cast<float>(kFactor); }

    // One host sample in, kFactor oversampled samples out (zero-stuffed, polyphase).
    void up(int channel, float x, float* out) {
        Channel& c = ch_[channel];
        c.upPos = (c.upPos + kPhaseTaps - 1) % kPhaseTaps;
        c.up[static_cast<size_t>(c.upPos)] = x;
        c.up[static_cast<size_t>(c.upPos + kPhaseTaps)] = x;
        const float* hist = &c.up[static_cast<size_t>(c.upPos)];
        for (int phase = 0; phase < kFactor; ++phase) {
            float s = 0.0f;
            for (int k = 0; k < kPhaseTaps; ++k) s += fir_[static_cast<size_t>(phase + k * kFactor)] * hist[k];
            out[phase] = s * static_cast<float>(kFactor);
        }
    }

    // kFactor oversampled samples in, one host sample out.
    float down(int channel, const float* in) {
        Channel& c = ch_[channel];
        for (int phase = 0; phase < kFactor; ++phase) {
            c.downPos = (c.downPos + kTaps - 1) % kTaps;
            c.down[static_cast<size_t>(c.downPos)] = in[phase];
            c.down[static_cast<size_t>(c.downPos + kTaps)] = in[phase];
        }
        const float* d = &c.down[static_cast<size_t>(c.downPos)];
        float out = 0.0f;
        for (int k = 0; k < kTaps; ++k) out += fir_[static_cast<size_t>(k)] * d[k];
        return out;
    }

private:
    static double besselI0(double x) {
        double sum = 1.0, term = 1.0;
        for (int k = 1; k < 32; ++k) {
            term *= (x / (2.0 * k)) * (x / (2.0 * k));
            sum += term;
            if (term < 1e-12 * sum) break;
        }
        return sum;
    }

    struct Channel {
        std::array<float, kPhaseTaps * 2> up{};
        std::array<float, kTaps * 2> down{};
        int upPos = 0;
        int downPos = 0;
    };
    std::array<float, kTaps> fir_{};
    std::array<Channel, kChannels> ch_{};
};

}  // namespace daw::fx
