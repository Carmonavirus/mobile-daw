#include "PhotoReader.h"

#include <algorithm>
#include <cfloat>
#include <cmath>
#include <map>
#include <tuple>
#include <numeric>
#include <utility>

namespace photo {
namespace {

constexpr double kPi = 3.14159265358979323846;
/** A pixel this much darker than its column's note colour is ink (a note name). */
constexpr float kInk = 0.9f;
/** A border this much darker than the bar either side of it, just before a name, splits notes. */
constexpr float kDip = 0.96f;

using Span = std::pair<int, int>;
using Floats = std::vector<float>;

int red(uint32_t c) { return static_cast<int>((c >> 16) & 255); }
int green(uint32_t c) { return static_cast<int>((c >> 8) & 255); }
int blue(uint32_t c) { return static_cast<int>(c & 255); }
int luma(uint32_t c) { return (red(c) * 77 + green(c) * 150 + blue(c) * 29) >> 8; }
int value(uint32_t c) { return std::max(red(c), std::max(green(c), blue(c))); }
int chroma(uint32_t c) { return value(c) - std::min(red(c), std::min(green(c), blue(c))); }
int roundi(float v) { return static_cast<int>(std::floor(v + 0.5f)); }
int mod12(int v) { return ((v % 12) + 12) % 12; }
size_t at(int i) { return static_cast<size_t>(i); }
float average(const Floats& v) {
    return v.empty() ? 0.0f : static_cast<float>(std::accumulate(v.begin(), v.end(), 0.0) / static_cast<double>(v.size()));
}
float median(Floats v) {
    if (v.empty()) return 0.0f;
    std::sort(v.begin(), v.end());
    return v[v.size() / 2];
}

using Mask = std::vector<uint8_t>;

/** Pixels that look like note bars. */
Mask noteMask(const Pixels& px, std::optional<uint32_t> noteColour) {
    Mask mask(px.size(), 0);
    if (noteColour) {
        const uint32_t n = *noteColour;
        const int nv = std::max(1, value(n));
        const float tol = static_cast<float>(std::max(70, chroma(n)));
        for (size_t i = 0; i < px.size(); ++i) {
            const uint32_t c = px[i];
            const int v = value(c);
            if (v < nv / 2 || v == 0) continue;
            // Compare the colour with brightness evened out (screens in photos fade at the edges).
            const float s = static_cast<float>(nv) / static_cast<float>(v);
            const float d = std::abs(static_cast<float>(red(c)) * s - static_cast<float>(red(n)))
                          + std::abs(static_cast<float>(green(c)) * s - static_cast<float>(green(n)))
                          + std::abs(static_cast<float>(blue(c)) * s - static_cast<float>(blue(n)));
            mask[i] = d < tol;
        }
        return mask;
    }
    // Otsu's threshold on colourfulness, kept in a sane range.
    std::vector<int64_t> hist(256, 0), lumHist(256, 0);
    int64_t count = 0;
    for (auto c : px) {
        if (value(c) >= 60) { hist[at(chroma(c))]++; count++; }
        lumHist[at(luma(c))]++;
    }
    int threshold = 60;
    if (count > 0) {
        double sum = 0, sumB = 0, best = -1;
        int64_t wB = 0;
        for (int i = 0; i < 256; ++i) sum += static_cast<double>(i) * static_cast<double>(hist[at(i)]);
        for (int t = 0; t < 255; ++t) {
            wB += hist[at(t)];
            if (wB == 0) continue;
            const int64_t wF = count - wB;
            if (wF == 0) break;
            sumB += static_cast<double>(t) * static_cast<double>(hist[at(t)]);
            const double d = sumB / static_cast<double>(wB) - (sum - sumB) / static_cast<double>(wF);
            const double between = static_cast<double>(wB) * static_cast<double>(wF) * d * d;
            if (between > best) { best = between; threshold = t + 1; }
        }
    }
    threshold = std::clamp(threshold, 45, 110);
    // On a dark roll, pale notes stand out by brightness alone.
    int64_t acc = 0;
    int bg = 0;
    for (int i = 0; i < 256; ++i) {
        acc += lumHist[at(i)];
        if (acc * 2 >= static_cast<int64_t>(px.size())) { bg = i; break; }
    }
    const int bright = bg < 90 ? std::max(bg + 90, 150) : 256;
    for (size_t i = 0; i < px.size(); ++i)
        mask[i] = (chroma(px[i]) >= threshold && value(px[i]) >= 90) || luma(px[i]) >= bright;
    return mask;
}

/** One connected patch of note pixels. */
struct Blob {
    int minX, maxX, minY, maxY, area;
    int64_t sumV;
    int w() const { return maxX - minX + 1; }
    int h() const { return maxY - minY + 1; }
    float fill() const { return static_cast<float>(area) / static_cast<float>(w() * h()); }
    float cx() const { return static_cast<float>(minX + maxX + 1) / 2.0f; }
    float cy() const { return static_cast<float>(minY + maxY + 1) / 2.0f; }

