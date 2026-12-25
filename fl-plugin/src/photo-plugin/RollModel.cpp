#include "RollModel.h"
#include <juce_audio_basics/juce_audio_basics.h>

namespace {
/** Longest side a picture is read at: a screenshot keeps its full size, so faint grid lines survive. */
constexpr int kMaxSide = 2400;
constexpr int kMaxBars = 64;
constexpr size_t kMaxUndo = 100;
const juce::Identifier kState{"PhotoNotes"};

photo::Pixels pixelsOf(const juce::Image& image) {
    const int w = image.getWidth(), h = image.getHeight();
    photo::Pixels px(static_cast<size_t>(w) * static_cast<size_t>(h));
    const juce::Image::BitmapData data(image, juce::Image::BitmapData::readOnly);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) px[static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x)] = data.getPixelColour(x, y).getARGB();
    return px;
}

juce::Image imageOf(const photo::Pixels& px, int w, int h) {
    juce::Image image(juce::Image::RGB, w, h, false, juce::SoftwareImageType());
    juce::Image::BitmapData data(image, juce::Image::BitmapData::writeOnly);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) data.setPixelColour(x, y, juce::Colour(px[static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x)]));
    return image;
}

/** A plain in-memory copy no larger than kMaxSide, see-through parts made black. */
juce::Image workingCopy(const juce::Image& source) {
    const float s = juce::jmin(1.0f, static_cast<float>(kMaxSide) / static_cast<float>(juce::jmax(source.getWidth(), source.getHeight())));
    const int w = juce::jmax(1, juce::roundToInt(static_cast<float>(source.getWidth()) * s));
    const int h = juce::jmax(1, juce::roundToInt(static_cast<float>(source.getHeight()) * s));
    juce::Image copy(juce::Image::RGB, w, h, true, juce::SoftwareImageType());
    juce::Graphics g(copy);
    g.setImageResamplingQuality(juce::Graphics::highResamplingQuality);
    g.drawImage(source, juce::Rectangle<int>(w, h).toFloat());
    return copy;
}
} // namespace

class RollModel::Reader : public juce::ThreadPoolJob {
public:
    Reader(RollModel& owner, juce::Image picture, std::optional<uint32_t> colour, bool straight, int job)
        : ThreadPoolJob("read picture"), owner_(&owner), picture_(std::move(picture)), colour_(colour), straight_(straight), job_(job) {}

    JobStatus runJob() override {
        const int w = picture_.getWidth(), h = picture_.getHeight();
        auto px = pixelsOf(picture_);
        Read read;
        const float tilt = straight_ ? 0.0f : photo::tiltDegrees(px, w, h, colour_);
        if (shouldExit()) return jobHasFinished;
        if (std::abs(tilt) >= 0.05f) px = photo::rotate(px, w, h, -tilt);
        read.straight = std::abs(tilt) >= 0.05f ? imageOf(px, w, h) : picture_;
        read.scan = photo::scan(px, w, h, colour_);
        juce::MessageManager::callAsync([owner = owner_, job = job_, read] {
            if (owner != nullptr) owner->finishedReading(job, read);
        });
        return jobHasFinished;
    }

private:
    juce::WeakReference<RollModel> owner_;
    juce::Image picture_;
    std::optional<uint32_t> colour_;
    bool straight_;
    int job_;
};

RollModel::RollModel() { publish(true); }
RollModel::~RollModel() { pool_.removeAllJobs(true, 10000); }

// ---------------------------------------------------------------- the picture

void RollModel::openPicture(juce::Image picture) {
    if (!picture.isValid()) return;
    startReading(workingCopy(picture), {}, false);
}

bool RollModel::openFile(const juce::File& file) {
    auto image = juce::ImageFileFormat::loadFrom(file);
    if (!image.isValid()) {
        message = "Couldn't open " + file.getFileName() + ". Use a PNG or JPG picture.";
        sendChangeMessage();
        return false;
    }
    openPicture(image);
    return true;
}

