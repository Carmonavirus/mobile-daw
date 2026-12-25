#include "ReceivedProject.h"

namespace {
bool isAudio(const juce::File& f) {
    return f.hasFileExtension("wav;mp3;flac;ogg;aif;aiff");
}
bool isMidi(const juce::File& f) { return f.hasFileExtension("mid;midi"); }

juce::Array<juce::File> filesIn(const juce::File& dir, bool (*want)(const juce::File&)) {
    juce::Array<juce::File> out;
    if (!dir.isDirectory()) return out;
    for (auto& f : dir.findChildFiles(juce::File::findFiles, false))
        if (want(f) && !f.isHidden()) out.add(f);
    struct ByName {
        static int compareElements(const juce::File& a, const juce::File& b) {
            return a.getFileName().compareNatural(b.getFileName());
        }
    } order;
    out.sort(order);
    return out;
}
} // namespace

int ReceivedProject::count(const juce::String& title) const {
    for (auto& g : groups)
        if (g.title == title) return g.files.size();
    return 0;
}

juce::File ReceivedProject::defaultRoot() {
    return juce::File::getSpecialLocation(juce::File::userDocumentsDirectory)
        .getChildFile("Mobile DAW")
        .getChildFile("FL Studio");
}

ReceivedProject ReceivedProject::load(const juce::File& folder) {
    ReceivedProject p;
    p.folder = folder;
    p.name = folder.getFileName();
    if (!folder.isDirectory()) return p;

    auto manifest = juce::JSON::parse(folder.getChildFile(manifestName));
    if (auto* o = manifest.getDynamicObject()) {
        if (o->hasProperty("name")) p.name = o->getProperty("name").toString();
        p.bpm = static_cast<double>(o->getProperty("bpm"));
        p.key = o->getProperty("key").toString();
        p.bars = static_cast<int>(o->getProperty("bars"));
    }

    auto add = [&p](juce::String title, juce::String hint, juce::Array<juce::File> files, bool dragAll, bool highlight = false) {
        if (files.isEmpty()) return;
        p.groups.push_back({std::move(title), std::move(hint), std::move(files), dragAll, highlight});
    };
    add("Stems", "Drag \"All stems\" onto the Playlist at bar 1: every channel lands on its own track, lined up.",
        filesIn(folder.getChildFile("Stems"), isAudio), true);
    add("All channels (MIDI)",
        "Drag onto the Channel rack: each channel becomes its own FL channel with its notes (if FL asks, keep \"one channel per track\").",
        filesIn(folder.getChildFile("MIDI").getChildFile("Channel rack"), isMidi), false, true);
    add("Song MIDI", "Every channel's notes in one file: open it with File > Import > MIDI file.",
        filesIn(folder.getChildFile("MIDI"), isMidi), false);
    add("MIDI per channel", "Drop one onto a Channel rack channel to put its notes in that channel's piano roll.",
        filesIn(folder.getChildFile("MIDI").getChildFile("Channels"), isMidi), false);
    add("MIDI per pattern", "Each pattern on its own, from bar 1.",
        filesIn(folder.getChildFile("MIDI").getChildFile("Patterns"), isMidi), false);
    add("Sounds", "The samples your channels use. Drop one onto the Channel rack to make a channel.",
        filesIn(folder.getChildFile("Sounds"), isAudio), false);

    // Anything else that came along (an older or newer phone app): still offer it.
    juce::Array<juce::File> other;
    for (auto& f : folder.findChildFiles(juce::File::findFiles, true)) {
        if (!(isAudio(f) || isMidi(f))) continue;
        bool known = false;
        for (auto& g : p.groups) known = known || g.files.contains(f);
        if (!known) other.add(f);
    }
    add("Other files", "Audio and MIDI files that came with the project.", other, false);
    return p;
}

ReceivedProject ReceivedProject::unpack(const juce::File& zipFile, const juce::File& root, juce::String& error) {
    juce::ZipFile zip(zipFile);
    if (zip.getNumEntries() == 0) {
        error = "What arrived isn't a readable project. Try sending it again.";
        return {};
    }
    const bool fl = zip.getIndexOfFileName(manifestName) >= 0;
    if (!fl && zip.getIndexOfFileName("mobile-daw-project.txt") >= 0) {
        error = juce::String::fromUTF8("The phone sent a whole Mobile DAW project instead of an FL Studio package. Update Mobile DAW on the phone and choose \"This phone \u2192 FL Studio\".");
        return {};
    }

    juce::String name = "Project";
    if (fl) {
        if (auto* entry = zip.getEntry(manifestName)) {
            std::unique_ptr<juce::InputStream> in(zip.createStreamForEntry(*entry));
            if (in != nullptr) {
                auto manifest = juce::JSON::parse(in->readEntireStreamAsString());
                auto n = manifest.getProperty("name", "").toString().trim();
                if (n.isNotEmpty()) name = n;
            }
        }
    }

    if (!root.createDirectory()) {
        error = "Couldn't make the folder " + root.getFullPathName() + ".";
        return {};
    }
    auto safe = juce::File::createLegalFileName(name).trim();
    if (safe.isEmpty()) safe = "Project";
    auto folder = root.getChildFile(safe);
    for (int i = 2; folder.exists(); ++i) folder = root.getChildFile(safe + " " + juce::String(i));
    if (!folder.createDirectory()) {
        error = "Couldn't make the folder " + folder.getFullPathName() + ".";
        return {};
    }

    // JUCE refuses entries that would land outside [folder] ("../" tricks).
    auto result = zip.uncompressTo(folder, true);
    if (result.failed()) {
        folder.deleteRecursively();
        error = "Couldn't unpack the project: " + result.getErrorMessage();
        return {};
    }
    auto p = load(folder);
    if (!p.valid()) {
        folder.deleteRecursively();
        error = "The project arrived but had no audio or MIDI in it. Is the song empty?";
        return {};
    }
    return p;
}
