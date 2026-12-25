#pragma once
#include <juce_core/juce_core.h>

/**
 * How notes get pasted into FL Studio: a plugin can't write into FL's piano roll, but a piano roll
 * script can. We keep a script called "Paste photo notes" in FL's scripts folder and hand it the
 * notes in a file next to it.
 */
namespace flscript {
/** What the entry is called in the piano roll's Scripts menu. */
inline const char* const kName = "Paste photo notes";

/** FL Studio's folder for the user's piano roll scripts, or no file if FL Studio's folder isn't there. */
juce::File folder();

/** Installs or updates the script so FL lists it. False if FL's folder isn't there or can't be written. */
bool install(const juce::File& folder);

/** Hands the notes to the script (and makes sure it's installed). */
bool copy(const juce::File& folder, const juce::var& notes);
} // namespace flscript
