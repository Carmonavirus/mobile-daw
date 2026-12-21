#include "PluginEditor.h"
#include "qrcodegen.hpp"

namespace {
namespace colours {
const juce::Colour bg{0xff1d2126};
const juce::Colour card{0xff2a3038};
const juce::Colour cardHover{0xff333a44};
const juce::Colour text{0xffeceff3};
const juce::Colour dim{0xff9aa3ad};
const juce::Colour accent{0xff3ddc97};
const juce::Colour warn{0xffffb454};
} // namespace colours

constexpr int kWidth = 460;
constexpr int kHeight = 640;
constexpr int kPad = 20;

juce::String sizeText(int64_t bytes) {
    if (bytes >= 1024 * 1024) return juce::String(static_cast<double>(bytes) / (1024.0 * 1024.0), 1) + " MB";
    return juce::String(juce::jmax<int64_t>(1, bytes / 1024)) + " KB";
}

juce::Font font(float size, bool bold = false) {
    return juce::Font(juce::FontOptions(size, bold ? juce::Font::bold : juce::Font::plain));
}
} // namespace

namespace mdlui {

// ---------------------------------------------------------------- QR

void QrView::setText(const juce::String& text) {
    if (text == text_) return;
    text_ = text;
    modules_.clear();
    if (text.isNotEmpty()) {
        auto qr = qrcodegen::QrCode::encodeText(text.toRawUTF8(), qrcodegen::QrCode::Ecc::MEDIUM);
        const int n = qr.getSize();
        modules_.assign(static_cast<size_t>(n), std::vector<bool>(static_cast<size_t>(n)));
        for (int y = 0; y < n; ++y)
            for (int x = 0; x < n; ++x) modules_[static_cast<size_t>(y)][static_cast<size_t>(x)] = qr.getModule(x, y);
    }
    repaint();
}

void QrView::paint(juce::Graphics& g) {
    auto area = getLocalBounds().toFloat();
    g.setColour(juce::Colours::white);
    g.fillRoundedRectangle(area, 12.0f);
    if (modules_.empty()) return;
    const int n = static_cast<int>(modules_.size());
    const int quiet = 3;
    const float cell = std::floor(juce::jmin(area.getWidth(), area.getHeight()) / static_cast<float>(n + 2 * quiet));
    const float x0 = std::round(area.getCentreX() - cell * static_cast<float>(n) / 2.0f);
    const float y0 = std::round(area.getCentreY() - cell * static_cast<float>(n) / 2.0f);
    g.setColour(juce::Colours::black);
    juce::RectangleList<float> dark;
    for (int y = 0; y < n; ++y)
        for (int x = 0; x < n; ++x)
            if (modules_[static_cast<size_t>(y)][static_cast<size_t>(x)])
                dark.addWithoutMerging({x0 + static_cast<float>(x) * cell, y0 + static_cast<float>(y) * cell, cell, cell});
    g.fillRectList(dark);
}

// ---------------------------------------------------------------- rows

FileRow::FileRow(juce::String title, juce::String detail, juce::Array<juce::File> files, bool primary)
    : title_(std::move(title)), detail_(std::move(detail)), files_(std::move(files)), primary_(primary) {
    setMouseCursor(juce::MouseCursor::DraggingHandCursor);
    setTooltip(files_.size() == 1 ? files_[0].getFullPathName() + "\nDrag into FL Studio. Double-click to show it in its folder."
                                  : "Drag all " + juce::String(files_.size()) + " files into FL Studio at once.");
}

void FileRow::paint(juce::Graphics& g) {
    auto r = getLocalBounds().toFloat().reduced(0.5f);
    g.setColour(isMouseOver() ? colours::cardHover : colours::card);
    g.fillRoundedRectangle(r, 8.0f);
    if (primary_) {
        g.setColour(colours::accent);
        g.drawRoundedRectangle(r, 8.0f, 1.5f);
    }
    // Grip: six dots, "you can drag this".
    g.setColour(colours::dim);
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 2; ++j)
            g.fillEllipse(12.0f + static_cast<float>(j) * 5.0f, r.getCentreY() - 7.0f + static_cast<float>(i) * 5.0f, 2.6f, 2.6f);

    auto text = getLocalBounds().withTrimmedLeft(30).withTrimmedRight(10);
    auto right = text.removeFromRight(90);
    g.setColour(primary_ ? colours::accent : colours::text);
    g.setFont(font(primary_ ? 15.0f : 14.0f, primary_));
    g.drawFittedText(title_, text, juce::Justification::centredLeft, 1, 0.8f);
    g.setColour(colours::dim);
    g.setFont(font(12.0f));
    g.drawFittedText(detail_, right, juce::Justification::centredRight, 1);
}

void FileRow::mouseDrag(const juce::MouseEvent& e) {
    if (dragging_ || e.getDistanceFromDragStart() < 5) return;
    dragging_ = true;
    juce::StringArray paths;
    for (auto& f : files_)
        if (f.existsAsFile()) paths.add(f.getFullPathName());
    if (!paths.isEmpty()) juce::DragAndDropContainer::performExternalDragDropOfFiles(paths, false, this);
}

