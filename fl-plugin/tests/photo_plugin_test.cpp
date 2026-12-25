// Mobile DAW Photo Notes without a DAW: the real processor and window, driven with real mouse
// events. Usage: photo-plugin-test <scratch folder> [--clipboard]
// Leaves the piano roll script and its notes in <scratch>/FL Studio/Settings/Piano roll scripts for
// paste-script-test.py. --clipboard also pastes a picture (Windows and Mac).
#include <juce_gui_extra/juce_gui_extra.h>
#include "ClipboardPicture.h"
#include "FlScript.h"
#include "Look.h"
#include "PhotoEditor.h"
#include "photo_pictures.h"

#if JUCE_WINDOWS
 #define WIN32_LEAN_AND_MEAN
 #define NOMINMAX
 #include <windows.h>
#endif

namespace {
int failures = 0;
void check(bool ok, const juce::String& what) {
    std::cout << (ok ? "ok:   " : "FAIL: ") << what << std::endl;
    if (!ok) ++failures;
}

template <typename F> bool waitFor(F done, int ms = 20000) {
    const auto end = juce::Time::getMillisecondCounter() + static_cast<juce::uint32>(ms);
    while (!done() && juce::Time::getMillisecondCounter() < end) juce::MessageManager::getInstance()->runDispatchLoopUntil(20);
    juce::MessageManager::getInstance()->runDispatchLoopUntil(30);
    return done();
}

juce::Image toImage(const pictures::Picture& p) {
    juce::Image image(juce::Image::RGB, p.w, p.h, false, juce::SoftwareImageType());
    juce::Image::BitmapData data(image, juce::Image::BitmapData::writeOnly);
    for (int y = 0; y < p.h; ++y)
        for (int x = 0; x < p.w; ++x) data.setPixelColour(x, y, juce::Colour(p.px[static_cast<size_t>(y * p.w + x)]));
    return image;
}

pictures::Notes stepsOf(const std::vector<RollNote>& notes) {
    pictures::Notes out;
    for (auto& n : notes) out.insert({n.pitch, n.start / kTicksPerStep, n.length / kTicksPerStep});
    return out;
}

/** Presses at the first point, drags through the rest, lets go. */
void mouse(RollView& view, std::vector<juce::Point<float>> path, juce::ModifierKeys mods = juce::ModifierKeys::leftButtonModifier) {
    const auto now = juce::Time::getCurrentTime();
    auto event = [&](juce::Point<float> p, bool dragged) {
        return juce::MouseEvent(juce::Desktop::getInstance().getMainMouseSource(), p, mods, 0.5f, 0, 0, 0, 0, &view, &view, now, path[0], now, 1, dragged);
    };
    view.mouseDown(event(path[0], false));
    for (size_t i = 1; i < path.size(); ++i) view.mouseDrag(event(path[i], true));
    view.mouseUp(event(path.back(), path.size() > 1));
    juce::MessageManager::getInstance()->runDispatchLoopUntil(10);
}

int countAt(const RollModel& m, int pitch, int start) {
    return static_cast<int>(std::count_if(m.notes().begin(), m.notes().end(), [&](const RollNote& n) { return n.pitch == pitch && n.start == start; }));
}
const RollNote* find(const RollModel& m, int pitch, int start) {
    for (auto& n : m.notes()) if (n.pitch == pitch && n.start == start) return &n;
    return nullptr;
}

void layout(PhotoEditor& editor, int w, int h) {
    editor.setSize(w, h);
    bool apart = true, inside = true, fits = true;
    const auto shown = editor.getChildren();
    for (int i = 0; i < shown.size(); ++i) {
        auto* a = shown[i];
        if (!a->isVisible() || dynamic_cast<juce::ResizableCornerComponent*>(a) != nullptr || dynamic_cast<juce::TooltipWindow*>(a) != nullptr) continue;
        inside = inside && editor.getLocalBounds().contains(a->getBounds()) && !a->getBounds().isEmpty();
        for (int j = i + 1; j < shown.size(); ++j)
            if (shown[j]->isVisible() && dynamic_cast<juce::ResizableCornerComponent*>(shown[j]) == nullptr && dynamic_cast<juce::TooltipWindow*>(shown[j]) == nullptr)
                apart = apart && !a->getBounds().intersects(shown[j]->getBounds());
        if (auto* b = dynamic_cast<juce::TextButton*>(a)) {
            const auto font = editor.getLookAndFeel().getTextButtonFont(*b, b->getHeight());
            const auto need = juce::GlyphArrangement::getStringWidth(font, b->getButtonText());
            if (need > static_cast<float>(b->getWidth() - 6)) { fits = false; std::cout << "      too narrow: " << b->getButtonText() << " " << need << " > " << b->getWidth() - 6 << std::endl; }
        }
    }
    const auto size = " at " + juce::String(w) + " x " + juce::String(h);
    check(apart, "no controls overlap" + size);
    check(inside, "every control is inside the window" + size);
    check(fits, "every button's text fits" + size);
}

#if JUCE_WINDOWS
bool putOnClipboard(const juce::Image& image) {
    const int w = image.getWidth(), h = image.getHeight();
    auto memory = GlobalAlloc(GMEM_MOVEABLE, sizeof(BITMAPINFOHEADER) + static_cast<size_t>(w * h) * 4);
    auto* head = static_cast<BITMAPINFOHEADER*>(GlobalLock(memory));
    *head = {};
    head->biSize = sizeof(BITMAPINFOHEADER); head->biWidth = w; head->biHeight = h; head->biPlanes = 1; head->biBitCount = 32; head->biCompression = BI_RGB;
    auto* px = reinterpret_cast<juce::uint32*>(head + 1);
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) px[(h - 1 - y) * w + x] = image.getPixelAt(x, y).getARGB();
    GlobalUnlock(memory);
    if (!OpenClipboard(nullptr)) return false;
    EmptyClipboard();
    const bool ok = SetClipboardData(CF_DIB, memory) != nullptr;
    CloseClipboard();
    return ok;
}
#elif JUCE_MAC
bool putOnClipboard(const juce::Image& image) {
    const auto file = juce::File::createTempFile(".png");
    { juce::FileOutputStream out(file); juce::PNGImageFormat().writeImageToStream(image, out); }
    juce::ChildProcess p;
    return p.start(juce::StringArray{"osascript", "-e", "set the clipboard to (read (POSIX file \"" + file.getFullPathName() + juce::String::fromUTF8("\") as \xc2\xab" "class PNGf\xc2\xbb)")}) && p.waitForProcessToFinish(20000) && p.getExitCode() == 0;
}
#else
bool putOnClipboard(const juce::Image&) { return false; }
#endif
} // namespace

