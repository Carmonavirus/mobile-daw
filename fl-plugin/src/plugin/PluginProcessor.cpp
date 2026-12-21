#include "PluginProcessor.h"
#include "PluginEditor.h"

LinkProcessor::LinkProcessor()
    : AudioProcessor(BusesProperties().withOutput("Output", juce::AudioChannelSet::stereo(), true)) {}

bool LinkProcessor::isBusesLayoutSupported(const BusesLayout& layouts) const {
    auto out = layouts.getMainOutputChannelSet();
    return out == juce::AudioChannelSet::stereo() || out == juce::AudioChannelSet::mono();
}

juce::AudioProcessorEditor* LinkProcessor::createEditor() { return new LinkEditor(*this); }

void LinkProcessor::getStateInformation(juce::MemoryBlock& dest) {
    juce::ValueTree state("MobileDawLink");
    const auto& p = session.project();
    if (session.stage() == LinkSession::Stage::Done && p.valid())
        state.setProperty("folder", p.folder.getFullPathName(), nullptr);
    if (auto xml = state.createXml()) copyXmlToBinary(*xml, dest);
}

void LinkProcessor::setStateInformation(const void* data, int size) {
    auto xml = getXmlFromBinary(data, size);
    if (xml == nullptr) return;
    auto folder = juce::ValueTree::fromXml(*xml).getProperty("folder").toString();
    if (folder.isEmpty() || !juce::File::isAbsolutePath(folder)) return;
    // The host may call this off the message thread.
    juce::File f(folder);
    juce::WeakReference<LinkSession> weak(&session);
    juce::MessageManager::callAsync([weak, f] {
        if (auto* s = weak.get()) s->restore(f);
    });
}

juce::AudioProcessor* JUCE_CALLTYPE createPluginFilter() { return new LinkProcessor(); }
