package com.mobiledaw.ui

import com.mobiledaw.model.STEPS_PER_BAR

/**
 * Where each step sits in the rack's step strip: [shown] bars side by side with [barSpacing]
 * between them, each split into [STEPS_PER_BAR] cells with [cellGap] between cells. All in px.
 * Plain maths (no Compose) so it can be unit tested.
 */
class StepGeometry(
    private val width: Float,
    private val shown: Int,
    private val barSpacing: Float,
    private val cellGap: Float,
    private val page: Int,
    private val bars: Int,
) {
    private val barWidth = ((width - barSpacing * (shown - 1)) / shown).coerceAtLeast(1f)
    private val cellWidth = ((barWidth - cellGap * (STEPS_PER_BAR - 1)) / STEPS_PER_BAR).coerceAtLeast(1f)

    /** Distance from one cell's left edge to the next one's. */
    val cellPitch: Float get() = cellWidth + cellGap

    /** First and last step that can be picked (the bars actually on screen). */
    val firstStep: Int get() = page * STEPS_PER_BAR
    val lastStep: Int get() = (minOf(page + shown, bars) * STEPS_PER_BAR - 1).coerceAtLeast(firstStep)

    /** The step under x; a gap belongs to the cell on its left. Clamped to the visible steps. */
    fun stepAt(x: Float): Int {
        val slotWidth = barWidth + barSpacing
        val slot = (x / slotWidth).toInt().coerceIn(0, shown - 1)
        val inBar = (x - slot * slotWidth).coerceIn(0f, barWidth)
        val col = (inBar / cellPitch).toInt().coerceIn(0, STEPS_PER_BAR - 1)
        return ((page + slot) * STEPS_PER_BAR + col).coerceIn(firstStep, lastStep)
    }

    /** Centre x of a step's cell. */
    fun centerOf(step: Int): Float {
        val slot = step / STEPS_PER_BAR - page
        val col = step % STEPS_PER_BAR
        return slot * (barWidth + barSpacing) + col * cellPitch + cellWidth / 2f
    }

    companion object {
        /** Below this cell width (in dp) the magnifier slows the finger down for fine picking. */
        const val FINE_BELOW_DP = 14f
        /** In fine mode the target moves this much for each px the finger moves. */
        const val FINE_FACTOR = 0.5f
    }
}
