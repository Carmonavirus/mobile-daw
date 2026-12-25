package com.mobiledaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.mobiledaw.model.STEPS_PER_BAR
import com.mobiledaw.ui.theme.DawColors
import kotlin.math.abs
import kotlin.math.roundToInt

/** How long a finger rests on the steps before the magnifier opens. */
private const val HOLD_MS = 280L

/** Steps shown either side of the picked one inside the magnifier. */
private const val LENS_SIDE = 4

private class Lens(val target: Int, val fingerX: Float, val cancelled: Boolean)

/**
 * The step strip of one rack channel. A quick tap toggles the step under the finger, as before.
 * Holding the finger still for a moment opens a magnifier above it that shows the nearby steps
 * big, with the one that will change outlined; slide to move it (slowed down when the cells are
 * tiny), lift to add/remove that step, or slide well up/down off the strip to cancel.
 */
@Composable
fun StepStrip(
    page: Int,
    shown: Int,
    bars: Int,
    activeSteps: Set<Int>,
    currentStep: Int,
    onToggle: (Int) -> Unit,
    cell: @Composable (step: Int, col: Int, modifier: Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val gap = if (shown == 1) 3.dp else if (shown == 2) 2.dp else 1.dp
    val barSpacing = if (shown == 1) 3.dp else 6.dp
    var size by remember { mutableStateOf(IntSize.Zero) }
    var lens by remember { mutableStateOf<Lens?>(null) }
    val toggle by rememberUpdatedState(onToggle)
    val geometry = remember(size.width, shown, page, bars, density) {
        with(density) {
            StepGeometry(size.width.toFloat(), shown, barSpacing.toPx(), gap.toPx(), page, bars)
        }
    }
    val geo by rememberUpdatedState(geometry)

    Box(Modifier.onSizeChanged { size = it }) {
        Row(
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Right click is handled by each cell (clears a step).
                    if (down.type == PointerType.Mouse && currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    val start = geo.stepAt(down.position.x)
                    // 0 = still holding when the timer ran out, 1 = tap, 2 = moved / someone else took it.
                    val outcome = withTimeoutOrNull(HOLD_MS) {
                        var r = 0
                        while (r == 0) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == down.id }
                            r = when {
                                c == null || e.changes.count { it.pressed } > 1 -> 2
                                !c.pressed -> if (c.isConsumed) 2 else { c.consume(); 1 }
                                c.isConsumed || (c.position - down.position).getDistance() > slop -> 2
                                else -> 0
                            }
                        }
                        r
                    } ?: 0
                    when (outcome) {
                        1 -> toggle(start)
                        0 -> {
                            // Magnifier mode: this finger now belongs to us (no scrolling or bar swipes).
                            val fine = geo.cellPitch < StepGeometry.FINE_BELOW_DP.dp.toPx()
                            val factor = if (fine) StepGeometry.FINE_FACTOR else 1f
                            // Anchor on the held cell's centre so fine mode starts exactly there.
                            val anchorX = geo.centerOf(start)
                            val cancelDist = 72.dp.toPx()
                            var target = start
                            var cancelled = false
                            lens = Lens(target, down.position.x, false)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull { it.id == down.id } ?: break
                                e.changes.forEach { it.consume() }
                                if (!c.pressed) break
                                val x = anchorX + (c.position.x - down.position.x) * factor
                                val next = geo.stepAt(x)
                                val off = abs(c.position.y - down.position.y) > cancelDist
                                if (next != target && !off) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                target = next
                                cancelled = off
                                lens = Lens(target, c.position.x, cancelled)
                            }
                            lens = null
                            if (!cancelled) toggle(target)
                        }
                    }
                }
            },
            horizontalArrangement = Arrangement.spacedBy(barSpacing),
        ) {
            for (b in page until page + shown) {
                if (b >= bars) {
                    Spacer(Modifier.weight(1f))
                    continue
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (col in 0 until STEPS_PER_BAR) {
                        cell(b * STEPS_PER_BAR + col, col, Modifier.weight(1f))
                    }
                }
            }
        }

        lens?.let { l ->
            val lensW = with(density) { (LENS_CELL * (LENS_SIDE * 2 + 1) + 28).dp.toPx() }
            val lensH = with(density) { 118.dp.toPx() }
            val lift = with(density) { 14.dp.toPx() }
            val maxX = (size.width - lensW).coerceAtLeast(0f)
            val x = (l.fingerX - lensW / 2f).coerceIn(minOf(0f, maxX), maxX)
            Popup(
                offset = IntOffset(x.roundToInt(), (-lensH - lift).roundToInt()),
                properties = PopupProperties(focusable = false),
            ) {
                LensView(l, bars, activeSteps, currentStep)
            }
        }
    }
}

private const val LENS_CELL = 28

@Composable
private fun LensView(l: Lens, bars: Int, activeSteps: Set<Int>, currentStep: Int) {
    val shape = RoundedCornerShape(18.dp)
    val total = bars * STEPS_PER_BAR
    val bar = l.target / STEPS_PER_BAR + 1
    val col = l.target % STEPS_PER_BAR
    val on = l.target in activeSteps
    Column(
        Modifier
            .shadow(10.dp, shape)
            .clip(shape)
            .background(DawColors.Card)
            .border(1.dp, DawColors.LineStrong, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Bar $bar · beat ${col / 4 + 1} · step ${col % 4 + 1}",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = DawColors.Ink,
        )
        Text(
            when {
                l.cancelled -> "Let go to cancel"
                on -> "Let go to remove"
                else -> "Let go to add"
            },
            fontSize = 11.sp,
            color = if (l.cancelled) DawColors.Mute else DawColors.Muted,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            for (s in l.target - LENS_SIDE..l.target + LENS_SIDE) {
                val inRange = s in 0 until total
                val c = ((s % STEPS_PER_BAR) + STEPS_PER_BAR) % STEPS_PER_BAR
                val isTarget = s == l.target
                // A bar line before the first step of each bar.
                if (inRange && c == 0 && s != l.target - LENS_SIDE) {
                    Box(Modifier.padding(bottom = 16.dp).width(2.dp).height(44.dp).background(DawColors.LineStrong))
                }
                Column(Modifier.width(LENS_CELL.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val cellShape = RoundedCornerShape(6.dp)
                    Box(
                        Modifier
                            .padding(horizontal = 2.dp)
                            .fillMaxWidth()
                            .height(if (isTarget) 52.dp else 44.dp)
                            .clip(cellShape)
                            .background(
                                when {
                                    !inRange -> Color.Transparent
                                    s in activeSteps -> DawColors.Note
                                    s == currentStep -> DawColors.AccentSoft
                                    (c / 4) % 2 == 1 -> DawColors.Chip
                                    else -> DawColors.Paper
                                },
                            )
                            .border(
                                if (isTarget) 2.5.dp else 1.dp,
                                when {
                                    !inRange -> Color.Transparent
                                    isTarget && l.cancelled -> DawColors.Mute
                                    isTarget -> DawColors.Accent
                                    else -> DawColors.Line
                                },
                                cellShape,
                            ),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (inRange) "${c + 1}" else "",
                        fontSize = 10.sp,
                        fontWeight = if (isTarget) FontWeight.Bold else FontWeight.Normal,
                        color = if (isTarget) DawColors.Ink else DawColors.Muted,
                    )
                }
            }
        }
    }
}
