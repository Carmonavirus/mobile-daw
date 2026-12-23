#include "PluginProcessor.h"
#include "PluginEditor.h"

LinkProcessor::LinkProcessor()
    : AudioProcessor(BusesProperties().withOutput("Output", juce::AudioChannelSet::stereo(), true)) {}

bool LinkProcessor::isBusesLayoutSupported(const BusesLayout& layouts) const {
    auto out = layouts.getMainOutputChannelSet();
    return out == juce::AudioChannelSet::stereo() || out == juce::AudioChannelSet::mono();
}

void LinkProcessor::processBlock(juce::AudioBuffer<float>& buffer, juce::MidiBuffer&) {
    buffer.clear();
    if (auto* head = getPlayHead())
        if (auto pos = head->getPosition())
            if (auto bpm = pos->getBpm(); bpm.hasValue() && *bpm > 0) hostBpm.store(*bpm);
}

juce::AudioProcessorEditor* LinkProcessor::createEditor() { return new LinkEditor(*this); }

void LinkProcessor::getStateInformation(juce::MemoryBlock& dest) {
    juce::ValueTree state("MobileDawLink");
    const auto& p = session.project();
    if (session.stage() == LinkSession::Stage::Done && p.valid())
        state.setProperty("folder", p.folder.getFullPathName(), nullptr);
    state.setProperty("tab", tab, nullptr);
    juce::StringArray send;
    if (sender.flp() != juce::File()) send.add(sender.flp().getFullPathName());
    for (auto& f : sender.files()) send.add(f.getFullPathName());
    if (!send.isEmpty()) state.setProperty("send", send.joinIntoString("\n"), nullptr);
    if (auto xml = state.createXml()) copyXmlToBinary(*xml, dest);
}

void LinkProcessor::setStateInformation(const void* data, int size) {
    auto xml = getXmlFromBinary(data, size);
    if (xml == nullptr) return;
    auto state = juce::ValueTree::fromXml(*xml);
    tab = static_cast<int>(state.getProperty("tab", 0)) == 1 ? 1 : 0;
    // The host may call this off the message thread.
    auto send = juce::StringArray::fromLines(state.getProperty("send").toString());
    send.removeEmptyStrings();
    if (!send.isEmpty()) {
        juce::WeakReference<SendSession> weak(&sender);
        juce::MessageManager::callAsync([weak, send] {
            if (auto* s = weak.get())
                if (s->stage() == SendSession::Stage::Picking && !s->hasInput()) s->add(send);
        });
    }
    auto folder = state.getProperty("folder").toString();
    if (folder.isEmpty() || !juce::File::isAbsolutePath(folder)) return;
    juce::File f(folder);
    juce::WeakReference<LinkSession> weak(&session);
    juce::MessageManager::callAsync([weak, f] {
        if (auto* s = weak.get()) s->restore(f);
    });
}

juce::AudioProcessor* JUCE_CALLTYPE createPluginFilter() { return new LinkProcessor(); }
