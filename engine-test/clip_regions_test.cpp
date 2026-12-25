// Shared audio-clip slots (ClipSlots.kt): one sample slot plays many playlist clips, each a region
// of its sample on key 60 + i. Two files are packed into one sample at different sample rates.
// Checks: each key plays its own region at its file's rate, regions overlap without choking each
// other, many short clips in a row all sound, keys past the regions are silent, and starting
// playback in the middle of a clip plays it from there.
#include <cmath>
#include <cstdio>
#include <vector>

#include "DawCore.h"

using namespace daw;

static const int sr = 48000;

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

// File A: 2 s of 200 Hz at packRate. File B: 2 s of 300 Hz at packRate / 2. Packed A, gap, B.
// packRate 48 kHz matches the output; 44.1 kHz (most imported files) makes setSample resample
// the pack, and the regions (given in the pack's own frames) must still land and play in time.
static int packRate = sr;

static Core* makeCore() {
    const int rateB = packRate / 2;
    const int lenA = packRate * 2, gap = 64, lenB = rateB * 2;
    auto* core = new Core();
    core->setSampleRate(sr);
    core->setBpm(120);  // one beat = 0.5 s = kTicksPerBeat ticks
    core->setChannelCount(1);
    core->setChannel(0, kSample, 0.8f, 0, false, false);
    core->setChannelSampler(0, false, 0.0f, 1.0f, 0, 0, 0, 0, 1.0f, 0.005f, 0, 0, false);
    core->setChannelClip(0, true);
    std::vector<float> s(static_cast<size_t>(lenA + gap + lenB), 0.0f);
    for (int n = 0; n < lenA; ++n) s[static_cast<size_t>(n)] = 0.5f * std::sin(2 * M_PI * 200.0 * n / packRate);
    for (int n = 0; n < lenB; ++n) s[static_cast<size_t>(lenA + gap + n)] = 0.5f * std::sin(2 * M_PI * 300.0 * n / rateB);
    core->setSample(0, s, static_cast<float>(packRate));
    const float a0 = 0, b0 = static_cast<float>(lenA + gap);
    const float regions[] = {
        a0, a0 + lenA, static_cast<float>(packRate),          // key 60: all of A
        b0, b0 + lenB, static_cast<float>(rateB),             // key 61: all of B
        b0 + lenB / 4.0f, b0 + lenB / 2.0f, static_cast<float>(rateB),  // key 62: 0.5 s of B
    };
    core->setChannelRegions(0, regions, 9);
    return core;
}

static std::vector<float> render(Core& core, int frames) {
    std::vector<float> buf(512), mono;
    for (int done = 0; done < frames; done += 256) {
        core.render(buf.data(), 256);
        core.collectGarbage();
        for (int i = 0; i < 256; ++i) mono.push_back(0.5f * (buf[i * 2] + buf[i * 2 + 1]));
    }
    return mono;
}

static std::vector<float> play(std::vector<NoteEvent> events, int frames, int64_t seekTick = 0) {
    Core* core = makeCore();
    core->setSequence(std::move(events), kTicksPerBeat * 64);
    if (seekTick > 0) core->seek(seekTick);
    core->setPlaying(true);
    auto out = render(*core, frames);
    delete core;
    return out;
}

static bool runAll() {
    std::printf("-- pack at %d Hz, output %d Hz --\n", packRate, sr);
    bool ok = true;
    const int beat = kTicksPerBeat;
    // Key 61 plays file B at its own rate: 300 Hz (not 600 Hz, as a 48 kHz read would give).
    {
        const auto out = play({{0, 0, beat * 4, 61, 1.0f}}, sr);
        const double g300 = goertzel(out, sr / 10, sr * 9 / 10, 300), g600 = goertzel(out, sr / 10, sr * 9 / 10, 600);
        const double g200 = goertzel(out, sr / 10, sr * 9 / 10, 200);
        std::printf("key 61: 300 Hz %.4f, 600 Hz %.4f, 200 Hz %.4f\n", g300, g600, g200);
        ok &= g300 > 0.05 && g300 > 10 * g600 && g300 > 10 * g200;
    }
    // Two clips on the same slot at the same time both sound (no choke).
    {
        const auto out = play({{0, 0, beat * 4, 60, 1.0f}, {0, 0, beat * 4, 61, 1.0f}}, sr);
        const double g200 = goertzel(out, sr / 10, sr * 9 / 10, 200), g300 = goertzel(out, sr / 10, sr * 9 / 10, 300);
        std::printf("overlap: 200 Hz %.4f, 300 Hz %.4f\n", g200, g300);
        ok &= g200 > 0.05 && g300 > 0.05;
    }
    // Twelve short chops in a row (an eighth each) all play.
    {
        std::vector<NoteEvent> ev;
        for (int i = 0; i < 12; ++i) ev.push_back({0, i * beat / 2, beat / 2, 62, 1.0f});
        const auto out = play(ev, sr * 3);
        int sounding = 0;
        for (int i = 0; i < 12; ++i) {
            const size_t a = static_cast<size_t>(i) * sr / 4 + sr / 50, b = static_cast<size_t>(i + 1) * sr / 4 - sr / 50;
            if (goertzel(out, a, b, 300) > 0.05) ++sounding;
        }
        std::printf("chops sounding: %d of 12\n", sounding);
        ok &= sounding == 12;
    }
    // Keys past the regions stay silent.
    {
        const auto out = play({{0, 0, beat * 2, 63, 1.0f}}, sr / 2);
        std::printf("outside key rms %.5f\n", rms(out, 0, out.size()));
        ok &= rms(out, 0, out.size()) < 1e-4;
    }
    // Starting playback a beat into a clip plays it from there.
    {
        const auto out = play({{0, 0, beat * 4, 61, 1.0f}}, sr / 2, beat);
        const double g = goertzel(out, sr / 20, sr * 2 / 5, 300);
        std::printf("resume midway: 300 Hz %.4f\n", g);
        ok &= g > 0.05;
    }
    // Key 60 lasts its whole 2 s (not cut short or stretched by a rate mix-up).
    {
        const auto out = play({{0, 0, beat * 4, 60, 1.0f}}, sr * 5 / 2);
        const double inside = rms(out, sr * 18 / 10, sr * 19 / 10), after = rms(out, sr * 21 / 10, sr * 24 / 10);
        std::printf("key 60 length: rms at 1.85 s %.4f, after 2.1 s %.5f\n", inside, after);
        ok &= inside > 0.1 && after < 1e-3;
    }
    return ok;
}

int main() {
    bool ok = runAll();
    packRate = 44100;
    ok &= runAll();
    std::printf(ok ? "PASS\n" : "FAIL\n");
    return ok ? 0 : 1;
}