    /** Shaped like a note bar (or a stack of them): solid, not a speck, not a thin upright line. */
    bool noteLike(int W, int H) const {
        if (area < std::max(12, static_cast<int>(static_cast<int64_t>(W) * H / 60000))) return false;
        if (h() < 3 || w() < 3 || fill() < 0.45f) return false;
        if (w() > W / 3 && h() > H / 3) return false; // a coloured panel
        return w() * 3 >= h();
    }
};

struct Blobs {
    std::vector<int> label;
    std::vector<Blob> all;
    std::vector<Blob> candidates; // the note-like ones
};

Blobs findBlobs(const Mask& mask, const Pixels& px, int w, int h) {
    Blobs out;
    out.label.assign(mask.size(), -1);
    std::vector<int> stack;
    for (int start = 0; start < w * h; ++start) {
        if (!mask[at(start)] || out.label[at(start)] >= 0) continue;
        const int id = static_cast<int>(out.all.size());
        Blob b{w, -1, h, -1, 0, 0};
        stack.push_back(start);
        out.label[at(start)] = id;
        auto visit = [&](int p) {
            if (mask[at(p)] && out.label[at(p)] < 0) { out.label[at(p)] = id; stack.push_back(p); }
        };
        while (!stack.empty()) {
            const int p = stack.back();
            stack.pop_back();
            const int x = p % w, y = p / w;
            b.minX = std::min(b.minX, x); b.maxX = std::max(b.maxX, x);
            b.minY = std::min(b.minY, y); b.maxY = std::max(b.maxY, y);
            b.area++;
            b.sumV += value(px[at(p)]);
            if (x > 0) visit(p - 1);
            if (x < w - 1) visit(p + 1);
            if (y > 0) visit(p - w);
            if (y < h - 1) visit(p + w);
        }
        out.all.push_back(b);
        if (b.noteLike(w, h)) out.candidates.push_back(b);
    }
    return out;
}

/** The height of one note bar: wide blobs count more, lower heights win over stacks of notes. */
float barHeight(const std::vector<Blob>& cand) {
    auto weighted = [](std::vector<Blob> ids, float frac) {
        std::stable_sort(ids.begin(), ids.end(), [](const Blob& a, const Blob& b) { return a.h() < b.h(); });
        int64_t total = 0, acc = 0;
        for (auto& b : ids) total += b.w();
        for (auto& b : ids) {
            acc += b.w();
            if (static_cast<float>(acc) >= static_cast<float>(total) * frac) return static_cast<float>(b.h());
        }
        return static_cast<float>(ids.back().h());
    };
    const float q = weighted(cand, 0.3f);
    std::vector<Blob> near;
    for (auto& b : cand)
        if (static_cast<float>(b.h()) >= q * 0.7f && static_cast<float>(b.h()) <= q * 1.45f) near.push_back(b);
    return std::max(3.0f, weighted(near, 0.5f));
}

struct Resultant { double length, angle; };

/** How well [values] line up on a grid of [period]: 1 = perfectly. The angle says where it sits. */
Resultant resultant(const Floats& values, float period, const Floats* weights = nullptr) {
    double sx = 0, sy = 0, total = 0;
    for (size_t i = 0; i < values.size(); ++i) {
        const double a = 2 * kPi * static_cast<double>(values[i]) / static_cast<double>(period);
        const double wt = weights != nullptr ? static_cast<double>((*weights)[i]) : 1.0;
        sx += wt * std::cos(a); sy += wt * std::sin(a); total += wt;
    }
    return {std::hypot(sx, sy) / std::max(1e-9, total), std::atan2(sy, sx)};
}

/** Bars about one row tall, and how much each counts: long notes outweigh icons beside the roll. */
std::vector<Blob> singleRows(const std::vector<Blob>& cand, float base, float upTo, Floats& weights) {
    std::vector<Blob> out;
    for (auto& b : cand)
        if (static_cast<float>(b.h()) <= base * upTo && static_cast<float>(b.h()) >= base * 0.6f) {
            out.push_back(b);
            weights.push_back(std::min(static_cast<float>(b.w()), base * 8.0f));
        }
    return out;
}

/** Splits a run of note colour where a narrow darker column (two touching notes' borders) cuts it. */
std::vector<Span> splitRun(int s, int e, const Floats& bright, float rowH) {
    if (static_cast<float>(e - s) < rowH * 0.8f) return {{s, e}};
    const int margin = std::max(2, roundi(rowH * 0.3f));
    const int reach = std::max(3, roundi(rowH));
    auto dark = [&](int x) {
        float l = 0, r = 0;
        for (int i = std::max(s, x - reach); i < x; ++i) l = std::max(l, bright[at(i)]);
        for (int i = x + 1; i <= std::min(e - 1, x + reach); ++i) r = std::max(r, bright[at(i)]);
        return bright[at(x)] < std::min(l, r) * 0.88f;
    };
    std::vector<Span> out;
    int start = s, x = s + margin;
    while (x < e - margin) {
        if (!dark(x)) { ++x; continue; }
        int g = x;
        while (g < e && dark(g)) ++g;
        if (static_cast<float>(g - x) <= std::max(2.0f, rowH * 0.35f) && e - g >= margin) {
            out.push_back({start, x});
            start = g;
            x = g + margin;
        } else x = g;
    }
    out.push_back({start, e});
    return out;
}

/**
 * Two touching notes of one pitch with only a faint border between them: FL writes a name at the
 * start of each note, so a second name inside a bar starts a second note.
 */
void splitAtLabels(Span run, const Floats& bright, const std::vector<int>& ink, float rowH, std::vector<Span>& out) {
    const auto [s, e] = run;
    if (static_cast<float>(e - s) < rowH * 1.5f) { out.push_back(run); return; }
    const int gap = std::max(3, roundi(rowH));
    std::vector<int> starts;
    int lastInk = -1000, clusterStart = -1, clusterCols = 0;
    auto close = [&] {
        if (clusterStart >= 0 && clusterCols >= 3 && static_cast<float>(lastInk - clusterStart + 1) >= rowH * 0.3f)
            starts.push_back(clusterStart);
    };
    for (int x = s; x < e; ++x) {
        if (ink[at(x)] < 2) continue;
        if (x - lastInk > gap) { close(); clusterStart = x; clusterCols = 0; }
        ++clusterCols;
        lastInk = x;
    }
    close();
    int start = s;
    for (int l : starts) {
        if (static_cast<float>(l - start) < rowH * 1.3f || static_cast<float>(e - l) < rowH * 0.5f) continue;
        int best = -1;
        for (int c = std::max(start + 1, l - roundi(rowH * 0.5f)); c < l; ++c)
            if (best < 0 || bright[at(c)] < bright[at(best)]) best = c;
        if (best < 0) continue;
        float left = 0, right = 0;
        for (int i = std::max(start, best - gap); i < best; ++i) left = std::max(left, bright[at(i)]);
        for (int i = best + 1; i <= std::min(e - 1, best + gap); ++i) right = std::max(right, bright[at(i)]);
        if (bright[at(best)] < std::min(left, right) * kDip) {
            out.push_back({start, best});
            start = best + 1;
        }
    }
    out.push_back({start, e});
}

template <typename F> void removeIf(std::vector<Bar>& v, F f) { v.erase(std::remove_if(v.begin(), v.end(), f), v.end()); }
int topRowOf(const std::vector<Bar>& v) { return std::min_element(v.begin(), v.end(), [](auto& a, auto& b) { return a.row < b.row; })->row; }
int lastRowOf(const std::vector<Bar>& v) { return std::max_element(v.begin(), v.end(), [](auto& a, auto& b) { return a.row < b.row; })->row; }
float leftOf(const std::vector<Bar>& v) { return std::min_element(v.begin(), v.end(), [](auto& a, auto& b) { return a.x0 < b.x0; })->x0; }
float rightOf(const std::vector<Bar>& v) { return std::max_element(v.begin(), v.end(), [](auto& a, auto& b) { return a.x1 < b.x1; })->x1; }

/** The keyboard reads as many identical bars near the left edge: drops them and what's left of them. */
void dropKeyboard(std::vector<Bar>& notes, int w, float rowH) {
    const float tol = std::max(3.0f, rowH * 0.2f);
    float edge = -1;
    for (auto& n : notes) {
        if (n.x0 > static_cast<float>(w) * 0.2f) continue;
        const auto same = std::count_if(notes.begin(), notes.end(), [&](const Bar& o) { return std::abs(o.x0 - n.x0) <= tol && std::abs(o.x1 - n.x1) <= tol; });
        if (same >= 8) edge = std::max(edge, n.x1);
    }
    if (edge >= 0) removeIf(notes, [&](const Bar& b) { return b.x1 <= edge + tol || b.x0 < edge - tol; });
}

bool isBlack(int pitch) {
    const int p = mod12(pitch);
    return p == 1 || p == 3 || p == 6 || p == 8 || p == 10;
}

/**
 * Which note row 0 is, read off the black and white keys drawn beside the roll, or off the darker
 * black-key rows behind the notes. Nothing when neither is clear.
 */
std::optional<int> pitchClassFromKeys(const Pixels& px, int w, int h, const Mask& mask, const std::vector<Bar>& notes, float rowH, float rowPhase) {
    const auto half = static_cast<float>(roundi(rowH * 0.25f));
    std::vector<int> rows;
    for (int k = -8; k <= lastRowOf(notes) + 8; ++k) {
        const float c = rowPhase + static_cast<float>(k) * rowH;
        if (c - half >= 0 && c + half < static_cast<float>(h)) rows.push_back(k);
    }
    if (rows.size() < 14) return {};
    auto match = [&](const Floats& v) -> std::pair<int, double> {
        const double n = static_cast<double>(v.size());
        const double mean = std::accumulate(v.begin(), v.end(), 0.0) / n;
        double dev = 0;
        for (float f : v) dev += (f - mean) * (f - mean);
        dev = std::sqrt(dev);
        if (dev < 1e-3) return {0, 0.0};
        int best = 0;
        double bestR = -1;
        for (int pc = 0; pc < 12; ++pc) {
            double km = 0, kd = 0, sum = 0;
            for (int r : rows) km += isBlack(pc - r) ? 0.0 : 1.0;
            km /= n;
            for (size_t i = 0; i < rows.size(); ++i) {
                const double key = (isBlack(pc - rows[i]) ? 0.0 : 1.0) - km;
                kd += key * key;
                sum += (v[i] - mean) * key;
            }
            if (kd < 1e-6) continue;
            const double r = sum / (dev * std::sqrt(kd));
            if (r > bestR) { bestR = r; best = pc; }
        }
        return {best, bestR};
    };
    // The keyboard: columns left of the notes whose brightness follows the keys.
    std::vector<double> votes(12, 0.0);
    int cols = 0;
    const int step = std::max(1, roundi(rowH / 8.0f));
    const int end = static_cast<int>(leftOf(notes));
    for (int x = 0; x < end; x += step) {
        Floats v;
        for (int r : rows) {
            const float c = rowPhase + static_cast<float>(r) * rowH;
            int sum = 0, n = 0;
            for (int y = std::max(0, roundi(c - half)); y <= std::min(h - 1, roundi(c + half)); ++y) { sum += luma(px[at(y * w + x)]); ++n; }
            v.push_back(static_cast<float>(sum) / static_cast<float>(std::max(1, n)));
        }
        const auto [lo, hi] = std::minmax_element(v.begin(), v.end());
        if (*hi - *lo < 40.0f) continue;
        const auto [pc, r] = match(v);
        if (r >= 0.75) { votes[at(pc)] += r; ++cols; }
    }
    const auto best = std::max_element(votes.begin(), votes.end());
    if (cols >= 4 && *best >= std::accumulate(votes.begin(), votes.end(), 0.0) * 0.7) return static_cast<int>(best - votes.begin());
    // No keyboard in the picture: the shading of the rows themselves.
    const int x1 = std::min(w - 1, static_cast<int>(rightOf(notes)));
    Floats shade, seen;
    for (int r : rows) {
        Floats vals;
        const int y = std::clamp(roundi(rowPhase + static_cast<float>(r) * rowH), 1, h - 2);
        for (int x = end; x <= x1; ++x)
            if (!mask[at(y * w + x)])
                vals.push_back(static_cast<float>(luma(px[at((y - 1) * w + x)]) + luma(px[at(y * w + x)]) + luma(px[at((y + 1) * w + x)])) / 3.0f);
        // A long note hides its own row; its neighbours say enough.
        shade.push_back(vals.size() >= 8 ? median(vals) : -1.0f);
        if (shade.back() >= 0) seen.push_back(shade.back());
    }
    if (seen.size() < 14) return {};
    const float fill = average(seen);
    for (auto& s : shade) if (s < 0) s = fill;
    const auto [pc, r] = match(shade);
    if (r >= 0.8) return pc;
    return {};
}

/** Row 0's pitch when nothing names an octave: the picture's keys if seen, else the best C major fit. */
int guessTopPitch(std::optional<int> pitchClass, const std::vector<Bar>& notes) {
    const int maxRow = lastRowOf(notes);
    const int from = maxRow <= 24 ? 60 : 58 - maxRow / 2;
    int bestTop = from + maxRow, bestScore = -1;
    for (int top = from + maxRow; top < from + maxRow + 12; ++top) {
        if (pitchClass) {
            if (mod12(top) == *pitchClass) return top;
            continue;
        }
        int score = 0;
        for (auto& n : notes) score += (isBlack(top - n.row) ? 0 : 4) + (mod12(top - n.row) == 0 ? 1 : 0);
        if (score > bestScore) { bestScore = score; bestTop = top; }
    }
    return bestTop;
}

/** The grid fitted to the note edges by least squares: a small error adds up over bars. */
std::pair<float, float> refineGrid(const Floats& edges, float unit, float phase) {
    float u = unit, p = phase;
    for (int round = 0; round < 3; ++round) {
        int n = 0;
        double sk = 0, sx = 0, skk = 0, skx = 0;
        for (float x : edges) {
            const int k = roundi((x - p) / u);
            if (std::abs(x - p - static_cast<float>(k) * u) > u * 0.25f) continue;
            ++n; sk += k; sx += x; skk += static_cast<double>(k) * k; skx += static_cast<double>(k) * x;
        }
        const double det = n * skk - sk * sk;
        if (n < 3 || det <= 0) break;
        const double nu = (n * skx - sk * sx) / det;
        if (std::abs(nu - unit) > unit * 0.05) break;
        u = static_cast<float>(nu);
        p = static_cast<float>((sx - nu * sk) / n);
    }
    return {u, p};
}

/** Bar width and a bar line's x, from the spacing the note edges share and the grid lines behind them. */
std::pair<float, float> barsFromGrid(const Pixels& px, int w, int h, const Mask& mask, const std::vector<Bar>& notes, float rowH, float rowPhase) {
    const float tol = std::max(2.5f, rowH * 0.3f);
    auto clustersOf = [&](Floats xs) {
        std::sort(xs.begin(), xs.end());
        Floats out, group;
        for (float x : xs) {
            if (!group.empty() && x - group.back() > tol) { out.push_back(average(group)); group.clear(); }
            group.push_back(x);
        }
        if (!group.empty()) out.push_back(average(group));
        return out;
    };
    Floats edges;
    for (auto& n : notes) edges.push_back(n.x0);
    // Note starts are the cleanest edges; ends join in when there are few distinct starts.
    if (clustersOf(edges).size() < 4) for (auto& n : notes) edges.push_back(n.x1 + 1.0f);
    const auto clusters = clustersOf(edges);
    Floats diffs;
    for (size_t i = 1; i < clusters.size(); ++i) diffs.push_back(clusters[i] - clusters[i - 1]);
    float dMin = median(diffs);
    if (diffs.empty()) for (auto& n : notes) dMin = std::max(dMin, n.x1 - n.x0);
    // Largest unit the edges still line up on.
    double bestR = 0;
    std::vector<std::pair<float, double>> fits;
    for (float u = 3.0f; u <= dMin * 1.08f; u *= 1.004f) {
        fits.push_back({u, resultant(edges, u).length});
        bestR = std::max(bestR, fits.back().second);
    }
    float unit = 0;
    for (auto& f : fits) if (f.second >= bestR * 0.92) unit = std::max(unit, f.first);
    if (unit <= 0) unit = std::max(3.0f, dMin);
    float phase = static_cast<float>(resultant(edges, unit).angle / (2 * kPi) * static_cast<double>(unit));
    phase = std::fmod(std::fmod(phase, unit) + unit, unit);

    // Grid-line strength per column: the median down the roll, note pixels left out. A grid line
    // runs the whole height, a note's edge doesn't.
    const int y0 = std::clamp(roundi(rowPhase - rowH * 4), 0, h - 1);
    const int y1 = std::clamp(roundi(rowPhase + static_cast<float>(lastRowOf(notes) + 4) * rowH), y0, h - 1);
    Floats prof(at(w), 0.0f), col;
    for (int x = 3; x < w - 3; ++x) {
        col.clear();
        for (int y = y0; y <= y1; ++y) {
            const size_t p = at(y * w + x);
            if (mask[p] || mask[p - 3] || mask[p + 3]) continue;
            col.push_back(static_cast<float>(luma(px[p])) - static_cast<float>(luma(px[p - 2]) + luma(px[p + 2])) / 2.0f);
        }
        if (static_cast<int>(col.size()) > (y1 - y0) / 4) {
            const auto mid = col.begin() + static_cast<std::ptrdiff_t>(col.size() / 2);
            std::nth_element(col.begin(), mid, col.end());
            prof[at(x)] = std::abs(*mid);
        } else prof[at(x)] = -1.0f;
    }
    const float xMin = leftOf(notes), xMax = rightOf(notes), first = xMin;
    const int lo = 3, hi = w - 4;
    Floats lines;
    for (int x = lo; x <= hi; ++x) if (prof[at(x)] >= 0) lines.push_back(prof[at(x)]);
    const float mean = average(lines) + 1e-3f;
    /** The strongest line within [reach] of x; -1 where notes hide it. */
    auto lineNear = [&](float x, int reach) {
        const int i = roundi(x);
        if (i - reach < lo || i + reach > hi) return -1.0f;
        float best = -1.0f;
        for (int k = i - reach; k <= i + reach; ++k) {
            if (prof[at(k)] < 0) return -1.0f;
            best = std::max(best, prof[at(k)]);
        }
        return best;
    };
    // For each spacing (in units): how strong its lines are, and where they sit. Ties go to the
    // lines that the first note starts on: a riff usually starts on a bar.
    struct Level { float ratio, x, lead; };
    std::map<int, Level> levels;
    const int wide = std::max(1, roundi(unit * 0.12f));
    for (int m : {1, 2, 4, 8, 16, 32}) {
        const float bw = unit * static_cast<float>(m);
        if (bw > static_cast<float>(w) * 1.2f) break;
        Floats scores;
        for (int j = 0; j < m; ++j) {
            float x = phase + static_cast<float>(j) * unit;
            x -= std::ceil((x - (xMin - bw)) / bw) * bw;
            Floats vals;
            for (; x <= xMax + bw; x += bw) { const float v = lineNear(x, wide); if (v >= 0) vals.push_back(v); }
            scores.push_back(vals.size() >= 2 ? median(vals) : 0.0f);
        }
        const float top = *std::max_element(scores.begin(), scores.end());
        int pick = 0;
        float pickD = FLT_MAX;
        for (int j = 0; j < m; ++j) {
            if (scores[at(j)] < top * 0.7f) continue;
            const float x = phase + static_cast<float>(j) * unit;
            const float d = std::abs(std::fmod(std::fmod(first - x, bw) + bw * 1.5f, bw) - bw * 0.5f);
            if (d < pickD) { pickD = d; pick = j; }
        }
        // How far these lines stand out from the other three beats' lines.
        float others = 0;
        if (m % 4 == 0) for (int b = 1; b < 4; ++b) others = std::max(others, scores[at((pick + b * m / 4) % m)]);
        levels[m] = {top / mean, phase + static_cast<float>(pick) * unit, m % 4 == 0 ? scores[at(pick)] / (others + 0.5f) : FLT_MAX};
    }
    // FL's grid has a line on every step (16 to a 4/4 bar). The notes may all sit on half bars or
    // on 1/32s, so try each spacing they allow as "one step" and keep the one the grid agrees with:
    // lines on every step, nothing halfway between steps, stronger lines on every 4th (the beats).
    const int near = std::max(1, roundi(rowH * 0.08f));
    auto typical = [&](float start, float step) -> std::optional<float> {
        Floats vals;
        for (float x = start - std::floor((start - xMin) / step) * step; x <= xMax; x += step) {
            const float v = lineNear(x, near);
            if (v >= 0) vals.push_back(v);
        }
        if (vals.size() < 2) return {};
        // The middle half: a few smeared or doubled lines don't count.
        std::sort(vals.begin(), vals.end());
        const auto cut = static_cast<std::ptrdiff_t>(vals.size() / 4);
        return average(Floats(vals.begin() + cut, vals.end() - cut));
    };
    Floats all;
    for (int x = roundi(xMin); x <= roundi(xMax); ++x) { const float v = lineNear(static_cast<float>(x), near); if (v >= 0) all.push_back(v); }
    std::sort(all.begin(), all.end());
    const float blank = (all.empty() ? 0.0f : all[all.size() * 3 / 10]) + 0.5f; // what "no line" looks like
    auto strength = [&](std::optional<float> v) { return std::clamp(std::log((v.value_or(0.0f) + 0.5f) / blank), -0.5f, 1.5f); };
    const auto [fineUnit, finePhase] = refineGrid(edges, unit, phase);
    float stepPx = unit, bestStep = -FLT_MAX;
    for (float d : {0.5f, 1.0f, 2.0f, 3.0f, 4.0f, 6.0f, 8.0f, 12.0f, 16.0f}) {
        const float s = fineUnit / d;
        if (s < 4.0f || s * 16 > static_cast<float>(w) * 1.2f) continue;
        const float on = strength(typical(finePhase + s, s * 2));
        const float halves = s >= 8.0f ? std::max(0.0f, strength(typical(finePhase + s / 2, s))) : 0.0f;
        std::optional<float> beats[4];
        for (int j = 0; j < 4; ++j) beats[j] = typical(finePhase + static_cast<float>(j) * s, s * 4);
        float beat = 0;
        if (beats[0] && beats[1] && beats[2] && beats[3])
            for (int j = 0; j < 4; ++j) {
                const float rest = std::max({*beats[(j + 1) % 4], *beats[(j + 2) % 4], *beats[(j + 3) % 4]});
                beat = std::max(beat, std::log((*beats[j] + 0.5f) / (rest + 0.5f)));
            }
        const float score = on - halves + 1.5f * std::min(1.0f, beat) * std::clamp(on * 1.5f, 0.0f, 1.0f);
        if (score > bestStep) { bestStep = score; stepPx = s; }
    }
    const float bw = stepPx * 16;
    const int m = roundi(bw / unit);
    // Bar lines drawn stronger than every other beat's line say where bars start; otherwise the first note does.
    const auto bar = levels.find(m), beat = levels.find(m / 4);
    if (bar != levels.end() && beat != levels.end() && bar->second.ratio >= 1.3f * beat->second.ratio && bar->second.ratio >= 1.6f && bar->second.lead >= 1.3f)
        return {bw, bar->second.x};
    return {bw, finePhase + static_cast<float>(roundi((first - finePhase) / stepPx)) * stepPx};
}

/** The bar numbers above the notes: a bar line's x (pretty much), the bar width, the line they're on. */
struct Ruler { float x, width, y; };

/**
 * Finds the ruler by its shape, without reading it: small marks the size of digits on one line, one
 * at every bar. Marks on the notes themselves (their names) don't count.
 */
std::optional<Ruler> findRuler(const Pixels& px, int w, int h, const std::vector<Bar>& notes, float rowH, float rowPhase) {
    std::vector<int> rows;
    for (auto& n : notes) rows.push_back(n.row);
    std::nth_element(rows.begin(), rows.begin() + static_cast<std::ptrdiff_t>(rows.size() / 2), rows.end());
    const int bottom = std::clamp(roundi(rowPhase + static_cast<float>(rows[rows.size() / 2]) * rowH), 0, h);
    // What stands out from its own line of pixels.
    std::vector<uint8_t> mark(at(bottom * w), 0);
    std::vector<int> line(at(w));
    for (int y = 0; y < bottom; ++y) {
        for (int x = 0; x < w; ++x) line[at(x)] = roundi(static_cast<float>(luma(px[at(y * w + x)])));
        auto sorted = line;
        std::nth_element(sorted.begin(), sorted.begin() + w / 2, sorted.end());
        for (int x = 0; x < w; ++x) mark[at(y * w + x)] = std::abs(line[at(x)] - sorted[at(w / 2)]) > 34;
    }
    for (auto& n : notes) {
        if (n.x1 - n.x0 < rowH * 1.5f) continue;
        const float c = rowPhase + static_cast<float>(n.row) * rowH;
        for (int y = std::max(0, roundi(c - rowH / 2)); y <= std::min(bottom - 1, roundi(c + rowH / 2)); ++y)
            for (int x = std::max(0, roundi(n.x0) - 2); x <= std::min(w - 1, roundi(n.x1) + 2); ++x) mark[at(y * w + x)] = 0;
    }
    struct Box { int x0, x1, y0, y1; };
    std::vector<Box> digits;
    std::vector<int> stack;
    const int tallest = roundi(rowH * 0.8f); // a short note fills its row, a digit doesn't
    for (int p0 = 0; p0 < bottom * w; ++p0) {
        if (!mark[at(p0)]) continue;
        Box b{w, 0, h, 0};
        mark[at(p0)] = 0;
        stack.assign(1, p0);
        while (!stack.empty()) {
            const int p = stack.back(), x = p % w, y = p / w;
            stack.pop_back();
            b = {std::min(b.x0, x), std::max(b.x1, x), std::min(b.y0, y), std::max(b.y1, y)};
            for (int yy = std::max(0, y - 1); yy <= std::min(bottom - 1, y + 1); ++yy)
                for (int xx = std::max(0, x - 1); xx <= std::min(w - 1, x + 1); ++xx)
                    if (mark[at(yy * w + xx)]) { mark[at(yy * w + xx)] = 0; stack.push_back(yy * w + xx); }
        }
        const int bh = b.y1 - b.y0 + 1, bw = b.x1 - b.x0 + 1;
        if (bh >= 5 && bh <= tallest && bw <= bh * 1.3f) digits.push_back(b);
    }
    std::sort(digits.begin(), digits.end(), [](const Box& a, const Box& b) { return a.x0 < b.x0; });
    // Digits side by side are one number.
    std::vector<Box> numbers;
    for (auto& d : digits) {
        bool joined = false;
        for (auto it = numbers.rbegin(); it != numbers.rend() && !joined; ++it) {
            const int bh = it->y1 - it->y0 + 1;
            if (std::abs(d.y0 - it->y0) > 2 || std::abs(d.y1 - it->y1) > 2 || d.x0 - it->x1 > std::max(2, bh * 2 / 5)) continue;
            it->x1 = std::max(it->x1, d.x1);
            joined = true;
        }
        if (!joined) numbers.push_back(d);
    }
    std::optional<Ruler> best;
    int bestHits = 0;
    const float tol = std::max(2.0f, rowH * 0.2f);
    for (size_t i = 0; i < numbers.size(); ++i) {
        const auto& a = numbers[i];
        const auto height = static_cast<float>(a.y1 - a.y0 + 1);
        std::vector<float> xs;
        for (auto& b : numbers)
            if (std::abs((b.y0 + b.y1) - (a.y0 + a.y1)) <= 4 && std::abs(static_cast<float>(b.y1 - b.y0 + 1) - height) <= std::max(2.5f, height * 0.25f))
                xs.push_back(static_cast<float>(b.x0));
        if (xs.size() < 3 || xs.size() > 200) continue;
        for (float other : xs) {
            const float x0 = static_cast<float>(a.x0), d = other - x0;
            if (d < rowH * 3) continue;
            std::map<int, float> hits;
            for (float x : xs) {
                const int k = roundi((x - x0) / d);
                if (std::abs(x - x0 - static_cast<float>(k) * d) <= tol) hits.emplace(k, x);
            }
            const int n = static_cast<int>(hits.size()), span = hits.rbegin()->first - hits.begin()->first + 1;
            if (n < 3 || n * 4 < span * 3 || n * 5 < static_cast<int>(xs.size()) * 3 || n <= bestHits) continue;
            double sk = 0, sx = 0, skk = 0, skx = 0;
            for (auto [k, x] : hits) { sk += k; sx += x; skk += static_cast<double>(k) * k; skx += static_cast<double>(k) * x; }
            const double slope = (n * skx - sk * sx) / (n * skk - sk * sk);
            bestHits = n;
            best = Ruler{static_cast<float>((sx - slope * sk) / n), static_cast<float>(slope), static_cast<float>(a.y0 + a.y1) / 2};
        }
    }
    return best;
}

/** The bar grid from the ruler, set exactly on the note starts. */
std::pair<float, float> barsFromRuler(const Ruler& ruler, const std::vector<Bar>& notes) {
    Floats starts;
    for (auto& n : notes) starts.push_back(n.x0);
    const float step = ruler.width / 16;
    // FL writes a number at its bar line or a little right of it.
    const auto phase = static_cast<float>(resultant(starts, step).angle / (2 * kPi) * static_cast<double>(step));
    const float line = phase + std::floor((ruler.x - phase) / step + 0.35f) * step;
    const auto [unit, x] = refineGrid(starts, step, line);
    return {unit * 16, x};
}

} // namespace

float tiltDegrees(const Pixels& px, int w, int h, std::optional<uint32_t> noteColour) {
    const auto b = findBlobs(noteMask(px, noteColour), px, w, h);
    if (b.candidates.size() < 3) return 0;
    const float base = barHeight(b.candidates);
    Floats weights;
    const auto singles = singleRows(b.candidates, base, 1.6f, weights);
    if (singles.size() < 3) return 0;
    const auto [lo, hi] = std::minmax_element(singles.begin(), singles.end(), [](auto& p, auto& q) { return p.cx() < q.cx(); });
    if (hi->cx() - lo->cx() < base * 3) return 0;
    // Turn the row grid until the note bars' centres sit on it best. Seen through a slight tilt a
    // bar looks a little taller, so the row height is searched for too.
    Floats v(singles.size());
    float bestDeg = 0;
    double bestScore = -1;
    for (int i = -120; i <= 120; ++i) {
        const float deg = static_cast<float>(i) * 0.05f;
        const auto t = static_cast<float>(std::tan(deg * kPi / 180));
        for (size_t k = 0; k < v.size(); ++k) v[k] = singles[k].cy() - singles[k].cx() * t;
        for (float r = base * 0.75f; r <= base * 1.5f; r += std::max(0.05f, base * 0.006f)) {
            const double score = resultant(v, r, &weights).length - std::abs(deg) * 0.002;
            if (score > bestScore) { bestScore = score; bestDeg = deg; }
        }
    }
    return bestScore > 0.6 ? bestDeg : 0;
}

Pixels rotate(const Pixels& px, int w, int h, float degrees) {
    if (std::abs(degrees) < 0.05f) return px;
    Pixels out(px.size(), 0xFF000000u);
    const double a = degrees * kPi / 180, c = std::cos(a), s = std::sin(a);
    const double cx = (w - 1) / 2.0, cy = (h - 1) / 2.0;
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const double dx = x - cx, dy = y - cy;
            const int sx = static_cast<int>(std::floor(c * dx + s * dy + cx + 0.5));
            const int sy = static_cast<int>(std::floor(-s * dx + c * dy + cy + 0.5));
            if (sx >= 0 && sx < w && sy >= 0 && sy < h) out[at(y * w + x)] = px[at(sy * w + sx)];
        }
    return out;
}

