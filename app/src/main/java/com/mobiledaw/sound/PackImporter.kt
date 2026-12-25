package com.mobiledaw.sound

import com.mobiledaw.audio.WavDecoder
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * "Import pack": takes a sample pack made for other music software (a .zip or an unzipped
 * folder) and puts everything we can play into the app's own libraries:
 *
 *  - one-shots and loops become a drum kit (files/kits/<pack>/), like Import .zip always did;
 *  - WAVs named after notes ("Rhodes C3.wav", "Piano_F#2_v2.wav"...) become playable
 *    instruments: we write a small .sfz that spreads them across the keyboard (files/sfz/<pack>/);
 *  - .sfz instruments come along with their samples, and .sf2/.sf3 SoundFonts are added;
 *  - Serum/Vital-style wavetables (.wav with 2048-sample cycles) go to files/wavetables/<pack>/
 *    for the wavetable synth.
 *
 * Anything that needs the original plugin (Serum/Vital presets, Kontakt instruments, Kontakt's
 * compressed .ncw samples...) is skipped and listed in the [Report], never decoded.
 *
 * Plain java.io only, so the sorting can be unit tested without a phone. [decode] turns
 * non-WAV one-shots (AIFF, FLAC, MP3, OGG) into samples for the drum kit.
 */
class PackImporter(
    private val filesDir: File,
    private val decode: (File) -> WavDecoder.Decoded? = { WavDecoder.decode(it) },
) {
    class Skipped(val reason: String, val files: List<String>)

    class Instrument(val name: String, val source: String, val samples: Int)

    class Report(
        val pack: String,
        /** The drum kit's name (in Kits), or null if the pack had no one-shots. */
        val kit: String?,
        val kitSounds: Int,
        /** Playable instruments we made from note-named samples, plus the pack's own .sfz files. */
        val instruments: List<Instrument>,
        /** Source strings of the SoundFonts added. */
        val soundFonts: List<String>,
        /** Paths (under the files folder) of the wavetables added. */
        val wavetables: List<String>,
        val skipped: List<Skipped>,
    ) {
        val added: Int get() = kitSounds + instruments.size + soundFonts.size + wavetables.size
    }

    /** Unzips [input] into [into] (nested .zip files are unzipped into a folder of their own). */
    fun unzip(input: InputStream, into: File) {
        unzip(input, into, depth = 0, budget = longArrayOf(MAX_UNZIPPED_BYTES))
    }

    private fun unzip(input: InputStream, into: File, depth: Int, budget: LongArray) {
        val canonical = into.canonicalPath + File.separator
        into.mkdirs()
        ZipInputStream(input.buffered()).use { zip ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory || ignoredPath(name)) continue
                val target = File(into, name)
                if (!target.canonicalPath.startsWith(canonical)) continue  // "zip slip"
                if (name.endsWith(".zip", ignoreCase = true) && depth < 2) {
                    unzip(NoClose(zip), File(target.parentFile, target.nameWithoutExtension), depth + 1, budget)
                    continue
                }
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        budget[0] -= n
                        if (budget[0] < 0) throw IllegalStateException("That pack is too big to unpack on this phone (over 3 GB).")
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    /** Lets a nested ZipInputStream read the outer entry without closing the outer zip. */
    private class NoClose(private val inner: InputStream) : InputStream() {
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
        override fun close() {}
    }

    /** Sorts every file under [src] (an unpacked pack) into the libraries. [src] is left as is. */
    fun import(src: File, packName: String): Report {
        val pack = cleanName(packName).ifEmpty { "Pack" }
        val all = src.walkTopDown()
            .filter { it.isFile && !ignoredPath(it.relativeTo(src).invariantSeparatorsPath) }
            .sortedBy { it.relativeTo(src).invariantSeparatorsPath.lowercase() }
            .toList()
        fun rel(f: File) = f.relativeTo(src).invariantSeparatorsPath

        val skipped = LinkedHashMap<String, MutableList<String>>()
        fun skip(reason: String, f: File) { skipped.getOrPut(reason) { mutableListOf() } += rel(f) }

        val sfzFiles = all.filter { it.extension.equals("sfz", true) }
        val sfzSamples = sfzFiles.flatMap { referencedSamples(it) }.toSet()
        val soundFontFiles = all.filter { it.extension.lowercase() in setOf("sf2", "sf3") }
        val audio = ArrayList<File>()
        for (f in all) {
            val ext = f.extension.lowercase()
            when {
                ext == "sfz" || ext in setOf("sf2", "sf3") -> {}
                ext in AUDIO -> if (f.name.lowercase() !in sfzSamples) audio += f
                ext in QUIET -> {}
                else -> skip(SKIP_REASONS.entries.firstOrNull { ext in it.value }?.key ?: "Files the app can't use", f)
            }
        }

        // Wavetables first: they're WAVs too, but not drum hits.
        val wavetableFiles = audio.filter { it.extension.equals("wav", true) && isWavetable(it, rel(it)) }
        audio.removeAll(wavetableFiles.toSet())

        // Note-named samples: grouped by folder and by the name left once the note is taken out.
        val groups = audio.mapNotNull { f -> parseSampleName(f.nameWithoutExtension)?.let { f to it } }
            .groupBy { (f, n) -> (f.parentFile?.path ?: "") + "|" + n.base.lowercase() }
            .values
            .filter { g -> g.map { it.second.note }.distinct().size >= MIN_NOTES }
        val instrumentFiles = groups.flatten().map { it.first }.toSet()
        audio.removeAll(instrumentFiles)

        val instruments = ArrayList<Instrument>()
        val sfzRoot = File(filesDir, "sfz")
        val sfzPack = if (groups.isNotEmpty() || sfzFiles.isNotEmpty()) unique(sfzRoot, pack) else null
        if (sfzPack != null) {
            val packDir = File(sfzRoot, sfzPack)
            // The pack's own .sfz instruments, with every sample they point at, keeping folders.
            if (sfzFiles.isNotEmpty()) {
                for (f in all) {
                    val ext = f.extension.lowercase()
                    if (ext == "sfz" || (ext in AUDIO && f.name.lowercase() in sfzSamples)) copy(f, File(packDir, rel(f)))
                }
                sfzFiles.forEach { f ->
                    instruments += Instrument(f.nameWithoutExtension, SfzLibrary.SOURCE + File(packDir, rel(f)).relativeTo(filesDir).invariantSeparatorsPath, 0)
                }
            }
            // Our own .sfz for each group of note-named samples, in a folder of its own so
            // sharing a project carries just that instrument.
            val usedNames = HashSet<String>()
            for (g in groups) {
                val first = g.first().first
                val folder = first.parentFile?.takeIf { it != src }?.name
                val base = g.first().second.base
                var name = cleanName(base.ifBlank { folder ?: pack }).ifEmpty { "Instrument" }
                var i = 2
                val stem = name
                while (!usedNames.add(name.lowercase()) || File(packDir, name).exists()) name = "$stem ${i++}"
                val dir = File(packDir, name)
                val sfz = writeInstrument(dir, name, g)
                instruments += Instrument(name, SfzLibrary.SOURCE + sfz.relativeTo(filesDir).invariantSeparatorsPath, g.size)
            }
        }

        // SoundFonts.
        val fontRoot = File(filesDir, "soundfonts").apply { mkdirs() }
        val soundFonts = soundFontFiles.map { f ->
            var target = File(fontRoot, cleanName(f.name))
            var i = 2
            while (target.exists()) target = File(fontRoot, cleanName(f.nameWithoutExtension) + " $i." + f.extension.lowercase()).also { i++ }
            copy(f, target)
            SoundFontLibrary.SOURCE_FILE + target.relativeTo(filesDir).invariantSeparatorsPath
        }

        // Wavetables.
        val wavetables = if (wavetableFiles.isEmpty()) emptyList() else {
            val dir = File(File(filesDir, Wavetables.FOLDER), unique(File(filesDir, Wavetables.FOLDER), pack))
            // One flat folder per pack, so the synth's list reads like the pack's table names.
            wavetableFiles.map { f ->
                var target = File(dir, cleanName(f.name))
                var i = 2
                while (target.exists()) target = File(dir, cleanName(f.nameWithoutExtension) + " ${i++}.wav")
                copy(f, target)
                target.relativeTo(filesDir).invariantSeparatorsPath
            }
        }

        // Everything else that plays is a one-shot or loop: the drum kit.
        var kit: String? = null
        var kitSounds = 0
        if (audio.isNotEmpty()) {
            val kitsRoot = File(filesDir, "kits")
            val name = unique(kitsRoot, pack)
            val dir = File(kitsRoot, name)
            // Drop a single wrapping folder ("Pack Name/Kicks/...") so the kit shows Kicks etc.
            val wrap = commonFolder(audio.map { rel(it) })
            for (f in audio) {
                val path = rel(f).removePrefix(wrap)
                if (f.extension.equals("wav", true)) {
                    copy(f, File(dir, path))
                    kitSounds++
                } else {
                    val d = runCatching { decode(f) }.getOrNull()
                    if (d == null || d.frames.isEmpty()) {
                        skip("Audio files that couldn't be read", f)
                        continue
                    }
                    AudioFiles.writeWav(File(dir, path.substringBeforeLast('.') + ".wav"), d.frames, d.sampleRate.toInt(), d.right)
                    kitSounds++
                }
            }
            if (kitSounds > 0) kit = name else dir.deleteRecursively()
        }

        return Report(
            pack = pack,
            kit = kit,
            kitSounds = kitSounds,
            instruments = instruments,
            soundFonts = soundFonts,
            wavetables = wavetables,
            skipped = skipped.map { (reason, files) -> Skipped(reason, files) },
        )
    }

    // ------------------------------------------------------------------ instruments from note names

    class SampleName(val base: String, val note: Int, val velocity: Int?, val roundRobin: Int?)

    /** Writes [dir]/<name>.sfz and copies the samples next to it. Returns the .sfz file. */
    private fun writeInstrument(dir: File, name: String, group: List<Pair<File, SampleName>>): File {
        dir.mkdirs()
        // One sample per note and velocity layer: the first round robin.
        val chosen = group.groupBy { it.second.note to it.second.velocity }
            .map { (_, list) -> list.minByOrNull { it.second.roundRobin ?: 0 }!! }
        val notes = chosen.map { it.second.note }.distinct().sorted()
        val layers = chosen.mapNotNull { it.second.velocity }.distinct().sorted()
        val text = StringBuilder()
        text.append("// Made by Mobile DAW from note-named samples in a pack.\n")
        text.append("<group> ampeg_release=0.4\n")
        val usedFiles = HashSet<String>()
        for ((file, n) in chosen.sortedWith(compareBy({ it.second.note }, { it.second.velocity ?: 0 }))) {
            val idx = notes.indexOf(n.note)
            val lo = if (idx == 0) 0 else (notes[idx - 1] + n.note) / 2 + 1
            val hi = if (idx == notes.size - 1) 127 else (n.note + notes[idx + 1]) / 2
            var fileName = cleanName(file.name)
            var k = 2
            while (!usedFiles.add(fileName.lowercase())) fileName = cleanName(file.nameWithoutExtension) + " ${k++}." + file.extension
            copy(file, File(dir, fileName))
            text.append("<region> sample=").append(fileName)
                .append(" lokey=").append(lo).append(" hikey=").append(hi)
                .append(" pitch_keycenter=").append(n.note)
            if (layers.size > 1 && n.velocity != null) {
                val li = layers.indexOf(n.velocity)
                val vlo = if (li == 0) 0 else li * 128 / layers.size
                val vhi = if (li == layers.size - 1) 127 else (li + 1) * 128 / layers.size - 1
                text.append(" lovel=").append(vlo).append(" hivel=").append(vhi)
            } else if (layers.size > 1) {
                continue  // an unlabelled extra take next to labelled layers: leave it out
            }
            text.append('\n')
        }
        val sfz = File(dir, "$name.sfz")
        sfz.writeText(text.toString())
        return sfz
    }

    // ------------------------------------------------------------------ helpers

    private fun isWavetable(f: File, relPath: String): Boolean {
        val folders = relPath.lowercase().split('/').dropLast(1)
        if (folders.any { it.matches(TABLE_FOLDER) }) return true
        val head = runCatching { f.inputStream().use { s -> ByteArray(4096).let { b -> b.copyOf(s.read(b).coerceAtLeast(0)) } } }.getOrNull() ?: return false
        if (wavetableCycle(head) != null) return true
        // Serum/Vital folders: a short WAV made only of whole 2048-sample cycles.
        if (folders.any { "serum" in it || "vital" in it }) {
            val d = runCatching { WavDecoder.decode(f) }.getOrNull() ?: return false
            val n = d.frames.size
            return n >= 2048 && n % 2048 == 0 && n <= 256 * 2048
        }
        return false
    }

    /** Sample names (lowercased file names) that the .sfz points at. */
    private fun referencedSamples(sfz: File): List<String> =
        runCatching {
            SAMPLE_OPCODE.findAll(sfz.readText()).map { m ->
                m.groupValues[1].trim().replace('\\', '/').substringAfterLast('/').lowercase()
            }.toList()
        }.getOrDefault(emptyList())

    private fun commonFolder(paths: List<String>): String {
        val firsts = paths.map { if ('/' in it) it.substringBefore('/') else "" }.distinct()
        return if (firsts.size == 1 && firsts[0].isNotEmpty()) firsts[0] + "/" else ""
    }

    private fun copy(from: File, to: File) {
        to.parentFile?.mkdirs()
        from.inputStream().use { input -> to.outputStream().use { input.copyTo(it) } }
    }

    private fun unique(root: File, base: String): String {
        if (!File(root, base).exists()) return base
        var i = 2
        while (File(root, "$base $i").exists()) i++
        return "$base $i"
    }

    companion object {
        private const val MIN_NOTES = 3
        private const val MAX_UNZIPPED_BYTES = 3L * 1024 * 1024 * 1024

        private val AUDIO = setOf("wav", "aif", "aiff", "flac", "ogg", "mp3")
        /** Text, pictures and other things packs ship that aren't worth mentioning. */
        private val QUIET = setOf(
            "txt", "pdf", "rtf", "md", "htm", "html", "url", "webloc", "nfo", "jpg", "jpeg", "png", "gif",
            "bmp", "webp", "ini", "db", "log", "json", "xml", "asd", "reapeaks", "pk", "ds_store",
        )
        private val SKIP_REASONS = linkedMapOf(
            "Serum presets (they need Serum itself)" to setOf("fxp", "fxb", "serumpreset", "serumpack", "serumbank"),
            "Vital presets (they need Vital itself)" to setOf("vital", "vitalbank", "vitaltable", "vitalskin"),
            "Kontakt instruments (they need Kontakt)" to setOf("nki", "nkm", "nkb", "nkc", "nkx", "nkr", "nicnt", "nkp", "nksn"),
            "Kontakt compressed samples (.ncw, locked format)" to setOf("ncw"),
            "Analog Lab / Arturia presets (they need Arturia's software)" to setOf("labx", "anlg", "arturia", "lab"),
            "Other plugin presets" to setOf(
                "vstpreset", "aupreset", "fst", "h2p", "nmsv", "nmsv2", "spf", "spf2", "ksd", "adv", "adg",
                "exs", "patch", "omnisphere", "prt_omn", "mse", "nmspresetx", "phaseplant", "pigments",
            ),
            "MIDI files (the app can't open MIDI yet)" to setOf("mid", "midi"),
            "DAW projects" to setOf("flp", "als", "alp", "logicx", "ptx", "rpp", "cpr", "song", "bwproject"),
            "RAR / 7z archives (unzip those first)" to setOf("rar", "7z"),
        )
        private val TABLE_FOLDER = Regex("(wave ?tables?|tables?|wt|wavetable presets?)")
        private val SAMPLE_OPCODE = Regex("sample=([^\\n<]*?\\.(?:wav|flac|ogg|mp3|aif|aiff))", RegexOption.IGNORE_CASE)

        /** Hidden files and folders, macOS zip leftovers and Windows thumbnails. */
        fun ignoredPath(path: String): Boolean {
            val parts = path.split('/')
            return parts.any { it.startsWith(".") || it == "__MACOSX" } || parts.last().equals("Thumbs.db", true)
        }

        private fun ascii(bytes: ByteArray, from: Int, count: Int): String =
            buildString { for (i in from until minOf(bytes.size, from + count)) append((bytes[i].toInt() and 0xFF).toChar()) }

        fun cleanName(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim()

        /**
         * The cycle length a Serum-style wavetable WAV declares in its "clm " chunk
         * ("<!>2048 ..."), or null. [bytes] = at least the file's first few KB.
         */
        fun wavetableCycle(bytes: ByteArray): Int? {
            if (bytes.size < 12 || ascii(bytes, 0, 4) != "RIFF") return null
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = ascii(bytes, pos, 4)
                val len = (bytes[pos + 4].toInt() and 0xFF) or ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                    ((bytes[pos + 6].toInt() and 0xFF) shl 16) or ((bytes[pos + 7].toInt() and 0xFF) shl 24)
                if (id == "clm ") {
                    val body = ascii(bytes, pos + 8, minOf(len, 16))
                    return Regex("^<!>(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 16..8192 }
                }
                if (id == "data" || len < 0) return null
                pos += 8 + len + (len and 1)
            }
            return null
        }

        private val NOTE_TOKEN = Regex("(?<![A-Za-z0-9])([A-Ga-g])(#|b|s|♯|♭)?(-?[0-9])(?![0-9])")
        private val VELOCITY_TOKEN = Regex("(?<![A-Za-z])(?:v|vel|velocity|layer|dyn)[ _-]?([0-9]{1,3})(?![0-9])", RegexOption.IGNORE_CASE)
        private val DYNAMIC_TOKEN = Regex("(?<![A-Za-z])(ppp|pp|p|mp|mf|f|ff|fff)(?![A-Za-z])", RegexOption.IGNORE_CASE)
        private val RR_TOKEN = Regex("(?<![A-Za-z])(?:rr|round ?robin|take|alt)[ _-]?([0-9]{1,2})(?![0-9])", RegexOption.IGNORE_CASE)
        private val DYNAMICS = listOf("ppp", "pp", "p", "mp", "mf", "f", "ff", "fff")

        /**
         * Reads a note out of a sample's file name: "Rhodes C3", "Piano_F#2_v3", "Pad-Eb4-rr2".
         * C4 = MIDI 60 (as in SFZ). The note is the last note-like token, so a name such as
         * "A Bass C2" still finds C2. Null if no note is there.
         */
        fun parseSampleName(stem: String): SampleName? {
            val m = NOTE_TOKEN.findAll(stem).lastOrNull() ?: return null
            val letter = m.groupValues[1].lowercase()[0]
            val accidental = when (m.groupValues[2]) { "#", "s", "♯" -> 1; "b", "♭" -> -1; else -> 0 }
            val octave = m.groupValues[3].toInt()
            val base = mapOf('c' to 0, 'd' to 2, 'e' to 4, 'f' to 5, 'g' to 7, 'a' to 9, 'b' to 11).getValue(letter)
            val note = ((octave + 1) * 12 + base + accidental).takeIf { it in 0..127 } ?: return null
            var rest = stem.removeRange(m.range)
            val rr = RR_TOKEN.find(rest)?.also { rest = rest.removeRange(it.range) }?.groupValues?.get(1)?.toIntOrNull()
            var velocity = VELOCITY_TOKEN.find(rest)?.also { rest = rest.removeRange(it.range) }?.groupValues?.get(1)?.toIntOrNull()
            if (velocity == null) {
                DYNAMIC_TOKEN.find(rest)?.let {
                    velocity = DYNAMICS.indexOf(it.groupValues[1].lowercase()) + 1
                    rest = rest.removeRange(it.range)
                }
            }
            val base2 = rest.replace(Regex("[_\\-.()\\[\\]]+"), " ").replace(Regex("\\s+"), " ").trim()
            return SampleName(base2, note, velocity, rr)
        }
    }
}
