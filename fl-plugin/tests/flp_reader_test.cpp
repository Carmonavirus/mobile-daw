// FlpReader on a small FL project built here byte by byte (FL 21 layout: UTF-16 text, 60-byte
// playlist items), plus an FL 9-era one (8-bit text, coarse tempo, 32-byte items).
//   flp-reader-test            runs the checks
//   flp-reader-test <file.flp> also prints what it reads from a real project
#include "FlpReader.h"

#include <cstdio>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s: %s\n", ok ? "ok" : "FAIL", what);
    if (!ok) ++failures;
}

struct Writer {
    std::vector<uint8_t> ev;
    bool unicode = true;
    void u8(int id, int v) { ev.push_back(uint8_t(id)); ev.push_back(uint8_t(v)); }
    void u16(int id, int v) { ev.push_back(uint8_t(id)); ev.push_back(uint8_t(v)); ev.push_back(uint8_t(v >> 8)); }
    void u32(int id, uint32_t v) { ev.push_back(uint8_t(id)); for (int i = 0; i < 4; ++i) ev.push_back(uint8_t(v >> (8 * i))); }
    void data(int id, const std::vector<uint8_t>& d) {
        ev.push_back(uint8_t(id));
        size_t n = d.size();
        do { uint8_t b = n & 0x7F; n >>= 7; if (n) b |= 0x80; ev.push_back(b); } while (n);
        ev.insert(ev.end(), d.begin(), d.end());
    }
    void text(int id, const std::string& s) {
        std::vector<uint8_t> d;
        if (unicode) {
            // ASCII plus "é" (C3 A9) -> U+00E9 for the test.
            for (size_t i = 0; i < s.size(); ++i) {
                uint32_t c = uint8_t(s[i]);
                if (c == 0xC3 && i + 1 < s.size()) c = 0xC0 | (uint8_t(s[++i]) & 0x3F);
                d.push_back(uint8_t(c)); d.push_back(uint8_t(c >> 8));
            }
            d.push_back(0); d.push_back(0);
        } else {
            d.assign(s.begin(), s.end());
            d.push_back(0);
        }
        data(id, d);
    }
    std::vector<uint8_t> file(int ppq) const {
        std::vector<uint8_t> f = {'F', 'L', 'h', 'd', 6, 0, 0, 0, 0, 0, 3, 0, uint8_t(ppq), uint8_t(ppq >> 8), 'F', 'L', 'd', 't'};
        uint32_t n = uint32_t(ev.size());
        for (int i = 0; i < 4; ++i) f.push_back(uint8_t(n >> (8 * i)));
        f.insert(f.end(), ev.begin(), ev.end());
        return f;
    }
};

void put16(std::vector<uint8_t>& d, int v) { d.push_back(uint8_t(v)); d.push_back(uint8_t(v >> 8)); }
void put32(std::vector<uint8_t>& d, uint32_t v) { for (int i = 0; i < 4; ++i) d.push_back(uint8_t(v >> (8 * i))); }
void putF(std::vector<uint8_t>& d, float f) { uint32_t v; std::memcpy(&v, &f, 4); put32(d, v); }

std::vector<uint8_t> note(uint32_t pos, int channel, uint32_t len, int key, int vel) {
    std::vector<uint8_t> d;
    put32(d, pos); put16(d, 0x4000); put16(d, channel); put32(d, len); put16(d, key); put16(d, 0);
    d.push_back(120); d.push_back(0); d.push_back(64); d.push_back(0); d.push_back(64); d.push_back(uint8_t(vel)); d.push_back(128); d.push_back(128);
    return d;
}

std::vector<uint8_t> item(uint32_t pos, int index, uint32_t len, int track, float startOffset, bool fl21, float endOffset = -1.0f, size_t size = 0) {
    std::vector<uint8_t> d;
    put32(d, pos); put16(d, 20480); put16(d, index); put32(d, len); put16(d, 499 - track); put16(d, 0);
    d.push_back(120); d.push_back(0); put16(d, 64); d.push_back(64); d.push_back(100); d.push_back(128); d.push_back(128);
    putF(d, startOffset); putF(d, endOffset);
    if (fl21) d.resize(d.size() + 28, 0);
    if (size) d.resize(size, 0);
    return d;
}

