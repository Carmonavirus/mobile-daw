// The picture reader on its own (no JUCE): both of marc's screenshots, redrawn, must come out note
// for note, level and tilted. Usage: photo-reader-test
#include "photo_pictures.h"
#include <cmath>
#include <string>
#include <cstdio>

static int failures = 0;
static void check(bool ok, const std::string& what) {
    std::printf("%s %s\n", ok ? "ok:  " : "FAIL:", what.c_str());
    if (!ok) ++failures;
}

static pictures::Notes read(const pictures::Picture& p, float& tilt) {
    pictures::Notes out;
    tilt = photo::tiltDegrees(p.px, p.w, p.h);
    const auto s = photo::scan(photo::rotate(p.px, p.w, p.h, -tilt), p.w, p.h);
    if (!s) return out;
    auto step = [&](float x) { return static_cast<int>(std::floor((x - s->barX) / s->barWidth * 16 + 0.5f)); };
    for (auto& n : s->notes) out.insert({s->topPitch - n.row, step(n.x0), step(n.x1 + 1) - step(n.x0)});
    return out;
}

int main() {
    float tilt = 0;
    auto one = pictures::first(), two = pictures::second(), none = pictures::empty();
    check(read(one, tilt) == one.expected() && std::abs(tilt) < 0.1f, "first screenshot: 32 notes, 4 bars, right pitch");
    check(read(two, tilt) == two.expected() && std::abs(tilt) < 0.1f, "second screenshot: 12 notes, 4 bars, right pitch, browser icons ignored");
    for (int late : {0, 4}) {
        auto numbered = pictures::numbered(late);
        check(read(numbered, tilt) == numbered.expected(), "FL's toolbar in the picture, tune starting " + std::to_string(late) + " steps in: icons ignored, bars from the bar numbers");
    }
    auto turned = two;
    turned.px = photo::rotate(two.px, two.w, two.h, 1.5f);
    check(read(turned, tilt) == two.expected() && std::abs(tilt - 1.5f) < 0.2f, "the same, photographed 1.5 degrees off level");
    check(!photo::scan(none.px, none.w, none.h).has_value(), "an empty piano roll gives no notes");
    check(!photo::scan({}, 0, 0).has_value() && !photo::scan(photo::Pixels(400, 0xffffffffu), 20, 20).has_value(), "nothing and a blank picture are no trouble");
    // Taking the colour from a note finds the same notes.
    const auto by = photo::scan(two.px, two.w, two.h, 0xffcec9e0u);
    check(by && by->notes.size() == 12, "note colour picked by hand");
    return failures;
}
