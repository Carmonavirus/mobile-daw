#pragma once
#include <juce_gui_extra/juce_gui_extra.h>
#include "PluginProcessor.h"

namespace mdlui {
/** The QR code for a link, drawn crisp at any size with a white quiet zone. */
class QrView : public juce::Component {
public:
    void setText(const juce::String& text);
    void paint(juce::Graphics& g) override;

private:
    juce::String text_;
    std::vector<std::vector<bool>> modules_;
};

/** One draggable row: a file, or a whole group ("All stems"). Drag it into FL Studio. */
class FileRow : public juce::Component, public juce::SettableTooltipClient {
public:
    FileRow(juce::String title, juce::String detail, juce::Array<juce::File> files, bool primary);
    void paint(juce::Graphics& g) override;
    void mouseEnter(const juce::MouseEvent&) override { repaint(); }
    void mouseExit(const juce::MouseEvent&) override { repaint(); }
    void mouseDown(const juce::MouseEvent&) override { dragging_ = false; }
    void mouseDrag(const juce::MouseEvent& e) override;
    void mouseDoubleClick(const juce::MouseEvent&) override;

private:
    juce::String title_, detail_;
    juce::Array<juce::File> files_;
    bool primary_ = false, dragging_ = false;
};

/** Every group of the received project, with a header and its rows. */
class ProjectList : public juce::Component {
public:
    void show(const ReceivedProject& p);
    int idealHeight() const { return height_; }
    void resized() override;
    void paint(juce::Graphics& g) override;

private:
    struct Header { juce::String title, hint; int y = 0; };
    std::vector<Header> headers_;
    std::vector<std::unique_ptr<FileRow>> rows_;
    std::vector<int> rowY_, rowH_;
    int height_ = 0;
};
} // namespace mdlui

class LinkEditor : public juce::AudioProcessorEditor, private juce::ChangeListener {
public:
    explicit LinkEditor(LinkProcessor&);
    ~LinkEditor() override;

    void paint(juce::Graphics&) override;
    void resized() override;

private:
    void changeListenerCallback(juce::ChangeBroadcaster*) override { refresh(); }
    void refresh();

    LinkProcessor& processor_;
    LinkSession& session_;
    mdlui::QrView qr_;
    juce::Viewport viewport_;
    mdlui::ProjectList list_;
    juce::TextButton another_{"Receive another project"}, folder_{"Open folder"}, retry_{"Try again"};
    juce::TooltipWindow tooltips_{this, 600};
    juce::File shownFolder_;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(LinkEditor)
};
