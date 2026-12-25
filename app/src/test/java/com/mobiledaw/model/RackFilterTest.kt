package com.mobiledaw.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RackFilterTest {
    private val hit = Note(0, TICKS_PER_STEP, 36)
    private fun ch(id: Long) = Channel(id = id, name = "c$id", instrument = Instrument.values().first())

    private val project = Project(
        name = "t",
        channels = listOf(ch(1), ch(2), ch(3), ch(4)),
        patterns = listOf(
            Pattern(10, "slow", notes = mapOf(1L to listOf(hit), 2L to listOf(hit))),
            Pattern(20, "drums 808s", notes = mapOf(2L to listOf(hit), 3L to listOf(hit))),
            Pattern(30, "fast", notes = mapOf(1L to listOf(hit), 3L to emptyList())),
        ),
    )

    @Test fun namesOtherPatternsInOrderWithoutTheCurrentOne() {
        assertEquals(listOf("fast"), otherPatternsUsing(project.patterns, 10, 1).map { it.name })
        assertEquals(listOf("slow"), otherPatternsUsing(project.patterns, 20, 2).map { it.name })
        assertEquals(listOf("slow", "fast"), otherPatternsUsing(project.patterns, 20, 1).map { it.name })
        assertEquals(emptyList<String>(), otherPatternsUsing(project.patterns, 20, 4).map { it.name })
    }

    @Test fun hidesOnlyChannelsUsedElsewhereButNotHere() {
        // In "drums 808s": channel 1 is only in slow/fast; 2 and 3 are used here; 4 is used nowhere.
        assertEquals(setOf(1L), channelsOnlyInOtherPatterns(project, 20))
        // In "slow": 3 is only in drums 808s (its empty list in "fast" doesn't count).
        assertEquals(setOf(3L), channelsOnlyInOtherPatterns(project, 10))
        assertEquals(setOf(2L, 3L), channelsOnlyInOtherPatterns(project, 30))
    }
}
