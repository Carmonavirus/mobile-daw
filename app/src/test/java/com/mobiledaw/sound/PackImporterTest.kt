package com.mobiledaw.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackImporterTest {
    /** A 16-bit mono WAV, optionally with Serum's "clm " chunk. */
    private fun wav(samples: Int, clm: String? = null): ByteArray {
        val clmBytes = clm?.toByteArray()?.let { if (it.size % 2 == 1) it + 0 else it }
        val dataBytes = samples * 2
        val size = 4 + (if (clmBytes != null) 8 + clmBytes.size else 0) + 8 + 16 + 8 + dataBytes
        val b = ByteBuffer.allocate(8 + size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(44100); b.putInt(88200); b.putShort(2); b.putShort(16)
        if (clmBytes != null) { b.put("clm ".toByteArray()); b.putInt(clmBytes.size); b.put(clmBytes) }
        b.put("data".toByteArray()); b.putInt(dataBytes)
        for (i in 0 until samples) b.putShort((Math.sin(i * 2 * Math.PI / 2048) * 12000).toInt().toShort())
        return b.array()
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in files) {
                z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun parsesNoteNames() {
        assertEquals(60, PackImporter.parseSampleName("Rhodes C4")!!.note)
        assertEquals(42, PackImporter.parseSampleName("Piano_F#2_v3")!!.note)
        assertEquals(3, PackImporter.parseSampleName("Piano_F#2_v3")!!.velocity)
        assertEquals("Piano", PackImporter.parseSampleName("Piano_F#2_v3")!!.base)
        assertEquals(63, PackImporter.parseSampleName("Pad-Eb4-rr2")!!.note)
        assertEquals(2, PackImporter.parseSampleName("Pad-Eb4-rr2")!!.roundRobin)
        assertEquals(36, PackImporter.parseSampleName("A Bass C2")!!.note)
        assertNull(PackImporter.parseSampleName("Kick 808 Hard"))
        assertNull(PackImporter.parseSampleName("Snare_12"))
    }

    @Test
    fun readsSerumCycleLength() {
        assertEquals(2048, PackImporter.wavetableCycle(wav(4096, "<!>2048 01000000 wavetable (www.xferrecords.com)")))
        assertNull(PackImporter.wavetableCycle(wav(4096)))
    }

    @Test
    fun sortsAPack() {
        val files = Files.createTempDirectory("app").toFile()
        val staging = Files.createTempDirectory("pack").toFile()
        try {
            val pack = zip(
                linkedMapOf(
                    "Trap Pack/Drums/Kicks/Kick 1.wav" to wav(2000),
                    "Trap Pack/Drums/Snares/Snare 1.wav" to wav(2000),
                    "Trap Pack/Keys/Rhodes C3.wav" to wav(3000),
                    "Trap Pack/Keys/Rhodes E3.wav" to wav(3000),
                    "Trap Pack/Keys/Rhodes G3.wav" to wav(3000),
                    "Trap Pack/Keys/Rhodes C4.wav" to wav(3000),
                    "Trap Pack/Serum/Tables/Growl.wav" to wav(2048 * 8),
                    "Trap Pack/Serum/Presets/Bass 1.fxp" to ByteArray(10),
                    "Trap Pack/Serum/Presets/Lead.SerumPreset" to ByteArray(10),
                    "Trap Pack/Kontakt/Choir.nki" to ByteArray(10),
                    "Trap Pack/Kontakt/Samples/Choir.ncw" to ByteArray(10),
                    "Trap Pack/Readme.txt" to "hi".toByteArray(),
                    "__MACOSX/Trap Pack/._Kick 1.wav" to ByteArray(10),
                    "../evil.wav" to wav(100),
                    "Trap Pack/Inner.zip" to zip(mapOf("Hat 1.wav" to wav(500))),
                ),
            )
            val importer = PackImporter(files)
            importer.unzip(pack.inputStream(), staging)
            assertTrue(!File(staging.parentFile, "evil.wav").exists())
            val r = importer.import(staging, "Trap Pack")

            assertEquals("Trap Pack", r.kit)
            assertEquals(3, r.kitSounds)  // kick, snare, hat from the zip inside the zip
            assertTrue(File(files, "kits/Trap Pack/Drums/Kicks/Kick 1.wav").exists())
            assertTrue(File(files, "kits/Trap Pack/Inner/Hat 1.wav").exists())

            assertEquals(1, r.instruments.size)
            val inst = r.instruments[0]
            assertEquals("Rhodes", inst.name)
            val sfz = File(files, inst.source.removePrefix(SfzLibrary.SOURCE))
            val text = sfz.readText()
            assertTrue(text, text.contains("sample=Rhodes C3.wav lokey=0 hikey=50 pitch_keycenter=48"))
            assertTrue(text, text.contains("sample=Rhodes C4.wav lokey=58 hikey=127 pitch_keycenter=60"))
            assertTrue(File(sfz.parentFile, "Rhodes E3.wav").exists())

            assertEquals(listOf("wavetables/Trap Pack/Growl.wav"), r.wavetables)
            val (samples, cycle) = Wavetables.read(File(files, r.wavetables[0]))!!
            assertEquals(2048, cycle)
            assertEquals(2048 * 8, samples.size)

            val reasons = r.skipped.associate { it.reason to it.files.size }
            assertEquals(2, reasons["Serum presets (they need Serum itself)"])
            assertEquals(1, reasons["Kontakt instruments (they need Kontakt)"])
            assertEquals(1, reasons["Kontakt compressed samples (.ncw, locked format)"])
            assertTrue(reasons.keys.none { it.contains("can't use") })  // readme and __MACOSX stay quiet
        } finally {
            files.deleteRecursively()
            staging.deleteRecursively()
        }
    }

    @Test
    fun keepsSfzInstrumentsWithTheirSamples() {
        val files = Files.createTempDirectory("app").toFile()
        val staging = Files.createTempDirectory("pack").toFile()
        try {
            File(staging, "Strings/samples").mkdirs()
            File(staging, "Strings/Strings.sfz").writeText("<region> sample=samples/Str_A3.wav key=57\n")
            File(staging, "Strings/samples/Str_A3.wav").writeBytes(wav(1000))
            File(staging, "Bonus/Clap.wav").also { it.parentFile.mkdirs() }.writeBytes(wav(500))
            File(staging, "Bonus/Piano.sf2").writeBytes(ByteArray(64))
            val r = PackImporter(files).import(staging, "Orchestra")
            assertEquals(1, r.instruments.size)
            assertTrue(File(files, "sfz/Orchestra/Strings/samples/Str_A3.wav").exists())
            assertEquals(1, r.kitSounds)  // only the clap: the SFZ sample isn't a drum
            assertEquals(1, r.soundFonts.size)
            assertNotNull(File(files, "soundfonts/Piano.sf2").takeIf { it.exists() })
        } finally {
            files.deleteRecursively()
            staging.deleteRecursively()
        }
    }
}
