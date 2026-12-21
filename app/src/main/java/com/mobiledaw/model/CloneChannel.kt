package com.mobiledaw.model

/**
 * FL-style "Clone channel": a copy of [channelId] with the same sound and every setting
 * (volume, pan, envelope, pitch, effects, mixer track…), placed right below the original, with
 * that channel's steps/notes in [patternId] copied onto it. Other patterns stay empty for the
 * clone, so nothing plays twice there. Effects get new ids so each copy is edited on its own.
 * Returns the new project and the clone's id, or null if the channel doesn't exist.
 */
fun cloneChannel(project: Project, channelId: Long, patternId: Long): Pair<Project, Long>? {
    val index = project.channels.indexOfFirst { it.id == channelId }
    if (index < 0) return null
    val source = project.channels[index]
    val newId = project.nextId()
    var effectId = project.nextEffectId()
    val clone = source.copy(
        id = newId,
        name = cloneName(source.name, project.channels.map { it.name }.toSet()),
        solo = false,
        effects = source.effects.map { it.copy(id = effectId++) },
    )
    val channels = project.channels.toMutableList().apply { add(index + 1, clone) }
    val patterns = project.patterns.map { pat ->
        val notes = pat.notesFor(channelId)
        if (pat.id == patternId && notes.isNotEmpty()) pat.copy(notes = pat.notes + (newId to notes)) else pat
    }
    return project.copy(channels = channels, patterns = patterns) to newId
}

/** "Kick" -> "Kick 2", "Kick 2" -> "Kick 3", skipping names already in the rack. */
fun cloneName(name: String, taken: Set<String>): String {
    val match = Regex("^(.*?) (\\d+)$").find(name)
    val base = match?.groupValues?.get(1) ?: name
    var n = (match?.groupValues?.get(2)?.toIntOrNull() ?: 1) + 1
    while ("$base $n" in taken) n++
    return "$base $n"
}
