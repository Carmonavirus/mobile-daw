#include "PhonePackage.h"
#include "FlpReader.h"
#include "TimeStretch.h"

#include <juce_audio_formats/juce_audio_formats.h>

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>
#include <set>

namespace {

// The phone's model (app/src/main/java/com/mobiledaw/model/Project.kt).
constexpr int kTicksPerBeat = 96;
constexpr int kTicksPerBar = kTicksPerBeat * 4;
constexpr int kMaxBars = 16;           // MAX_BARS
constexpr int kMaxChannels = 32;       // NativeEngine.MAX_CHANNELS
constexpr int kMaxRows = 64;           // MAX_PLAYLIST_ROWS
constexpr int kDefaultRows = 8;        // DEFAULT_PLAYLIST_ROWS
constexpr juce::int64 kMasterTrack = 0; // MASTER_TRACK_ID: audio clips play straight to the master

struct PNote { int start, length, pitch, velocity; };

struct PChannel {
    juce::int64 id = 0;
    juce::String name, instrument, sample;
};

struct PPattern {
    juce::int64 id = 0;
    juce::String name;
    int bars = 1;
    std::map<juce::int64, std::vector<PNote>> notes;
};

struct PClip { int lane, tick, trim, length; juce::int64 pattern; };

struct PAudio {
    juce::int64 id = 0;
    int lane = 0, tick = 0;
    juce::String path, name;
    double seconds = 0, offset = 0, fileSeconds = 0;
};

/** A song-long pattern cut into parts of at most 16 bars (the phone's limit). */
struct Parts {
    std::vector<juce::int64> ids;
    int ticks = 0; // whole length
};

juce::String safeName(const juce::String& s, const juce::String& fallback) {
    auto t = s.replaceCharacters("\\/:*?\"<>|", "_________").trim();
    while (t.startsWithChar('.')) t = t.substring(1);
    if (t.length() > 60) t = t.substring(0, 60).trim();
    return t.isEmpty() ? fallback : t;
}

juce::String fromUtf8(const std::string& s) { return juce::String::fromUTF8(s.c_str(), static_cast<int>(s.size())); }

/** A phone instrument for a plugin channel, from its name (the phone can't run FL's plugins). */
juce::String guessInstrument(const juce::String& name, const std::vector<PNote>& notes) {
    const auto n = name.toLowerCase();
    auto has = [&](std::initializer_list<const char*> words) {
        for (auto* w : words) if (n.contains(w)) return true;
        return false;
    };
    if (has({"kick", "bd ", "bassdrum", "bass drum"})) return "KICK";
    if (has({"snare", "snr", "rim"})) return "SNARE";
    if (has({"clap", "snap"})) return "CLAP";
    if (has({"hat", "hh", "cymbal", "ride", "crash", "shaker", "perc", "tamb"})) return "HAT";
    if (has({"808", "bass", "sub"})) return "BASS";
    if (has({"pad", "string", "choir", "atmo"})) return "PAD";
    if (has({"pluck", "bell", "keys", "piano", "guitar", "harp", "marimba"})) return "PLUCK";
    if (!notes.empty()) {
        std::vector<int> p;
        for (auto& x : notes) p.push_back(x.pitch);
        std::nth_element(p.begin(), p.begin() + static_cast<long>(p.size() / 2), p.end());
        if (p[p.size() / 2] < 48) return "BASS";
    }
    return "LEAD";
}

/** General MIDI drum note -> phone drum. */
const char* gmDrum(int key) {
    switch (key) {
    case 35: case 36: return "KICK";
    case 37: case 38: case 40: return "SNARE";
    case 39: return "CLAP";
    default: return "HAT";
    }
}

const char* drumLabel(const juce::String& instrument) {
    if (instrument == "KICK") return "Kick";
    if (instrument == "SNARE") return "Snare";
    if (instrument == "CLAP") return "Clap";
    return "Hi-hat";
}

/** How FL changes a sample before playing it. */
struct Change {
    double factor = 1;     // how many times as long it gets
    double cents = 0;      // pitch, on top of what [resample] does
    bool resample = false; // like a record: longer is also lower
    bool none() const { return std::abs(factor - 1) < 0.0005 && std::abs(cents) < 0.5; }
};

class Builder {
public:
    Builder(const PhonePackage::Input& in, const juce::File& work) : input(in), workDir(work) {
        formats.registerBasicFormats();
    }

