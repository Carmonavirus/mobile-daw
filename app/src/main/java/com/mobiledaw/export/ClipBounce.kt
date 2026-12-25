package com.mobiledaw.export

import com.mobiledaw.audio.NativeEngine
import com.mobiledaw.model.Clip
import com.mobiledaw.model.Project
import com.mobiledaw.model.SequenceCompiler
import com.mobiledaw.model.TICKS_PER_BEAT
import java.io.File
import kotlin.math.abs

/**
 * "Render as audio clip" (FL's "Render to audio" / consolidate): bounces one playlist pattern clip
 * offline through the engine into a 32-bit float WAV.
 *
 * Only that clip plays (from its trim point, for its length, as it sounds in the song), through
 * each channel's own effects and mixer track, but not the master: the audio clip plays back through
 * the master like everything else, so master effects and volume would otherwise count twice.
 * Notes still ringing at the clip's end are kept as a tail (up to [MAX_TAIL_SECONDS]).
 */
object ClipBounce {
    const val MAX_TAIL_SECONDS = 10

    class Result(
        /** Length of the whole file, tail included. */
        val fileSeconds: Float,
        /** Length of the clip itself (without its tail). */
        val clipSeconds: Float,
        val peak: Float,
    )

    /** The engine sequence for [clip] alone, unmuted, starting at tick 0 and ending at its end. */
    fun compile(project: Project, clip: Clip): SequenceCompiler.Compiled {
        val alone = project.copy(
            clips = listOf(clip.copy(muted = false).movedTo(0, 0)),
            audioClips = emptyList(),
            mutedRows = emptyList(),
        )
        return SequenceCompiler.Compiled(SequenceCompiler.song(alone).events, project.clipLength(clip))
    }

    /**
     * Renders [compiled] into [file]. Call between NativeEngine.offlineBegin / offlineEnd.
     * [breathe] is called between blocks (the browser renders on the page's only thread).
     */
    suspend fun render(compiled: SequenceCompiler.Compiled, bpm: Int, sampleRate: Int, file: File, breathe: suspend () -> Unit): Result {
        val block = 2048
        val buf = FloatArray(block * 2)
        val clipFrames = (compiled.loopTicks.toDouble() / TICKS_PER_BEAT * 60.0 / bpm * sampleRate).toLong()
        var frames = 0L
        var tail = 0L
        var quietTail = 0L
        var peak = 0f
        NativeEngine.setSequence(compiled.events, compiled.loopTicks)
        NativeEngine.offlineDry(true)
        val wav = WavWriter(file, sampleRate, 32)
        try {
            NativeEngine.offlineStart(-1L)
            while (true) {
                breathe()
                val playing = NativeEngine.offlineRender(buf, block)
                var blockPeak = 0f
                for (i in 0 until block * 2) blockPeak = maxOf(blockPeak, abs(buf[i]))
                peak = maxOf(peak, blockPeak)
                wav.write(buf, block)
                frames += block
                if (!playing && frames >= clipFrames) {
                    tail += block
                    // -80 dB for a quarter of a second counts as silence.
                    quietTail = if (blockPeak < QUIET) quietTail + block else 0
                    if (quietTail >= sampleRate / 4 || tail >= MAX_TAIL_SECONDS.toLong() * sampleRate) break
                }
            }
        } finally {
            runCatching { wav.close() }
        }
        return Result(
            fileSeconds = frames.toFloat() / sampleRate,
            clipSeconds = minOf(clipFrames, frames).toFloat() / sampleRate,
            peak = peak,
        )
    }

    private const val QUIET = 1e-4f

    /** "<dir>/<name>.wav" (then "<name> 2.wav", ...): the first one [exists] says is free. */
    fun freePath(dir: String, name: String, exists: (String) -> Boolean): String {
        val base = Exporter.safeName(name).take(60)
        var n = 1
        while (true) {
            val rel = "$dir/" + (if (n == 1) base else "$base $n") + ".wav"
            if (!exists(rel)) return rel
            n++
        }
    }
}
