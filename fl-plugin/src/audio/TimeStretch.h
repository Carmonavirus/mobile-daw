#pragma once
// Offline time stretching and pitch shifting of a whole sound, for audio clips FL Studio plays
// stretched: the phone gets the sound already at the length it has in FL. Plain C++17, no JUCE.
// The work is done by Signalsmith Stretch (MIT), which keeps left and right locked together.
#include <vector>

namespace mdl::audio {

/** [in] (one vector per channel, same lengths) made [factor] times as long and shifted by [cents],
 *  independently of each other. */
std::vector<std::vector<float>> stretch(const std::vector<std::vector<float>>& in, double sampleRate, double factor, double cents);

} // namespace mdl::audio