    bool run(PhonePackage& out, juce::String& error) {
        for (auto& f : input.files) {
            if (PhonePackage::isAudio(f)) audioDrops.add(f);
            else if (PhonePackage::isMidi(f)) midiDrops.add(f);
        }

        const bool haveFlp = input.flp.existsAsFile();
        mdl::flp::Project flp;
        if (haveFlp) {
            std::string err;
            if (!mdl::flp::readFile(input.flp.getFullPathName().toStdString(), flp, err)) {
                error = fromUtf8(err);
                return false;
            }
        } else if (audioDrops.isEmpty() && midiDrops.isEmpty()) {
            error = "Drop a saved FL Studio project (.flp), audio or MIDI files first.";
            return false;
        }

        name = haveFlp ? input.flp.getFileNameWithoutExtension()
                       : (audioDrops.isEmpty() ? midiDrops[0] : audioDrops[0]).getFileNameWithoutExtension();
        name = safeName(name, "FL Studio");
        soundDir = "imports/" + name; // where the sounds go on the phone (relative to its files folder)

        // The .flp's tempo; FL 2025+ files have none, so FL's own (the playhead), else what its
        // audio clips say.
        double tempo = haveFlp && flp.tempo > 0 ? flp.tempo : input.hostBpm;
        if (!(tempo > 0) && haveFlp) tempo = flp.tempoFromClips;
        if (!(tempo > 0)) tempo = midiTempo();
        bpm = tempo > 0 ? juce::jlimit(20, 999, juce::roundToInt(tempo)) : 140;
        if (tempo > 0 && std::abs(tempo - bpm) > 0.01)
            out.notes.add("The phone uses whole BPM: " + juce::String(tempo, 2) + " became " + juce::String(bpm) + ".");

        if (haveFlp) fromFlp(flp, out);
        nextLane = usedRows();
        for (auto& f : audioDrops)
            if (!usedAsSample.count(f.getFullPathName())) dropAudio(f, out);
        for (auto& f : midiDrops) dropMidi(f, out);

        if (channels.empty() && patterns.empty() && audio.empty()) {
            error = "Nothing in there could go to the phone: no notes, samples or audio.";
            return false;
        }
        if (patterns.empty()) patterns.push_back({nextId++, "Pattern 1", 1, {}});

        return write(out, error);
    }

private:
    // ------------------------------------------------------------ the .flp

