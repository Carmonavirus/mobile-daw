package com.mobiledaw.sound

import com.mobiledaw.audio.WavDecoder
import java.io.File

/** Imported wavetables (files/wavetables/<pack>/...), as added by [PackImporter]. */
object Wavetables {
    const val FOLDER = "wavetables"
    private const val MAX_CYCLES = 256

    /** Paths (under [filesDir]) of every imported wavetable, by pack. */
    fun list(filesDir: File): Map<String, List<String>> {
        val root = File(filesDir, FOLDER)
        return root.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name.lowercase() }.associate { pack ->
            pack.name to pack.walkTopDown().filter { it.isFile && it.extension.equals("wav", true) }
                .map { it.relativeTo(filesDir).invariantSeparatorsPath }
                .sortedBy { it.lowercase() }
                .toList()
        }.filterValues { it.isNotEmpty() }
    }

    fun nameOf(path: String?): String = path?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported"

    fun deletePack(filesDir: File, pack: String) {
        File(File(filesDir, FOLDER), pack).deleteRecursively()
    }

    /**
     * Reads a wavetable .wav as whole single cycles: the cycle length comes from Serum's "clm "
     * chunk if there is one, else 2048 (the usual size), else the whole file is one cycle.
     */
    fun read(file: File): Pair<FloatArray, Int>? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val decoded = WavDecoder.decode(bytes, maxSeconds = 600) ?: return null
        val n = decoded.frames.size
        if (n < 16) return null
        val declared = PackImporter.wavetableCycle(bytes.copyOf(minOf(bytes.size, 4096)))
        val cycle = when {
            declared != null && n >= declared -> declared
            n % 2048 == 0 -> 2048
            n <= 4096 -> n
            else -> 2048
        }
        val cycles = (n / cycle).coerceIn(1, MAX_CYCLES)
        return decoded.frames.copyOf(cycles * cycle) to cycle
    }
}
