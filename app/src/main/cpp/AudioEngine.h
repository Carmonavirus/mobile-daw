// Owns the Oboe output stream and feeds it from the platform-independent Core.
#pragma once

#include <atomic>
#include <memory>
#include <mutex>

#include <oboe/Oboe.h>

#include "DawCore.h"

namespace daw {

class AudioEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    /**
     * Makes sure the output stream is open and running: opens it, or replaces one that was
     * disconnected or stopped behind our back. Cheap when it is already running.
     */
    bool start();
    void stop();
    /**
     * Throws the stream away and opens a fresh one in the safest mode (shared, no MMAP). Used when
     * the stream claims to run but no audio callbacks arrive, which some phones do after a route change.
     */
    bool restart();
    /** Frames the stream has asked for so far; stops growing when the audio callbacks stop. */
    int64_t renderedFrames() const { return renderedFrames_.load(); }
    Core& core() { return core_; }

    /**
     * How long it takes from writing a frame until it is heard, in ms, measured from the
     * stream's timestamps (includes Bluetooth delay on most phones). Negative when unknown.
     */
    double outputLatencyMillis();
    /** Android AudioDeviceInfo id the stream plays to, 0 when unknown. */
    int outputDeviceId();
    /**
     * Plays to the Android AudioDeviceInfo [deviceId] (0 = let Android route it), reopening the
     * stream if it is running. If that device can't be opened (unplugged), falls back to routing.
     */
    void setOutputDevice(int deviceId);
    /** Latency the buffer alone adds (buffer size / rate), in ms; a floor when timestamps are missing. */
    double bufferLatencyMillis();

    /**
     * Export: takes the Core away from the live stream (which plays silence meanwhile) so another
     * thread can render it offline with Core::renderMix. Returns once no callback is inside the Core.
     */
    void beginOffline();
    void endOffline();
    bool offline() const { return offline_.load(); }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openStream();
    bool openStreamOn(int deviceId, oboe::SharingMode sharing, oboe::PerformanceMode performance);
    void closeStream();
    bool streamRunning() const;

    Core core_;
    std::mutex lock_;
    int preferredDevice_ = 0;  // guarded by lock_
    bool wanted_ = false;      // guarded by lock_: true between start() and stop()
    bool safeMode_ = false;    // guarded by lock_: skip exclusive/MMAP after a stuck stream
    std::atomic<int64_t> renderedFrames_{0};
    std::atomic<bool> offline_{false};
    std::atomic<bool> inCallback_{false};
    std::shared_ptr<oboe::AudioStream> stream_;
};

}  // namespace daw
