#include "TimeStretch.h"

#include <signalsmith-stretch/signalsmith-stretch.h>

#include <algorithm>
#include <cmath>

namespace mdl::audio {

std::vector<std::vector<float>> stretch(const std::vector<std::vector<float>>& in, double sampleRate, double factor, double cents) {
    if (in.empty() || in[0].empty() || !(factor > 0)) return in;
    const int channels = static_cast<int>(in.size());
    const int length = static_cast<int>(in[0].size());
    const int wanted = std::max(1, static_cast<int>(std::lround(length * factor)));

    // Silence around the sound, so its first hit and its last samples are treated like the rest
    // (and very short sounds are long enough to work on). It is cut off again below.
    const int padOut = static_cast<int>(sampleRate * 0.25);
    const int padIn = static_cast<int>(std::ceil(padOut / factor));
    const int pad = static_cast<int>(std::lround(padIn * factor));

    std::vector<std::vector<float>> source(in.size()), out(in.size());
    for (size_t c = 0; c < in.size(); ++c) {
        source[c].assign(static_cast<size_t>(length) + 2 * static_cast<size_t>(padIn), 0.0f);
        std::copy(in[c].begin(), in[c].end(), source[c].begin() + padIn);
        out[c].assign(static_cast<size_t>(wanted) + 2 * static_cast<size_t>(pad), 0.0f);
    }

    signalsmith::stretch::SignalsmithStretch<float> engine;
    engine.presetDefault(channels, static_cast<float>(sampleRate));
    engine.setTransposeSemitones(static_cast<float>(cents / 100.0));
    engine.exact(source, static_cast<int>(source[0].size()), out, static_cast<int>(out[0].size()));

    for (auto& ch : out) {
        ch.erase(ch.begin(), ch.begin() + pad);
        ch.resize(static_cast<size_t>(wanted));
        for (auto& s : ch) if (!std::isfinite(s)) s = 0.0f;
    }
    return out;
}

} // namespace mdl::audio
