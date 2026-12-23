#pragma once
#include <juce_gui_extra/juce_gui_extra.h>
#include "PhotoProcessor.h"
#include "RollView.h"

/** Drag this into FL Studio: the notes as a MIDI file. */
class DragTile : public juce::Component, public juce::SettableTooltipClient {
public:
    std::function<juce::File()> makeFile;
    void paint(juce::Graphics&) override;
    void mouseEnter(const juce::MouseEvent&) override { repaint(); }
    void mouseExit(const juce::MouseEvent&) override { repaint(); }
    void mouseDown(const juce::MouseEvent&) override { dragging_ = false; }
    void mouseDrag(const juce::MouseEvent&) override;

private:
    bool dragging_ = false;
};

/** The window: pictures in at the top, the piano roll in the middle, notes out at the bottom. */
class PhotoEditor : public juce::AudioProcessorEditor,
                    public juce::FileDragAndDropTarget,
                    private juce::ChangeListener,
                    private juce::Timer {
public:
    explicit PhotoEditor(PhotoProcessor&);
    ~PhotoEditor() override;

    void paint(juce::Graphics&) override;
    void resized() override;
    bool keyPressed(const juce::KeyPress&) override;

    bool isInterestedInFileDrag(const juce::StringArray& files) override;
    void filesDropped(const juce::StringArray& files, int, int) override;
    void fileDragEnter(const juce::StringArray&, int, int) override { dropping_ = true; repaint(); }
    void fileDragExit(const juce::StringArray&) override { dropping_ = false; repaint(); }
    void paintOverChildren(juce::Graphics&) override;

    RollView& roll() { return roll_; }
    juce::String status() const { return status_.getText(); }

    void choosePicture();
    void pastePicture();
    void copyForFl();
    /** Writes the notes to a .mid file to drag; no file if there are none. */
    juce::File midiToDrag() const;

private:
    void changeListenerCallback(juce::ChangeBroadcaster*) override;
    void timerCallback() override;
    void refresh();
    void say(const juce::String& text, bool good = false);
    void scaleBars(float factor);

    PhotoProcessor& processor_;
    RollModel& model_;
    RollView roll_;
    juce::TextButton choose_{"Choose picture"}, paste_{"Paste picture"}, move_{"Move picture"}, turn_{"Turn"}, colour_{"Note colour"}, clear_{"Clear"};
    juce::TextButton play_{"Play"}, undo_{"Undo"}, redo_{"Redo"}, octaveDown_{juce::String::fromUTF8("Octave \u2212")}, octaveUp_{"Octave +"},
        semiDown_{juce::String::fromUTF8("Semitone \u2212")}, semiUp_{"Semitone +"}, half_{juce::String::fromUTF8("Bars \u00f72")}, double_{juce::String::fromUTF8("Bars \u00d72")},
        fit_{"Fit"};
    juce::ToggleButton showPicture_{"Picture"};
    juce::ComboBox snap_;
    juce::Label status_;
    DragTile drag_;
    juce::TextButton copy_{"Copy for FL"};
    std::unique_ptr<juce::FileChooser> chooser_;
    juce::TooltipWindow tooltips_{this, 500};
    bool dropping_ = false;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(PhotoEditor)
};
