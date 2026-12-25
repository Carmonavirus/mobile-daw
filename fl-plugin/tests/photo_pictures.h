#pragma once
// Pictures of FL Studio's piano roll, drawn in code: the same two as the phone app's
// PhotoNotesTest.kt (marc's screenshots redrawn), with the notes that must come out.
#include "PhotoReader.h"
#include <algorithm>
#include <set>
#include <string>
#include <tuple>
#include <utility>

namespace pictures {
struct N { int pitch, step, steps; };
using Notes = std::set<std::tuple<int, int, int>>;

struct Picture {
    int w, h;
    photo::Pixels px;
    std::vector<N> notes;
    void rect(int l, int t, int r, int b, uint32_t rgb) {
        for (int y = std::max(0, t); y <= std::min(h - 1, b); ++y)
            for (int x = std::max(0, l); x <= std::min(w - 1, r); ++x) px[static_cast<size_t>(y * w + x)] = 0xff000000u | rgb;
    }
    Notes expected() const {
        Notes out;
        for (auto& n : notes) out.insert({n.pitch, n.step, n.steps});
        return out;
    }
};

inline bool black(int pitch) { const int p = pitch % 12; return p == 1 || p == 3 || p == 6 || p == 8 || p == 10; }

struct Look { int w, x0; float step; bool beats, browser; bool marks = false; };

inline Picture draw(std::vector<N> notes, Look look) {
    const float rowH = 18.27f;
    Picture p{look.w, 1080, photo::Pixels(static_cast<size_t>(look.w) * 1080, 0xff161817u), std::move(notes)};
    auto rowY = [&](int pitch) { return 135 + static_cast<float>(85 - pitch) * rowH; };
    auto xOf = [&](int step) { return static_cast<int>(static_cast<float>(look.x0) + static_cast<float>(step) * look.step); };
    for (int s = 0; xOf(s) < p.w; ++s) p.rect(xOf(s), 60, xOf(s), 960, look.beats && s % 4 != 0 ? 0x111312 : 0x080a09);
    if (look.browser) for (int k = 0; k < 36; ++k) p.rect(62, 60 + k * 26, 74, 72 + k * 26, 0xe6e6e6);
    p.rect(look.x0 - 88, 60, look.x0 - 4, 960, 0xc8c8d0);
    for (int n = 41; n <= 88; ++n) if (black(n)) p.rect(look.x0 - 88, static_cast<int>(rowY(n) - 9), look.x0 - 33, static_cast<int>(rowY(n) + 8), 0x1e1e20);
    for (auto& n : p.notes) {
        const int y = static_cast<int>(rowY(n.pitch)), a = xOf(n.step), b = xOf(n.step + n.steps) - 1;
        p.rect(a, y - 8, b, y + 8, 0xbebace);
        p.rect(a + 1, y - 7, b - 1, y + 7, 0xcec9e0);
        for (int g = 0; g < 3; ++g) p.rect(a + 3 + g * 5, y - 4, a + 5 + g * 5, y + 4, 0x787487); // its name
    }
    if (look.marks) {
        // FL's toolbar icons, and the bar numbers (a hook the size of a digit does).
        const std::pair<int, uint32_t> icons[] = {{-38, 0x78dc8c}, {-14, 0x78dc8c}, {80, 0xe6b446}, {106, 0xe6e6e6}};
        for (auto& [x, colour] : icons) p.rect(look.x0 + x, 14, look.x0 + x + 13, 28, colour);
        for (int bar = 1; xOf(bar * 16) + 6 < p.w; ++bar) {
            const int x = xOf(bar * 16) + 1;
            p.rect(x, 40, x + 5, 41, 0x969696);
            p.rect(x + 4, 40, x + 5, 49, 0x969696);
            p.rect(x, 48, x + 5, 49, 0x969696);
        }
    }
    for (auto& n : p.notes) p.rect(xOf(n.step), 1020, xOf(n.step) + 1, 1079, 0xc8c8cd); // velocity stems
    return p;
}

/** 32 notes, 4 bars, every grid line alike. */
inline std::vector<N> firstNotes() {
    return {{83, 10, 12}, {81, 14, 12}, {80, 4, 9}, {80, 24, 16}, {78, 40, 14}, {76, 0, 9}, {76, 46, 14}, {74, 50, 7}, {74, 58, 4},
                 {73, 28, 16}, {73, 54, 10}, {71, 16, 16}, {71, 40, 16}, {69, 6, 9}, {69, 33, 16}, {69, 49, 9}, {68, 0, 12}, {68, 20, 16},
                 {68, 56, 4}, {66, 32, 16}, {66, 48, 14}, {64, 6, 9}, {64, 18, 16}, {62, 34, 16}, {62, 50, 14}, {61, 4, 12}, {61, 16, 16},
                 {57, 0, 12}, {47, 32, 16}, {47, 48, 16}, {45, 16, 16}, {42, 0, 12}};
}
inline Picture first() { return draw(firstNotes(), {1665, 100, 24.15f, false, false}); }

/** The same with FL's toolbar and bar numbers in the picture, the tune starting [late] steps into bar 1. */
inline Picture numbered(int late) {
    auto notes = firstNotes();
    for (auto& n : notes) n.step += late;
    return draw(notes, {1665 + late * 25, 100, 24.15f, false, false, true});
}

/** 12 notes that mostly start on half bars, a sample browser beside the roll. */
inline Picture second() {
    return draw({{85, 56, 8}, {83, 16, 9}, {83, 48, 9}, {81, 0, 9}, {81, 32, 16}, {80, 24, 9}, {76, 8, 16}, {69, 32, 32}, {68, 0, 32},
                 {47, 32, 32}, {45, 16, 16}, {42, 0, 16}},
                {2340, 478, 14.35f, true, true});
}

/** No notes at all. */
inline Picture empty() { return draw({}, {1665, 100, 24.15f, true, false}); }
} // namespace pictures
