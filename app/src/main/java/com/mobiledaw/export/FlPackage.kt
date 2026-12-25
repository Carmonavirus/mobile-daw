package com.mobiledaw.export

import com.mobiledaw.model.Channel
import com.mobiledaw.model.NOTE_NAMES
import com.mobiledaw.model.isChopped
import com.mobiledaw.model.Project
import com.mobiledaw.model.SequenceCompiler
import com.mobiledaw.model.TICKS_PER_BAR
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What "This phone → FL Studio" sends to the Mobile DAW Link plugin (fl-plugin/): the open song
 * made ready for FL Studio, as one .zip the plugin unpacks next to the user's FL projects:
 *
 *   mobile-daw-fl.json          name, tempo, key, bars
 *   Stems/NN <channel>.wav      every channel / mixer track, 24-bit, the whole song, all from bar 1
 *   MIDI/<song>.mid             every channel's notes
 *   MIDI/Channel rack/All channels.mid: every channel, each on its own MIDI channel (16 per file): one drag
 *                               onto FL's Channel rack makes a channel per part, with its notes
 *   MIDI/Channels/NN <ch>.mid   one channel each (drops onto one FL channel)
 *   MIDI/Patterns/NN <p>.mid    one pattern each
 *   Sounds/<file>               the samples the channels play
 *
 * The stems are rendered by the same offline bounce as Export (Exporter), so they sound exactly
 * like the phone, effects included. Keep the layout in step with fl-plugin/src/plugin/ReceivedProject.
 */
object FlPackage {
    const val MANIFEST = "mobile-daw-fl.json"
    const val FORMAT = 1

    class Built(val file: File, val stems: Int)

    /**
     * A drum channel for "Drums: MIDI notes only": the built-in Kick/Snare/Hi-hat/Clap and sampler
     * channels, except chopped samples (their chops are audio, not drum hits).
     */
    fun isDrum(c: Channel): Boolean = c.instrument.isDrum && !c.isChopped

    /**
     * Renders [project] (loaded in the engine) into [workDir] and packs it. [progress] gets 0..1 and
     * what is happening; throws [ExportCancelled] once [cancelled] says so. [workDir] must belong
     * to this build alone: it is emptied first.
     *
     * [drumAudio] false: drum channels come as MIDI (and their samples) only, no stems. Audio clips
     * on the playlist and every other channel are always rendered.
     */
    suspend fun build(
        project: Project,
        filesDir: File,
        workDir: File,
        maxSlots: Int,
        appVersion: String,
        drumAudio: Boolean,
        progress: (Float, String) -> Unit,
        cancelled: () -> Boolean,
    ): Built {
        val compiled = SequenceCompiler.song(project)
        val stems = Exporter.stemsFor(project, compiled, maxSlots) { drumAudio || !isDrum(it) }
        val base = Exporter.safeName(project.name)
        workDir.deleteRecursively()
        val dir = File(workDir, "render")
        if (!dir.mkdirs()) throw java.io.IOException("Couldn't make a folder to render into (is the phone full?)")
        val options = ExportOptions(
            wav = false, mp3 = false, stems = stems.isNotEmpty(), midi = true,
            midiChannels = true, midiPatterns = true, song = true, wavBits = 24,
        )
        val files = Exporter(project, compiled, stems, options, dir, base, { f, label -> progress(f * 0.9f, label) }, cancelled).run()
        if (cancelled()) throw ExportCancelled()

        val sounds = LinkedHashMap<String, File>() // zip name -> file
        for (c in project.channels) {
            val f = c.sample?.let { File(filesDir, it) }?.takeIf { it.isFile } ?: continue
            if (f in sounds.values) continue
            var name = f.name
            var n = 2
            while ("Sounds/$name" in sounds) name = "${f.nameWithoutExtension} ${n++}.${f.extension}"
            sounds["Sounds/$name"] = f
        }

        val entries = ArrayList<Pair<String, File>>()
        for (f in files) {
            val parent = f.parentFile?.name
            val name = when {
                f.extension == "mid" && parent == "$base ${Exporter.MIDI_CHANNELS}" -> "MIDI/Channels/${f.name}"
                f.extension == "mid" && parent == "$base ${Exporter.MIDI_PATTERNS}" -> "MIDI/Patterns/${f.name}"
                f.extension == "mid" -> "MIDI/${f.name}"
                parent == "$base stems" -> "Stems/${f.name}"
                else -> f.name
            }
            entries += name to f
        }
        entries += sounds.map { (k, v) -> k to v }

        // One drag for the whole Channel rack. FL splits a dropped file by MIDI channel, and there
        // are 16, so bigger songs get a file per 16 channels.
        val rack = ArrayList<Pair<String, ByteArray>>()
        val parts = MidiWriter.parts(project, compiled.events)
        val song = MidiWriter.song(project, compiled.loopTicks)
        val chunks = parts.chunked(16)
        chunks.forEachIndexed { i, chunk ->
            val name = if (chunks.size == 1) "All channels" else "Channels ${i * 16 + 1}-${i * 16 + chunk.size}"
            rack += "MIDI/Channel rack/$name.mid" to MidiWriter.rackBytes(song, chunk)
        }

        val manifest = JsonObject(
            mapOf(
                "format" to JsonPrimitive(FORMAT),
                "app" to JsonPrimitive("Mobile DAW $appVersion"),
                "name" to JsonPrimitive(project.name),
                "bpm" to JsonPrimitive(project.bpm),
                "key" to JsonPrimitive(NOTE_NAMES[project.key.coerceIn(0, 11)] + if (project.minor) " minor" else " major"),
                "drums" to JsonPrimitive(if (drumAudio) "audio" else "midi"),
                "bars" to JsonPrimitive(maxOf(1, (compiled.loopTicks + TICKS_PER_BAR - 1) / TICKS_PER_BAR)),
                "stems" to JsonArray(entries.filter { it.first.startsWith("Stems/") }.map { JsonPrimitive(it.first) }),
            ),
        )

        val out = File(workDir, "$base (FL Studio).zip")
        val total = entries.sumOf { it.second.length() }.coerceAtLeast(1L)
        var done = 0L
        val buf = ByteArray(1 shl 16)
        ZipOutputStream(out.outputStream().buffered(1 shl 16)).use { zip ->
            // Stems are mostly long runs of silence before and after each part: the fastest level
            // still squeezes those to nothing, so less has to travel.
            zip.setLevel(1)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toString().encodeToByteArray())
            zip.closeEntry()
            for ((name, bytes) in rack) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            for ((name, f) in entries) {
                if (cancelled()) throw ExportCancelled()
                zip.putNextEntry(ZipEntry(name))
                f.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        zip.write(buf, 0, n)
                        done += n
                    }
                }
                zip.closeEntry()
                progress(0.9f + 0.1f * done / total, "Packing it for FL Studio")
            }
        }
        dir.deleteRecursively()
        return Built(out, stems.size)
    }
}