void RollModel::turnPicture() {
    if (!picture_.isValid() || busy_) return;
    const int w = picture_.getWidth(), h = picture_.getHeight();
    juce::Image turned(juce::Image::RGB, h, w, true, juce::SoftwareImageType());
    juce::Graphics g(turned);
    g.drawImageTransformed(picture_, juce::AffineTransform::rotation(juce::MathConstants<float>::halfPi).translated(static_cast<float>(h), 0.0f));
    startReading(turned, {}, false);
}

void RollModel::useNoteColour(juce::Colour colour) {
    if (picture_.isValid() && !busy_) startReading(picture_, colour.getARGB(), true);
}

void RollModel::startReading(juce::Image picture, std::optional<uint32_t> colour, bool alreadyStraight) {
    busy_ = true;
    message.clear();
    pool_.addJob(new Reader(*this, std::move(picture), colour, alreadyStraight, ++job_), true);
    sendChangeMessage();
}

void RollModel::finishedReading(int job, Read read) {
    if (job != job_) return; // a newer picture is on its way
    busy_ = false;
    checkpoint();
    picture_ = read.straight;
    notes_.clear();
    if (read.scan) {
        const auto& s = *read.scan;
        grid_ = {s.barX, s.barWidth, s.rowHeight, s.rowPhase, s.topPitch};
        for (auto& bar : s.notes) {
            RollNote n;
            n.pitch = juce::jlimit(0, 127, s.topPitch - bar.row);
            n.px0 = bar.x0;
            n.px1 = bar.x1 + 1.0f; // FL leaves a pixel between a note's end and the next note
            notes_.push_back(n);
        }
        retime();
        message = juce::String(notes_.size()) + (notes_.size() == 1 ? " note, " : " notes, ") + juce::String(lengthInBars()) + (lengthInBars() == 1 ? " bar. " : " bars. ")
                + "Wrong start? Press Move picture and drag it. "
                + (s.pitchClass ? "Too high or low? Use Octave." : "The pitch is a guess: use Semitone and Octave.");
    } else {
        message = "No notes found. Try Note colour and click a note in the picture, or crop closer to the piano roll.";
    }
    publish(true);
    sendChangeMessage();
}

void RollModel::clearAll() {
    ++job_;
    busy_ = false;
    checkpoint();
    picture_ = {};
    notes_.clear();
    grid_ = {};
    message.clear();
    publish(true);
    sendChangeMessage();
}

// ---------------------------------------------------------------- the notes

void RollModel::retime() {
    const auto snapped = [&](float x) { return juce::roundToInt(grid_.tickOf(x) / static_cast<float>(snap_)) * snap_; };
    for (auto& n : notes_) {
        if (!n.fromPicture()) continue;
        n.start = juce::jlimit(0, kMaxBars * kTicksPerBar - snap_, snapped(n.px0));
        n.length = juce::jmax(snap_, snapped(n.px1) - n.start);
    }
}

void RollModel::setSnap(int ticks) {
    if (ticks == snap_ || ticks < 1) return;
    // Notes still as the picture has them are read again on the new grid.
    const bool reread = std::any_of(notes_.begin(), notes_.end(), [](const RollNote& n) { return n.fromPicture(); });
    if (reread) checkpoint();
    snap_ = ticks;
    if (reread) retime();
    changed();
}

int RollModel::lengthInBars() const {
    int end = 0;
    for (auto& n : notes_) end = juce::jmax(end, n.end());
    return (end + kTicksPerBar - 1) / kTicksPerBar;
}

bool RollModel::anySelected() const {
    return std::any_of(notes_.begin(), notes_.end(), [](const RollNote& n) { return n.selected; });
}

void RollModel::checkpoint() {
    undo_.push_back({notes_, grid_, picture_});
    if (undo_.size() > kMaxUndo) undo_.erase(undo_.begin());
    redo_.clear();
}

void RollModel::swapIn(std::vector<Snapshot>& from, std::vector<Snapshot>& to) {
    if (from.empty() || busy_) return;
    to.push_back({notes_, grid_, picture_});
    auto s = std::move(from.back());
    from.pop_back();
    const bool otherPicture = s.picture != picture_;
    notes_ = std::move(s.notes);
    grid_ = s.grid;
    picture_ = s.picture;
    message.clear();
    publish(otherPicture);
    sendChangeMessage();
}

