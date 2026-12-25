#pragma once
// Reads the parts of a saved FL Studio project (.flp) that a phone can use: tempo, channels and
// their samples, the notes in every pattern, and where patterns and audio clips sit on the
// playlist. Plain C++17, no JUCE, so the tests can run it on its own.
//
// An .flp is a "FLhd" header (format, channel count, PPQ) and a "FLdt" chunk of events. Each
// event is an id byte and a value: ids 0-63 carry 1 byte, 64-127 2 bytes, 128-191 4 bytes and
// 192-255 a length (7-bit varint) and that many bytes. Text is UTF-16LE from FL 11.5 on.
// What the ids mean comes from the community's notes on the format (PyFLP's documentation).
// Anything else in the file (plugin states, mixer, automation) is skipped.
#include <cstdint>
#include <map>
#include <string>
#include <vector>

namespace mdl::flp {

struct Channel {
    int iid = -1;              // index in the Channel rack; notes refer to it
    int type = 0;              // 0 Sampler, 2 native plugin, 3 layer, 4 instrument / audio clip, 5 automation
    std::string name;          // as shown in the Channel rack (UTF-8)
    std::string plugin;        // FL's internal plugin name ("Fruity Wrapper", "Fruit Kick"); empty for samples
    std::string samplePath;    // the sample on disk as FL stored it (may hold %FLStudioFactoryData% etc.)

    // The Time stretching box in the channel's settings.
    double stretchBeats = 0;   // TIME: how long the whole sample is made, in beats; 0 = not set
    int stretchCents = 0;      // PITCH
    double stretchMultiplier = 1; // MUL
    bool resample = true;      // mode "Resample": speed and pitch change together, like a record

    bool hasSample() const { return !samplePath.empty(); }
    bool isAutomation() const { return type == 5; }
    bool isLayer() const { return type == 3; }
};

struct Note {
    int64_t position = 0;      // in PPQ ticks from the pattern start
    int64_t length = 0;
    int key = 60;              // MIDI note number (FL's C5 = 60)
    int velocity = 100;        // 0..128
    int channel = 0;           // Channel::iid
};

struct Pattern {
    int iid = 0;               // 1-based, as in FL
    std::string name;
    int64_t length = 0;        // set length in ticks (0 = automatic)
    std::vector<Note> notes;
};

struct PlaylistItem {
    int64_t position = 0;      // ticks
    int64_t length = 0;        // ticks
    int track = 0;             // 0-based playlist track
    int pattern = 0;           // pattern iid, or 0 for a channel (audio clip) item
    int channel = -1;          // channel iid for audio clip items
    // Where the item starts and ends inside its source (< 0: not set, the whole source). Pattern
    // items count in ticks; audio clip items in milliseconds of the sample.
    double startOffset = -1;
    double endOffset = -1;
    /** FL 2025+: this item's own stretch, on top of its channel's (2 = twice as long). */
    double stretch = 1;
};

struct Project {
    int ppq = 96;
    double tempo = 0;          // BPM, 0 if the file didn't say (FL 2025+ doesn't, see tempoFromClips)
    /** BPM worked out from trimmed audio clips that aren't stretched (their length in ticks
     *  vs. in ms); 0 if none. */
    double tempoFromClips = 0;
    std::string version;       // "20.8.4.2576"
    std::string title;
    std::map<int, Channel> channels;   // by iid
    std::map<int, Pattern> patterns;   // by iid
    std::vector<PlaylistItem> playlist; // of the arrangement that was open
    std::vector<std::string> trackNames; // by track index where named

    const Pattern* pattern(int iid) const {
        auto it = patterns.find(iid);
        return it == patterns.end() ? nullptr : &it->second;
    }
    const Channel* channel(int iid) const {
        auto it = channels.find(iid);
        return it == channels.end() ? nullptr : &it->second;
    }
};

/** Parses [data]. On failure returns false and says why in [error] (in words for the user). */
bool read(const std::vector<uint8_t>& data, Project& out, std::string& error);

/** Reads the file at [path] (UTF-8). */
bool readFile(const std::string& path, Project& out, std::string& error);

} // namespace mdl::flp
