#include "RollView.h"
#include "Look.h"

RollView::RollView(RollModel& m, PreviewSynth& s) : model_(m), synth_(s) {
    setWantsKeyboardFocus(true);
    model_.addChangeListener(this);
    shownPicture_ = model_.picture();
    startTimerHz(30);
}

RollView::~RollView() { model_.removeChangeListener(this); }

void RollView::changeListenerCallback(juce::ChangeBroadcaster*) {
    // A picture was just read, or another one came back: show it all.
    if (model_.picture() != shownPicture_ || (wasBusy_ && !model_.busy())) {
        shownPicture_ = model_.picture();
        movePicture(false);
        fit();
    }
    wasBusy_ = model_.busy();
    if (synth_.playing()) synth_.update(model_.notes());
    repaint();
}

void RollView::timerCallback() {
    const bool playing = synth_.playing();
    if (playing || wasPlaying_) repaint();
    wasPlaying_ = playing;
}

void RollView::fit() {
    const auto area = getLocalBounds().toFloat().withTrimmedLeft(kKeys).withTrimmedTop(kRuler);
    if (area.getWidth() < 20 || area.getHeight() < 20) return;
    fitted_ = true;
    const auto& g = model_.grid();
    juce::Rectangle<float> show;
    if (model_.notes().empty() && model_.picture().isValid()) {
        show = model_.picture().getBounds().toFloat();
    } else {
        int low = 60, high = 72, end = kTicksPerBar * 4;
        if (!model_.notes().empty()) {
            low = 127; high = 0; end = kTicksPerBar;
            for (auto& n : model_.notes()) { low = juce::jmin(low, n.pitch); high = juce::jmax(high, n.pitch); end = juce::jmax(end, n.end()); }
        }
        show = juce::Rectangle<float>::leftTopRightBottom(g.xOf(0), g.yOf(high + 2), g.xOf(static_cast<float>(end)) + g.barWidth * 0.1f, g.yOf(low - 2));
    }
    zoom_ = juce::jlimit(0.05f, 8.0f, juce::jmin(area.getWidth() / show.getWidth(), area.getHeight() / show.getHeight()));
    pan_ = {area.getX() - show.getX() * zoom_, area.getCentreY() - show.getCentreY() * zoom_};
    repaint();
}

void RollView::pickColour(bool on) {
    if (picking_ == on) return;
    picking_ = on;
    setMouseCursor(on ? juce::MouseCursor::CrosshairCursor : juce::MouseCursor::NormalCursor);
    repaint();
    if (on) moving_ = false;
    if (onModeChanged) onModeChanged();
}

void RollView::movePicture(bool on) {
    if (moving_ == on) return;
    moving_ = on;
    if (on) picking_ = false;
    setMouseCursor(on ? juce::MouseCursor::DraggingHandCursor : juce::MouseCursor::NormalCursor);
    if (onModeChanged) onModeChanged();
}

// ---------------------------------------------------------------- drawing

juce::Rectangle<float> RollView::boundsOf(const RollNote& n) const {
    const auto& g = model_.grid();
    const auto a = toView(g.xOf(static_cast<float>(n.start)), g.yOf(n.pitch) - g.rowHeight / 2);
    const auto b = toView(g.xOf(static_cast<float>(n.end())), g.yOf(n.pitch) + g.rowHeight / 2);
    return juce::Rectangle<float>(a, b);
}

juce::Point<float> RollView::pointAt(float tick, int pitch) const { return toView(model_.grid().xOf(tick), model_.grid().yOf(pitch)); }