    void fromFlp(const mdl::flp::Project& flp, PhonePackage& out) {
        const auto folder = input.flp.getParentDirectory();
        const double scale = static_cast<double>(kTicksPerBeat) / flp.ppq;
        auto ticks = [scale](double t) { return static_cast<int>(std::llround(t * scale)); };

        // Which channels are used as audio clips on the playlist, and which have notes.
        std::set<int> asClip, withNotes;
        for (auto& it : flp.playlist) if (it.pattern == 0) asClip.insert(it.channel);
        for (auto& [i, p] : flp.patterns) for (auto& n : p.notes) withNotes.insert(n.channel);

        // The Channel rack: channels with notes first if there are more than the phone has.
        std::vector<const mdl::flp::Channel*> rack;
        for (auto& [i, c] : flp.channels) {
            if (c.isAutomation() || c.isLayer()) continue;
            const bool notes = withNotes.count(i) > 0;
            const bool soundOnly = c.hasSample() || !c.plugin.empty();
            if (notes || (soundOnly && !asClip.count(i))) rack.push_back(&c);
        }
        std::stable_sort(rack.begin(), rack.end(), [&](auto* a, auto* b) { return withNotes.count(a->iid) > withNotes.count(b->iid); });
        if (static_cast<int>(rack.size()) > kMaxChannels) {
            out.notes.add(juce::String(static_cast<int>(rack.size()) - kMaxChannels) + " channels were left out: the phone has room for " + juce::String(kMaxChannels) + ".");
            rack.resize(kMaxChannels);
        }
        std::sort(rack.begin(), rack.end(), [](auto* a, auto* b) { return a->iid < b->iid; });

        // Notes per FL channel, to help guess an instrument.
        std::map<int, std::vector<PNote>> notesOf;
        for (auto& [i, p] : flp.patterns)
            for (auto& n : p.notes) notesOf[n.channel].push_back({0, 0, n.key, 0});

        juce::StringArray pluginNames, missing;
        std::map<int, juce::int64> phoneId;
        for (auto* c : rack) {
            PChannel pc;
            pc.id = nextId++;
            pc.name = fromUtf8(c->name).trim();
            if (c->hasSample()) {
                auto file = findSample(fromUtf8(c->samplePath), folder);
                if (pc.name.isEmpty()) pc.name = juce::File::createFileWithoutCheckingPath(fromUtf8(c->samplePath).replaceCharacter('\\', '/')).getFileNameWithoutExtension();
                if (auto s = sound(file, stretchOf(*c, 1.0, file)); s != nullptr) {
                    pc.instrument = "SAMPLE";
                    pc.sample = s->path;
                } else {
                    pc.instrument = guessInstrument(pc.name, notesOf[c->iid]);
                    missing.add(pc.name);
                }
            } else {
                if (pc.name.isEmpty()) pc.name = c->plugin.empty() ? "Channel " + juce::String(c->iid + 1) : fromUtf8(c->plugin);
                pc.instrument = guessInstrument(pc.name + " " + fromUtf8(c->plugin), notesOf[c->iid]);
                if (!c->plugin.empty()) pluginNames.add(pc.name);
            }
            pc.name = pc.name.substring(0, 40);
            phoneId[c->iid] = pc.id;
            channels.push_back(pc);
        }
        if (!pluginNames.isEmpty())
            out.notes.add(juce::String(pluginNames.size()) + (pluginNames.size() == 1 ? " plugin channel uses" : " plugin channels use")
                          + " a phone sound instead (FL's plugins don't run on the phone): " + pluginNames.joinIntoString(", ") + ".");

        // Patterns, cut in parts of 16 bars. Each is as long as its notes, its set length and the
        // longest clip of it on the playlist.
        std::map<int, Parts> parts;
        for (auto& [i, p] : flp.patterns) {
            std::map<juce::int64, std::vector<PNote>> notes;
            int end = 0;
            for (auto& n : p.notes) {
                auto id = phoneId.find(n.channel);
                if (id == phoneId.end()) continue;
                PNote pn{ticks(static_cast<double>(n.position)), std::max(1, ticks(static_cast<double>(n.length))),
                         juce::jlimit(0, 127, n.key), juce::jlimit(1, 127, n.velocity)};
                end = std::max(end, pn.start + pn.length);
                notes[id->second].push_back(pn);
            }
            int length = std::max(end, ticks(static_cast<double>(p.length)));
            bool placed = false;
            for (auto& it : flp.playlist) {
                if (it.pattern != i) continue;
                placed = true;
                length = std::max(length, ticks(std::max(0.0, it.startOffset)) + ticks(static_cast<double>(it.length)));
            }
            if (notes.empty() && !placed) continue;
            auto label = fromUtf8(p.name).trim();
            if (label.isEmpty()) label = "Pattern " + juce::String(i);
            parts[i] = addPattern(label, notes, length);
        }

        // The playlist, on the same rows (squeezed together if FL used rows past the phone's 64).
        std::set<int> tracks;
        for (auto& it : flp.playlist) tracks.insert(it.track);
        std::map<int, int> lane;
        const bool fits = tracks.empty() || *tracks.rbegin() < kMaxRows;
        int k = 0;
        for (int t : tracks) lane[t] = fits ? t : std::min(k++, kMaxRows - 1);

        for (auto& it : flp.playlist) {
            const int at = ticks(static_cast<double>(it.position));
            const int len = std::max(1, ticks(static_cast<double>(it.length)));
            if (it.pattern > 0) {
                const int trim = ticks(std::max(0.0, it.startOffset));
                auto p = parts.find(it.pattern);
                if (p != parts.end()) place(p->second, lane[it.track], at, trim, len);
                continue;
            }
            const auto* c = flp.channel(it.channel);
            if (c == nullptr || !c->hasSample()) continue;
            auto file = findSample(fromUtf8(c->samplePath), folder);
            const auto change = stretchOf(*c, it.stretch, file);
            const auto* s = sound(file, change);
            if (s == nullptr) {
                missing.addIfNotAlreadyThere(fromUtf8(c->name).isEmpty() ? file.getFileName() : fromUtf8(c->name));
                continue;
            }
            PAudio a;
            a.id = 0; // numbered when written
            a.lane = lane[it.track];
            a.tick = at;
            a.path = s->path;
            a.name = (fromUtf8(c->name).isEmpty() ? s->name : fromUtf8(c->name)).substring(0, 40);
            a.fileSeconds = s->seconds;
            // Audio clip offsets are milliseconds into the sample before stretching. The clip lasts
            // as long as it does on FL's playlist.
            const double shown = len * 60.0 / (bpm * kTicksPerBeat);
            a.offset = std::min(s->seconds, std::max(0.0, it.startOffset) / 1000.0 * change.factor);
            a.seconds = std::max(0.01, std::min(s->seconds - a.offset, shown));
            if (it.startOffset >= 0 && it.endOffset > it.startOffset) {
                // What is cut out of the sample should fill the clip, or the stretching was read wrong.
                const double span = (it.endOffset - it.startOffset) / 1000.0 * change.factor;
                if (std::abs(span - shown) > std::max(0.02 * span, 0.03)) unsure.insert(a.name);
            }
            audio.push_back(a);
        }
        if (!unsure.empty()) {
            juce::StringArray names;
            for (auto& n : unsure) names.add(n);
            out.notes.add("The speed of these may differ from FL (their time stretching couldn't be worked out): " + names.joinIntoString(", ") + ".");
        }
        if (!missing.isEmpty())
            out.notes.add(juce::String(missing.size() == 1 ? "This sample wasn't" : "These samples weren't") + " found on this computer: "
                          + missing.joinIntoString(", ") + ". Drop the sound files here too and send again.");
    }