void modern() {
    Writer w;
    w.data(199, {'2', '1', '.', '2', '.', '3', '.', '4', '0', '0', '4', 0});
    w.u32(156, 142500);         // 142.5 BPM
    w.text(194, "Night drive");
    // Channel 0: a Sampler with a kick; 1: a VST synth; 2: an audio clip channel; 3: automation.
    w.u16(64, 0); w.u8(21, 0); w.text(201, ""); w.text(203, "Kick"); w.text(196, "%FLStudioFactoryData%\\Data\\Patches\\Packs\\Drums\\Kicks\\Kick 1.wav");
    w.u16(65, 1); w.text(193, "Drums");
    {
        std::vector<uint8_t> notes;
        for (int i = 0; i < 4; ++i) { auto n = note(i * 192, 0, 48, 60, 100); notes.insert(notes.end(), n.begin(), n.end()); }
        auto n = note(0, 1, 768, 36, 90); notes.insert(notes.end(), n.begin(), n.end());
        w.data(224, notes);
    }
    w.u16(64, 1); w.u8(21, 2); w.text(201, "Fruity Wrapper"); w.text(203, "Serum Bass");
    w.u16(64, 2); w.u8(21, 4); w.text(201, ""); w.text(203, "Vocal t\xC3\xA9st"); w.text(196, "C:\\Users\\me\\Vocals\\vox.wav");
    w.u16(64, 3); w.u8(21, 5); w.text(203, "Automation");
    // The mixer: a slot plugin name must not rename the last channel.
    w.u16(98, 0); w.text(203, "Fruity Limiter");
    w.u16(65, 2); w.text(193, "Empty");
    // Two arrangements: the current one (1) is used.
    w.u16(99, 0);
    w.data(233, item(0, 20481, 768, 0, -1, true));
    w.u16(99, 1);
    {
        std::vector<uint8_t> items;
        for (auto& it : {item(0, 20481, 768, 2, -1, true), item(768, 20481, 384, 2, 192.0f, true), item(0, 2, 1536, 5, -1, true)})
            items.insert(items.end(), it.begin(), it.end());
        w.data(233, items);
    }
    w.data(238, {0, 0, 0, 0}); w.text(239, "Beat");
    w.u16(100, 1);

    mdl::flp::Project p;
    std::string error;
    check(mdl::flp::read(w.file(192), p, error), "reads an FL 21 project");
    check(p.ppq == 192 && std::abs(p.tempo - 142.5) < 1e-9, "ppq and tempo");
    check(p.title == "Night drive" && p.version == "21.2.3.4004", "title and version");
    check(p.channels.size() == 4, "four channels");
    check(p.channel(0)->name == "Kick" && p.channel(0)->hasSample() && p.channel(0)->type == 0, "Sampler channel with its sample");
    check(p.channel(0)->samplePath.find("%FLStudioFactoryData%") == 0, "sample path kept as FL stored it");
    check(p.channel(1)->name == "Serum Bass" && p.channel(1)->plugin == "Fruity Wrapper" && !p.channel(1)->hasSample(), "plugin channel");
    check(p.channel(2)->name == "Vocal t\xC3\xA9st", "UTF-16 names come out as UTF-8");
    check(p.channel(3)->isAutomation() && p.channel(3)->name == "Automation", "automation channel kept its name, not the mixer plugin's");
    check(p.patterns.size() == 2 && p.pattern(1)->name == "Drums" && p.pattern(1)->notes.size() == 5, "pattern with its notes");
    const auto& n = p.pattern(1)->notes;
    check(n[1].position == 192 && n[1].length == 48 && n[1].key == 60 && n[1].velocity == 100 && n[1].channel == 0, "note fields");
    check(n[4].channel == 1 && n[4].key == 36 && n[4].velocity == 90, "notes for another channel in the same pattern");
    check(p.playlist.size() == 3, "the current arrangement's playlist");
    check(p.playlist[0].pattern == 1 && p.playlist[0].track == 2 && p.playlist[0].startOffset < 0, "pattern item: no trim");
    check(p.playlist[1].position == 768 && p.playlist[1].length == 384 && p.playlist[1].startOffset == 192, "pattern item cut at the start");
    check(p.playlist[2].pattern == 0 && p.playlist[2].channel == 2 && p.playlist[2].track == 5, "audio clip item");
    check(p.trackNames.size() == 1 && p.trackNames[0] == "Beat", "track name");
}