void FileRow::mouseDoubleClick(const juce::MouseEvent&) {
    if (!files_.isEmpty()) files_[0].revealToUser();
}

// ---------------------------------------------------------------- list

void ProjectList::show(const ReceivedProject& p) {
    rows_.clear();
    rowY_.clear();
    rowH_.clear();
    headers_.clear();
    int y = 0;
    for (auto& group : p.groups) {
        headers_.push_back({group.title, group.hint, y});
        y += 56;
        auto addRow = [&](juce::String title, juce::String detail, juce::Array<juce::File> files, bool primary) {
            auto row = std::make_unique<FileRow>(std::move(title), std::move(detail), std::move(files), primary);
            addAndMakeVisible(*row);
            rows_.push_back(std::move(row));
            rowY_.push_back(y);
            rowH_.push_back(primary ? 40 : 32);
            y += rowH_.back() + 4;
        };
        if (group.dragAll && group.files.size() > 1) {
            int64_t total = 0;
            for (auto& f : group.files) total += f.getSize();
            addRow("All " + group.title.toLowerCase() + " (" + juce::String(group.files.size()) + ")", sizeText(total), group.files, true);
        }
        for (auto& f : group.files) addRow(f.getFileNameWithoutExtension(), sizeText(f.getSize()), {f}, group.highlight);
        y += 10;
    }
    height_ = y;
    setSize(getWidth(), height_);
    resized();
    repaint();
}

void ProjectList::resized() {
    for (size_t i = 0; i < rows_.size(); ++i) rows_[i]->setBounds(0, rowY_[i], getWidth(), rowH_[i]);
}

void ProjectList::paint(juce::Graphics& g) {
    for (auto& h : headers_) {
        g.setColour(colours::text);
        g.setFont(font(14.0f, true));
        g.drawText(h.title, 2, h.y + 2, getWidth() - 4, 18, juce::Justification::centredLeft);
        g.setColour(colours::dim);
        g.setFont(font(12.0f));
        g.drawFittedText(h.hint, 2, h.y + 20, getWidth() - 4, 32, juce::Justification::topLeft, 2, 0.9f);
    }
}
} // namespace mdlui

// ---------------------------------------------------------------- the window

LinkEditor::LinkEditor(LinkProcessor& p) : AudioProcessorEditor(p), processor_(p), session_(p.session) {
    setOpaque(true);
    addChildComponent(qr_);
    viewport_.setViewedComponent(&list_, false);
    viewport_.setScrollBarsShown(true, false);
    addChildComponent(viewport_);
    for (auto* b : {&another_, &folder_, &retry_}) {
        b->setColour(juce::TextButton::buttonColourId, colours::card);
        b->setColour(juce::TextButton::textColourOffId, colours::text);
        addChildComponent(*b);
    }
    another_.setColour(juce::TextButton::buttonColourId, colours::accent.darker(0.35f));
    another_.onClick = [this] { session_.receiveAnother(); };
    retry_.onClick = [this] { session_.begin(); };
    folder_.onClick = [this] {
        auto& project = session_.project();
        if (project.folder.isDirectory()) project.folder.startAsProcess();
    };
    session_.addChangeListener(this);
    setSize(kWidth, kHeight);
    session_.begin(); // show a code straight away (does nothing if one is up or a project is shown)
    refresh();
}

LinkEditor::~LinkEditor() { session_.removeChangeListener(this); }

void LinkEditor::refresh() {
    using S = LinkSession::Stage;
    const auto stage = session_.stage();
    qr_.setVisible(stage == S::Showing);
    qr_.setText(session_.link());
    viewport_.setVisible(stage == S::Done);
    another_.setVisible(stage == S::Done);
    folder_.setVisible(stage == S::Done);
    retry_.setVisible(stage == S::Failed);
    if (stage == S::Done && shownFolder_ != session_.project().folder) {
        shownFolder_ = session_.project().folder;
        list_.setSize(viewport_.getMaximumVisibleWidth(), 10);
        list_.show(session_.project());
        viewport_.setViewPosition(0, 0);
    }
    if (stage != S::Done) shownFolder_ = juce::File();
    resized();
    repaint();
}

void LinkEditor::resized() {
    auto r = getLocalBounds().reduced(kPad);
    r.removeFromTop(56); // header
    const int qrSize = 270;
    qr_.setBounds(r.getCentreX() - qrSize / 2, r.getY() + 8, qrSize, qrSize);

    auto bottom = r.removeFromBottom(40);
    folder_.setBounds(bottom.removeFromLeft(140));
    bottom.removeFromLeft(10);
    another_.setBounds(bottom);
    retry_.setBounds(r.getCentreX() - 80, r.getY() + 150, 160, 36);

    r.removeFromBottom(12);
    r.removeFromTop(66); // project name + tempo line
    viewport_.setBounds(r);
    const int w = viewport_.getMaximumVisibleWidth() - 6;
    if (list_.getWidth() != w) list_.setSize(w, list_.idealHeight());
}

