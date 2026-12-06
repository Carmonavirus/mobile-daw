#include "AudioEngine.h"

#include <algorithm>
#include <chrono>
#include <thread>

#include <android/log.h>

#define LOG_TAG "MobileDawEngine"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace daw {

bool AudioEngine::openStream() {
    // Most capable first, then step down: a phone that is busy switching to Bluetooth, or where
    // another app holds the exclusive (MMAP) path, often refuses the first try but takes a shared one.
    using oboe::PerformanceMode;
    using oboe::SharingMode;
    if (!safeMode_) {
        if (preferredDevice_ != 0 && openStreamOn(preferredDevice_, SharingMode::Exclusive, PerformanceMode::LowLatency)) return true;
        if (openStreamOn(oboe::kUnspecified, SharingMode::Exclusive, PerformanceMode::LowLatency)) return true;
    }
    if (preferredDevice_ != 0 && openStreamOn(preferredDevice_, SharingMode::Shared, PerformanceMode::LowLatency)) return true;
    if (openStreamOn(oboe::kUnspecified, SharingMode::Shared, PerformanceMode::LowLatency)) return true;
    return openStreamOn(oboe::kUnspecified, SharingMode::Shared, PerformanceMode::None);
}

bool AudioEngine::openStreamOn(int deviceId, oboe::SharingMode sharing, oboe::PerformanceMode performance) {
    closeStream();
    oboe::AudioStreamBuilder builder;
    builder.setDeviceId(deviceId);
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(performance)
        ->setSharingMode(sharing)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        LOGE("openStream(device %d) failed: %s", deviceId, oboe::convertToText(result));
        stream_.reset();
        return false;
    }
    // Two bursts of buffering is a good latency/glitch trade-off on most phones.
    stream_->setBufferSizeInFrames(stream_->getFramesPerBurst() * 2);
    core_.setSampleRate(stream_->getSampleRate());
    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(result));
        closeStream();
        return false;
    }
    return true;
}

void AudioEngine::closeStream() {
    if (!stream_) return;
    stream_->stop();
    stream_->close();
    stream_.reset();
}

bool AudioEngine::streamRunning() const {
    if (!stream_) return false;
    auto state = stream_->getState();
    return state == oboe::StreamState::Starting || state == oboe::StreamState::Started;
}

bool AudioEngine::start() {
    std::lock_guard<std::mutex> guard(lock_);
    wanted_ = true;
    if (streamRunning()) return true;
    // A stream that exists but isn't running was disconnected, paused or stopped without us
    // hearing about it (or its error callback is still on the way): replace it.
    if (stream_) LOGE("stream found in state %s; reopening", oboe::convertToText(stream_->getState()));
    return openStream();
}

bool AudioEngine::restart() {
    std::lock_guard<std::mutex> guard(lock_);
    wanted_ = true;
    safeMode_ = true;
    LOGE("audio callbacks stalled; reopening in shared mode");
    return openStream();
}

void AudioEngine::stop() {
    std::lock_guard<std::mutex> guard(lock_);
    wanted_ = false;
    closeStream();
}

oboe::DataCallbackResult AudioEngine::onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) {
    // inCallback_ is raised before offline_ is read, and beginOffline raises offline_ before it
    // reads inCallback_, so the two threads can never both be inside the Core.
    inCallback_.store(true);
    if (offline_.load()) {
        std::fill_n(static_cast<float*>(audioData), static_cast<size_t>(numFrames) * 2, 0.0f);
    } else {
        core_.render(static_cast<float*>(audioData), numFrames);
    }
    inCallback_.store(false);
    renderedFrames_.fetch_add(numFrames, std::memory_order_relaxed);
    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::beginOffline() {
    offline_.store(true);
    while (inCallback_.load()) std::this_thread::sleep_for(std::chrono::milliseconds(1));
}

void AudioEngine::endOffline() {
    offline_.store(false);
}

double AudioEngine::outputLatencyMillis() {
    std::lock_guard<std::mutex> guard(lock_);
    if (!stream_ || stream_->getState() != oboe::StreamState::Started) return -1.0;
    auto result = stream_->calculateLatencyMillis();
    return result ? result.value() : -1.0;
}

void AudioEngine::setOutputDevice(int deviceId) {
    std::lock_guard<std::mutex> guard(lock_);
    if (deviceId == preferredDevice_ && (!stream_ || deviceId == 0 || stream_->getDeviceId() == deviceId)) return;
    preferredDevice_ = deviceId;
    if (!stream_) return;  // not started yet: start() opens on it
    closeStream();
    openStream();
}

int AudioEngine::outputDeviceId() {
    std::lock_guard<std::mutex> guard(lock_);
    return stream_ ? stream_->getDeviceId() : 0;
}

double AudioEngine::bufferLatencyMillis() {
    std::lock_guard<std::mutex> guard(lock_);
    if (!stream_ || stream_->getSampleRate() <= 0) return -1.0;
    return 1000.0 * stream_->getBufferSizeInFrames() / stream_->getSampleRate();
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* closed, oboe::Result error) {
    // A disconnect (headphone plug/unplug, Bluetooth connecting, or another app taking exclusive
    // audio) closes the stream. Reopen so playback resumes on the current device instead of going
    // silent. Oboe calls this on its own thread, so it may wait and retry: right after a route
    // change the new device often refuses the first open.
    LOGE("stream closed with error: %s; reopening", oboe::convertToText(error));
    for (int attempt = 0; attempt < 6; ++attempt) {
        if (attempt > 0) std::this_thread::sleep_for(std::chrono::milliseconds(150 * attempt));
        std::lock_guard<std::mutex> guard(lock_);
        // Stopped on purpose (app in the background) or already replaced (device change, start()).
        if (!wanted_) return;
        if (stream_ && stream_.get() != closed) return;
        if (stream_) stream_.reset();  // the failed stream; Oboe has closed it already
        if (openStream()) return;
    }
    LOGE("could not reopen the stream; the next Play will try again");
}

}  // namespace daw