    /** Adds a pattern [length] ticks long as one or more phone patterns. */
    Parts addPattern(const juce::String& label, const std::map<juce::int64, std::vector<PNote>>& notes, int length) {
        Parts out;
        const int bars = std::max(1, (std::max(1, length) + kTicksPerBar - 1) / kTicksPerBar);
        out.ticks = bars * kTicksPerBar;
        const int count = (bars + kMaxBars - 1) / kMaxBars;
        for (int k = 0; k < count; ++k) {
            PPattern p;
            p.id = nextId++;
            p.name = (count > 1 ? label + " " + juce::String(k + 1) : label).substring(0, 40);
            p.bars = std::min(kMaxBars, bars - k * kMaxBars);
            const int from = k * kMaxBars * kTicksPerBar, to = from + p.bars * kTicksPerBar;
            for (auto& [ch, list] : notes)
                for (auto& n : list)
                    if (n.start >= from && n.start < to) {
                        PNote m = n;
                        m.start -= from;
                        m.length = std::min(m.length, to - n.start);
                        p.notes[ch].push_back(m);
                    }
            out.ids.push_back(p.id);
            patterns.push_back(std::move(p));
        }
        return out;
    }

    /** Puts the part of a (possibly split) pattern from [trim] for [length] ticks at [at] on [lane]. */
    void place(const Parts& parts, int laneIndex, int at, int trim, int length) {
        const int span = kMaxBars * kTicksPerBar;
        const int from = std::clamp(trim, 0, parts.ticks), to = std::clamp(trim + length, 0, parts.ticks);
        for (size_t k = 0; k < parts.ids.size(); ++k) {
            const int a = static_cast<int>(k) * span, b = std::min(parts.ticks, a + span);
            const int s = std::max(from, a), e = std::min(to, b);
            if (e <= s) continue;
            clips.push_back({laneIndex, at + (s - from), s - a, (s == a && e == b) ? 0 : e - s, parts.ids[k]});
        }
    }

    int usedRows() const {
        int rows = 0;
        for (auto& c : clips) rows = std::max(rows, c.lane + 1);
        for (auto& a : audio) rows = std::max(rows, a.lane + 1);
        return rows;
    }

    // ------------------------------------------------------------ dropped files

    void dropAudio(const juce::File& f, PhonePackage& out) {
        const auto* s = sound(f);
        if (s == nullptr) { out.notes.add("Couldn't read " + f.getFileName() + "."); return; }
        if (nextLane >= kMaxRows) { out.notes.add(f.getFileName() + " didn't fit: the playlist is full."); return; }
        PAudio a;
        a.lane = nextLane++;
        a.tick = 0;
        a.path = s->path;
        a.name = f.getFileNameWithoutExtension().substring(0, 40);
        a.seconds = a.fileSeconds = s->seconds;
        audio.push_back(a);
    }

    double midiTempo() {
        for (auto& f : midiDrops) {
            juce::FileInputStream in(f);
            juce::MidiFile midi;
            if (!in.openedOk() || !midi.readFrom(in)) continue;
            juce::MidiMessageSequence tempos;
            midi.findAllTempoEvents(tempos);
            if (tempos.getNumEvents() > 0) {
                const double spq = tempos.getEventPointer(0)->message.getTempoSecondsPerQuarterNote();
                if (spq > 0) return 60.0 / spq;
            }
        }
        return 0;
    }

