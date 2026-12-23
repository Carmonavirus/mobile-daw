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
/** FL Studio -> phone: the files picked for sending, each with a remove button. */
class SendList : public juce::Component {
public:
    std::function<void(const juce::File&)> onRemove;
    void show(const juce::File& flp, const juce::Array<juce::File>& files);
    int idealHeight() const { return static_cast<int>(rows_.size()) * 36; }
    void resized() override;
    void paint(juce::Graphics& g) override;

private:
    struct Row { juce::File file; juce::String kind; std::unique_ptr<juce::TextButton> remove; };
    std::vector<Row> rows_;
};
} // namespace mdlui

class LinkEditor : public juce::AudioProcessorEditor,
                   public juce::FileDragAndDropTarget,
                   private juce::ChangeListener {
public:
    explicit LinkEditor(LinkProcessor&);
    ~LinkEditor() override;

    void paint(juce::Graphics&) override;
    void resized() override;

    bool isInterestedInFileDrag(const juce::StringArray&) override { return true; }
    void fileDragEnter(const juce::StringArray&, int, int) override { dragOver_ = true; repaint(); }
    void fileDragExit(const juce::StringArray&) override { dragOver_ = false; repaint(); }
    void filesDropped(const juce::StringArray& files, int, int) override;

private:
    void changeListenerCallback(juce::ChangeBroadcaster*) override { refresh(); }
    void refresh();
    void showTab(int tab);
    void paintReceive(juce::Graphics& g, juce::Rectangle<int> r);
    void paintSend(juce::Graphics& g, juce::Rectangle<int> r);
    void paintStatus(juce::Graphics& g, juce::Rectangle<int> r, const juce::String& title, const juce::String& text,
                     float progress, bool failed, bool working);
    juce::Rectangle<int> content() const;
    juce::Rectangle<int> dropZone() const;

    LinkProcessor& processor_;
    LinkSession& session_;
    mdlui::QrView qr_;
    juce::Viewport viewport_;
    mdlui::ProjectList list_;
    juce::TextButton another_{"Receive another project"}, folder_{"Open folder"}, retry_{"Try again"};
    juce::TextButton toFl_, toPhone_;

    // FL Studio -> phone
    SendSession& sender_;
    juce::Viewport sendViewport_;
    mdlui::SendList sendList_;
    juce::TextButton send_{"Send to phone"}, choose_, clear_{"Clear"}, back_{"Back"}, again_{"Send again"};
    std::unique_ptr<juce::FileChooser> chooser_;
    bool dragOver_ = false;
    juce::TooltipWindow tooltips_{this, 600};
    juce::File shownFolder_;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(LinkEditor)
};