void RollView::paint(juce::Graphics& g) {
    const auto& grid = model_.grid();
    const auto area = getLocalBounds().withTrimmedLeft(kKeys).withTrimmedTop(kRuler);
    const float rowH = grid.rowHeight * zoom_;
    const int highest = juce::jmin(127, grid.pitchOf(toPicture(area.getTopLeft().toFloat()).y) + 1);
    const int lowest = juce::jmax(0, grid.pitchOf(toPicture(area.getBottomLeft().toFloat()).y) - 1);
    const bool picture = pictureShown_ && model_.picture().isValid();
    g.fillAll(look::roll);

    {
        juce::Graphics::ScopedSaveState clip(g);
        g.reduceClipRegion(area);
        if (picture) {
            g.setOpacity(0.75f);
            g.drawImageTransformed(model_.picture(), juce::AffineTransform::scale(zoom_).translated(pan_));
        } else {
            for (int p = lowest; p <= highest; ++p) {
                const float y = toView(0, grid.yOf(p)).y - rowH / 2;
                g.setColour(juce::MidiMessage::isMidiNoteBlack(p) ? look::rowBlack : look::rowWhite);
                g.fillRect(static_cast<float>(area.getX()), y, static_cast<float>(area.getWidth()), rowH - 0.5f);
            }
        }
        // Bars and beats (steps too when there's room).
        const float stepW = grid.barWidth * zoom_ / 16.0f;
        const int every = stepW >= 9 ? 1 : stepW * 4 >= 9 ? 4 : 16;
        const float left = grid.tickOf(toPicture(area.getTopLeft().toFloat()).x), right = grid.tickOf(toPicture(area.getTopRight().toFloat()).x);
        for (int s = juce::jmax(0, static_cast<int>(left / kTicksPerStep) / every * every); static_cast<float>(s * kTicksPerStep) <= right; s += every) {
            const float x = toView(grid.xOf(static_cast<float>(s * kTicksPerStep)), 0).x;
            const bool bar = s % 16 == 0;
            g.setColour(look::bars.withAlpha(bar ? 0.8f : s % 4 == 0 ? 0.28f : 0.1f));
            g.fillRect(x - (bar ? 0.75f : 0.5f), static_cast<float>(area.getY()), bar ? 1.5f : 1.0f, static_cast<float>(area.getHeight()));
        }
        // The notes.
        for (auto& n : model_.notes()) {
            const auto r = boundsOf(n).reduced(0.5f);
            if (!r.intersects(area.toFloat())) continue;
            const auto colour = n.selected ? look::selected : look::accent;
            g.setColour(colour.withAlpha(picture ? 0.62f : 0.9f));
            g.fillRoundedRectangle(r, 2.5f);
            g.setColour(colour.brighter(0.4f));
            g.drawRoundedRectangle(r, 2.5f, 1.2f);
            if (r.getHeight() >= 11 && r.getWidth() >= 24) {
                g.setColour(juce::Colours::black);
                g.setFont(look::font(juce::jmin(12.0f, r.getHeight() - 1), true));
                g.drawText(look::noteName(n.pitch), r.withTrimmedLeft(4), juce::Justification::centredLeft, false);
            }
        }
        if (drag_ == Drag::Select) {
            g.setColour(look::selected.withAlpha(0.2f));
            g.fillRect(marquee_);
            g.setColour(look::selected);
            g.drawRect(marquee_, 1.0f);
        }
        if (synth_.playing()) {
            g.setColour(juce::Colours::white);
            g.fillRect(toView(grid.xOf(synth_.position()), 0).x - 0.75f, static_cast<float>(area.getY()), 1.5f, static_cast<float>(area.getHeight()));
        }
        if (model_.notes().empty() && !model_.picture().isValid() && !model_.busy()) {
            g.setColour(look::text);
            g.setFont(look::font(18.0f, true));
            auto box = area.withSizeKeepingCentre(area.getWidth() - 40, 110);
            g.drawFittedText("Drop a picture of a piano roll here", box.removeFromTop(32), juce::Justification::centred, 1);
            g.setColour(look::dim);
            g.setFont(look::font(14.0f));
            g.drawFittedText("Or use Choose picture, or take a screenshot and press Paste picture.\nYou can also just click to draw notes.", box, juce::Justification::centredTop, 3);
        }
        if (model_.busy()) {
            g.setColour(look::bg.withAlpha(0.7f));
            g.fillRect(area);
            g.setColour(look::text);
            g.setFont(look::font(18.0f, true));
            g.drawText("Reading the notes...", area, juce::Justification::centred);
        }
    }

    // The keys.
    {
        juce::Graphics::ScopedSaveState clip(g);
        g.reduceClipRegion(0, kRuler, kKeys, getHeight() - kRuler);
        for (int p = lowest; p <= highest; ++p) {
            const bool black = juce::MidiMessage::isMidiNoteBlack(p);
            const juce::Rectangle<float> key(0, toView(0, grid.yOf(p)).y - rowH / 2, static_cast<float>(kKeys - 2), rowH - 0.5f);
            g.setColour(black ? look::keyBlack : look::keyWhite);
            g.fillRect(key);
            if (p % 12 == 0 && rowH >= 7) {
                g.setColour(juce::Colours::black);
                g.setFont(look::font(juce::jmin(11.0f, rowH), true));
                g.drawText(look::noteName(p), key.withTrimmedRight(3), juce::Justification::centredRight, false);
            }
        }
    }
    // The bar numbers.
    g.setColour(look::card);
    g.fillRect(0, 0, getWidth(), kRuler);
    juce::Graphics::ScopedSaveState clip(g);
    g.reduceClipRegion(kKeys, 0, getWidth() - kKeys, kRuler);
    g.setFont(look::font(13.0f, true));
    const float barW = grid.barWidth * zoom_;
    const int skip = barW >= 26 ? 1 : barW >= 7 ? 4 : 16;
    for (int bar = 0; bar < 1000; bar += skip) {
        const float x = barLineX(bar);
        if (x > static_cast<float>(getWidth())) break;
        g.setColour(look::bars);
        g.fillRect(x - 0.75f, 0.0f, 1.5f, static_cast<float>(kRuler));
        g.drawText(juce::String(bar + 1), juce::Rectangle<float>(x + 4, 0, 40, static_cast<float>(kRuler)), juce::Justification::centredLeft, false);
    }
}

