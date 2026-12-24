#include "FlpReader.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>

namespace mdl::flp {
namespace {

// Event ids (see FlpReader.h).
constexpr int WORD = 64, DWORD = 128, TEXT = 192, DATA = 208;

constexpr int kChannelType = 21;
constexpr int kChannelNew = WORD;               // 64
constexpr int kPatternNew = WORD + 1;           // 65
constexpr int kTempoCoarse = WORD + 2;          // 66, before FL 3.4
constexpr int kTempoFine = WORD + 29;           // 93
constexpr int kSlotIndex = WORD + 34;           // 98, mixer slots start
constexpr int kArrangementNew = WORD + 35;      // 99
constexpr int kArrangementCurrent = WORD + 36;  // 100
constexpr int kInsertOutput = DWORD + 19;       // 147, mixer inserts
constexpr int kTempo = DWORD + 28;              // 156, BPM * 1000
constexpr int kPatternLength = DWORD + 36;      // 164
constexpr int kChannelOldName = TEXT;           // 192
constexpr int kPatternName = TEXT + 1;          // 193
constexpr int kTitle = TEXT + 2;                // 194
constexpr int kSamplePath = TEXT + 4;           // 196
constexpr int kVersion = TEXT + 7;              // 199
constexpr int kPluginInternalName = TEXT + 9;   // 201
constexpr int kPluginName = TEXT + 11;          // 203
constexpr int kInsertName = TEXT + 12;          // 204
constexpr int kChannelParams = DATA + 7;         // 215
constexpr int kNotes = DATA + 16;               // 224
constexpr int kMixerParams = DATA + 17;         // 225
constexpr int kPlaylist = DATA + 25;            // 233
constexpr int kInsertRouting = DATA + 27;       // 235
constexpr int kInsertFlags = DATA + 28;         // 236
constexpr int kTrackData = DATA + 30;           // 238
constexpr int kTrackName = TEXT + 47;           // 239
constexpr int kPatternBase = 20480;             // playlist items above this are patterns

uint32_t u16(const uint8_t* p) { return p[0] | (p[1] << 8); }
uint32_t u32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | (static_cast<uint32_t>(p[3]) << 24); }
float f32(const uint8_t* p) {
    uint32_t v = u32(p);
    float f;
    std::memcpy(&f, &v, 4);
    return f;
}

void appendUtf8(std::string& s, uint32_t c) {
    if (c < 0x80) s += static_cast<char>(c);
    else if (c < 0x800) { s += static_cast<char>(0xC0 | (c >> 6)); s += static_cast<char>(0x80 | (c & 0x3F)); }
    else if (c < 0x10000) {
        s += static_cast<char>(0xE0 | (c >> 12));
        s += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        s += static_cast<char>(0x80 | (c & 0x3F));
    } else {
        s += static_cast<char>(0xF0 | (c >> 18));
        s += static_cast<char>(0x80 | ((c >> 12) & 0x3F));
        s += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        s += static_cast<char>(0x80 | (c & 0x3F));
    }
}

/** FL 11.5+ text: UTF-16LE with a 0 at the end. Older: 8-bit (taken as Latin-1). */
std::string text(const uint8_t* p, size_t n, bool unicode) {
    std::string s;
    if (unicode) {
        for (size_t i = 0; i + 1 < n; i += 2) {
            uint32_t c = u16(p + i);
            if (c == 0) break;
            if (c >= 0xD800 && c < 0xDC00 && i + 3 < n) {
                uint32_t lo = u16(p + i + 2);
                if (lo >= 0xDC00 && lo < 0xE000) { c = 0x10000 + ((c - 0xD800) << 10) + (lo - 0xDC00); i += 2; }
            }
            appendUtf8(s, c);
        }
    } else {
        for (size_t i = 0; i < n && p[i]; ++i) appendUtf8(s, p[i]);
    }
    return s;
}

struct Arrangement {
    std::vector<PlaylistItem> items;
    std::vector<std::string> trackNames;
    int tracks = 0;
};

} // namespace