    void dropMidi(const juce::File& f, PhonePackage& out) {
        juce::FileInputStream in(f);
        juce::MidiFile midi;
        if (!in.openedOk() || !midi.readFrom(in) || midi.getTimeFormat() <= 0) {
            out.notes.add("Couldn't read " + f.getFileName() + " (only MIDI files with beats, not SMPTE time).");
            return;
        }
        const double scale = static_cast<double>(kTicksPerBeat) / midi.getTimeFormat();
        const auto base = f.getFileNameWithoutExtension();

        // One phone channel per track and MIDI channel; drums (MIDI channel 10) split per drum.
        struct Part { juce::String name, instrument; std::vector<PNote> notes; };
        std::map<juce::String, Part> partsByKey;
        std::vector<juce::String> order;
        int end = 0;
        for (int t = 0; t < midi.getNumTracks(); ++t) {
            juce::MidiMessageSequence seq(*midi.getTrack(t));
            seq.updateMatchedPairs();
            juce::String trackName;
            for (int i = 0; i < seq.getNumEvents(); ++i) {
                auto& m = seq.getEventPointer(i)->message;
                if (m.isTrackNameEvent()) { trackName = m.getTextFromTextMetaEvent().trim(); break; }
            }
            for (int i = 0; i < seq.getNumEvents(); ++i) {
                auto* e = seq.getEventPointer(i);
                auto& m = e->message;
                if (!m.isNoteOn()) continue;
                const int start = static_cast<int>(std::llround(m.getTimeStamp() * scale));
                const double off = e->noteOffObject != nullptr ? e->noteOffObject->message.getTimeStamp() : m.getTimeStamp() + midi.getTimeFormat() / 4.0;
                const int length = std::max(1, static_cast<int>(std::llround(off * scale)) - start);
                const bool drums = m.getChannel() == 10;
                juce::String instrument = drums ? juce::String(gmDrum(m.getNoteNumber())) : juce::String();
                const auto key = juce::String(t) + ":" + juce::String(m.getChannel()) + ":" + instrument;
                auto [it, fresh] = partsByKey.try_emplace(key);
                if (fresh) {
                    order.push_back(key);
                    auto label = trackName.isNotEmpty() ? trackName : base;
                    it->second.name = drums ? label + " " + drumLabel(instrument) : label;
                    it->second.instrument = instrument;
                }
                it->second.notes.push_back({start, length, drums ? 60 : m.getNoteNumber(), juce::jlimit(1, 127, static_cast<int>(m.getVelocity()))});
                end = std::max(end, start + length);
            }
        }
        if (order.empty()) { out.notes.add(f.getFileName() + " has no notes."); return; }

        std::map<juce::int64, std::vector<PNote>> notes;
        int dropped = 0;
        // Names used twice get a number.
        std::map<juce::String, int> seen;
        for (auto& key : order) {
            auto& part = partsByKey[key];
            if (static_cast<int>(channels.size()) >= kMaxChannels) { ++dropped; continue; }
            PChannel c;
            c.id = nextId++;
            const int n = ++seen[part.name];
            c.name = (n > 1 ? part.name + " " + juce::String(n) : part.name).substring(0, 40);
            c.instrument = part.instrument.isNotEmpty() ? part.instrument : guessInstrument(part.name, part.notes);
            channels.push_back(c);
            notes[c.id] = part.notes;
        }
        if (dropped > 0) out.notes.add(juce::String(dropped) + " parts of " + f.getFileName() + " were left out: the phone has room for " + juce::String(kMaxChannels) + " channels.");
        if (notes.empty()) return;
        if (nextLane >= kMaxRows) { out.notes.add(f.getFileName() + " didn't fit: the playlist is full."); return; }
        const auto parts = addPattern(base, notes, end);
        place(parts, nextLane++, 0, 0, parts.ticks);
    }

    // ------------------------------------------------------------ sounds

    struct Sound { juce::String path, name; double seconds = 0; };

    /** A sample FL stored, else a dropped file or one near the .flp with the same name. */
    juce::File findSample(const juce::String& stored, const juce::File& folder) {
        auto f = PhonePackage::resolveFlPath(stored, folder);
        if (f.existsAsFile()) return f;
        const auto fileName = stored.replaceCharacter('\\', '/').fromLastOccurrenceOf("/", false, false);
        if (fileName.isEmpty()) return {};
        for (auto& d : audioDrops)
            if (d.getFileName().equalsIgnoreCase(fileName)) { usedAsSample.insert(d.getFullPathName()); return d; }
        if (auto it = nearby.find(fileName.toLowerCase()); it != nearby.end()) return it->second;
        if (!searched && folder.isDirectory()) {
            searched = true;
            int n = 0;
            for (const auto& entry : juce::RangedDirectoryIterator(folder, true, "*", juce::File::findFiles)) {
                if (++n > 20000) break;
                nearby.emplace(entry.getFile().getFileName().toLowerCase(), entry.getFile());
            }
            if (auto it = nearby.find(fileName.toLowerCase()); it != nearby.end()) return it->second;
        }
        return {};
    }