// ---------------------------------------------------------------- the mouse

int RollView::noteAt(juce::Point<float> p) const {
    const auto& notes = model_.notes();
    // The one drawn last is on top.
    for (int i = static_cast<int>(notes.size()) - 1; i >= 0; --i)
        if (boundsOf(notes[static_cast<size_t>(i)]).contains(p)) return i;
    return -1;
}

bool RollView::onRightEdge(int note, juce::Point<float> p) const {
    const auto r = boundsOf(model_.notes()[static_cast<size_t>(note)]);
    return p.x >= r.getRight() - juce::jmin(8.0f, r.getWidth() / 3);
}

int RollView::snapDown(float tick) const {
    return juce::jmax(0, static_cast<int>(std::floor(tick / static_cast<float>(model_.snap()))) * model_.snap());
}

void RollView::touch() {
    if (touched_) return;
    touched_ = true;
    model_.checkpoint();
}

void RollView::eraseAt(juce::Point<float> p) {
    const int i = noteAt(p);
    if (i < 0) return;
    touch();
    model_.edit().erase(model_.edit().begin() + i);
    model_.changed();
}

void RollView::mouseDown(const juce::MouseEvent& e) {
    grabKeyboardFocus();
    if (model_.busy()) return;
    drag_ = Drag::None;
    touched_ = false;
    from_ = last_ = e.position;
    const auto& grid = model_.grid();
    const auto at = toPicture(e.position);

    if (picking_) {
        const int x = static_cast<int>(at.x), y = static_cast<int>(at.y);
        const bool inside = model_.picture().isValid() && model_.picture().getBounds().contains(x, y) && e.x >= kKeys && e.y >= kRuler;
        pickColour(false);
        if (inside) model_.useNoteColour(model_.picture().getPixelAt(x, y));
        return;
    }
    if (e.mods.isMiddleButtonDown()) { drag_ = Drag::Pan; panFrom_ = pan_; return; }
    if (e.y < kRuler) {
        if (e.x < kKeys) return;
        // The nearest bar number: 1 slides the bars, the others stretch them from bar 1.
        drag_ = Drag::Bars;
        gridBefore_ = grid;
        before_ = model_.notes();
        dragBar_ = juce::jmax(0, juce::roundToInt(grid.tickOf(at.x) / static_cast<float>(kTicksPerBar)));
        return;
    }
    if (e.x < kKeys) {
        drag_ = Drag::Keys;
        heard_ = juce::jlimit(0, 127, grid.pitchOf(at.y));
        synth_.audition(heard_);
        return;
    }
    if ((moving_ || e.mods.isAltDown()) && model_.picture().isValid() && !e.mods.isRightButtonDown()) {
        drag_ = Drag::Picture;
        gridBefore_ = grid;
        panFrom_ = pan_;
        before_ = model_.notes();
        leftOut_ = 0;
        return;
    }
    if (e.mods.isRightButtonDown()) { drag_ = Drag::Erase; eraseAt(e.position); return; }

    int i = noteAt(e.position);
    auto& notes = model_.edit();
    if (i < 0) {
        if (e.mods.isCommandDown()) {
            drag_ = Drag::Select;
            marquee_ = {};
            return;
        }
        const bool hadSelection = model_.anySelected();
        for (auto& n : notes) n.selected = false;
        if (hadSelection) { model_.changed(); return; } // the first click just lets go of the selection
        touch();
        RollNote n;
        n.start = snapDown(grid.tickOf(at.x));
        n.length = lastLength_;
        n.pitch = juce::jlimit(0, 127, grid.pitchOf(at.y));
        notes.push_back(n);
        i = static_cast<int>(notes.size()) - 1;
        heard_ = n.pitch;
        synth_.audition(n.pitch);
        model_.changed();
        drag_ = Drag::Move;
    } else {
        auto& n = notes[static_cast<size_t>(i)];
        if (e.mods.isCommandDown() || e.mods.isShiftDown()) {
            n.selected = !n.selected;
            model_.changed();
            return;
        }
        if (!n.selected) for (auto& o : notes) o.selected = false;
        lastLength_ = n.length;
        heard_ = n.pitch;
        synth_.audition(n.pitch);
        drag_ = onRightEdge(i, e.position) ? Drag::Resize : Drag::Move;
        repaint();
    }
    // What a drag works on: the selection if the note is in it, else just the note.
    before_ = notes;
    if (!notes[static_cast<size_t>(i)].selected)
        for (size_t k = 0; k < before_.size(); ++k) before_[k].selected = static_cast<int>(k) == i;
}

