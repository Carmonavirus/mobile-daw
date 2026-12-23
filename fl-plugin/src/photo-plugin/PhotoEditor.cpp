#include "PhotoEditor.h"
#include "ClipboardPicture.h"
#include "FlScript.h"
#include "Look.h"

namespace {
const char* const kPictures = "*.png;*.jpg;*.jpeg;*.gif";
#if JUCE_MAC
const char* const kPasteAgain = "Cmd+Opt+Y";
#else
const char* const kPasteAgain = "Ctrl+Alt+Y";
#endif

bool isPicture(const juce::String& path) { return juce::File(path).hasFileExtension("png;jpg;jpeg;gif"); }
} // namespace

// ---------------------------------------------------------------- the drag tile

void DragTile::paint(juce::Graphics& g) {
    const auto r = getLocalBounds().toFloat().reduced(1.0f);
    g.setColour(isMouseOver() && isEnabled() ? look::cardHover : look::card);
    g.fillRoundedRectangle(r, 8.0f);
    const auto colour = isEnabled() ? look::accent : look::dim.withAlpha(0.5f);
    g.setColour(colour);
    g.drawRoundedRectangle(r, 8.0f, 1.5f);
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 2; ++j)
            g.fillEllipse(12.0f + static_cast<float>(j) * 5.0f, r.getCentreY() - 6.5f + static_cast<float>(i) * 5.0f, 2.6f, 2.6f);
    g.setFont(look::font(14.0f, true));
    g.drawFittedText("Drag into FL", getLocalBounds().withTrimmedLeft(28).withTrimmedRight(8), juce::Justification::centredLeft, 1);
}

void DragTile::mouseDrag(const juce::MouseEvent& e) {
    if (dragging_ || !isEnabled() || e.getDistanceFromDragStart() < 5 || !makeFile) return;
    dragging_ = true;
    const auto file = makeFile();
    if (file.existsAsFile()) juce::DragAndDropContainer::performExternalDragDropOfFiles({file.getFullPathName()}, false, this);
}

// ---------------------------------------------------------------- the window

PhotoEditor::PhotoEditor(PhotoProcessor& p) : AudioProcessorEditor(p), processor_(p), model_(p.model), roll_(p.model, p.synth) {
    setOpaque(true);
    setWantsKeyboardFocus(true);
    addAndMakeVisible(roll_);

    const auto button = [this](juce::TextButton& b, const char* tip, std::function<void()> action) {
        b.setColour(juce::TextButton::buttonColourId, look::card);
        b.setColour(juce::TextButton::buttonOnColourId, look::selected.darker(0.5f));
        b.setColour(juce::TextButton::textColourOffId, look::text);
        b.setWantsKeyboardFocus(false);
        b.setTooltip(tip);
        b.onClick = std::move(action);
        addAndMakeVisible(b);
    };
    button(choose_, "Open a photo or screenshot of a piano roll (PNG or JPG).", [this] { choosePicture(); });
    button(paste_, "Take a screenshot, then press this to read it straight from the clipboard.", [this] { pastePicture(); });
    button(move_, "Drag the picture and its notes to where bar 1 should be (or hold Alt and drag). Up and down changes the pitch.", [this] {
        roll_.movePicture(!roll_.movingPicture());
        if (roll_.movingPicture()) say("Drag the picture so its first bar sits on bar 1. Press Move picture again when you're done.");
    });
    button(turn_, "Turn the picture a quarter and read it again.", [this] { model_.turnPicture(); });
    button(colour_, "Notes missed? Press this, then click a note in the picture.", [this] { roll_.pickColour(!roll_.pickingColour()); });
    button(clear_, "Start again with an empty piano roll.", [this] { model_.clearAll(); });
    button(play_, "Hear the notes at FL Studio's tempo.", [this] {
        if (processor_.synth.playing()) processor_.synth.stop();
        else processor_.synth.play(model_.notes());
        refresh();
    });
    button(undo_, "Undo the last change.", [this] { model_.undo(); });
    button(redo_, "Redo.", [this] { model_.redo(); });
    button(octaveDown_, "Move the selected notes (or all) down an octave.", [this] { model_.transpose(-12); });
    button(octaveUp_, "Move the selected notes (or all) up an octave.", [this] { model_.transpose(12); });
    button(semiDown_, "Move the selected notes (or all) down a semitone.", [this] { model_.transpose(-1); });
    button(semiUp_, "Move the selected notes (or all) up a semitone.", [this] { model_.transpose(1); });
    button(half_, "Bars twice too long? Make each bar half as wide on the picture.", [this] { scaleBars(0.5f); });
    button(double_, "Bars twice too short? Make each bar twice as wide on the picture.", [this] { scaleBars(2.0f); });
    button(fit_, "Show all the notes.", [this] { roll_.fit(); });
    button(copy_, "Copy the notes, then paste them in FL's piano roll: Tools > Scripting > Paste photo notes.", [this] { copyForFl(); });
    copy_.setColour(juce::TextButton::buttonColourId, look::accent.darker(0.45f));

    showPicture_.setToggleState(true, juce::dontSendNotification);
    showPicture_.setWantsKeyboardFocus(false);
    showPicture_.setColour(juce::ToggleButton::textColourId, look::text);
    showPicture_.setTooltip("Show the picture behind the notes.");
    showPicture_.onClick = [this] { roll_.setPictureShown(showPicture_.getToggleState()); };
    addAndMakeVisible(showPicture_);

    const std::pair<const char*, int> snaps[] = {{"1/4", 96}, {"1/8", 48}, {"1/8 triplet", 32}, {"1/16", 24}, {"1/16 triplet", 16}, {"1/32", 12}};
    for (auto& [name, ticks] : snaps) snap_.addItem(juce::String("Snap ") + name, ticks);
    snap_.setWantsKeyboardFocus(false);
    snap_.setTooltip("The grid the notes are read on, and land on when you add, move or resize them.");
    snap_.onChange = [this] { if (snap_.getSelectedId() > 0) model_.setSnap(snap_.getSelectedId()); };
    addAndMakeVisible(snap_);

    status_.setFont(look::font(13.0f));
    status_.setMinimumHorizontalScale(0.8f);
    status_.setJustificationType(juce::Justification::centredLeft);
    addAndMakeVisible(status_);
    drag_.makeFile = [this] { return midiToDrag(); };
    drag_.setTooltip("Drag this onto a channel or into a piano roll in FL Studio.");
    addAndMakeVisible(drag_);

    roll_.onModeChanged = [this] {
        if (roll_.pickingColour()) say("Now click one of the notes in the picture.");
        refresh();
    };
    model_.addChangeListener(this);
    // Already there the first time FL's Scripts menu is opened.
    flscript::install(flscript::folder());

    setResizable(true, true);
    setResizeLimits(950, 480, 2400, 1600);
    setSize(1000, 680);
    refresh();
    say(model_.message.isNotEmpty() ? model_.message : juce::String("Click to add a note, drag to move it, drag its end to resize, right-click to delete."));
    startTimerHz(10);
}