void old() {
    Writer w;
    w.unicode = false;
    w.data(199, {'9', '.', '1', '.', '0', 0});
    w.u16(66, 128); w.u16(93, 500); // 128.5 BPM, the old way
    w.u16(64, 0); w.u8(21, 0); w.text(192, "Old kick"); w.text(196, "C:\\Samples\\kick.wav");
    w.u16(65, 1);
    w.data(224, note(0, 0, 24, 60, 100));
    w.data(233, item(96, 20481, 384, 1, -1, false));
    mdl::flp::Project p;
    std::string error;
    check(mdl::flp::read(w.file(96), p, error), "reads an FL 9 project");
    check(std::abs(p.tempo - 128.5) < 1e-9, "old tempo events");
    check(p.channel(0)->name == "Old kick" && p.channel(0)->samplePath == "C:\\Samples\\kick.wav", "8-bit text");
    check(p.playlist.size() == 1 && p.playlist[0].position == 96 && p.playlist[0].track == 1, "32-byte playlist items");
}

// FL 2025+: 88-byte playlist items, no tempo event, audio clip offsets in milliseconds.
void fl2025() {
    Writer w;
    w.data(199, {'2', '6', '.', '2', '.', '2', '.', '5', '8', '8', '5', 0});
    w.u16(64, 0); w.u8(21, 4); w.text(201, ""); w.text(203, "Take"); w.text(196, "C:\\Rec\\take.wav");
    w.u16(65, 3); w.text(193, "drums");
    w.data(224, note(0, 0, 24, 60, 100));
    w.u16(99, 0);
    std::vector<uint8_t> items;
    // At 129 BPM, 31 bars (11904 ticks) are 57674.4 ms; one clip is stretched (disagrees).
    for (auto& it : {item(1351, 0, 11904, 10, 5813.954f, false, 63488.391f, 88), item(0, 0, 24, 11, 3953.488f, false, 4069.766f, 88),
                     item(0, 0, 384, 9, 0.0f, false, 2000.0f, 88), item(7824, 20483, 1776, 5, 0.0f, false, 0.0f, 88)})
        items.insert(items.end(), it.begin(), it.end());
    w.data(233, items);
    mdl::flp::Project p;
    std::string error;
    check(mdl::flp::read(w.file(96), p, error), "reads an FL 2025 project");
    check(p.tempo == 0 && std::abs(p.tempoFromClips - 129.0) < 0.05, "tempo worked out from its audio clips");
    check(p.playlist.size() == 4, "88-byte playlist items");
    check(p.playlist[0].channel == 0 && p.playlist[0].track == 10 && p.playlist[0].position == 1351 && p.playlist[0].length == 11904,
          "audio clip item: where and how long");
    check(std::abs(p.playlist[0].startOffset - 5813.954) < 0.01 && std::abs(p.playlist[0].endOffset - 63488.391) < 0.01, "audio clip offsets (ms)");
    check(p.playlist[3].pattern == 3 && p.playlist[3].track == 5 && p.playlist[3].position == 7824, "pattern item");
}

