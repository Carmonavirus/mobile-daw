#pragma once
#include <juce_audio_basics/juce_audio_basics.h>
#include <juce_gui_basics/juce_gui_basics.h>

/** Colours and text sizes of the window (the same family as Mobile DAW Link). */
namespace look {
const juce::Colour bg{0xff1d2126}, card{0xff2a3038}, cardHover{0xff333a44}, text{0xffeceff3}, dim{0xff9aa3ad};
const juce::Colour accent{0xff3ddc97}, selected{0xffffc93c}, bars{0xff4fc3f7};
const juce::Colour roll{0xff14171a}, rowWhite{0xff232930}, rowBlack{0xff1b2025}, keyWhite{0xffdfe3e8}, keyBlack{0xff22262b};

inline juce::Font font(float size, bool bold = false) { return juce::Font(juce::FontOptions(size, bold ? juce::Font::bold : juce::Font::plain)); }

/** FL Studio's names: middle C is C5. */
inline juce::String noteName(int pitch) { return juce::MidiMessage::getMidiNoteName(pitch, true, true, 5); }
} // namespace look