PhotoEditor::~PhotoEditor() {
    processor_.synth.stop();
    model_.removeChangeListener(this);
}

void PhotoEditor::say(const juce::String& text, bool good) {
    status_.setText(text, juce::dontSendNotification);
    status_.setColour(juce::Label::textColourId, good ? look::accent : look::dim);
}

void PhotoEditor::changeListenerCallback(juce::ChangeBroadcaster*) {
    // Said once, when a picture was read; later edits leave whatever is showing.
    if (model_.message.isNotEmpty()) {
        say(model_.message);
        model_.message.clear();
    }
    refresh();
}

void PhotoEditor::timerCallback() {
    const juce::String want = processor_.synth.playing() ? "Stop" : "Play";
    if (play_.getButtonText() != want) play_.setButtonText(want);
}

void PhotoEditor::refresh() {
    const bool notes = !model_.notes().empty(), picture = model_.picture().isValid(), idle = !model_.busy();
    for (auto* b : {&move_, &turn_, &colour_, &half_, &double_}) b->setEnabled(picture && idle);
    for (auto* b : {&play_, &octaveDown_, &octaveUp_, &semiDown_, &semiUp_, &copy_}) b->setEnabled(notes && idle);
    drag_.setEnabled(notes && idle);
    drag_.repaint();
    clear_.setEnabled(notes || picture);
    if (!picture && roll_.movingPicture()) roll_.movePicture(false);
    undo_.setEnabled(model_.canUndo() && idle);
    redo_.setEnabled(model_.canRedo() && idle);
    showPicture_.setEnabled(picture);
    colour_.setToggleState(roll_.pickingColour(), juce::dontSendNotification);
    move_.setToggleState(roll_.movingPicture(), juce::dontSendNotification);
    snap_.setSelectedId(model_.snap(), juce::dontSendNotification);
    timerCallback();
}

void PhotoEditor::scaleBars(float factor) {
    model_.checkpoint();
    model_.setBars(model_.grid().barX, model_.grid().barWidth * factor);
}

// ---------------------------------------------------------------- in

void PhotoEditor::choosePicture() {
    chooser_ = std::make_unique<juce::FileChooser>("Choose a picture of a piano roll", juce::File::getSpecialLocation(juce::File::userPicturesDirectory), kPictures);
    juce::Component::SafePointer<PhotoEditor> safe(this);
    chooser_->launchAsync(juce::FileBrowserComponent::openMode | juce::FileBrowserComponent::canSelectFiles, [safe](const juce::FileChooser& c) {
        if (safe != nullptr && c.getResult().existsAsFile()) safe->model_.openFile(c.getResult());
    });
}

void PhotoEditor::pastePicture() {
    const auto image = pictureFromClipboard();
    if (image.isValid()) model_.openPicture(image);
    else say("There's no picture on the clipboard. Take a screenshot of the piano roll first, then press Paste picture.");
}

bool PhotoEditor::isInterestedInFileDrag(const juce::StringArray& files) { return files.size() > 0 && isPicture(files[0]); }

