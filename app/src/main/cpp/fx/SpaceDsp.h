// Small building blocks shared by the Reverb and the Delay: a parameter glide, a TPT
// state-variable filter (stable when its cutoff moves), and a 4-point Hermite read from a
// power-of-two ring buffer. Portable C++, header only.
#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

#include "Denormal.h"

namespace daw::fx::space {

constexpr float kPi = 3.14159265358979f;

// One-pole glide toward a target, snapped once it is within a hair so the glide ends.
struct Glide {
    float value = 0.0f;
    float k = 0.0f;
    void setTime(float seconds, float sampleRate) { k = 1.0f - std::exp(-1.0f / (seconds * sampleRate)); }
    float step(float target) {
        value += (target - value) * k;
        if (std::fabs(target - value) < 1e-6f * (1.0f + std::fabs(target))) value = target;
        return value;
    }
    // Advance n samples at once (used on a fixed control grid): the same glide, in one step.
    float stepN(float target, int n) {
        const float kn = 1.0f - std::pow(1.0f - k, static_cast<float>(n));
        value += (target - value) * kn;
        if (std::fabs(target - value) < 1e-6f * (1.0f + std::fabs(target))) value = target;
        return value;
    }
};

// Topology-preserving-transform state-variable filter (Zavalishin / Simper), 12 dB/oct.
// Low-pass and high-pass from one structure; Q fixed at Butterworth (no resonant bump).
struct Svf {
    float g = 0.0f, k = 1.41421356f, a1 = 0.0f, a2 = 0.0f, a3 = 0.0f;
    float ic1 = 0.0f, ic2 = 0.0f;
    void set(float hz, float sampleRate) {
        hz = std::clamp(hz, 10.0f, 0.49f * sampleRate);
        g = std::tan(kPi * hz / sampleRate);
        a1 = 1.0f / (1.0f + g * (g + k));
        a2 = g * a1;
        a3 = g * a2;
    }
    // Returns the low-pass; `high` receives the high-pass.
    inline float run(float x, float& high) {
        const float v3 = x - ic2;
        const float v1 = a1 * ic1 + a2 * v3;
        const float v2 = ic2 + a2 * ic1 + a3 * v3;
        ic1 = 2.0f * v1 - ic1;
        ic2 = 2.0f * v2 - ic2;
        // A bright filter rings down within a few samples, so its state can reach the
        // subnormal range inside one block: snap it per sample, not just per block.
        if (std::fabs(ic1) < 1e-15f) ic1 = 0.0f;
        if (std::fabs(ic2) < 1e-15f) ic2 = 0.0f;
        high = x - k * v1 - v2;
        return v2;
    }
    inline float low(float x) {
        float h;
        return run(x, h);
    }
    inline float highPass(float x) {
        float h;
        run(x, h);
        return h;
    }
    void clear() { ic1 = ic2 = 0.0f; }
    void flush() {
        flushDenormal(ic1);
        flushDenormal(ic2);
    }
};

// Ring buffer with a power-of-two size and fractional reads.
struct Ring {
    std::vector<float> buf;
    int mask = 0;
    int write = 0;
    void allocate(int minSize) {
        int n = 1;
        while (n < minSize) n <<= 1;
        buf.assign(static_cast<size_t>(n), 0.0f);
        mask = n - 1;
        write = 0;
    }
    void clear() {
        std::fill(buf.begin(), buf.end(), 0.0f);
        write = 0;
    }
    int size() const { return mask + 1; }
    // Values far below hearing are stored as 0, so recirculating echoes never go subnormal.
    inline void push(float x) {
        if (std::fabs(x) < 1e-15f) x = 0.0f;
        buf[static_cast<size_t>(write)] = x;
        write = (write + 1) & mask;
    }
    // Sample written `d` samples ago (d >= 1 is the last one pushed).
    inline float tap(int d) const { return buf[static_cast<size_t>((write - d) & mask)]; }
    // Fractional delay (>= 2), 4-point Hermite: smooth when the delay is modulated.
    inline float read(float delay) const {
        const int i = static_cast<int>(delay);
        const float f = delay - static_cast<float>(i);
        const float xm1 = tap(i - 1), x0 = tap(i), x1 = tap(i + 1), x2 = tap(i + 2);
        const float c1 = 0.5f * (x1 - xm1);
        const float c2 = xm1 - 2.5f * x0 + 2.0f * x1 - 0.5f * x2;
        const float c3 = 0.5f * (x2 - xm1) + 1.5f * (x0 - x1);
        return ((c3 * f + c2) * f + c1) * f + x0;
    }
};

// Mix law shared by both effects: the dry signal stays at full level up to 50% and the wet
// signal reaches full level at 50%, so a little reverb never makes the dry sound quieter.
inline float dryGain(float mix) { return std::min(1.0f, 2.0f * (1.0f - mix)); }
inline float wetGain(float mix) { return std::min(1.0f, 2.0f * mix); }

}  // namespace daw::fx::space
