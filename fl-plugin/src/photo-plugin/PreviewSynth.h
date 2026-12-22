#pragma once
#include <juce_audio_basics/juce_audio_basics.h>
#include <array>
#include <atomic>
#include "RollModel.h"

/**
 * A small plucked-keys sound to check the notes by ear, and for notes FL plays into this channel.
 * render() is the audio thread: no allocation, and it never waits (a try-lock guards the note list).
 */
class PreviewSynth {
public:
    void prepare(double sampleRate);

    // ---- message thread
    void play(const std::vector<RollNote>& notes);
    /** Keeps playing with the edited notes. */
    void update(const std::vector<RollNote>& notes);
    void stop() { command_.store(Stop); }
    /** One short note, as when clicking a key. */
    void audition(int pitch) { audition_.store(pitch); }
    bool playing() const { return playing_.load(); }
    /** Where playback is, in ticks. */
    float position() const { return position_.load(); }

    // ---- audio thread
    void render(juce::AudioBuffer<float>& out, const juce::MidiBuffer& midi, double bpm);

private:
    enum Command { None, Start, Stop };
    struct Voice {
        bool active = false, held = false;
        int pitch = 0;
        float phase = 0, step = 0, level = 0, env = 0, attack = 0;
        int samplesLeft = 0; // until its note ends; < 0 = until a note-off
    };
    struct Item { int start, length, pitch, velocity; };

    void startVoice(int pitch, int velocity, int samples);
    void releaseVoice(int pitch);
    static std::vector<Item> sorted(const std::vector<RollNote>& notes);

    juce::SpinLock lock_;
    std::vector<Item> items_;
    std::array<Voice, 32> voices_;
    std::atomic<int> command_{None}, audition_{-1};
    std::atomic<bool> playing_{false};
    std::atomic<float> position_{0};
    double rate_ = 44100, tick_ = 0;
    float attackStep_ = 0.01f, decay_ = 0.9999f, release_ = 0.999f;
};
