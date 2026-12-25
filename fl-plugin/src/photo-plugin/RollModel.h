#pragma once
#include <juce_gui_basics/juce_gui_basics.h>
#include "PhotoReader.h"

/** 96 ticks to a beat, 4/4, like the phone app. */
constexpr int kTicksPerBeat = 96;
constexpr int kTicksPerStep = kTicksPerBeat / 4;
constexpr int kTicksPerBar = kTicksPerBeat * 4;

struct RollNote {
    int start = 0, length = kTicksPerStep, pitch = 60, velocity = 100;
    bool selected = false;
    /** Where the bar sits in the picture, until its timing is edited by hand (x1 <= x0 = not from the picture). */
    float px0 = 0, px1 = 0;
    bool fromPicture() const { return px1 > px0; }
    int end() const { return start + length; }
};

/** Where bars and pitch rows are, in the picture's pixels (or in plain units with no picture). */
struct RollGrid {
    float barX = 0, barWidth = 320, rowHeight = 14, rowPhase = 0;
    int topPitch = 84;

    float xOf(float tick) const { return barX + tick / static_cast<float>(kTicksPerBar) * barWidth; }
    float tickOf(float x) const { return (x - barX) / barWidth * static_cast<float>(kTicksPerBar); }
    float yOf(int pitch) const { return rowPhase + static_cast<float>(topPitch - pitch) * rowHeight; }
    int pitchOf(float y) const { return topPitch - juce::roundToInt((y - rowPhase) / rowHeight); }
};

/**
 * The notes being worked on, the picture they came from and the undo history. Lives in the
 * processor, so closing the window loses nothing, and is saved with the FL project.
 * Everything is called on the message thread except save() and load().
 */
class RollModel : public juce::ChangeBroadcaster {
public:
    RollModel();
    ~RollModel() override;

    // ---- the picture
    /** Reads a new picture in the background; the notes appear when it's done. */
    void openPicture(juce::Image picture);
    bool openFile(const juce::File& file);
    void turnPicture();
    /** Reads again, taking [colour] as the colour of the notes. */
    void useNoteColour(juce::Colour colour);
    void clearAll();
    bool busy() const { return busy_; }
    const juce::Image& picture() const { return picture_; }
    /** What to tell the person about the last picture; empty if nothing. */
    juce::String message;

    // ---- the notes
    const std::vector<RollNote>& notes() const { return notes_; }
    const RollGrid& grid() const { return grid_; }
    int snap() const { return snap_; }
    void setSnap(int ticks);
    int lengthInBars() const;
    bool anySelected() const;

    /** Remembers the notes as they are, for Undo. Call before a change (once per drag). */
    void checkpoint();
    void undo();
    void redo();
    bool canUndo() const { return !undo_.empty(); }
    bool canRedo() const { return !redo_.empty(); }

    /** The change itself: edit the notes in place, then changed(). */
    std::vector<RollNote>& edit() { return notes_; }
    void changed();
    /** Moves the selected notes, or all of them, as one undo step. */
    void transpose(int semitones);
    void removeSelected();
    /**
     * Puts the picture somewhere else on the bars and keys, its notes with it: [grid] is where it
     * goes and [notes] are the notes as they were at [from]. Notes that end up before bar 1 are
     * left out; returns how many.
     */
    int placePicture(const std::vector<RollNote>& notes, const RollGrid& from, const RollGrid& grid);
    /** Moves or stretches the bar grid under the notes read from the picture. */
    void setBars(float barX, float barWidth);

    // ---- out
    juce::MemoryBlock midiFile() const;
    juce::var toJson() const;

    void save(juce::MemoryBlock& dest) const;
    void load(const void* data, int size);

private:
    struct Snapshot { std::vector<RollNote> notes; RollGrid grid; juce::Image picture; };
    struct Read { juce::Image straight; std::optional<photo::Scan> scan; };
    class Reader;

    void startReading(juce::Image picture, std::optional<uint32_t> colour, bool alreadyStraight);
    void finishedReading(int job, Read read);
    void retime();
    void swapIn(std::vector<Snapshot>& from, std::vector<Snapshot>& to);
    void publish(bool pictureChanged);
    void restore(const juce::ValueTree& tree);

    juce::Image picture_;
    std::vector<RollNote> notes_;
    RollGrid grid_;
    int snap_ = kTicksPerStep;
    std::vector<Snapshot> undo_, redo_;
    bool busy_ = false;
    int job_ = 0;
    juce::ThreadPool pool_{juce::ThreadPoolOptions{}.withNumberOfThreads(1).withThreadName("Photo Notes reader")};

    // What the host gets when it saves; it may ask from any thread.
    mutable juce::CriticalSection savedLock_;
    juce::ValueTree saved_;
    juce::MemoryBlock pictureBytes_;

    JUCE_DECLARE_WEAK_REFERENCEABLE(RollModel)
    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(RollModel)
};
