package com.mobiledaw.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "All channels" MIDI for FL Studio's Channel rack (FlPackage): one MIDI channel per part. */
class MidiRackTest {
    private val song = MidiWriter.Song("Test", 140, 0, true, 96 * 4)

    private fun part(name: String, drum: Boolean) =
        MidiWriter.Part(name, drum, listOf(MidiWriter.Note(0, 48, 60, 100), MidiWriter.Note(96, 48, 62, 90)))

    @Test
    fun everyPartGetsItsOwnMidiChannelEvenDrums() {
        val parts = listOf(part("Kick", true), part("Snare", true), part("Bass", false), part("Hat", true))
        val b = MidiWriter.rackBytes(song, parts)
        assertEquals("MThd", String(b, 0, 4, Charsets.US_ASCII))
        assertEquals(1, b[9].toInt())                 // format 1
        assertEquals(1 + parts.size, b[11].toInt())   // tempo track + one per part

        // Walk the tracks: collect the channels of note-ons per track, and the track names.
        var i = 14
        val channels = ArrayList<Set<Int>>()
        val names = ArrayList<String>()
        while (i < b.size) {
            assertEquals("MTrk", String(b, i, 4, Charsets.US_ASCII))
            val len = ((b[i + 4].toInt() and 0xFF) shl 24) or ((b[i + 5].toInt() and 0xFF) shl 16) or
                ((b[i + 6].toInt() and 0xFF) shl 8) or (b[i + 7].toInt() and 0xFF)
            val start = i + 8
            val end = start + len
            val chs = HashSet<Int>()
            var p = start
            var name = ""
            while (p < end) {
                while (b[p].toInt() and 0x80 != 0) p++  // delta time
                p++
                val status = b[p].toInt() and 0xFF
                if (status == 0xFF) {
                    val type = b[p + 1].toInt() and 0xFF
                    val l = b[p + 2].toInt() and 0xFF
                    if (type == 0x03) name = String(b, p + 3, l, Charsets.UTF_8)
                    p += 3 + l
                } else {
                    if (status and 0xF0 == 0x90) chs += status and 0x0F
                    p += 3
                }
            }
            channels += chs
            names += name
            i = end
        }
        assertEquals(listOf("Test", "Kick", "Snare", "Bass", "Hat"), names)
        assertTrue(channels[0].isEmpty())
        assertEquals(listOf(setOf(0), setOf(1), setOf(2), setOf(3)), channels.drop(1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun moreThanSixteenPartsAreRefused() {
        MidiWriter.rackBytes(song, (1..17).map { part("P$it", false) })
    }
}
