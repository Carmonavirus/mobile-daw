#include "FlScript.h"

namespace flscript {
namespace {
// Only documented calls: https://www.image-line.com/fl-studio-learning/fl-studio-online-manual/html/pianoroll_scripting_api.htm
const char* const kScript = R"PY(# Installed by Mobile DAW Photo Notes. Puts the notes copied there into this piano roll.
import flpianoroll as flp
import json

DATA = %DATA%
REPLACE = "Replace the notes already here"


def load():
    try:
        with open(DATA, encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {"notes": [], "bars": 0, "ticksPerBeat": 96}


def createDialog():
    data = load()
    count = len(data["notes"])
    if count:
        text = "%d notes, %d bars, from bar 1." % (count, data["bars"])
    else:
        text = "Nothing copied yet. In Photo Notes, press Copy for FL first."
    form = flp.ScriptDialog("Paste photo notes", text)
    form.addInputCheckbox(REPLACE, 0)
    return form


def apply(form):
    data = load()
    if not data["notes"]:
        return
    if form.getInputValue(REPLACE):
        flp.score.clearNotes(True)
    scale = flp.score.PPQ / float(data["ticksPerBeat"])
    for n in data["notes"]:
        note = flp.Note()
        note.number = int(n["pitch"])
        note.time = int(round(n["start"] * scale))
        note.length = max(1, int(round(n["length"] * scale)))
        note.velocity = n["velocity"] / 127.0
        flp.score.addNote(note)
)PY";

juce::File dataFile(const juce::File& folder) { return folder.getChildFile("Mobile DAW photo notes.json"); }
} // namespace

juce::File folder() {
    const auto test = juce::SystemStats::getEnvironmentVariable("MDPN_FL_FOLDER", {}); // tests only
    const auto fl = test.isNotEmpty() ? juce::File(test)
                                      : juce::File::getSpecialLocation(juce::File::userDocumentsDirectory).getChildFile("Image-Line").getChildFile("FL Studio");
    return fl.isDirectory() ? fl.getChildFile("Settings").getChildFile("Piano roll scripts") : juce::File();
}

bool install(const juce::File& folder) {
    if (folder == juce::File() || !folder.createDirectory()) return false;
    // A JSON string is also a valid Python string, whatever is in the path.
    const auto text = juce::String::fromUTF8(kScript).replace("%DATA%", juce::JSON::toString(juce::var(dataFile(folder).getFullPathName())));
    const auto file = folder.getChildFile(juce::String(kName) + ".pyscript");
    return (file.existsAsFile() && file.loadFileAsString() == text) || file.replaceWithText(text, false, false, "\n");
}

bool copy(const juce::File& folder, const juce::var& notes) {
    return install(folder) && dataFile(folder).replaceWithText(juce::JSON::toString(notes, true), false, false, "\n");
}
} // namespace flscript