void RollView::mouseDrag(const juce::MouseEvent& e) {
    const auto moved = e.position - from_;
    auto& grid = model_.grid();
    switch (drag_) {
        case Drag::None: break;
        case Drag::Pan: pan_ = panFrom_ + moved; repaint(); break;
        case Drag::Keys: {
            const int p = juce::jlimit(0, 127, grid.pitchOf(toPicture(e.position).y));
            if (p != heard_) synth_.audition(heard_ = p);
            break;
        }
        case Drag::Erase: {
            // Every note on the way, however fast the mouse moves.
            const float distance = last_.getDistanceFrom(e.position);
            for (float d = 0; d <= distance; d += 4) eraseAt(last_ + (e.position - last_) * (distance > 0 ? d / distance : 0));
            break;
        }
        case Drag::Picture: dragPicture(moved); break;
        case Drag::Bars: {
            if (std::abs(moved.x) < 2 && !touched_) break;
            touch();
            const float dx = moved.x / zoom_;
            if (dragBar_ == 0) {
                auto to = gridBefore_;
                to.barX += dx;
                leftOut_ = model_.placePicture(before_, gridBefore_, to);
            }
            else model_.setBars(gridBefore_.barX, gridBefore_.barWidth + dx / static_cast<float>(dragBar_));
            break;
        }
        case Drag::Select:
            marquee_ = juce::Rectangle<float>(from_, e.position);
            for (auto& n : model_.edit()) n.selected = marquee_.intersects(boundsOf(n));
            repaint();
            break;
        case Drag::Move:
        case Drag::Resize: {
            auto& notes = model_.edit();
            if (notes.size() != before_.size()) break;
            const int snap = model_.snap();
            int dt = juce::roundToInt(moved.x / zoom_ / grid.barWidth * static_cast<float>(kTicksPerBar) / static_cast<float>(snap)) * snap;
            int dp = drag_ == Drag::Move ? -juce::roundToInt(moved.y / zoom_ / grid.rowHeight) : 0;
            // The whole group stops at the edges.
            for (auto& n : before_) {
                if (!n.selected) continue;
                if (drag_ == Drag::Move) { dt = juce::jmax(dt, -n.start); dp = juce::jlimit(-n.pitch, 127 - n.pitch, dp); }
            }
            bool different = false;
            for (size_t k = 0; k < notes.size(); ++k) {
                if (!before_[k].selected) continue;
                RollNote n = before_[k];
                n.selected = notes[k].selected;
                if (drag_ == Drag::Move) { n.start += dt; n.pitch += dp; }
                else n.length = juce::jmax(juce::jmin(snap, n.length), n.length + dt);
                if (n.start != before_[k].start || n.length != before_[k].length) n.px0 = n.px1 = 0;
                if (n.start != notes[k].start || n.length != notes[k].length || n.pitch != notes[k].pitch) {
                    if (!different) touch();
                    different = true;
                    if (drag_ == Drag::Resize) lastLength_ = n.length;
                    if (n.pitch != notes[k].pitch && heard_ != n.pitch) synth_.audition(heard_ = n.pitch);
                }
                notes[k] = n;
            }
            if (different) model_.changed();
            break;
        }
    }
    last_ = e.position;
}