bool read(const std::vector<uint8_t>& d, Project& out, std::string& error) {
    out = Project{};
    if (d.size() < 22 || std::memcmp(d.data(), "FLhd", 4) != 0) {
        error = "That isn't an FL Studio project (.flp) file.";
        return false;
    }
    const uint32_t headerSize = u32(&d[4]);
    if (headerSize < 6 || 8 + headerSize + 8 > d.size()) { error = "This .flp file is damaged."; return false; }
    out.ppq = static_cast<int>(u16(&d[12]));
    if (out.ppq <= 0) out.ppq = 96;
    size_t pos = 8 + headerSize;
    if (std::memcmp(&d[pos], "FLdt", 4) != 0) { error = "This .flp file is damaged."; return false; }
    const size_t end = std::min(d.size(), pos + 8 + static_cast<size_t>(u32(&d[pos + 4])));
    pos += 8;

    bool unicode = true; // until the version says otherwise
    Channel* ch = nullptr;     // events after a channel's New belong to it...
    Pattern* pat = nullptr;
    std::map<int, Arrangement> arrangements;
    int arrangement = 0, current = -1;
    double coarse = 0, fine = 0;

    while (pos < end) {
        const int id = d[pos++];
        size_t n;
        if (id < WORD) n = 1;
        else if (id < DWORD) n = 2;
        else if (id < TEXT) n = 4;
        else {
            n = 0;
            int shift = 0;
            for (;;) {
                if (pos >= end || shift > 28) { error = "This .flp file is damaged."; return false; }
                const uint8_t b = d[pos++];
                n |= static_cast<size_t>(b & 0x7F) << shift;
                shift += 7;
                if (!(b & 0x80)) break;
            }
        }
        if (n > end - pos) { error = "This .flp file is damaged (it ends too early)."; return false; }
        const uint8_t* v = &d[pos];
        pos += n;
        const uint32_t num = id < WORD ? v[0] : id < DWORD ? u16(v) : id < TEXT ? u32(v) : 0;

        switch (id) {
        case kVersion:
            out.version.clear();
            for (size_t i = 0; i < n && v[i]; ++i) out.version += static_cast<char>(v[i]);
            {
                const int major = std::atoi(out.version.c_str());
                const auto dot = out.version.find('.');
                const int minor = dot == std::string::npos ? 0 : std::atoi(out.version.c_str() + dot + 1);
                unicode = major > 11 || (major == 11 && minor >= 5);
            }
            break;
        case kTempo: out.tempo = num / 1000.0; break;
        case kTempoCoarse: coarse = num; break;
        case kTempoFine: fine = num; break;
        case kTitle: out.title = text(v, n, unicode); break;

        case kChannelNew: {
            auto& c = out.channels[static_cast<int>(num)];
            c.iid = static_cast<int>(num);
            ch = &c;
            break;
        }
        case kChannelType: if (ch) ch->type = num; break;
        case kSamplePath: if (ch) ch->samplePath = text(v, n, unicode); break;
        case kPluginInternalName: if (ch) ch->plugin = text(v, n, unicode); break;
        case kPluginName: if (ch) ch->name = text(v, n, unicode); break;
        case kChannelOldName: if (ch && ch->name.empty()) ch->name = text(v, n, unicode); break;

        case kChannelParams: {
            // Time stretching: TIME at 96, PITCH (cents) at 100, MUL (log2 * 10000) at 104, mode at 108
            // (0 = Resample, the rest keep the pitch). TIME counts 192 to a beat, as a whole number
            // in older files and a float in FL 2025+.
            if (!ch || n < 112) break;
            const uint32_t raw = u32(v + 96);
            const double time = raw >= 0x3F000000u ? static_cast<double>(f32(v + 96)) : static_cast<double>(raw);
            ch->stretchBeats = std::isfinite(time) && time > 0 && time < 1e8 ? time / 192.0 : 0;
            ch->stretchCents = std::clamp(static_cast<int>(static_cast<int32_t>(u32(v + 100))), -4800, 4800);
            const double mul = std::pow(2.0, static_cast<int32_t>(u32(v + 104)) / 10000.0);
            ch->stretchMultiplier = mul >= 0.1 && mul <= 10 ? mul : 1;
            ch->resample = u32(v + 108) == 0;
            break;
        }

        case kPatternNew: {
            auto& p = out.patterns[static_cast<int>(num)];
            p.iid = static_cast<int>(num);
            pat = &p;
            ch = nullptr;
            break;
        }
        case kPatternName: if (pat) pat->name = text(v, n, unicode); break;
        case kPatternLength: if (pat) pat->length = num; break;
        case kNotes:
            if (pat) {
                for (size_t i = 0; i + 24 <= n; i += 24) {
                    const uint8_t* e = v + i;
                    Note note;
                    note.position = u32(e);
                    note.channel = static_cast<int>(u16(e + 6));
                    note.length = u32(e + 8);
                    note.key = static_cast<int>(u16(e + 12));
                    note.velocity = e[21];
                    pat->notes.push_back(note);
                }
            }
            break;

        // The mixer comes after the channels: its plugin names aren't channel names.
        case kSlotIndex: case kInsertOutput: case kInsertName: case kMixerParams:
        case kInsertRouting: case kInsertFlags:
            ch = nullptr;
            break;

        case kArrangementNew: arrangement = static_cast<int>(num); arrangements[arrangement]; ch = nullptr; break;
        case kArrangementCurrent: current = static_cast<int>(num); break;
        case kPlaylist: {
            // 32 bytes per item, 60 from FL 21, 88 in FL 2025+. Every item says 20480 at +4,
            // which tells the sizes apart.
            size_t size = 0;
            for (size_t candidate : {88, 60, 32}) {
                if (n == 0 || n % candidate != 0) continue;
                bool ok = true;
                for (size_t i = 0; i + candidate <= n && ok; i += candidate) ok = u16(v + i + 4) == kPatternBase;
                if (ok) { size = candidate; break; }
            }
            if (size == 0) break; // a layout we don't know: leave the playlist out rather than guess
            auto& a = arrangements[arrangement];
            for (size_t i = 0; i + size <= n; i += size) {
                const uint8_t* e = v + i;
                PlaylistItem it;
                it.position = u32(e);
                const uint32_t index = u16(e + 6);
                it.length = u32(e + 8);
                it.track = 499 - static_cast<int>(u16(e + 12)); // stored reversed
                const float start = f32(e + 24), stop = f32(e + 28);
                it.startOffset = std::isfinite(start) && start >= 0 ? start : -1;
                it.endOffset = std::isfinite(stop) && stop >= 0 ? stop : -1;
                if (index > kPatternBase) it.pattern = static_cast<int>(index - kPatternBase);
                else it.channel = static_cast<int>(index);
                if (it.track < 0) it.track = 0;
                if (size == 88 && it.pattern == 0) {
                    uint64_t bits = u32(e + 64) | static_cast<uint64_t>(u32(e + 68)) << 32;
                    double ratio;
                    std::memcpy(&ratio, &bits, 8);
                    if (ratio >= 0.01 && ratio <= 100) it.stretch = ratio;
                }
                a.items.push_back(it);
            }
            break;
        }
        case kTrackData: arrangements[arrangement].tracks++; break;
        case kTrackName: {
            auto& a = arrangements[arrangement];
            const int t = std::max(0, a.tracks - 1);
            if (static_cast<int>(a.trackNames.size()) <= t) a.trackNames.resize(t + 1);
            a.trackNames[t] = text(v, n, unicode);
            break;
        }
        default: break;
        }
    }

    if (out.tempo <= 0 && coarse > 0) out.tempo = coarse + fine / 1000.0;

    // The arrangement that was open, else the first one with anything on it.
    const Arrangement* chosen = nullptr;
    if (auto it = arrangements.find(current); it != arrangements.end() && !it->second.items.empty()) chosen = &it->second;
    for (auto& [i, a] : arrangements)
        if (!chosen && !a.items.empty()) chosen = &a;
    if (chosen) {
        out.playlist = chosen->items;
        out.trackNames = chosen->trackNames;
    }
    // No tempo event (FL 2025+): a trimmed audio clip is [length] ticks long on the playlist and
    // (end - start) ms long in its sample; the tempo most clips agree on wins (time-stretched
    // clips disagree).
    if (out.tempo <= 0) {
        std::map<int, int> votes; // BPM * 10 -> clips
        for (auto& it : out.playlist) {
            const Channel* c = out.channel(it.channel);
            if (c && (c->stretchBeats > 0 || c->stretchMultiplier != 1 || (c->resample && c->stretchCents != 0))) continue;
            if (it.stretch != 1) continue;
            if (it.pattern != 0 || it.startOffset < 0 || it.endOffset <= it.startOffset || it.length <= 0) continue;
            const double bpm = static_cast<double>(it.length) / out.ppq * 60000.0 / (it.endOffset - it.startOffset);
            if (bpm >= 20 && bpm <= 999) votes[static_cast<int>(std::lround(bpm * 10))] += 1;
        }
        int best = 0;
        for (auto& [b, n] : votes)
            if (n > best) { best = n; out.tempoFromClips = b / 10.0; }
    }

    // Pattern items pointing at patterns that don't exist are dropped.
    std::vector<PlaylistItem> kept;
    for (auto& it : out.playlist)
        if (it.pattern > 0 ? out.patterns.count(it.pattern) > 0 : out.channels.count(it.channel) > 0) kept.push_back(it);
    out.playlist.swap(kept);

    if (out.channels.empty() && out.patterns.empty()) {
        error = "This .flp file has no channels or patterns in it.";
        return false;
    }
    return true;
}

bool readFile(const std::string& path, Project& out, std::string& error) {
    std::ifstream f(std::filesystem::u8path(path), std::ios::binary);
    if (!f) { error = "Couldn't open the .flp file."; return false; }
    std::vector<uint8_t> data((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
    return read(data, out, error);
}

} // namespace mdl::flp
