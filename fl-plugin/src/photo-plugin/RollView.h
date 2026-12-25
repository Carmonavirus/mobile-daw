#pragma once
#include <juce_gui_basics/juce_gui_basics.h>
#include "PreviewSynth.h"
#include "RollModel.h"

/**
 * The piano roll: the notes on top of the picture they were read from. FL Studio's own gestures:
 * click to add, drag to move, drag the right edge to resize, right-click to delete, Ctrl-drag to
 * select; wheel scrolls, Shift+wheel sideways, Ctrl+wheel zooms. Move picture (or Alt-drag) slides
 * the picture and its notes to another start; dragging a bar number stretches the bars to fit it.
 */
class RollView : public juce::Component, private juce::ChangeListener, private juce::Timer {
public:
    RollView(RollModel&, PreviewSynth&);
    ~RollView() override;

    /** Shows all the notes (or the whole picture if there are none). */
    void fit();
    void setPictureShown(bool shown) { pictureShown_ = shown; repaint(); }
    /** The next click takes the notes' colour from the picture. */
    void pickColour(bool on);
    bool pickingColour() const { return picking_; }
    /** Drags move the picture and its notes over the bars, instead of editing (Alt-drag always does). */
    void movePicture(bool on);
    bool movingPicture() const { return moving_; }
    std::function<void()> onModeChanged;

    void paint(juce::Graphics&) override;
    void resized() override { if (!fitted_) fit(); }
    void mouseDown(const juce::MouseEvent&) override;
    void mouseDrag(const juce::MouseEvent&) override;
    void mouseUp(const juce::MouseEvent&) override;
    void mouseMove(const juce::MouseEvent&) override;
    void mouseWheelMove(const juce::MouseEvent&, const juce::MouseWheelDetails&) override;
    void mouseMagnify(const juce::MouseEvent&, float scale) override;

    /** Where a note is drawn, in this component (tests click on it). */
    juce::Rectangle<float> boundsOf(const RollNote&) const;
    juce::Point<float> pointAt(float tick, int pitch) const;
    float barLineX(int bar) const { return toView(model_.grid().xOf(static_cast<float>(bar * kTicksPerBar)), 0).x; }

    static constexpr int kKeys = 48, kRuler = 24;

private:
    enum class Drag { None, Move, Resize, Erase, Select, Pan, Bars, Keys, Picture };

    void changeListenerCallback(juce::ChangeBroadcaster*) override;
    void timerCallback() override;
    juce::Point<float> toView(float x, float y) const { return {x * zoom_ + pan_.x, y * zoom_ + pan_.y}; }
    juce::Point<float> toPicture(juce::Point<float> p) const { return (p - pan_) / zoom_; }
    int noteAt(juce::Point<float> p) const;
    bool onRightEdge(int note, juce::Point<float> p) const;
    int snapDown(float tick) const;
    void touch(); // one undo step per drag, taken at the first real change
    void eraseAt(juce::Point<float> p);
    void dragPicture(juce::Point<float> moved);
    void zoomAt(juce::Point<float> p, float factor);

    RollModel& model_;
    PreviewSynth& synth_;
    float zoom_ = 1;
    juce::Point<float> pan_{static_cast<float>(kKeys), static_cast<float>(kRuler)};
    bool pictureShown_ = true, fitted_ = false, picking_ = false, moving_ = false;
    juce::Image shownPicture_;
    bool wasBusy_ = false, wasPlaying_ = false;

    Drag drag_ = Drag::None;
    bool touched_ = false;
    juce::Point<float> from_, panFrom_, last_;
    juce::Rectangle<float> marquee_;
    std::vector<RollNote> before_;
    RollGrid gridBefore_;
    int leftOut_ = 0;
    int dragBar_ = 0, heard_ = -1;
    int lastLength_ = kTicksPerBeat;
};
