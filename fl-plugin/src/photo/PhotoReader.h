#pragma once
#include <cstdint>
#include <optional>
#include <vector>

/**
 * Reads notes off a picture of a piano roll (FL Studio's in particular). This is the phone app's
 * reader, app/.../model/PhotoNotes.kt, in C++ without its text reading: change both together.
 * Pixels are 0xAARRGGBB, row by row.
 */
namespace photo {

using Pixels = std::vector<uint32_t>;

/** A note bar in the straightened picture (pixels). [row] counts down from row 0. */
struct Bar {
    float x0 = 0, x1 = 0;
    int row = 0;
};

/**
 * What was read: the note bars, the pitch rows and the bar grid. Row k's centre is at
 * y = rowPhase + k * rowHeight and its pitch is topPitch - k; bar lines are at barX + n * barWidth.
 */
struct Scan {
    std::vector<Bar> notes;
    float rowHeight = 0, rowPhase = 0;
    float barWidth = 0, barX = 0;
    int topPitch = 0;
    /** Row 0's note as the piano keys in the picture show it (0 = C ... 11 = B), if they're visible. */
    std::optional<int> pitchClass;
};

/** How far the picture is turned, in degrees (positive = rows run down to the right). */
float tiltDegrees(const Pixels& px, int w, int h, std::optional<uint32_t> noteColour = {});

/** Turns the picture about its centre, same size, black outside. Pass -tiltDegrees() to straighten it. */
Pixels rotate(const Pixels& px, int w, int h, float degrees);

/** Finds the notes in a straightened picture; nothing if there are none. */
std::optional<Scan> scan(const Pixels& px, int w, int h, std::optional<uint32_t> noteColour = {});

} // namespace photo