void RollModel::undo() { swapIn(undo_, redo_); }
void RollModel::redo() { swapIn(redo_, undo_); }

void RollModel::changed() {
    publish(false);
    sendChangeMessage();
}

void RollModel::transpose(int semitones) {
    if (notes_.empty()) return;
    const bool some = anySelected();
    for (auto& n : notes_)
        if ((!some || n.selected) && (n.pitch + semitones < 0 || n.pitch + semitones > 127)) return;
    checkpoint();
    for (auto& n : notes_) if (!some || n.selected) n.pitch += semitones;
    // All of them: the picture's rows get the new names too, so the notes stay on top of it.
    if (!some) grid_.topPitch += semitones;
    changed();
}

void RollModel::removeSelected() {
    if (!anySelected()) return;
    checkpoint();
    notes_.erase(std::remove_if(notes_.begin(), notes_.end(), [](const RollNote& n) { return n.selected; }), notes_.end());
    changed();
}

int RollModel::placePicture(const std::vector<RollNote>& notes, const RollGrid& from, const RollGrid& grid) {
    grid_ = grid;
    const auto snapped = [&](float x) { return juce::roundToInt(grid.tickOf(x) / static_cast<float>(snap_)) * snap_; };
    const int later = juce::roundToInt(grid.tickOf(from.barX));
    const int higher = grid.topPitch - from.topPitch;
    notes_.clear();
    int out = 0;
    for (auto n : notes) {
        int start = n.start + later, end = n.end() + later;
        if (n.fromPicture()) { start = snapped(n.px0); end = juce::jmax(start + snap_, snapped(n.px1)); }
        n.pitch += higher;
        if (end <= 0 || start >= kMaxBars * kTicksPerBar || n.pitch < 0 || n.pitch > 127) { ++out; continue; }
        n.start = juce::jmax(0, start);
        n.length = end - n.start;
        notes_.push_back(n);
    }
    changed();
    return out;
}

void RollModel::setBars(float barX, float barWidth) {
    grid_.barX = barX;
    grid_.barWidth = juce::jmax(16.0f, barWidth);
    retime();
    changed();
}

// ---------------------------------------------------------------- out

juce::MemoryBlock RollModel::midiFile() const {
    juce::MidiMessageSequence track;
    track.addEvent(juce::MidiMessage::textMetaEvent(3, "Photo notes"));
    for (auto& n : notes_) {
        track.addEvent(juce::MidiMessage::noteOn(1, n.pitch, static_cast<juce::uint8>(juce::jlimit(1, 127, n.velocity))), n.start);
        track.addEvent(juce::MidiMessage::noteOff(1, n.pitch), n.end());
    }
    // Ends first where a note starts again on the same tick.
    track.sort();
    juce::MidiMessageSequence ordered;
    for (int i = 0; i < track.getNumEvents();) {
        int j = i;
        const double t = track.getEventTime(i);
        while (j < track.getNumEvents() && juce::approximatelyEqual(track.getEventTime(j), t)) ++j;
        for (int pass = 0; pass < 2; ++pass)
            for (int k = i; k < j; ++k)
                if (track.getEventPointer(k)->message.isNoteOff() == (pass == 0)) ordered.addEvent(track.getEventPointer(k)->message);
        i = j;
    }
    juce::MidiFile file;
    file.setTicksPerQuarterNote(kTicksPerBeat);
    file.addTrack(ordered);
    juce::MemoryOutputStream out;
    file.writeTo(out, 0);
    return out.getMemoryBlock();
}

juce::var RollModel::toJson() const {
    juce::Array<juce::var> list;
    for (auto& n : notes_) {
        auto* o = new juce::DynamicObject();
        o->setProperty("pitch", n.pitch);
        o->setProperty("start", n.start);
        o->setProperty("length", n.length);
        o->setProperty("velocity", n.velocity);
        list.add(juce::var(o));
    }
    auto* root = new juce::DynamicObject();
    root->setProperty("ticksPerBeat", kTicksPerBeat);
    root->setProperty("bars", lengthInBars());
    root->setProperty("notes", list);
    return juce::var(root);
}

// ---------------------------------------------------------------- saving with the FL project

