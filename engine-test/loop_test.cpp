// Song loop region test: playback jumps from the region's end back to its start (on time, with
// the region's notes firing again each pass), runs on to the song's end first when started past
// the region, turns off cleanly, and never loops an export (stop-at-end renders the whole song).
#include <cstdio>
#include <vector>

#include "DawCore.h"

using namespace daw;

static const int sr = 48000;
static const int block = 192;
static const int bar = kTicksPerBeat * 4;
static int failures = 0;

static void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++failures;
}

static void setup(Core& core) {
    core.setSampleRate(sr);
    core.setBpm(120);  // one bar = 2 s = 96000 samples
    core.setChannelCount(1);
    core.setChannel(0, 0, 0.8f, 0.0f, false, false);
    // A note at the start of every bar of a four-bar song.
    std::vector<NoteEvent> ev;
    for (int b = 0; b < 4; ++b) ev.push_back({b * bar, 0, 60, kTicksPerStep, 1.0f});
    core.setSequence(ev, bar * 4);
}

// Renders `seconds` and returns the position after each block.
static std::vector<long> run(Core& core, double seconds, bool live = true) {
    std::vector<long> pos;
    std::vector<float> buf(block * 2);
    for (long done = 0; done < static_cast<long>(seconds * sr); done += block) {
        if (live) core.render(buf.data(), block); else core.renderMix(buf.data(), block);
        pos.push_back(static_cast<long>(core.positionTicks()));
    }
    return pos;
}

int main() {
    {
        // Region bars 2-3 (ticks bar..3*bar), play from its start for 9 s = 4.5 bars.
        Core core;
        setup(core);
        core.setLoopRange(bar, bar * 3);
        core.seek(bar);
        core.setPlaying(true);
        auto pos = run(core, 9.0);
        long lo = 1L << 40, hi = 0;
        int wraps = 0;
        for (size_t i = 0; i < pos.size(); ++i) {
            lo = std::min(lo, pos[i]);
            hi = std::max(hi, pos[i]);
            if (i > 0 && pos[i] < pos[i - 1]) ++wraps;
        }
        std::printf("region: min %ld max %ld wraps %d\n", lo, hi, wraps);
        check(lo >= bar && hi < bar * 3, "playhead stays inside the region");
        check(wraps == 2, "two passes back to the start in 4.5 bars of a 2-bar region");
        // 2 bars = 4 s = 192000 samples: the first wrap lands within a block of that.
        size_t first = 0;
        for (size_t i = 1; i < pos.size(); ++i) if (pos[i] < pos[i - 1]) { first = i; break; }
        const long at = static_cast<long>(first) * block;
        check(at >= 192000 - block && at <= 192000 + block, "wraps at the region's end, on time");
    }
    {
        // Started past the region: plays to the song's end, then comes back to the region.
        Core core;
        setup(core);
        core.setLoopRange(bar, bar * 2);
        core.seek(bar * 3);
        core.setPlaying(true);
        auto pos = run(core, 3.0);
        long after = -1;
        for (size_t i = 1; i < pos.size(); ++i) if (pos[i] < pos[i - 1]) { after = pos[i]; break; }
        std::printf("past region: wrapped to %ld\n", after);
        check(after >= bar && after < bar + kTicksPerBeat, "song end wraps to the region's start, not bar 1");
    }
    {
        // Turned off: plays through the whole song again.
        Core core;
        setup(core);
        core.setLoopRange(0, bar);
        core.setLoopRange(-1, -1);
        core.setPlaying(true);
        auto pos = run(core, 7.0);
        long hi = 0;
        for (long p : pos) hi = std::max(hi, p);
        check(hi > bar * 3, "with the region off the song plays past it");
    }
    {
        // Export (stop at end) ignores the region and stops at the song's end.
        Core core;
        setup(core);
        core.setLoopRange(0, bar);
        core.setStopAtEnd(true);
        core.setPlaying(true);
        auto pos = run(core, 9.0, false);
        long hi = 0;
        bool back = false;
        for (size_t i = 0; i < pos.size(); ++i) {
            hi = std::max(hi, pos[i]);
            // (Once stopped the position reads the start tick, 0; a loop would land on bar 1+.)
            if (i > 0 && pos[i] < pos[i - 1] && pos[i] != 0) back = true;
        }
        std::printf("export: max %ld, playing %d\n", hi, core.isPlaying() ? 1 : 0);
        check(!back && hi >= bar * 4 - 1 && !core.isPlaying(), "export renders the whole song once");
    }
    std::printf(failures ? "%d FAILED\n" : "all loop region checks passed\n", failures);
    return failures ? 1 : 0;
}