    /** The channel's time stretching for a playlist item with its own [ratio], at the phone's BPM. */
    Change stretchOf(const mdl::flp::Channel& c, double ratio, const juce::File& f) {
        Change out;
        out.resample = c.resample;
        if (!c.resample) out.cents = c.stretchCents;
        if (c.stretchBeats > 0) {
            const double seconds = secondsOf(f);
            if (seconds <= 0) return {};
            out.factor = c.stretchBeats * 60.0 / bpm / seconds;
        } else if (c.resample) {
            out.factor = std::pow(2.0, -c.stretchCents / 1200.0);
        }
        out.factor *= c.stretchMultiplier * ratio;
        if (!(out.factor >= 0.05 && out.factor <= 20)) return {};
        return out;
    }

    double secondsOf(const juce::File& f) {
        if (!f.existsAsFile()) return 0;
        auto [it, fresh] = lengths.emplace(f.getFullPathName(), 0.0);
        if (fresh)
            if (std::unique_ptr<juce::AudioFormatReader> r(formats.createReaderFor(f)); r != nullptr && r->sampleRate > 0)
                it->second = static_cast<double>(r->lengthInSamples) / r->sampleRate;
        return it->second;
    }

    /** Converts [f] to a WAV in the package, once for every [change]; null when it can't be read. */
    const Sound* sound(const juce::File& f, Change change = {}) {
        if (!f.existsAsFile()) return nullptr;
        if (change.none()) change = {};
        const auto key = f.getFullPathName()
                         + (change.none() ? juce::String()
                                          : "|" + juce::String(change.factor, 4) + "|" + juce::String(change.cents, 0) + (change.resample ? "r" : ""));
        if (auto it = sounds.find(key); it != sounds.end()) return it->second.path.isEmpty() ? nullptr : &it->second;
        auto& s = sounds[key];
        std::unique_ptr<juce::AudioFormatReader> reader(formats.createReaderFor(f));
        if (reader == nullptr || reader->sampleRate <= 0 || reader->lengthInSamples <= 0) return nullptr;

        auto stem = safeName(f.getFileNameWithoutExtension(), "Sound");
        auto rel = soundDir + "/" + stem + ".wav";
        for (int i = 2; usedPaths.count(rel.toLowerCase()); ++i) rel = soundDir + "/" + stem + " " + juce::String(i) + ".wav";
        auto target = workDir.getChildFile("files").getChildFile(rel);
        target.getParentDirectory().createDirectory();
        const int channelsOut = static_cast<int>(std::min<juce::uint32>(2, reader->numChannels));
        // Resampling needs no work on the samples: played at another rate they are just that much
        // longer and lower, and the phone takes a WAV of any rate.
        const double rate = change.resample ? std::max(1.0, std::round(reader->sampleRate / change.factor)) : reader->sampleRate;
        juce::int64 length = reader->lengthInSamples;
        std::vector<std::vector<float>> samples;
        if (!change.none() && !change.resample) {
            samples = stretchedSamples(*reader, channelsOut, change);
            if (samples.empty()) return nullptr;
            length = static_cast<juce::int64>(samples[0].size());
        }
        // Stretching moves peaks around, so a loud sound can end up over full scale: floats keep that.
        float peak = 0;
        for (auto& c : samples) for (float v : c) peak = std::max(peak, std::abs(v));
        {
            juce::WavAudioFormat wav;
            std::unique_ptr<juce::OutputStream> stream = std::make_unique<juce::FileOutputStream>(target);
            if (!static_cast<juce::FileOutputStream*>(stream.get())->openedOk()) return nullptr;
            std::unique_ptr<juce::AudioFormatWriter> writer(wav.createWriterFor(
                stream, juce::AudioFormatWriterOptions{}
                            .withSampleRate(rate)
                            .withNumChannels(channelsOut)
                            .withBitsPerSample(peak > 1.0f ? 32 : 24)));
            bool ok = writer != nullptr;
            if (ok && samples.empty()) {
                ok = writer->writeFromAudioReader(*reader, 0, length);
            } else if (ok) {
                std::vector<const float*> from;
                for (auto& c : samples) from.push_back(c.data());
                ok = writer->writeFromFloatArrays(from.data(), channelsOut, static_cast<int>(length));
            }
            if (!ok) {
                writer.reset();
                target.deleteFile();
                return nullptr;
            }
        }
        usedPaths.insert(rel.toLowerCase());
        s.path = rel;
        s.name = f.getFileNameWithoutExtension();
        s.seconds = static_cast<double>(length) / rate;
        files.add({target, rel});
        return &s;
    }

