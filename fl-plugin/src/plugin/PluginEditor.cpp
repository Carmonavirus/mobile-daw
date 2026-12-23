#include "PluginEditor.h"
#include "qrcodegen.hpp"
#include "PhonePackage.h"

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
// ---------------------------------------------------------------- files to send

void SendList::show(const juce::File& flp, const juce::Array<juce::File>& files) {
    rows_.clear();
    removeAllChildren();
    auto add = [this](const juce::File& f, juce::String kind) {
        Row row{f, std::move(kind), std::make_unique<juce::TextButton>(juce::String::fromUTF8("\u2715"))};
        row.remove->setTooltip("Leave this one out");
        row.remove->setColour(juce::TextButton::buttonColourId, colours::card);
        row.remove->setColour(juce::TextButton::textColourOffId, colours::dim);
        row.remove->onClick = [this, f] { if (onRemove) onRemove(f); };
        addAndMakeVisible(*row.remove);
        rows_.push_back(std::move(row));
    };
    if (flp != juce::File()) add(flp, "FL project");
    for (auto& f : files) add(f, PhonePackage::isMidi(f) ? "MIDI" : "Audio");
    setSize(getWidth(), idealHeight());
    resized();
    repaint();
}

void SendList::resized() {
    for (size_t i = 0; i < rows_.size(); ++i)
        rows_[i].remove->setBounds(getWidth() - 34, static_cast<int>(i) * 36 + 4, 28, 24);
}

void SendList::paint(juce::Graphics& g) {
    for (size_t i = 0; i < rows_.size(); ++i) {
        auto r = juce::Rectangle<int>(0, static_cast<int>(i) * 36, getWidth(), 32).toFloat();
        const bool flp = rows_[i].kind == "FL project";
        g.setColour(colours::card);
        g.fillRoundedRectangle(r, 8.0f);
        if (flp) {
            g.setColour(colours::accent);
            g.drawRoundedRectangle(r.reduced(0.5f), 8.0f, 1.5f);
        }
        auto text = r.toNearestInt().withTrimmedLeft(12).withTrimmedRight(40);
        g.setColour(colours::dim);
        g.setFont(font(12.0f));
        g.drawText(rows_[i].kind, text.removeFromRight(80), juce::Justification::centredRight);
        g.setColour(flp ? colours::accent : colours::text);
        g.setFont(font(14.0f, flp));
        g.drawFittedText(rows_[i].file.getFileName(), text, juce::Justification::centredLeft, 1, 0.8f);
    }
}
} // namespace mdlui

// ---------------------------------------------------------------- the window

LinkEditor::LinkEditor(LinkProcessor& p)
    : AudioProcessorEditor(p), processor_(p), session_(p.session), sender_(p.sender) {
    setOpaque(true);
    addChildComponent(qr_);
    viewport_.setViewedComponent(&list_, false);
    viewport_.setScrollBarsShown(true, false);
    addChildComponent(viewport_);
    sendViewport_.setViewedComponent(&sendList_, false);
    sendViewport_.setScrollBarsShown(true, false);
    addChildComponent(sendViewport_);
    sendList_.onRemove = [this](const juce::File& f) { sender_.remove(f); };

    choose_.setButtonText(juce::String::fromUTF8("Choose files\u2026"));
    toFl_.setButtonText(juce::String::fromUTF8("Phone \u2192 FL Studio"));
    toPhone_.setButtonText(juce::String::fromUTF8("FL Studio \u2192 phone"));
    for (auto* b : {&another_, &folder_, &retry_, &send_, &choose_, &clear_, &back_, &again_, &toFl_, &toPhone_}) {
        b->setColour(juce::TextButton::buttonColourId, colours::card);
        b->setColour(juce::TextButton::textColourOffId, colours::text);
        addChildComponent(*b);
    }
    for (auto* b : {&toFl_, &toPhone_}) {
        b->setClickingTogglesState(false);
        b->setColour(juce::TextButton::buttonOnColourId, colours::accent.darker(0.35f));
        b->setColour(juce::TextButton::textColourOnId, colours::text);
        b->setVisible(true);
    }
    toFl_.setConnectedEdges(juce::Button::ConnectedOnRight);
    toPhone_.setConnectedEdges(juce::Button::ConnectedOnLeft);
    toFl_.onClick = [this] { showTab(0); };
    toPhone_.onClick = [this] { showTab(1); };

    another_.setColour(juce::TextButton::buttonColourId, colours::accent.darker(0.35f));
    send_.setColour(juce::TextButton::buttonColourId, colours::accent.darker(0.35f));
    again_.setColour(juce::TextButton::buttonColourId, colours::accent.darker(0.35f));
    another_.onClick = [this] { session_.receiveAnother(); };
    retry_.onClick = [this] {
        if (processor_.tab == 1) sender_.send();
        else session_.begin();
    };
    folder_.onClick = [this] {
        auto& project = session_.project();
        if (project.folder.isDirectory()) project.folder.startAsProcess();
    };
    send_.onClick = [this] { sender_.send(); };
    again_.onClick = [this] { sender_.send(); };
    back_.onClick = [this] { sender_.back(); };
    clear_.onClick = [this] { sender_.clear(); };
    choose_.onClick = [this] {
        auto start = sender_.flp() != juce::File() ? sender_.flp().getParentDirectory()
                                                   : juce::File::getSpecialLocation(juce::File::userDocumentsDirectory).getChildFile("Image-Line").getChildFile("FL Studio").getChildFile("Projects");
        chooser_ = std::make_unique<juce::FileChooser>("Pick a saved FL project (.flp), audio or MIDI", start, "*.flp;*.wav;*.aif;*.aiff;*.flac;*.ogg;*.mp3;*.mid;*.midi");
        chooser_->launchAsync(juce::FileBrowserComponent::openMode | juce::FileBrowserComponent::canSelectFiles | juce::FileBrowserComponent::canSelectMultipleItems,
                              [this](const juce::FileChooser& c) {
                                  juce::StringArray paths;
                                  for (auto& f : c.getResults()) paths.add(f.getFullPathName());
                                  if (!paths.isEmpty()) sender_.add(paths);
                              });
    };

    session_.addChangeListener(this);
    sender_.addChangeListener(this);
    setSize(kWidth, kHeight);
    showTab(processor_.tab);
}