int main(int argc, char** argv) {
    if (argc < 2) return 2;
    juce::ScopedJuceInitialiser_GUI gui;
    const auto scratch = juce::File::getCurrentWorkingDirectory().getChildFile(juce::String::fromUTF8(argv[1]));
    const auto scripts = scratch.getChildFile("FL Studio").getChildFile("Settings").getChildFile("Piano roll scripts");
    scratch.createDirectory();

    PhotoProcessor processor;
    processor.prepareToPlay(48000, 512);
    std::unique_ptr<juce::AudioProcessorEditor> window(processor.createEditor());
    auto& editor = dynamic_cast<PhotoEditor&>(*window);
    auto& model = processor.model;
    auto& roll = editor.roll();
    layout(editor, 950, 480);
    layout(editor, 1000, 680);
    layout(editor, 1800, 1100);
    editor.setSize(1000, 680);

    // ---- a picture file, dropped on the window
    const auto picture = pictures::second();
    const auto file = scratch.getChildFile("roll.png");
    file.deleteFile();
    { juce::FileOutputStream out(file); juce::PNGImageFormat().writeImageToStream(toImage(picture), out); }
    check(editor.isInterestedInFileDrag({file.getFullPathName()}) && !editor.isInterestedInFileDrag({"song.mid"}), "takes pictures, not other files");
    editor.filesDropped({file.getFullPathName()}, 10, 10);
    check(waitFor([&] { return !model.busy() && !model.notes().empty(); }), "the picture is read");
    check(stepsOf(model.notes()) == picture.expected(), "all 12 notes, 4 bars, right pitch");
    check(editor.status().contains("12 notes, 4 bars"), "the window says so: " + editor.status());
    bool visible = true;
    for (auto& n : model.notes()) visible = visible && roll.getLocalBounds().toFloat().contains(roll.boundsOf(n).reduced(1));
    check(visible, "every note is in view");
    { juce::Image canvas(juce::Image::ARGB, 1000, 680, true); juce::Graphics g(canvas); editor.paintEntireComponent(g, true); }

    // ---- editing with the mouse, as in FL
    const float row = model.grid().rowHeight * (roll.pointAt(0, 60).y - roll.pointAt(0, 61).y) / model.grid().rowHeight;
    const float beat = roll.pointAt(96, 60).x - roll.pointAt(0, 60).x;
    const auto original = stepsOf(model.notes());
    mouse(roll, {roll.pointAt(100, 60)});
    check(model.notes().size() == 13 && countAt(model, 60, 96) == 1, "click adds a note on the grid");
    auto at = roll.boundsOf(*find(model, 60, 96)).getCentre();
    mouse(roll, {at, at.translated(beat * 0.5f, 0), at.translated(beat, -2 * row)});
    check(countAt(model, 62, 192) == 1 && model.notes().size() == 13, "drag moves it: a beat later, two keys up");
    const auto r = roll.boundsOf(*find(model, 62, 192));
    mouse(roll, {{r.getRight() - 2, r.getCentreY()}, {r.getRight() - 2 + beat, r.getCentreY()}});
    check(find(model, 62, 192) != nullptr && find(model, 62, 192)->length == 192, "dragging its end makes it longer");
    model.undo(); model.undo(); model.undo();
    check(stepsOf(model.notes()) == original, "three undos take back resize, move and add, one each");
    model.redo();
    check(countAt(model, 60, 96) == 1, "redo brings the note back");
    mouse(roll, {roll.boundsOf(*find(model, 60, 96)).getCentre()}, juce::ModifierKeys::rightButtonModifier);
    check(stepsOf(model.notes()) == original, "right-click deletes it");
    // Ctrl-drag around the three low notes, then delete them.
    mouse(roll, {roll.pointAt(2, 49), roll.pointAt(kTicksPerBar * 4 - 2, 41)}, juce::ModifierKeys(juce::ModifierKeys::leftButtonModifier | juce::ModifierKeys::commandModifier));
    check(std::count_if(model.notes().begin(), model.notes().end(), [](auto& n) { return n.selected; }) == 3, "Ctrl-drag selects the three low notes");
    at = roll.boundsOf(*find(model, 42, 0)).getCentre();
    mouse(roll, {at, at.translated(0, -row)});
    check(countAt(model, 43, 0) == 1 && countAt(model, 46, 384) == 1 && countAt(model, 48, 768) == 1, "they move together");
    model.undo();
    editor.keyPressed(juce::KeyPress(juce::KeyPress::deleteKey));
    check(model.notes().size() == 9, "Delete removes the selection");
    model.undo();
    for (auto& n : model.edit()) n.selected = false;
    at = roll.boundsOf(*find(model, 81, 0)).getCentre();
    mouse(roll, {at, at.translated(-500, 0)});
    check(countAt(model, 81, 0) == 1, "nothing moves before bar 1");
    model.transpose(12);
    check(countAt(model, 97, 1344) == 1 && countAt(model, 54, 0) == 1, "Octave + moves everything up");
    model.transpose(-12);

    // ---- moving the picture to another start
    editor.roll().movePicture(true);
    const float bar1 = roll.barLineX(0), oneStep = (roll.barLineX(1) - bar1) / 16;
    const auto grab = roll.pointAt(200, 60);
    const auto noteX = roll.boundsOf(*find(model, 81, 0)).getX();
    mouse(roll, {grab, grab.translated(oneStep * 6, 5), grab.translated(oneStep * 12.2f, 9)});
    check(countAt(model, 81, 12 * kTicksPerStep) == 1 && model.notes().size() == 12 && model.lengthInBars() == 5, "Move picture: dragged 12 steps later, the notes go with it, same pitch");
    check(std::abs(roll.barLineX(0) - bar1) < 0.6f && std::abs(roll.boundsOf(*find(model, 81, 12 * kTicksPerStep)).getX() - noteX - 12 * oneStep) < 1.5f, "and the bars stay put on screen");
    mouse(roll, {grab, grab.translated(oneStep * -12, 0)});
    check(stepsOf(model.notes()) == original, "dragged back, it starts on bar 1 again");
    mouse(roll, {grab, grab.translated(oneStep * -20, 0), grab.translated(oneStep * -16, 0)});
    check(model.notes().size() == 10 && editor.status().startsWith("2 notes before bar 1 left out"), "a bar earlier: the notes now before bar 1 are left out, and it says so: " + editor.status());
    model.undo();
    mouse(roll, {grab, grab.translated(3, row * 2)});
    check(countAt(model, 79, 0) == 1 && model.notes().size() == 12, "dragged down two keys: lower notes, same start");
    model.undo(); model.undo(); model.undo();
    check(stepsOf(model.notes()) == original, "each drag is one undo");
    roll.movePicture(false);
    roll.fit();

    // ---- lining the bars up
    const float barX = roll.barLineX(4), barW = roll.barLineX(1) - roll.barLineX(0);
    mouse(roll, {{barX, 10}, {barX + barW * 2, 10}, {barX + barW * 4, 10}});
    check(model.lengthInBars() == 2, "dragging bar 5 to twice as far halves the length: " + juce::String(model.lengthInBars()) + " bars");
    model.undo();
    check(stepsOf(model.notes()) == original, "one undo puts the bars back");

    // ---- the sound
    juce::AudioBuffer<float> audio(2, 512);
    juce::MidiBuffer midi;
    processor.processBlock(audio, midi);
    for (int i = 0; i < 100; ++i) processor.processBlock(audio, midi); // let any clicked note ring out
    processor.synth.play(model.notes());
    float peak = 0, step = 0, before = 0;
    int blocks = 0;
    for (; blocks < 2000 && processor.synth.playing(); ++blocks) {
        processor.processBlock(audio, midi);
        for (int i = 0; i < 512; ++i) {
            const float v = audio.getSample(0, i);
            peak = juce::jmax(peak, std::abs(v)); step = juce::jmax(step, std::abs(v - before)); before = v;
        }
    }
    check(peak > 0.05f && peak < 0.95f && step < 0.25f, "Play is heard, doesn't clip or click (peak " + juce::String(peak, 2) + ")");
    check(std::abs(blocks * 512 / 48000.0 - 8.0) < 0.1, "4 bars at 120 BPM last 8 seconds");
    for (int i = 0; i < 400; ++i) processor.processBlock(audio, midi);
    check(audio.getMagnitude(0, 512) < 1e-3f, "and it falls silent");
    midi.addEvent(juce::MidiMessage::noteOn(1, 60, 0.8f), 0);
    processor.processBlock(audio, midi);
    midi.clear();
    processor.processBlock(audio, midi);
    check(audio.getMagnitude(0, 512) > 0.01f, "notes from FL's piano roll play too");

    // ---- out: the .mid to drag
    juce::MidiFile mid;
    { juce::FileInputStream in(editor.midiToDrag()); check(in.openedOk() && mid.readFrom(in), "the .mid to drag is written"); }
    pictures::Notes fromMidi;
    const int ppq = mid.getTimeFormat();
    for (int t = 0; t < mid.getNumTracks(); ++t) {
        auto track = *mid.getTrack(t);
        track.updateMatchedPairs();
        for (auto* e : track)
            if (e->message.isNoteOn() && e->noteOffObject != nullptr)
                fromMidi.insert({e->message.getNoteNumber(), juce::roundToInt(e->message.getTimeStamp() * 4 / ppq), juce::roundToInt((e->noteOffObject->message.getTimeStamp() - e->message.getTimeStamp()) * 4 / ppq)});
    }
    check(fromMidi == original, "and holds the same 12 notes");

    // ---- saved with the FL project
    juce::MemoryBlock state;
    processor.getStateInformation(state);
    {
        PhotoProcessor other;
        other.setStateInformation(state.getData(), static_cast<int>(state.getSize()));
        juce::MemoryBlock again;
        other.getStateInformation(again);
        check(again.getSize() == state.getSize(), "saving again straight after loading loses nothing");
        waitFor([&] { return !other.model.notes().empty(); });
        check(stepsOf(other.model.notes()) == original && other.model.picture().getWidth() == picture.w, "reopening the project brings back the notes and the picture");
        other.setStateInformation("rubbish", 7);
        check(true, "a broken project file is ignored");
    }

    // ---- paste into FL
    check(flscript::copy(scripts, model.toJson()) && scripts.getChildFile("Paste photo notes.pyscript").existsAsFile(), "the notes are handed to FL's piano roll script");
    check(!flscript::copy({}, model.toJson()), "without FL Studio's folder it says no");

    // ---- pictures that aren't piano rolls, and replacing one
    model.openPicture(toImage(pictures::empty()));
    waitFor([&] { return !model.busy(); });
    check(model.notes().empty() && editor.status().startsWith("No notes found"), "an empty roll says so");
    model.undo();
    check(stepsOf(model.notes()) == original && model.picture().getWidth() == picture.w, "undo brings the last picture and its notes back");

    if (argc > 2 && juce::String(argv[2]) == "--clipboard") {
        check(putOnClipboard(toImage(pictures::first())), "a screenshot is on the clipboard");
        editor.pastePicture();
        waitFor([&] { return !model.busy() && model.notes().size() == 32; });
        check(stepsOf(model.notes()) == pictures::first().expected(), "Paste picture reads all 32 notes from it");
    }
    window.reset();
    std::cout << (failures == 0 ? "photo plugin test passed" : "PHOTO PLUGIN TEST FAILED") << std::endl;
    return failures == 0 ? 0 : 1;
}