    static std::vector<std::vector<float>> stretchedSamples(juce::AudioFormatReader& reader, int channelCount, const Change& change) {
        const auto n = static_cast<int>(std::min<juce::int64>(reader.lengthInSamples, std::numeric_limits<int>::max() / 32));
        std::vector<std::vector<float>> source(static_cast<size_t>(channelCount), std::vector<float>(static_cast<size_t>(n)));
        std::vector<float*> into;
        for (auto& c : source) into.push_back(c.data());
        if (!reader.read(into.data(), channelCount, 0, n)) return {};
        return mdl::audio::stretch(source, reader.sampleRate, change.factor, change.cents);
    }

    // ------------------------------------------------------------ the .zip

    static juce::var note(const PNote& n) {
        auto* o = new juce::DynamicObject();
        o->setProperty("start", n.start);
        o->setProperty("length", n.length);
        o->setProperty("pitch", n.pitch);
        o->setProperty("velocity", n.velocity);
        return o;
    }

    juce::String projectJson() {
        juce::Array<juce::var> ch, pat, cl, au;
        for (auto& c : channels) {
            auto* o = new juce::DynamicObject();
            o->setProperty("id", c.id);
            o->setProperty("name", c.name);
            o->setProperty("instrument", c.instrument);
            if (c.sample.isNotEmpty()) o->setProperty("sample", c.sample);
            ch.add(o);
        }
        for (auto& p : patterns) {
            auto* o = new juce::DynamicObject();
            o->setProperty("id", p.id);
            o->setProperty("name", p.name);
            o->setProperty("bars", p.bars);
            auto* notes = new juce::DynamicObject();
            for (auto& [id, list] : p.notes) {
                juce::Array<juce::var> arr;
                auto sorted = list;
                std::stable_sort(sorted.begin(), sorted.end(), [](auto& a, auto& b) { return a.start < b.start; });
                for (auto& n : sorted) arr.add(note(n));
                notes->setProperty(juce::Identifier(juce::String(id)), arr);
            }
            o->setProperty("notes", notes);
            pat.add(o);
        }
        for (auto& c : clips) {
            auto* o = new juce::DynamicObject();
            o->setProperty("lane", c.lane);
            o->setProperty("bar", c.tick / kTicksPerBar);
            o->setProperty("patternId", c.pattern);
            o->setProperty("nudge", c.tick % kTicksPerBar);
            o->setProperty("trim", c.trim);
            o->setProperty("length", c.length);
            cl.add(o);
        }
        for (auto& a : audio) {
            auto* o = new juce::DynamicObject();
            o->setProperty("id", nextId++);
            o->setProperty("lane", a.lane);
            o->setProperty("startTick", a.tick);
            o->setProperty("path", a.path);
            o->setProperty("seconds", a.seconds);
            o->setProperty("name", a.name);
            o->setProperty("trackId", kMasterTrack);
            o->setProperty("offset", a.offset);
            o->setProperty("fileSeconds", a.fileSeconds);
            au.add(o);
        }
        auto* root = new juce::DynamicObject();
        root->setProperty("name", name);
        root->setProperty("bpm", bpm);
        root->setProperty("channels", ch);
        root->setProperty("patterns", pat);
        root->setProperty("clips", cl);
        root->setProperty("audioClips", au);
        root->setProperty("playlistRows", juce::jlimit(kDefaultRows, kMaxRows, usedRows()));
        return juce::JSON::toString(juce::var(root), juce::JSON::FormatOptions{}.withSpacing(juce::JSON::Spacing::multiLine));
    }

