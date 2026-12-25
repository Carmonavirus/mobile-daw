// Live edits while the song plays (playlist row mute, clip mute, deleting a clip): a new sequence
// that leaves an event out must silence the sound that event started right away, not when play
// is pressed again; putting the event back must bring a long audio clip back in mid-way. Sounds
// whose events are still there must play on untouched.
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

static std::vector<float> sine(double freq, int seconds) {
    std::vector<float> s(static_cast<size_t>(sr * seconds));
    for (size_t n = 0; n < s.size(); ++n) s[n] = 0.5f * static_cast<float>(std::sin(2 * M_PI * freq * n / sr));
    return s;
}

static void render(Core& core, std::vector<float>& mono, int frames) {
    std::vector<float> buf(512);
    for (int done = 0; done < frames; done += 256) {
        core.render(buf.data(), 256);
        core.collectGarbage();
        for (int i = 0; i < 256; ++i) mono.push_back(0.5f * (buf[i * 2] + buf[i * 2 + 1]));
    }
}

int main() {
    int failures = 0;
    auto check = [&](bool ok, const char* what, double a, double b) {
        std::printf("%s %s (%.4f vs %.4f)\n", ok ? "PASS" : "FAIL", what, a, b);
        if (!ok) ++failures;
    };

    Core core;
    core.setSampleRate(sr);
    core.setBpm(120);  // one beat = 0.5 s
    core.setChannelCount(2);
    for (int c = 0; c < 2; ++c) {
        core.setChannel(c, kSample, 0.8f, 0, false, false);
        core.setChannelSampler(c, false, 0.0f, 1.0f, 0, 0, 0, 0, 1.0f, 0.005f, 0, 0, false);
        core.setChannelClip(c, true);  // audio-clip slots resume mid-way
    }
    core.setSample(0, sine(200.0, 8), static_cast<float>(sr));  // "stem" on row 1
    core.setSample(1, sine(300.0, 8), static_cast<float>(sr));  // "stem" on row 2
    const int len = kTicksPerBeat * 16;  // 8 s
    const std::vector<NoteEvent> both = {{0, 0, len, 60, 1.0f}, {1, 0, len, 60, 1.0f}};
    const std::vector<NoteEvent> onlyB = {{1, 0, len, 60, 1.0f}};
    core.setSequence(both, kTicksPerBeat * 32);
    core.setPlaying(true);

    std::vector<float> out;
    const size_t s = static_cast<size_t>(sr);
    render(core, out, sr);                    // 0-1 s: both play
    core.setSequence(both, kTicksPerBeat * 32);  // unrelated edit (same events): nothing changes
    render(core, out, sr);                    // 1-2 s
    core.setSequence(onlyB, kTicksPerBeat * 32);  // mute row 1
    render(core, out, sr);                    // 2-3 s
    core.setSequence(both, kTicksPerBeat * 32);  // unmute row 1
    render(core, out, sr);                    // 3-4 s

    const double a0 = goertzel(out, s / 2, s, 200), b0 = goertzel(out, s / 2, s, 300);
    check(a0 > 0.05 && b0 > 0.05, "both clips play", a0, b0);
    const double a1 = goertzel(out, s + s / 10, 2 * s, 200);
    check(a1 > 0.8 * a0, "a no-op edit keeps the clip playing", a1, a0);
    const double aMuted = goertzel(out, 2 * s + s / 20, 3 * s, 200);
    check(aMuted < 0.01 * a0, "muted clip goes silent within 50 ms", aMuted, a0);
    const double bMuted = goertzel(out, 2 * s, 3 * s, 300);
    check(bMuted > 0.9 * b0, "the other clip plays on through the mute", bMuted, b0);
    const double aBack = goertzel(out, 3 * s + s / 20, 4 * s, 200);
    check(aBack > 0.8 * a0, "unmuted clip comes back mid-way", aBack, a0);
    const double bBack = goertzel(out, 3 * s, 4 * s, 300);
    check(bBack > 0.9 * b0, "the other clip plays on through the unmute", bBack, b0);
    // No pop: the mute fades out instead of stopping on a non-zero sample.
    float jump = 0;
    for (size_t i = 2 * s - 1024; i < 2 * s + 2048; ++i) jump = std::max(jump, std::fabs(out[i + 1] - out[i]));
    check(jump < 0.1f, "no click at the mute", jump, 0.1);

    std::printf(failures ? "live edit test FAILED (%d)\n" : "live edit test passed\n", failures);
    return failures ? 1 : 0;
}
