package com.mobiledaw.model

/**
 * Undo / redo for the playlist: clips, audio clips, rows and muted rows (plus the pattern and channel lists
 * when an edit also changed those, like Clone or Split by channel).
 *
 * [record] is told about every project change; it keeps a step only when the playlist changed.
 * Quick repeats on the same clip (a volume slider, the timing nudge buttons) merge into one step.
 * A step goes stale (and the history is dropped) if what it touched was changed some other way
 * that the history did not see, e.g. a project reload.
 */
class PlaylistHistory(private val maxSteps: Int = 100, private val mergeNanos: Long = 900_000_000L) {

    /** The parts of a project one step changed, before and after. Null = that part was not touched. */
    data class Part(
        val clips: List<Clip>,
        val audioClips: List<AudioClip>,
        val rows: Int,
        val mutedRows: List<Int>,
        val patterns: List<Pattern>?,
        val channels: List<Channel>?,
    )

    data class Step(val before: Part, val after: Part, val key: String?, val atNanos: Long)

    private val undo = ArrayList<Step>()
    private val redo = ArrayList<Step>()

    /** Bumps on every change, so Compose can read it as state through the view model. */
    var version = 0
        private set

    fun clear() {
        if (undo.isEmpty() && redo.isEmpty()) return
        undo.clear()
        redo.clear()
        version++
    }

    fun canUndo(current: Project): Boolean = undo.lastOrNull()?.let { matches(current, it.after) } == true
    fun canRedo(current: Project): Boolean = redo.lastOrNull()?.let { matches(current, it.before) } == true

    /** Called after every project change from [old] to [new]. */
    fun record(old: Project, new: Project, nowNanos: Long) {
        if (
            old.clips == new.clips && old.audioClips == new.audioClips && old.playlistRows == new.playlistRows &&
            old.mutedRows == new.mutedRows
        ) return
        val patternsChanged = old.patterns != new.patterns
        val channelsChanged = old.channels != new.channels
        val key = mergeKey(old, new)
        val top = undo.lastOrNull()
        if (key != null && top != null && top.key == key && nowNanos - top.atNanos < mergeNanos &&
            !patternsChanged && !channelsChanged && top.before.patterns == null && top.before.channels == null &&
            matches(old, top.after)
        ) {
            undo[undo.lastIndex] = top.copy(after = part(new, false, false), atNanos = nowNanos)
        } else {
            undo += Step(part(old, patternsChanged, channelsChanged), part(new, patternsChanged, channelsChanged), key, nowNanos)
            while (undo.size > maxSteps) undo.removeAt(0)
        }
        redo.clear()
        version++
    }

    /** The project with the last playlist edit taken back, or null when there is nothing (valid) to undo. */
    fun undo(current: Project): Project? {
        val s = undo.lastOrNull() ?: return null
        if (!matches(current, s.after)) {
            clear()
            return null
        }
        undo.removeAt(undo.lastIndex)
        redo += s
        version++
        return apply(current, s.before)
    }

    /** The project with the last undone edit put back, or null. */
    fun redo(current: Project): Project? {
        val s = redo.lastOrNull() ?: return null
        if (!matches(current, s.before)) {
            redo.clear()
            version++
            return null
        }
        redo.removeAt(redo.lastIndex)
        undo += s
        version++
        return apply(current, s.after)
    }

    private fun part(p: Project, patterns: Boolean, channels: Boolean) =
        Part(p.clips, p.audioClips, p.playlistRows, p.mutedRows, if (patterns) p.patterns else null, if (channels) p.channels else null)

    private fun matches(p: Project, part: Part): Boolean =
        p.clips == part.clips && p.audioClips == part.audioClips && p.playlistRows == part.rows && p.mutedRows == part.mutedRows &&
            (part.patterns == null || p.patterns == part.patterns) &&
            (part.channels == null || p.channels == part.channels)

    private fun apply(p: Project, part: Part): Project = p.copy(
        clips = part.clips,
        audioClips = part.audioClips,
        playlistRows = part.rows,
        mutedRows = part.mutedRows,
        patterns = part.patterns ?: p.patterns,
        channels = part.channels ?: p.channels,
    )

    /** Same single clip changed in place (nothing added, removed or reordered): merge candidates. */
    private fun mergeKey(old: Project, new: Project): String? {
        if (old.playlistRows != new.playlistRows || old.mutedRows != new.mutedRows) return null
        if (old.clips == new.clips && old.audioClips.size == new.audioClips.size) {
            val diff = old.audioClips.indices.filter { old.audioClips[it] != new.audioClips[it] }
            val i = diff.singleOrNull() ?: return null
            if (old.audioClips[i].id != new.audioClips[i].id) return null
            // Moving or resizing is its own step each time; only settings (volume, pitch...) merge.
            val a = old.audioClips[i]
            val b = new.audioClips[i]
            if (a.lane != b.lane || a.startTick != b.startTick || a.seconds != b.seconds || a.offset != b.offset) return null
            return "audio:${a.id}"
        }
        return null
    }
}