    bool write(PhonePackage& out, juce::String& error) {
        const auto json = projectJson();
        workDir.getChildFile("project.json").replaceWithText(json, false, false, "\n");
        workDir.getChildFile("mobile-daw-project.txt")
            .replaceWithText("Mobile DAW project, made by Mobile DAW Link from FL Studio. Open it in Mobile DAW: Projects > Import project.\n", false, false, "\n");

        juce::ZipFile::Builder zip;
        zip.addFile(workDir.getChildFile("mobile-daw-project.txt"), 6, "mobile-daw-project.txt");
        zip.addFile(workDir.getChildFile("project.json"), 6, "project.json");
        for (auto& [file, rel] : files) zip.addFile(file, 0, "files/" + rel); // WAV barely shrinks: store it

        out.zip = workDir.getChildFile(name + " (Mobile DAW).zip");
        out.zip.deleteFile();
        {
            juce::FileOutputStream stream(out.zip);
            if (!stream.openedOk() || !zip.writeToStream(stream, nullptr)) {
                error = "Couldn't write the package (is the disk full?).";
                return false;
            }
        }
        out.name = name;
        out.bpm = bpm;
        out.channels = static_cast<int>(channels.size());
        out.patterns = static_cast<int>(patterns.size());
        out.clips = static_cast<int>(clips.size());
        out.audioClips = static_cast<int>(audio.size());
        out.sounds = files.size();
        return true;
    }

    const PhonePackage::Input& input;
    juce::File workDir;
    juce::AudioFormatManager formats;
    juce::Array<juce::File> audioDrops, midiDrops;
    std::set<juce::String> usedAsSample;
    std::set<juce::String> unsure;
    juce::String name, soundDir;
    int bpm = 140;
    int nextLane = 0;
    juce::int64 nextId = 1;

    std::vector<PChannel> channels;
    std::vector<PPattern> patterns;
    std::vector<PClip> clips;
    std::vector<PAudio> audio;

    std::map<juce::String, Sound> sounds; // by source file and Change
    std::map<juce::String, double> lengths; // seconds, by source file
    std::set<juce::String> usedPaths;
    juce::Array<std::pair<juce::File, juce::String>> files;
    std::multimap<juce::String, juce::File> nearby;
    bool searched = false;
};

juce::Array<juce::File> flInstallFolders() {
    juce::Array<juce::File> out;
#if JUCE_WINDOWS
    for (auto env : {"ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"}) {
        auto root = juce::SystemStats::getEnvironmentVariable(env, {});
        if (root.isEmpty()) continue;
        auto il = juce::File(root).getChildFile("Image-Line");
        for (auto& d : il.findChildFiles(juce::File::findDirectories, false, "FL Studio*")) out.addIfNotAlreadyThere(d);
    }
#elif JUCE_MAC
    for (auto& app : juce::File("/Applications").findChildFiles(juce::File::findDirectories, false, "FL Studio*.app"))
        out.add(app.getChildFile("Contents/Resources/FL"));
#endif
    // Each is tried in turn until the sample is found, so the order doesn't matter.
    return out;
}

} // namespace

bool PhonePackage::isAudio(const juce::File& f) {
    return f.hasFileExtension("wav;wave;aif;aiff;flac;ogg;mp3;m4a");
}

bool PhonePackage::isMidi(const juce::File& f) { return f.hasFileExtension("mid;midi"); }

juce::File PhonePackage::resolveFlPath(const juce::String& stored, const juce::File& flpFolder) {
    auto path = stored.trim();
    if (path.isEmpty()) return {};
#if !JUCE_WINDOWS
    path = path.replaceCharacter('\\', '/');
#endif
    // %Variables%: FL's own, then the system's.
    juce::Array<juce::File> roots;
    juce::String rest = path;
    if (path.startsWithChar('%') && path.indexOfChar(1, '%') > 0) {
        const int close = path.indexOfChar(1, '%');
        const auto var = path.substring(1, close);
        rest = path.substring(close + 1).trimCharactersAtStart("\\/");
        if (var.equalsIgnoreCase("FLStudioFactoryData")) roots = flInstallFolders();
        else if (var.equalsIgnoreCase("FLStudioUserData"))
            roots.add(juce::File::getSpecialLocation(juce::File::userDocumentsDirectory).getChildFile("Image-Line").getChildFile("FL Studio"));
        auto value = juce::SystemStats::getEnvironmentVariable(var, {});
        if (value.isNotEmpty()) roots.insert(0, juce::File(value));
        for (auto& r : roots) {
            auto f = r.getChildFile(rest);
            if (f.existsAsFile()) return f;
        }
        return {};
    }
    if (juce::File::isAbsolutePath(path)) return juce::File(path);
    return flpFolder.getChildFile(path);
}

bool PhonePackage::build(const Input& in, const juce::File& workDir, PhonePackage& out, juce::String& error) {
    out = {};
    workDir.deleteRecursively();
    if (!workDir.createDirectory()) {
        error = "Couldn't make a folder for the package.";
        return false;
    }
    Builder b(in, workDir);
    return b.run(out, error);
}
