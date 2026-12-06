// Sample chop: a sliced sampler channel plays slice i on key 60 + i at the sample's own pitch,
// a note's transpose (pitch >= 256, see kTuneBias) shifts just that note, keys outside the slices
// are silent, and a chop stops at the end of its note.
#include <cmath>
#include <cstdio>
#include <vector>

#include "DawCore.h"

using namespace daw;

static const int sr = 48000;
static const double freqs[4] = {200.0, 300.0, 450.0, 600.0};

static double goertzel(const std::vector<float>& x, size_t from, size_t to, double freq) {
    const double w = 2 * M_PI * freq / sr, c = 2 * std::cos(w);
    double s1 = 0, s2 = 0;
    for (size_t i = from; i < to && i < x.size(); ++i) {
        const double s = x[i] + c * s1 - s2;
        s2 = s1;
        s1 = s;
    }
    return std::sqrt(std::max(0.0, s1 * s1 + s2 * s2 - c * s1 * s2)) / std::max<size_t>(1, to - from);
}

static double rms(const std::vector<float>& x, size_t from, size_t to) {
    double e = 0;
    for (size_t i = from; i < to && i < x.size(); ++i) e += x[i] * x[i];
    return std::sqrt(e / std::max<size_t>(1, to - from));
}

// Renders one note (key, length in ticks) on a 4-slice channel at 120 bpm (one beat = 0.5 s).
static std::vector<float> play(int pitch, int lengthTicks) {
    Core core;
    core.setSampleRate(sr);
    core.setBpm(120);
    core.setChannelCount(1);
    core.setChannel(0, kSample, 0.8f, 0, false, false);
    // Four half-second tones back to back: one per slice.
    std::vector<float> s(sr * 2);
    for (size_t n = 0; n < s.size(); ++n) s[n] = 0.5f * std::sin(2 * M_PI * freqs[n / (sr / 2)] * n / sr);
    core.setSample(0, s, static_cast<float>(sr));
    const float edges[5] = {0.0f, 0.25f, 0.5f, 0.75f, 1.0f};
    core.setChannelSlices(0, edges, 5);
    core.setSequence({{0, 0, lengthTicks, pitch, 1.0f}}, kTicksPerBeat * 16);
    core.setPlaying(true);
    std::vector<float> buf(512), mono;
    for (int done = 0; done < sr; done += 256) {
        core.render(buf.data(), 256);
        core.collectGarbage();
        for (int i = 0; i < 256; ++i) mono.push_back(0.5f * (buf[i * 2] + buf[i * 2 + 1]));
    }
    return mono;
}

int main() {
    bool ok = true;
    // Each key plays its own slice: its tone is far stronger than the others'.
    for (int i = 0; i < 4; ++i) {
        const auto out = play(kSliceRootKey + i, kTicksPerBeat);
        const size_t a = sr / 20, b = sr * 2 / 5;
        double best = 0;
        int bestIdx = -1;
        for (int j = 0; j < 4; ++j) {
            const double g = goertzel(out, a, b, freqs[j]);
            if (g > best) { best = g; bestIdx = j; }
        }
        std::printf("key %d -> slice %d (%.4f)\n", kSliceRootKey + i, bestIdx, best);
        ok &= bestIdx == i && best > 0.01;
    }
    // Octave up on slice 1 (300 Hz -> 600 Hz) via the note transpose.
    {
        const auto out = play(kSliceRootKey + 1 + (12 + kTuneBias) * 256, kTicksPerBeat);
        const double up = goertzel(out, sr / 40, sr / 5, 600.0), orig = goertzel(out, sr / 40, sr / 5, 300.0);
        std::printf("octave up: 600 Hz %.4f vs 300 Hz %.4f\n", up, orig);
        ok &= up > 4 * orig;
    }
    // Keys past the last slice are silent.
    {
        const auto out = play(kSliceRootKey + 4, kTicksPerBeat);
        std::printf("outside key rms %.5f\n", rms(out, 0, out.size()));
        ok &= rms(out, 0, out.size()) < 1e-4;
    }
    // A short note (an eighth = 0.25 s) cuts the chop off; a full one rings to the slice end.
    {
        const auto shortNote = play(kSliceRootKey, kTicksPerBeat / 2);
        const auto longNote = play(kSliceRootKey, kTicksPerBeat * 4);
        const double s = rms(shortNote, sr * 3 / 10, sr * 45 / 100), l = rms(longNote, sr * 3 / 10, sr * 45 / 100);
        const double tail = rms(longNote, sr * 55 / 100, sr * 9 / 10);
        std::printf("gate: short %.5f long %.5f, after slice end %.5f\n", s, l, tail);
        ok &= s < 1e-3 && l > 0.1 && tail < 1e-3;
    }
    std::printf(ok ? "PASS\n" : "FAIL\n");
    return ok ? 0 : 1;
}
