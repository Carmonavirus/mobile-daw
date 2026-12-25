#pragma once
#include <juce_core/juce_core.h>

/**
 * FL Studio -> phone: turns a saved FL project (.flp) and any audio or MIDI files dropped next to
 * it into a Mobile DAW project .zip, the same format the phone's Projects -> Import project and
 * Transfer by QR read (mobile-daw-project.txt + project.json + files/<path>).
 *
 * From the .flp: tempo, channels (Sampler channels keep their sample, plugin channels get a phone
 * instrument picked from their name), every pattern's notes, and the playlist (pattern clips and
 * audio clips, on the same rows). Patterns longer than the phone's 16 bars are split in parts.
 * Dropped audio lands on its own playlist row at bar 1; a dropped MIDI file becomes channels and a
 * pattern at bar 1. A dropped sound with the same file name as a sample FL can't find fills it in.
 *
 * Can't come across (FL keeps them in its own binary formats): plugin sounds, effects, mixer,
 * automation, and anything not saved in the .flp yet.
 */
struct PhonePackage {
    juce::File zip;
    juce::String name;
    int bpm = 140;
    int channels = 0, patterns = 0, clips = 0, audioClips = 0, sounds = 0;
    /** Plain notes for the user about what changed on the way (plugin sounds, missing samples...). */
    juce::StringArray notes;

    struct Input {
        juce::File flp;                // may be empty
        juce::Array<juce::File> files; // dropped audio and MIDI
        double hostBpm = 0;            // FL's tempo from the playhead (used without a .flp)
    };

    /**
     * Builds the .zip in [workDir] (emptied first). Returns false with [error] in words for the
     * user when nothing usable was found. Runs on any thread; can take a while for long audio.
     */
    static bool build(const Input& in, const juce::File& workDir, PhonePackage& out, juce::String& error);

    /** Audio files the phone can get (decoded here, sent as WAV). */
    static bool isAudio(const juce::File& f);
    static bool isMidi(const juce::File& f);
    static bool isFlp(const juce::File& f) { return f.hasFileExtension("flp"); }

    /** Where FL keeps a sample, with %FLStudioFactoryData% and other variables filled in. */
    static juce::File resolveFlPath(const juce::String& stored, const juce::File& flpFolder);
};
