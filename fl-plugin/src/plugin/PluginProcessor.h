#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "LinkSession.h"

/**
 * Mobile DAW Link: makes no sound. It sits in FL Studio's Channel rack (or any DAW) so its window
 * can show the QR code that brings a project over from the phone. The folder of the last project
 * it received is saved with the FL project, so reopening the song shows those files again.
 */
class LinkProcessor : public juce::AudioProcessor {
public:
    LinkProcessor();

    void prepareToPlay(double, int) override {}
    void releaseResources() override {}
    bool isBusesLayoutSupported(const BusesLayout& layouts) const override;
    void processBlock(juce::AudioBuffer<float>& buffer, juce::MidiBuffer&) override { buffer.clear(); }

    juce::AudioProcessorEditor* createEditor() override;
    bool hasEditor() const override { return true; }

    const juce::String getName() const override { return "Mobile DAW Link"; }
    bool acceptsMidi() const override { return false; }
    bool producesMidi() const override { return false; }
    double getTailLengthSeconds() const override { return 0.0; }

    int getNumPrograms() override { return 1; }
    int getCurrentProgram() override { return 0; }
    void setCurrentProgram(int) override {}
    const juce::String getProgramName(int) override { return {}; }
    void changeProgramName(int, const juce::String&) override {}

    void getStateInformation(juce::MemoryBlock& dest) override;
    void setStateInformation(const void* data, int size) override;

    LinkSession session;

private:
    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(LinkProcessor)
};
