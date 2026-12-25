#include "PhotoProcessor.h"
#include "PhotoEditor.h"

PhotoProcessor::PhotoProcessor()
    : AudioProcessor(BusesProperties().withOutput("Output", juce::AudioChannelSet::stereo(), true)) {}

bool PhotoProcessor::isBusesLayoutSupported(const BusesLayout& layouts) const {
    auto out = layouts.getMainOutputChannelSet();
    return out == juce::AudioChannelSet::stereo() || out == juce::AudioChannelSet::mono();
}

void PhotoProcessor::processBlock(juce::AudioBuffer<float>& buffer, juce::MidiBuffer& midi) {
    juce::ScopedNoDenormals noDenormals;
    if (auto* head = getPlayHead())
        if (auto position = head->getPosition())
            if (auto bpm = position->getBpm()) bpm_ = *bpm;
    synth.render(buffer, midi, bpm_);
}

juce::AudioProcessorEditor* PhotoProcessor::createEditor() { return new PhotoEditor(*this); }

juce::AudioProcessor* JUCE_CALLTYPE createPluginFilter() { return new PhotoProcessor(); }
