package com.mobiledaw.model

/**
 * The melodic notes sounding at [tick], lowest first, with no repeats. In song mode [tick] is a
 * song tick and every heard pattern clip under it counts; otherwise it is a tick inside pattern
 * [patternId]. Drums and chopped samples are left out (their keys pick a sound, not a pitch), and
 * so are muted notes, muted channels and channels silenced by another channel's solo.
 */
fun Project.notesAt(tick: Int, song: Boolean, patternId: Long): List<Int> {
    val anySolo = channels.any { it.solo }
    val melodic = channels.filter {
        !it.instrument.isDrum && !it.isChopped && !it.mute && (!anySolo || it.solo)
    }
    if (melodic.isEmpty() || tick < 0) return emptyList()
    val pitches = sortedSetOf<Int>()
    fun collect(pattern: Pattern, at: Int) {
        for (channel in melodic) {
            for (n in pattern.notesFor(channel.id)) {
                if (!n.muted && at >= n.start && at < n.start + n.length) pitches += n.pitch
            }
        }
    }
    if (song) {
        for (clip in clips) {
            if (silent(clip) || tick < clip.startTick || tick >= clipEnd(clip)) continue
            val pattern = pattern(clip.patternId) ?: continue
            collect(pattern, tick - clip.startTick + clip.trim)
        }
    } else {
        pattern(patternId)?.let { collect(it, tick % maxOf(1, it.lengthTicks)) }
    }
    return pitches.toList()
}