void LinkEditor::paint(juce::Graphics& g) {
    using S = LinkSession::Stage;
    g.fillAll(colours::bg);
    auto r = getLocalBounds().reduced(kPad);

    // Header
    auto header = r.removeFromTop(56);
    g.setColour(colours::accent);
    g.fillRoundedRectangle(header.getX(), header.getY() + 4, 6, 40, 3);
    g.setColour(colours::text);
    g.setFont(font(21.0f, true));
    g.drawText("Mobile DAW Link", header.withTrimmedLeft(16).removeFromTop(28), juce::Justification::centredLeft);
    g.setColour(colours::dim);
    g.setFont(font(13.0f));
    g.drawText(juce::String::fromUTF8("Phone projects into FL Studio  \u00b7  v" MDL_VERSION), header.withTrimmedLeft(16).withTrimmedTop(28).removeFromTop(20),
               juce::Justification::centredLeft);

    const auto stage = session_.stage();
    if (stage == S::Showing) {
        auto text = r.withTrimmedTop(290);
        g.setColour(colours::text);
        g.setFont(font(15.0f, true));
        g.drawText("Scan this with Mobile DAW on your phone", text.removeFromTop(24), juce::Justification::centred);
        text.removeFromTop(6);
        g.setFont(font(14.0f));
        g.setColour(colours::text);
        g.drawFittedText(juce::String::fromUTF8(
                             "1.  In Mobile DAW open Projects \u2192 Transfer by QR\n"
                             "2.  Choose \u201cThis phone \u2192 FL Studio\u201d and scan\n"
                             "3.  The open project\u2019s stems, MIDI and sounds land here"),
                         text.removeFromTop(78), juce::Justification::topLeft, 3);
        if (session_.trouble().isNotEmpty()) {
            g.setColour(colours::warn);
            g.setFont(font(13.0f));
            g.drawFittedText(session_.trouble(), text.removeFromTop(40), juce::Justification::topLeft, 2);
        }
        g.setColour(colours::dim);
        g.setFont(font(12.0f));
        g.drawFittedText("The phone and this computer both need internet. The project goes straight from the phone to here, encrypted.",
                         r.removeFromBottom(34), juce::Justification::centredLeft, 2);
    } else if (stage == S::Working || stage == S::Failed || stage == S::Idle) {
        auto box = r.withTrimmedTop(40).removeFromTop(150);
        g.setColour(stage == S::Failed ? colours::warn : colours::text);
        g.setFont(font(18.0f, true));
        g.drawText(session_.title().isEmpty() ? juce::String("One moment") : session_.title(), box.removeFromTop(30), juce::Justification::centred);
        g.setColour(colours::dim);
        g.setFont(font(14.0f));
        g.drawFittedText(session_.text(), box.removeFromTop(60), juce::Justification::centredTop, 3);
        const float p = session_.progress();
        if (stage == S::Working && p >= 0.0f) {
            auto bar = box.removeFromTop(10).reduced(30, 0).toFloat();
            g.setColour(colours::card);
            g.fillRoundedRectangle(bar, 5.0f);
            g.setColour(colours::accent);
            g.fillRoundedRectangle(bar.withWidth(juce::jmax(10.0f, bar.getWidth() * juce::jlimit(0.0f, 1.0f, p))), 5.0f);
            g.setColour(colours::dim);
            g.setFont(font(12.0f));
            g.drawText(juce::String(juce::roundToInt(p * 100.0f)) + "%", box.removeFromTop(24), juce::Justification::centred);
        }
    } else if (stage == S::Done) {
        const auto& p = session_.project();
        g.setColour(colours::text);
        g.setFont(font(18.0f, true));
        g.drawFittedText(p.name, r.removeFromTop(26), juce::Justification::centredLeft, 1);
        juce::StringArray facts;
        if (p.bpm > 0) facts.add(juce::String(p.bpm, p.bpm == std::floor(p.bpm) ? 0 : 2) + " BPM");
        if (p.key.isNotEmpty()) facts.add(p.key);
        if (p.bars > 0) facts.add(juce::String(p.bars) + (p.bars == 1 ? " bar" : " bars"));
        g.setColour(colours::dim);
        g.setFont(font(13.0f));
        g.drawText(facts.joinIntoString(juce::String::fromUTF8("  \u00b7  ")), r.removeFromTop(18), juce::Justification::centredLeft);
        if (p.bpm > 0) {
            g.setColour(colours::accent);
            g.drawFittedText("Set FL Studio's tempo to " + juce::String(p.bpm, p.bpm == std::floor(p.bpm) ? 0 : 2)
                                 + " first, then drag the rows below into FL.",
                             r.removeFromTop(20), juce::Justification::centredLeft, 1);
        }
    }
}