// The Time stretching box (event 215) and FL 2025+'s stretch of a single playlist item.
void stretched() {
    auto params = [](uint32_t time, int cents, int mul, int mode) {
        std::vector<uint8_t> d(96, 0);
        put32(d, time); put32(d, uint32_t(cents)); put32(d, uint32_t(mul)); put32(d, uint32_t(mode));
        d.resize(168, 0);
        return d;
    };
    uint32_t bits;
    const float time = 6142.0f;
    std::memcpy(&bits, &time, 4);
    Writer w;
    w.u16(64, 0); w.u8(21, 4); w.text(203, "Loop"); w.text(196, "loop.wav"); w.data(215, params(bits, -600, 0, -1));
    w.u16(64, 1); w.u8(21, 4); w.text(203, "Older"); w.text(196, "a.wav"); w.data(215, params(3072, 0, 10000, 0));
    w.u16(64, 2); w.u8(21, 4); w.text(203, "Plain"); w.text(196, "b.wav"); w.data(215, params(0, 0, 0, -1));
    auto half = item(0, 0, 1535, 0, -1, false, -1, 88);
    const double ratio = 1535.0 / 3071.0;
    std::memcpy(&half[64], &ratio, 8);
    // Two cuts of the stretched loop must not decide the tempo; the one of the plain sample does.
    std::vector<uint8_t> items;
    auto cut = item(0, 0, 676, 0, 0.0f, false, 3523.118f, 88);
    std::memcpy(&cut[64], &ratio, 8);
    for (auto& it : {half, cut, cut, item(0, 2, 384, 1, 0.0f, false, 2000.0f, 88)}) items.insert(items.end(), it.begin(), it.end());
    w.data(233, items);
    mdl::flp::Project p;
    std::string error;
    check(mdl::flp::read(w.file(96), p, error), "reads a project with stretched clips");
    check(std::abs(p.channel(0)->stretchBeats - 6142.0 / 192) < 1e-6 && p.channel(0)->stretchCents == -600 && !p.channel(0)->resample,
          "stretch time (float), pitch, mode");
    check(p.channel(1)->stretchBeats == 16 && std::abs(p.channel(1)->stretchMultiplier - 2) < 1e-9 && p.channel(1)->resample,
          "stretch time (whole number), multiplier, Resample");
    check(p.channel(2)->stretchBeats == 0 && p.channel(2)->stretchMultiplier == 1, "not stretched");
    check(p.playlist[0].stretch == ratio && p.playlist[3].stretch == 1, "a playlist item's own stretch");
    check(std::abs(p.tempoFromClips - 120) < 0.05, "stretched clips don't decide the tempo");
}

void broken() {
    mdl::flp::Project p;
    std::string error;
    check(!mdl::flp::read({'R', 'I', 'F', 'F', 0, 0, 0, 0}, p, error) && !error.empty(), "a WAV isn't a project");
    Writer w;
    w.data(199, {'2', '0', '.', '8', 0});
    w.u16(64, 0);
    auto f = w.file(96);
    f.resize(f.size() - 1);
    check(!mdl::flp::read(f, p, error), "a cut-off file is refused");
}
} // namespace

int main(int argc, char** argv) {
    modern();
    old();
    fl2025();
    stretched();
    broken();
    if (argc > 1) {
        mdl::flp::Project p;
        std::string error;
        if (!mdl::flp::readFile(argv[1], p, error)) { std::printf("ERROR %s\n", error.c_str()); return 1; }
        std::printf("FL %s, PPQ %d, %.3f BPM, %zu channels, %zu patterns, %zu playlist items\n", p.version.c_str(), p.ppq, p.tempo,
                    p.channels.size(), p.patterns.size(), p.playlist.size());
        for (auto& [i, c] : p.channels)
            std::printf("  channel %d type %d \"%s\" plugin \"%s\" sample \"%s\"\n", i, c.type, c.name.c_str(), c.plugin.c_str(), c.samplePath.c_str());
        for (auto& [i, pt] : p.patterns) std::printf("  pattern %d \"%s\" %zu notes\n", i, pt.name.c_str(), pt.notes.size());
    }
    std::printf(failures ? "FLP READER TEST FAILED\n" : "flp reader test passed\n");
    return failures ? 1 : 0;
}
