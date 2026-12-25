package com.mobiledaw.model

/**
 * Which hidden engine slot (after the rack channels) plays each playlist audio clip.
 *
 * The engine has 32 slots in all, shared with the rack. Giving every clip its own slot meant
 * that once a song had more clips than free slots, the newest clips (chops cut from a sound,
 * copies of a loop) were silently left out of playback. Now clips that play the same way (mixer
 * track, volume, pitch, reverse) share a slot: each clip is a region of the slot's sample, played
 * on key [ROOT_KEY] + region. Pieces cut from the same file, and copies of the same piece, share
 * one region list; small files (chops made unique, short one-shots) are packed into one sample
 * up to [PACK_SECONDS]. A long file keeps a slot to itself, so nothing big is ever copied.
 */
object ClipSlots {
    /** Regions per slot (engine kMaxRegions); region i plays on key ROOT_KEY + i. */
    const val MAX_REGIONS = 64
    const val ROOT_KEY = 60

    /** Files up to this long (in seconds, together) are packed into one slot's sample. */
    const val PACK_SECONDS = 60f

    /** The part of a sound a clip plays: [from]..[to] as fractions of the sound [source]. */
    data class Region(val source: String, val from: Float, val to: Float)

    /** One engine slot: its [sources] (packed in this order), [regions], and the clips it plays. */
    class Slot(
        val index: Int,
        val clips: List<AudioClip>,
        /** One clip per sound, in packing order; [sourceKey] of each is the sound. */
        val sources: List<AudioClip>,
        val regions: List<Region>,
    ) {
        val first: AudioClip get() = clips.first()
    }

    class Layout(val slots: List<Slot>, private val keys: Map<Long, Pair<Int, Int>>, val dropped: Int) {
        /**
         * Engine slot and key of a clip, or null when there was no free slot. Muted clips (and
         * clips on muted rows) keep their slot so muting or unmuting while the song plays never
         * moves the other clips to other slots; the song just leaves their notes out.
         */
        fun of(clip: AudioClip): Pair<Int, Int>? = keys[clip.id]
    }

    /** Which sound a clip's slot plays: its file, or a pitch-shifted copy of it at the same length. */
    fun sourceKey(clip: AudioClip): String =
        if (clip.keepsTempo) "${clip.path}#stretch${clip.stretch.id}:${clip.pitchSemis}" else clip.path

    private data class GroupKey(val trackId: Long?, val gain: Float, val reverse: Boolean, val pitch: Int)

    private fun groupKey(clip: AudioClip) =
        GroupKey(clip.trackId, clip.gain, clip.reverse, if (clip.keepsTempo) 0 else clip.pitchSemis)

    private class Builder(val index: Int, val key: GroupKey, val packed: Boolean) {
        val clips = ArrayList<AudioClip>()
        val sources = LinkedHashMap<String, AudioClip>()
        val regions = ArrayList<Region>()
        var seconds = 0f
    }

    fun layout(project: Project, maxSlots: Int = 32): Layout {
        val first = project.channels.size
        val builders = ArrayList<Builder>()
        val keys = HashMap<Long, Pair<Int, Int>>()
        var dropped = 0
        for (clip in project.audioClips) {
            val key = groupKey(clip)
            val src = sourceKey(clip)
            val (a, b) = ClipEdit.trimFractions(clip)
            val region = Region(src, a, b)
            val seconds = clip.sourceSeconds.coerceAtLeast(0f)
            val small = seconds <= PACK_SECONDS
            val slot = builders.firstOrNull {
                it.key == key && src in it.sources && (region in it.regions || it.regions.size < MAX_REGIONS)
            } ?: builders.firstOrNull {
                small && it.packed && it.key == key && it.seconds + seconds <= PACK_SECONDS && it.regions.size < MAX_REGIONS
            } ?: if (first + builders.size < maxSlots) {
                Builder(first + builders.size, key, small).also { builders += it }
            } else {
                null
            }
            if (slot == null) {
                dropped++
                continue
            }
            if (src !in slot.sources) {
                slot.sources[src] = clip
                slot.seconds += seconds
            }
            var r = slot.regions.indexOf(region)
            if (r < 0) {
                slot.regions += region
                r = slot.regions.size - 1
            }
            slot.clips += clip
            keys[clip.id] = slot.index to ROOT_KEY + r
        }
        val slots = builders.map { Slot(it.index, it.clips, it.sources.values.toList(), it.regions.toList()) }
        return Layout(slots, keys, dropped)
    }
}