LinkEditor::~LinkEditor() {
    session_.removeChangeListener(this);
    sender_.removeChangeListener(this);
}

void LinkEditor::showTab(int tab) {
    processor_.tab = tab;
    if (tab == 1) {
        session_.pause();
    } else {
        sender_.pause();
        session_.begin(); // show a code straight away (does nothing if one is up or a project is shown)
    }
    refresh();
}

void LinkEditor::filesDropped(const juce::StringArray& files, int, int) {
    dragOver_ = false;
    if (processor_.tab != 1) showTab(1);
    sender_.add(files);
}

juce::Rectangle<int> LinkEditor::content() const {
    auto r = getLocalBounds().reduced(kPad);
    r.removeFromTop(56); // header
    r.removeFromTop(44); // tabs
    return r;
}

juce::Rectangle<int> LinkEditor::dropZone() const { return content().removeFromTop(120); }

void LinkEditor::refresh() {
    using S = LinkSession::Stage;
    using T = SendSession::Stage;
    const bool receive = processor_.tab == 0;
    toFl_.setToggleState(receive, juce::dontSendNotification);
    toPhone_.setToggleState(!receive, juce::dontSendNotification);

    const auto stage = session_.stage();
    const auto st = sender_.stage();
    qr_.setVisible(receive ? stage == S::Showing : st == T::Showing);
    qr_.setText(receive ? session_.link() : sender_.link());
    viewport_.setVisible(receive && stage == S::Done);
    another_.setVisible(receive && stage == S::Done);
    folder_.setVisible(receive && stage == S::Done);
    retry_.setVisible(receive ? stage == S::Failed : st == T::Failed);

    const bool picking = !receive && st == T::Picking;
    sendViewport_.setVisible(picking && sender_.hasInput());
    choose_.setVisible(picking);
    clear_.setVisible(picking && sender_.hasInput());
    send_.setVisible(picking);
    send_.setEnabled(sender_.hasInput());
    back_.setVisible(!receive && (st == T::Showing || st == T::Done || st == T::Failed));
    again_.setVisible(!receive && st == T::Done);
    if (picking) sendList_.show(sender_.flp(), sender_.files());

    if (receive && stage == S::Done && shownFolder_ != session_.project().folder) {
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
    auto tabs = getLocalBounds().reduced(kPad).withTrimmedTop(56).removeFromTop(34);
    toFl_.setBounds(tabs.removeFromLeft(tabs.getWidth() / 2));
    toPhone_.setBounds(tabs);

    auto r = content();
    const int qrSize = 250;
    qr_.setBounds(r.getCentreX() - qrSize / 2, r.getY(), qrSize, qrSize);

    auto bottom = r.removeFromBottom(40);
    auto b2 = bottom;
    folder_.setBounds(b2.removeFromLeft(140));
    b2.removeFromLeft(10);
    another_.setBounds(b2);
    retry_.setBounds(r.getCentreX() - 80, r.getY() + 150, 160, 36);

    // FL Studio -> phone
    {
        auto b = bottom;
        if (sender_.stage() == SendSession::Stage::Picking) {
            choose_.setBounds(b.removeFromLeft(130));
            b.removeFromLeft(8);
            if (sender_.hasInput()) { clear_.setBounds(b.removeFromLeft(80)); b.removeFromLeft(8); }
            send_.setBounds(b);
        } else {
            back_.setBounds(b.removeFromLeft(sender_.stage() == SendSession::Stage::Done ? 140 : b.getWidth()));
            b.removeFromLeft(10);
            again_.setBounds(b);
        }
        auto list = r.withTrimmedTop(132).withTrimmedBottom(12 + 54);
        sendViewport_.setBounds(list);
        const int w = sendViewport_.getMaximumVisibleWidth() - 6;
        if (sendList_.getWidth() != w) { sendList_.setSize(w, sendList_.idealHeight()); sendList_.resized(); }
    }

    r.removeFromBottom(12);
    r.removeFromTop(66); // project name + tempo line
    viewport_.setBounds(r);
    const int w = viewport_.getMaximumVisibleWidth() - 6;
    if (list_.getWidth() != w) list_.setSize(w, list_.idealHeight());
}

void LinkEditor::paint(juce::Graphics& g) {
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
    g.drawText(juce::String::fromUTF8("Your phone and FL Studio, both ways  \u00b7  v" MDL_VERSION), header.withTrimmedLeft(16).withTrimmedTop(28).removeFromTop(20),
               juce::Justification::centredLeft);

    if (processor_.tab == 1) paintSend(g, content());
    else paintReceive(g, content());
}

void LinkEditor::paintStatus(juce::Graphics& g, juce::Rectangle<int> r, const juce::String& title, const juce::String& text,
                             float p, bool failed, bool working) {
    auto box = r.withTrimmedTop(30).removeFromTop(150);
    g.setColour(failed ? colours::warn : colours::text);
    g.setFont(font(18.0f, true));
    g.drawText(title.isEmpty() ? juce::String("One moment") : title, box.removeFromTop(30), juce::Justification::centred);
    g.setColour(colours::dim);
    g.setFont(font(14.0f));
    g.drawFittedText(text, box.removeFromTop(60), juce::Justification::centredTop, 3);
    if (working && p >= 0.0f) {
        auto bar = box.removeFromTop(10).reduced(30, 0).toFloat();
        g.setColour(colours::card);
        g.fillRoundedRectangle(bar, 5.0f);
        g.setColour(colours::accent);
        g.fillRoundedRectangle(bar.withWidth(juce::jmax(10.0f, bar.getWidth() * juce::jlimit(0.0f, 1.0f, p))), 5.0f);
        g.setColour(colours::dim);
        g.setFont(font(12.0f));
        g.drawText(juce::String(juce::roundToInt(p * 100.0f)) + "%", box.removeFromTop(24), juce::Justification::centred);
    }
}

void LinkEditor::paintReceive(juce::Graphics& g, juce::Rectangle<int> r) {
    using S = LinkSession::Stage;
    const auto stage = session_.stage();
    if (stage == S::Showing) {
        auto text = r.withTrimmedTop(262);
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
        paintStatus(g, r, session_.title(), session_.text(), session_.progress(), stage == S::Failed, stage == S::Working);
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

void LinkEditor::paintSend(juce::Graphics& g, juce::Rectangle<int> r) {
    using T = SendSession::Stage;
    const auto st = sender_.stage();
    const auto& pkg = sender_.package();
    auto notes = [&](juce::Rectangle<int> area) {
        if (pkg.notes.isEmpty()) return;
        g.setColour(colours::warn);
        g.setFont(font(12.5f));
        for (auto& n : pkg.notes) {
            const int h = n.length() > 70 ? 34 : 18;
            if (area.getHeight() < h) break;
            g.drawFittedText(n, area.removeFromTop(h), juce::Justification::topLeft, 2, 0.9f);
            area.removeFromTop(4);
        }
    };

    if (st == T::Picking) {
        auto zone = dropZone().toFloat();
        g.setColour(dragOver_ ? colours::cardHover : colours::card);
        g.fillRoundedRectangle(zone, 12.0f);
        juce::Path border;
        border.addRoundedRectangle(zone.reduced(1.0f), 12.0f);
        juce::Path dashed;
        const float dash[] = {6.0f, 5.0f};
        juce::PathStrokeType(1.5f).createDashedStroke(dashed, border, dash, 2);
        g.setColour(dragOver_ ? colours::accent : colours::dim);
        g.fillPath(dashed);
        auto t = zone.toNearestInt().reduced(16, 14);
        g.setColour(colours::text);
        g.setFont(font(15.0f, true));
        g.drawText("Drop your saved FL project here", t.removeFromTop(22), juce::Justification::centred);
        g.setColour(colours::dim);
        g.setFont(font(13.0f));
        g.drawFittedText(juce::String::fromUTF8("The .flp file (save in FL first, Ctrl+S), plus any WAV or MIDI you want with it, "
                                                "such as stems of synths the phone can\u2019t play."),
                         t.removeFromTop(54), juce::Justification::centredTop, 3);

        auto below = r.withTrimmedTop(132);
        if (!sender_.hasInput()) {
            g.setColour(colours::text);
            g.setFont(font(14.0f, true));
            g.drawText("What comes across", below.removeFromTop(22), juce::Justification::centredLeft);
            g.setColour(colours::dim);
            g.setFont(font(13.0f));
            g.drawFittedText(juce::String::fromUTF8(
                                 "Tempo, channels, every pattern\u2019s notes, the samples in Sampler and audio clip channels, "
                                 "and where patterns and audio clips sit on the playlist.\n\n"
                                 "Plugin sounds (Serum, Sytrus, FLEX\u2026), effects, mixer and automation stay in FL: "
                                 "those channels arrive with their notes and a phone sound. Drop a WAV of a synth to send its real sound."),
                             below.removeFromTop(150), juce::Justification::topLeft, 9);
        }
        auto foot = r.withTrimmedBottom(52).removeFromBottom(50);
        g.setColour(colours::dim);
        g.setFont(font(12.0f));
        juce::String line;
        if (sender_.flp() == juce::File() && sender_.hasInput())
            line = sender_.hostBpm() > 0 ? "No .flp: the phone gets FL's tempo, " + juce::String(sender_.hostBpm(), sender_.hostBpm() == std::floor(sender_.hostBpm()) ? 0 : 2) + " BPM."
                                         : juce::String("No .flp: the tempo comes from the MIDI, else 140 BPM.");
        if (sender_.skipped().isNotEmpty()) line = sender_.skipped();
        g.drawFittedText(line, foot.removeFromBottom(32), juce::Justification::bottomLeft, 2);
        return;
    }

    if (st == T::Showing) {
        auto text = r.withTrimmedTop(262);
        g.setColour(colours::text);
        g.setFont(font(15.0f, true));
        g.drawText("Scan this with Mobile DAW on your phone", text.removeFromTop(22), juce::Justification::centred);
        g.setFont(font(13.5f));
        g.drawFittedText(juce::String::fromUTF8("Projects \u2192 Transfer by QR \u2192 \u201cFL Studio \u2192 this phone\u201d"),
                         text.removeFromTop(20), juce::Justification::centred, 1);
        text.removeFromTop(6);
        juce::StringArray facts;
        facts.add(juce::String(pkg.bpm) + " BPM");
        if (pkg.channels > 0) facts.add(juce::String(pkg.channels) + (pkg.channels == 1 ? " channel" : " channels"));
        if (pkg.patterns > 0) facts.add(juce::String(pkg.patterns) + (pkg.patterns == 1 ? " pattern" : " patterns"));
        if (pkg.audioClips > 0) facts.add(juce::String(pkg.audioClips) + (pkg.audioClips == 1 ? " audio clip" : " audio clips"));
        g.setColour(colours::dim);
        g.drawText("\"" + pkg.name + "\":  " + facts.joinIntoString(juce::String::fromUTF8("  \u00b7  ")), text.removeFromTop(20),
                   juce::Justification::centred);
        text.removeFromTop(6);
        if (sender_.trouble().isNotEmpty()) {
            g.setColour(colours::warn);
            g.setFont(font(13.0f));
            g.drawFittedText(sender_.trouble(), text.removeFromTop(36), juce::Justification::topLeft, 2);
        }
        notes(text.withTrimmedBottom(52));
        return;
    }

    paintStatus(g, r, sender_.title(), sender_.text(), sender_.progress(), st == T::Failed, st == T::Working);
    if (st == T::Done) notes(r.withTrimmedTop(150).withTrimmedBottom(52));
}
