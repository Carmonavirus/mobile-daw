#pragma once
#include <juce_core/juce_core.h>
#include <vector>

/**
 * A project the phone sent, unpacked in Documents/Mobile DAW/FL Studio/<name>/:
 *
 *   mobile-daw-fl.json          name, tempo, key, bars (written by the phone)
 *   Stems/NN <channel>.wav      every channel / mixer track, full song length, all start at bar 1
 *   MIDI/<song>.mid             the whole song, every channel
 *   MIDI/Channel rack/All channels.mid: every channel on its own MIDI channel (16 per file): one drag
 *                               onto the Channel rack makes a channel per part
 *   MIDI/Channels/NN <ch>.mid   one channel each (drops onto one FL channel)
 *   MIDI/Patterns/NN <p>.mid    one pattern each
 *   Sounds/<file>               the samples the channels use
 */
struct ReceivedProject {
    juce::File folder;
    juce::String name;
    double bpm = 0;
    juce::String key;
    int bars = 0;

    struct Group {
        juce::String title;
        juce::String hint;   // what to do with it in FL Studio
        juce::Array<juce::File> files;
        bool dragAll = false; // the whole group drags as one (stems onto the Playlist)
        bool highlight = false; // each row is a main action (drawn like "All stems")
    };
    std::vector<Group> groups;

    bool valid() const { return folder.isDirectory() && !groups.empty(); }
    int count(const juce::String& title) const;

    static constexpr const char* manifestName = "mobile-daw-fl.json";

    /** Reads an unpacked project folder. */
    static ReceivedProject load(const juce::File& folder);

    /**
     * Unpacks the .zip the phone sent into a new folder under [root]; on failure [error] says why
     * in words for the user.
     */
    static ReceivedProject unpack(const juce::File& zip, const juce::File& root, juce::String& error);

    /** Documents/Mobile DAW/FL Studio */
    static juce::File defaultRoot();
};