void PhotoEditor::filesDropped(const juce::StringArray& files, int, int) {
    dropping_ = false;
    repaint();
    if (files.size() > 0) model_.openFile(juce::File(files[0]));
}

// ---------------------------------------------------------------- out

void PhotoEditor::copyForFl() {
    if (model_.notes().empty()) return;
    const auto count = juce::String(model_.notes().size()) + (model_.notes().size() == 1 ? " note" : " notes");
    if (flscript::copy(flscript::folder(), model_.toJson()))
        say("Copied " + count + ". In FL's piano roll menu choose Tools > Scripting > " + flscript::kName + ". After that, " + kPasteAgain + " pastes again.", true);
    else
        say("Couldn't find FL Studio's folder in Documents, so pasting won't work here. Use Drag into FL instead.");
}

juce::File PhotoEditor::midiToDrag() const {
    if (model_.notes().empty()) return {};
    const auto folder = juce::File::getSpecialLocation(juce::File::tempDirectory).getChildFile("Mobile DAW Photo Notes");
    const auto file = folder.getChildFile("Photo notes.mid");
    const auto midi = model_.midiFile();
    if (!folder.createDirectory() || !file.replaceWithData(midi.getData(), midi.getSize())) return {};
    return file;
}

bool PhotoEditor::keyPressed(const juce::KeyPress& key) {
    const auto cmd = juce::ModifierKeys::commandModifier;
    if (key == juce::KeyPress('z', cmd, 0)) model_.undo();
    else if (key == juce::KeyPress('y', cmd, 0) || key == juce::KeyPress('z', cmd | juce::ModifierKeys::shiftModifier, 0)) model_.redo();
    else if (key == juce::KeyPress('v', cmd, 0)) pastePicture();
    else if (key == juce::KeyPress('c', cmd, 0)) copyForFl();
    else if (key == juce::KeyPress('a', cmd, 0)) { for (auto& n : model_.edit()) n.selected = true; model_.changed(); }
    else if (key == juce::KeyPress::deleteKey || key == juce::KeyPress::backspaceKey) model_.removeSelected();
    else if (key == juce::KeyPress::escapeKey && roll_.pickingColour()) roll_.pickColour(false);
    else if (key == juce::KeyPress::escapeKey && roll_.movingPicture()) roll_.movePicture(false);
    else return false;
    return true;
}

// ---------------------------------------------------------------- layout

void PhotoEditor::resized() {
    auto r = getLocalBounds().reduced(12, 10);
    const auto place = [](juce::Rectangle<int>& row, juce::Component& c, int width, int gap = 6) {
        c.setBounds(row.removeFromLeft(width));
        row.removeFromLeft(gap);
    };
    auto top = r.removeFromTop(32);
    top.removeFromLeft(210); // the title
    clear_.setBounds(top.removeFromRight(64));
    top.removeFromRight(6);
    colour_.setBounds(top.removeFromRight(100));
    top.removeFromRight(6);
    turn_.setBounds(top.removeFromRight(60));
    top.removeFromRight(6);
    move_.setBounds(top.removeFromRight(116));
    top.removeFromRight(6);
    paste_.setBounds(top.removeFromRight(124));
    top.removeFromRight(6);
    choose_.setBounds(top.removeFromRight(124));

    r.removeFromTop(8);
    auto tools = r.removeFromTop(28);
    place(tools, play_, 56);
    place(tools, undo_, 54, 4);
    place(tools, redo_, 54);
    place(tools, snap_, 124);
    place(tools, octaveDown_, 74, 4);
    place(tools, octaveUp_, 74);
    place(tools, semiDown_, 88, 4);
    place(tools, semiUp_, 88);
    place(tools, half_, 64, 4);
    place(tools, double_, 64);
    place(tools, fit_, 34, 4);
    showPicture_.setBounds(tools.removeFromLeft(92));

    auto bottom = r.removeFromBottom(40);
    copy_.setBounds(bottom.removeFromRight(130));
    bottom.removeFromRight(8);
    drag_.setBounds(bottom.removeFromRight(130));
    bottom.removeFromRight(10);
    status_.setBounds(bottom);
    r.removeFromBottom(8);
    r.removeFromTop(8);
    roll_.setBounds(r);
}

void PhotoEditor::paint(juce::Graphics& g) {
    g.fillAll(look::bg);
    auto title = getLocalBounds().reduced(12, 10).removeFromTop(32).removeFromLeft(206);
    g.setColour(look::accent);
    g.fillRoundedRectangle(title.removeFromLeft(5).toFloat().reduced(0, 3), 2.5f);
    title.removeFromLeft(9);
    g.setColour(look::text);
    g.setFont(look::font(19.0f, true));
    g.drawText("Photo Notes", title.removeFromLeft(118), juce::Justification::centredLeft);
    g.setColour(look::dim);
    g.setFont(look::font(12.0f));
    g.drawText("v" MDL_VERSION, title, juce::Justification::centredLeft);
}

void PhotoEditor::paintOverChildren(juce::Graphics& g) {
    if (!dropping_) return;
    g.setColour(look::accent);
    g.drawRect(getLocalBounds(), 4);
}
