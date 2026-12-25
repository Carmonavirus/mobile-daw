#include "PreviewSynth.h"
#include <cmath>

void PreviewSynth::prepare(double sampleRate) {
    rate_ = sampleRate > 0 ? sampleRate : 44100.0;
    attackStep_ = static_cast<float>(1.0 / (0.003 * rate_));           // 3 ms, no click
    decay_ = static_cast<float>(std::exp(-1.0 / (1.2 * rate_)));       // rings about as long as an e-piano
    release_ = static_cast<float>(std::exp(-1.0 / (0.04 * rate_)));
    for (auto& v : voices_) v.active = false;
}

std::vector<PreviewSynth::Item> PreviewSynth::sorted(const std::vector<RollNote>& notes) {
    std::vector<Item> items;
    items.reserve(notes.size());
    for (auto& n : notes) items.push_back({n.start, n.length, n.pitch, n.velocity});
    std::sort(items.begin(), items.end(), [](const Item& a, const Item& b) { return a.start < b.start; });
    return items;
}

void PreviewSynth::play(const std::vector<RollNote>& notes) {
    if (notes.empty()) return;
    update(notes);
    position_.store(0);
    playing_.store(true);
    command_.store(Start);
}

void PreviewSynth::update(const std::vector<RollNote>& notes) {
    auto items = sorted(notes);
    {
        const juce::SpinLock::ScopedLockType sl(lock_);
        items_.swap(items);
    }
    // The old list is freed here, on this thread.
}

void PreviewSynth::startVoice(int pitch, int velocity, int samples) {
    Voice* pick = &voices_[0];
    for (auto& v : voices_) {
        if (!v.active) { pick = &v; break; }
        if (v.env * v.level < pick->env * pick->level) pick = &v;
    }
    pick->active = pick->held = true;
    pick->pitch = pitch;
    pick->phase = 0;
    pick->step = static_cast<float>(440.0 * std::pow(2.0, (pitch - 69) / 12.0) / rate_);
    pick->level = 0.14f * static_cast<float>(velocity) / 127.0f; // leaves room for big chords
    pick->env = 1;
    pick->attack = 0;
    pick->samplesLeft = samples;
}

void PreviewSynth::releaseVoice(int pitch) {
    for (auto& v : voices_) if (v.active && v.held && v.samplesLeft < 0 && v.pitch == pitch) v.held = false;
}

void PreviewSynth::render(juce::AudioBuffer<float>& out, const juce::MidiBuffer& midi, double bpm) {
    out.clear();
    const int frames = out.getNumSamples();
    if (frames <= 0 || out.getNumChannels() <= 0) return;
    const double ticksPerSample = (bpm > 1 ? bpm : 120.0) * kTicksPerBeat / 60.0 / rate_;

    const int command = command_.exchange(None);
    if (command != None) {
        for (auto& v : voices_) v.held = false;
        tick_ = 0;
        if (command == Stop) { playing_.store(false); position_.store(0); }
    }
    if (const int pitch = audition_.exchange(-1); pitch >= 0) startVoice(pitch, 100, static_cast<int>(rate_ * 0.25));
    for (const auto meta : midi) {
        const auto m = meta.getMessage();
        if (m.isNoteOn()) startVoice(m.getNoteNumber(), m.getVelocity(), -1);
        else if (m.isNoteOff()) releaseVoice(m.getNoteNumber());
        else if (m.isAllNotesOff() || m.isAllSoundOff()) for (auto& v : voices_) v.held = false;
    }
    if (playing_.load()) {
        // Being edited this very moment? Then try again next block without losing our place.
        const juce::SpinLock::ScopedTryLockType tl(lock_);
        if (tl.isLocked()) {
            const double end = tick_ + ticksPerSample * frames;
            int last = 0;
            for (auto& n : items_) {
                last = juce::jmax(last, n.start + n.length);
                if (n.start >= tick_ && n.start < end) startVoice(n.pitch, n.velocity, juce::jmax(1, static_cast<int>(n.length / ticksPerSample)));
            }
            tick_ = end;
            position_.store(static_cast<float>(tick_));
            if (tick_ > last) { playing_.store(false); position_.store(0); }
        }
    }

    float* mix = out.getWritePointer(0);
    for (auto& v : voices_) {
        if (!v.active) continue;
        for (int i = 0; i < frames; ++i) {
            if (v.samplesLeft > 0 && --v.samplesLeft == 0) v.held = false;
            v.attack = juce::jmin(1.0f, v.attack + attackStep_);
            v.env *= v.held ? decay_ : release_;
            const float a = v.phase * juce::MathConstants<float>::twoPi;
            mix[i] += (std::sin(a) + 0.35f * v.env * std::sin(2 * a) + 0.12f * v.env * v.env * std::sin(4 * a)) * v.env * v.attack * v.level;
            v.phase += v.step;
            if (v.phase >= 1.0f) v.phase -= 1.0f;
        }
        if (v.env < 1e-4f) v.active = false; // also keeps denormals away
    }
    for (int ch = 1; ch < out.getNumChannels(); ++ch) out.copyFrom(ch, 0, out, 0, 0, frames);
}
