#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "PreviewSynth.h"
#include "RollModel.h"

/**
 * Mobile DAW Photo Notes: a picture of a piano roll in, editable notes out. Sits in FL Studio's
 * Channel rack; plays a simple keys sound for checking the notes and for whatever FL's piano roll
 * sends this channel.
 */
class PhotoProcessor : public juce::AudioProcessor {
public:
    PhotoProcessor();

    void prepareToPlay(double sampleRate, int) override { synth.prepare(sampleRate); }
    void releaseResources() override {}
    bool isBusesLayoutSupported(const BusesLayout& layouts) const override;
    void processBlock(juce::AudioBuffer<float>& buffer, juce::MidiBuffer& midi) override;

    juce::AudioProcessorEditor* createEditor() override;
    bool hasEditor() const override { return true; }

    const juce::String getName() const override { return "Mobile DAW Photo Notes"; }
    bool acceptsMidi() const override { return true; }
    bool producesMidi() const override { return false; }
    double getTailLengthSeconds() const override { return 0.3; }

    int getNumPrograms() override { return 1; }
    int getCurrentProgram() override { return 0; }
    void setCurrentProgram(int) override {}
    const juce::String getProgramName(int) override { return {}; }
    void changeProgramName(int, const juce::String&) override {}

    void getStateInformation(juce::MemoryBlock& dest) override { model.save(dest); }
    void setStateInformation(const void* data, int size) override { model.load(data, size); }

    RollModel model;
    PreviewSynth synth;

private:
    double bpm_ = 120.0;
    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(PhotoProcessor)
};