void RollModel::publish(bool pictureChanged) {
    juce::MemoryBlock bytes;
    if (pictureChanged && picture_.isValid()) {
        juce::MemoryOutputStream out(bytes, false);
        juce::JPEGImageFormat jpeg;
        jpeg.setQuality(0.85f);
        jpeg.writeImageToStream(picture_, out);
        out.flush();
    }
    juce::ValueTree tree(kState);
    tree.setProperty("barX", grid_.barX, nullptr);
    tree.setProperty("barWidth", grid_.barWidth, nullptr);
    tree.setProperty("rowHeight", grid_.rowHeight, nullptr);
    tree.setProperty("rowPhase", grid_.rowPhase, nullptr);
    tree.setProperty("topPitch", grid_.topPitch, nullptr);
    tree.setProperty("snap", snap_, nullptr);
    for (auto& n : notes_) {
        juce::ValueTree t("Note");
        t.setProperty("start", n.start, nullptr);
        t.setProperty("length", n.length, nullptr);
        t.setProperty("pitch", n.pitch, nullptr);
        t.setProperty("velocity", n.velocity, nullptr);
        t.setProperty("px0", n.px0, nullptr);
        t.setProperty("px1", n.px1, nullptr);
        tree.appendChild(t, nullptr);
    }
    const juce::ScopedLock sl(savedLock_);
    if (pictureChanged) pictureBytes_ = std::move(bytes);
    saved_ = tree;
}

void RollModel::save(juce::MemoryBlock& dest) const {
    const juce::ScopedLock sl(savedLock_);
    auto tree = saved_.createCopy();
    if (!pictureBytes_.isEmpty()) tree.setProperty("picture", juce::var(pictureBytes_), nullptr);
    juce::MemoryOutputStream out(dest, false);
    tree.writeToStream(out);
}

void RollModel::load(const void* data, int size) {
    if (data == nullptr || size <= 0) return;
    auto tree = juce::ValueTree::readFromData(data, static_cast<size_t>(size));
    if (!tree.hasType(kState)) return;
    {
        // Saved again before the window thread catches up: still the same project.
        const juce::ScopedLock sl(savedLock_);
        pictureBytes_.reset();
        if (auto* bytes = tree.getProperty("picture").getBinaryData()) pictureBytes_ = *bytes;
        saved_ = tree.createCopy();
        saved_.removeProperty("picture", nullptr);
    }
    juce::WeakReference<RollModel> weak(this);
    juce::MessageManager::callAsync([weak, tree] {
        if (weak != nullptr) weak->restore(tree);
    });
}

void RollModel::restore(const juce::ValueTree& tree) {
    ++job_;
    busy_ = false;
    undo_.clear();
    redo_.clear();
    message.clear();
    picture_ = {};
    if (auto* bytes = tree.getProperty("picture").getBinaryData()) picture_ = juce::ImageFileFormat::loadFrom(bytes->getData(), bytes->getSize());
    grid_.barX = tree.getProperty("barX", 0.0f);
    grid_.barWidth = juce::jmax(16.0f, static_cast<float>(tree.getProperty("barWidth", 320.0f)));
    grid_.rowHeight = juce::jmax(2.0f, static_cast<float>(tree.getProperty("rowHeight", 14.0f)));
    grid_.rowPhase = tree.getProperty("rowPhase", 0.0f);
    grid_.topPitch = tree.getProperty("topPitch", 84);
    snap_ = juce::jmax(1, static_cast<int>(tree.getProperty("snap", kTicksPerStep)));
    notes_.clear();
    for (const auto& t : tree) {
        RollNote n;
        n.start = juce::jmax(0, static_cast<int>(t.getProperty("start")));
        n.length = juce::jmax(1, static_cast<int>(t.getProperty("length")));
        n.pitch = juce::jlimit(0, 127, static_cast<int>(t.getProperty("pitch")));
        n.velocity = juce::jlimit(1, 127, static_cast<int>(t.getProperty("velocity", 100)));
        n.px0 = t.getProperty("px0", 0.0f);
        n.px1 = t.getProperty("px1", 0.0f);
        notes_.push_back(n);
    }
    // The host already has this state saved; only the notes on screen change.
    sendChangeMessage();
}
