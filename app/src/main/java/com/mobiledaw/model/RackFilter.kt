package com.mobiledaw.model

/**
 * Which other patterns a channel has notes in, by pattern, in the project's pattern order
 * (the selected pattern [currentId] left out). Shown as a tag next to the channel's name in the rack.
 */
fun otherPatternsUsing(patterns: List<Pattern>, currentId: Long, channelId: Long): List<Pattern> =
    patterns.filter { it.id != currentId && it.notesFor(channelId).isNotEmpty() }

/**
 * Channels that "belong" to other patterns: no notes in the selected pattern, but notes in at
 * least one other. These are what the rack's Hide switch tucks away. Channels with no notes
 * anywhere (say one just added) always stay, so they can be filled in.
 */
fun channelsOnlyInOtherPatterns(project: Project, currentId: Long): Set<Long> {
    val current = project.patterns.firstOrNull { it.id == currentId }
    return project.channels.map { it.id }.filter { id ->
        current?.notesFor(id).isNullOrEmpty() &&
            project.patterns.any { it.id != currentId && it.notesFor(id).isNotEmpty() }
    }.toSet()
}