std::optional<Scan> scan(const Pixels& px, int w, int h, std::optional<uint32_t> noteColour) {
    if (w < 16 || h < 16 || px.size() != at(w) * at(h)) return {};
    const auto mask = noteMask(px, noteColour);
    const auto b = findBlobs(mask, px, w, h);
    if (b.candidates.empty()) return {};

    // ---- row height: the shortest common note-bar height, refined on the row centres.
    const float base = barHeight(b.candidates);
    Floats weights, centres;
    for (auto& s : singleRows(b.candidates, base, 1.45f, weights)) centres.push_back(s.cy());
    float rowH = base + 1.0f;
    if (centres.size() >= 3) {
        const auto [lo, hi] = std::minmax_element(centres.begin(), centres.end());
        if (*hi - *lo > base * 2.5f) {
            double best = -1;
            for (float r = base * 0.75f; r <= base * 1.5f; r += std::max(0.02f, base * 0.0025f)) {
                const double score = resultant(centres, r, &weights).length - std::abs(r - (base + 1.0f)) / base * 0.02;
                if (score > best) { best = score; rowH = r; }
            }
        }
    }
    float rowPhase = static_cast<float>(resultant(centres, rowH, &weights).angle / (2 * kPi) * static_cast<double>(rowH));
    rowPhase = std::fmod(std::fmod(rowPhase, rowH) + rowH, rowH);

    // ---- core note pixels: blobs the right height, minus their darker borders and text.
    std::vector<int> coreMin(b.all.size(), 1 << 20); // out of reach = not a note
    for (size_t i = 0; i < b.all.size(); ++i) {
        const auto& c = b.all[i];
        const auto bh = static_cast<float>(c.h());
        if (!c.noteLike(w, h) || bh < rowH * 0.5f) continue;
        if (static_cast<float>(c.w()) < rowH * 0.6f && bh > rowH * 1.6f) continue; // velocity stems and other upright lines
        coreMin[i] = static_cast<int>(static_cast<double>(c.sumV / c.area) * 0.72);
    }
    auto core = [&](int x, int y) {
        const size_t p = at(y * w + x);
        const int l = b.label[p];
        return l >= 0 && value(px[p]) >= coreMin[at(l)];
    };

    // ---- read each row across.
    std::vector<Bar> notes;
    const int firstRow = static_cast<int>(std::ceil((rowH * 0.5f - rowPhase) / rowH));
    const int lastRow = static_cast<int>(std::floor((static_cast<float>(h) - rowH * 0.5f - rowPhase) / rowH));
    std::vector<uint8_t> on(at(w)), solid(at(w));
    std::vector<int> ink(at(w));
    Floats bright(at(w));
    for (int k = firstRow; k <= lastRow; ++k) {
        const float c = rowPhase + static_cast<float>(k) * rowH;
        const int tA = std::max(0, roundi(c - 0.40f * rowH)), tB = std::max(tA, roundi(c - 0.18f * rowH));
        const int bA = std::min(h - 1, roundi(c + 0.18f * rowH)), bB = std::max(bA, std::min(h - 1, roundi(c + 0.40f * rowH)));
        const int mA = std::max(0, roundi(c - 0.42f * rowH)), mB = std::min(h - 1, roundi(c + 0.42f * rowH));
        const int iA = std::max(0, roundi(c - 0.3f * rowH)), iB = std::min(h - 1, roundi(c + 0.3f * rowH));
        bool any = false;
        for (int x = 0; x < w; ++x) {
            int t = 0, bt = 0, p1 = 0, p2 = 0, p3 = 0, dark = 0;
            for (int y = tA; y <= tB; ++y) t += core(x, y);
            for (int y = bA; y <= bB; ++y) bt += core(x, y);
            for (int y = mA; y <= mB; ++y) {
                if (!core(x, y)) continue;
                const int v = value(px[at(y * w + x)]);
                if (v > p1) { p3 = p2; p2 = p1; p1 = v; } else if (v > p2) { p3 = p2; p2 = v; } else if (v > p3) p3 = v;
            }
            const bool top = static_cast<float>(t) / static_cast<float>(tB - tA + 1) >= 0.5f;
            const bool bottom = static_cast<float>(bt) / static_cast<float>(bB - bA + 1) >= 0.5f;
            // Note names darken one band, not both: a column is note if either band is.
            on[at(x)] = top || bottom;
            solid[at(x)] = top && bottom;
            // The border between two touching notes darkens the whole column; a letter doesn't.
            bright[at(x)] = static_cast<float>(p1 + p2 + p3) / 3.0f;
            const float inkBelow = bright[at(x)] * kInk;
            for (int y = iA; y <= iB; ++y) dark += static_cast<float>(value(px[at(y * w + x)])) < inkBelow;
            ink[at(x)] = dark;
            any = any || on[at(x)];
        }
        if (!any) continue;
        for (int x = 0; x < w;) {
            if (!on[at(x)]) { ++x; continue; }
            int e = x;
            while (e < w && on[at(e)]) ++e;
            std::vector<Span> parts;
            for (auto run : splitRun(x, e, bright, rowH)) splitAtLabels(run, bright, ink, rowH, parts);
            for (auto [s, t] : parts) {
                const auto len = static_cast<float>(t - s);
                // Short bars must be note-shaped top to bottom (not a playhead arrow or icon).
                const bool shape = len >= rowH * 0.6f || std::count(solid.begin() + s, solid.begin() + t, uint8_t{1}) * 10 >= (t - s) * 7;
                if (len >= std::max(3.0f, rowH * 0.3f) && shape) notes.push_back({static_cast<float>(s), static_cast<float>(t), k});
            }
            x = e;
        }
    }
    dropKeyboard(notes, w, rowH);
    // A bright keyboard drawn as one tall block on the left: nothing left of its edge is a note.
    int keysEdge = -1;
    for (auto& c : b.all)
        if (static_cast<float>(c.h()) >= static_cast<float>(h) * 0.35f && static_cast<float>(c.minX) < static_cast<float>(w) * 0.2f
            && static_cast<float>(c.w()) < static_cast<float>(w) * 0.25f) keysEdge = std::max(keysEdge, c.maxX);
    if (keysEdge >= 0) removeIf(notes, [&](const Bar& n) { return n.x0 < static_cast<float>(keysEdge - 2); });

    // Something bright in the very top strip, well above every other note, is FL's toolbar.
    while (!notes.empty()) {
        const int top = topRowOf(notes);
        int next = 1 << 20;
        for (auto& n : notes) if (n.row > top) next = std::min(next, n.row);
        if (next == 1 << 20 || next - top < 4 || rowPhase + static_cast<float>(top) * rowH >= static_cast<float>(h) * 0.08f) break;
        removeIf(notes, [&](const Bar& n) { return n.row == top; });
    }
    if (notes.empty()) return {};
    // Nothing above the bar numbers is a note either (toolbar icons, the song overview).
    auto ruler = findRuler(px, w, h, notes, rowH, rowPhase);
    if (ruler) {
        const auto above = [&](const Bar& n) { return rowPhase + static_cast<float>(n.row) * rowH < ruler->y + rowH * 0.5f; };
        if (std::count_if(notes.begin(), notes.end(), above) * 2 < static_cast<int>(notes.size())) removeIf(notes, above);
        else ruler.reset();
    }

    Scan out;
    // Row 0 is the top note's row.
    const int top = topRowOf(notes);
    for (auto& n : notes) n.row -= top;
    rowPhase += static_cast<float>(top) * rowH;
    out.rowHeight = rowH;
    out.rowPhase = rowPhase;
    out.pitchClass = pitchClassFromKeys(px, w, h, mask, notes, rowH, rowPhase);
    out.topPitch = guessTopPitch(out.pitchClass, notes);
    auto [barW, barX] = barsFromGrid(px, w, h, mask, notes, rowH, rowPhase);
    // Zoomed far out FL only numbers some bars: then the numbers have to agree with the grid lines.
    if (ruler && (ruler->width >= rowH * 5 || std::abs(ruler->width - barW) < barW * 0.05f)) std::tie(barW, barX) = barsFromRuler(*ruler, notes);
    out.barWidth = barW;
    // Bar 1 = the first bar holding notes.
    out.barX = barX + std::floor((leftOf(notes) - barX + barW * 0.02f) / barW) * barW;
    out.notes = std::move(notes);
    return out;
}

} // namespace photo
