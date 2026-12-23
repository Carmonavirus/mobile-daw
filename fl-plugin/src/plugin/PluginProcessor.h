#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "LinkSession.h"
#include "SendSession.h"
#include <atomic>

/**
 * Mobile DAW Link: makes no sound. It sits in FL Studio's Channel rack (or any DAW) so its window
 * can show the QR code that brings a project over from the phone, or (the other tab) sends a saved
 * FL project to the phone. The folder of the last project it received, the files picked for
 * sending and the open tab are saved with the FL project.
 */
class LinkProcessor : public juce::AudioProcessor {
public:
    LinkProcessor();

    void prepareToPlay(double, int) override {}
    void releaseResources() override {}
    bool isBusesLayoutSupported(const BusesLayout& layouts) const override;
    void processBlock(juce::AudioBuffer<float>& buffer, juce::MidiBuffer&) override;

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

    /** FL's tempo from the playhead (0 until the host says), for sending without a .flp. */
    std::atomic<double> hostBpm{0.0};
    LinkSession session;
    SendSession sender{hostBpm};
    /** The open tab: 0 phone -> FL Studio, 1 FL Studio -> phone. */
    int tab = 0;

private:
    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR(LinkProcessor)
};