void RollView::dragPicture(juce::Point<float> moved) {
    if (!touched_ && moved.getDistanceFromOrigin() < 4) return;
    touch();
    // Sideways or up and down, whichever is further: setting the start shouldn't change the pitch.
    const bool sideways = std::abs(moved.x) >= std::abs(moved.y);
    const auto& from = gridBefore_;
    const float step = from.barWidth * zoom_ / 16.0f;
    // Holds on to whole steps, so the picture's own lines stay on the plugin's.
    float dx = sideways ? moved.x : 0.0f;
    const float whole = std::round(dx / step) * step;
    if (std::abs(dx - whole) <= juce::jmin(8.0f, step * 0.35f)) dx = whole;
    const int higher = sideways ? 0 : -juce::roundToInt(moved.y / (from.rowHeight * zoom_));
    auto to = from;
    to.barX -= dx / zoom_;
    to.topPitch += higher;
    // The bars and keys stay put on screen: it's the picture that moves.
    pan_ = panFrom_ + juce::Point<float>(dx, -static_cast<float>(higher) * from.rowHeight * zoom_);
    leftOut_ = model_.placePicture(before_, from, to);
}

void RollView::mouseUp(const juce::MouseEvent&) {
    if ((drag_ == Drag::Picture || drag_ == Drag::Bars) && leftOut_ > 0) {
        model_.message = juce::String(leftOut_) + (leftOut_ == 1 ? " note" : " notes") + " before bar 1 left out. Undo brings " + (leftOut_ == 1 ? "it" : "them") + " back.";
        model_.changed();
    }
    leftOut_ = 0;
    if (drag_ == Drag::Select) model_.changed();
    drag_ = Drag::None;
    before_.clear();
    repaint();
}

void RollView::mouseMove(const juce::MouseEvent& e) {
    if (picking_) return;
    if ((moving_ || e.mods.isAltDown()) && model_.picture().isValid() && e.x >= kKeys && e.y >= kRuler) {
        setMouseCursor(juce::MouseCursor::DraggingHandCursor);
        return;
    }
    auto cursor = juce::MouseCursor::NormalCursor;
    if (e.x >= kKeys && e.y < kRuler) cursor = juce::MouseCursor::LeftRightResizeCursor;
    else if (e.x >= kKeys) {
        const int i = noteAt(e.position);
        if (i >= 0) cursor = onRightEdge(i, e.position) ? juce::MouseCursor::LeftRightResizeCursor : juce::MouseCursor::DraggingHandCursor;
    }
    setMouseCursor(cursor);
}

void RollView::zoomAt(juce::Point<float> p, float factor) {
    const auto at = toPicture(p);
    zoom_ = juce::jlimit(0.05f, 12.0f, zoom_ * factor);
    pan_ = p - at * zoom_;
    repaint();
}

void RollView::mouseWheelMove(const juce::MouseEvent& e, const juce::MouseWheelDetails& w) {
    if (drag_ != Drag::None) return;
    if (e.mods.isCommandDown()) { zoomAt(e.position, std::pow(2.0f, w.deltaY * 1.5f)); return; }
    if (e.mods.isShiftDown()) pan_.x += (std::abs(w.deltaX) > std::abs(w.deltaY) ? w.deltaX : w.deltaY) * 300;
    else { pan_.x += w.deltaX * 300; pan_.y += w.deltaY * 300; }
    repaint();
}

void RollView::mouseMagnify(const juce::MouseEvent& e, float scale) {
    if (drag_ == Drag::None) zoomAt(e.position, scale);
}
