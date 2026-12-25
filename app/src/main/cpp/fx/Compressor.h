// Compressor: turns the loud parts down so the sound sits steadier and punchier in the mix.
// Threshold is where it starts working, Ratio how hard it pushes back (4:1 = every 4 dB over
// the threshold comes out as 1 dB), Attack how fast it grabs a peak, Release how fast it lets
// go, Knee how gently it eases in around the threshold. Makeup (or Auto) brings the level back
// up, Mix blends in the dry sound (parallel / "New York" compression), and SC low cut stops the
// bass from pumping the whole mix. Stereo-linked, no latency. Portable C++.
#pragma once

#include <atomic>

#include "SpaceDsp.h"

namespace daw::fx {

// Parameter slots.
enum CompParam : int {
    kCompThreshold = 0,  // dB, -60..0
    kCompRatio = 1,      // 1..20 (x:1)
    kCompAttack = 2,     // ms, 0.1..100
    kCompRelease = 3,    // ms, 10..1000
    kCompKnee = 4,       // dB, 0..24
    kCompMakeup = 5,     // dB, 0..24
    kCompAuto = 6,       // 0/1: automatic makeup (half the gain reduction a full-scale signal gets)
    kCompMix = 7,        // 0..1 dry/wet
    kCompScHpf = 8,      // Hz, sidechain low cut on the detector; below 20 = off
    kCompDetector = 9,   // 0 = peak, 1 = RMS (10 ms)
    kCompParamCount = 10,
};

// What the UI reads back (Core::readComp).
enum CompOut : int { kCompOutGr = 0, kCompOutIn = 1, kCompOutCount = 2 };

class Compressor {
public:
    void prepare(float sampleRate);
    void reset();
    void process(float* left, float* right, int frames, const float* params);

    // Static curve: gain change in dB (<= 0) for a detector level in dB.
    static float gainComputer(float levelDb, float threshold, float slope, float knee);

    // Gain reduction of the last block in dB (>= 0) and the detector's peak level in dBFS.
    void read(float* out) const {
        out[kCompOutGr] = grDb_.load(std::memory_order_relaxed);
        out[kCompOutIn] = inDb_.load(std::memory_order_relaxed);
    }

private:
    float sampleRate_ = 48000.0f;
    bool primed_ = false;
    // Glides so knob moves never click.
    space::Glide threshold_, slope_, knee_, makeup_, auto_, mix_, rmsBlend_;
    float scHz_ = 10.0f;  // gliding sidechain cutoff (log domain, per block)
    space::Svf scL_, scR_;
    float ms_ = 0.0f;               // RMS detector (mean square)
    float y1_ = 0.0f, yL_ = 0.0f;   // smooth decoupled peak detector on the gain reduction (dB)
    int holdLeft_ = 0;              // samples the inner stage still holds its peak
    std::atomic<float> grDb_{0.0f};
    std::atomic<float> inDb_{-120.0f};
};

}  // namespace daw::fx
