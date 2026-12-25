package com.mobiledaw.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    /**
     * A pairing code as the laptop shows it, module for module. This exact pattern was read back
     * by an independent QR decoder (jsQR) when the encoder was written, so any change to it means
     * phones might not read the codes any more.
     */
    @Test
    fun pairingCodeMatchesDecodedReference() {
        val q = QrCode.encode("mobiledaw://qr/abcdefghijklmnop1234/receive")
        val expected = listOf(
            "111111101011111110100011001111111",
            "100000100010011000111000001000001",
            "101110100000001001111101001011101",
            "101110101110100011000111001011101",
            "101110101111100010010010001011101",
            "100000101011000101001101101000001",
            "111111101010101010101010101111111",
            "000000001010001001111110100000000",
            "100010111000000101001101011111001",
            "110100000100100111100101010101000",
            "100101100011111100101001100110100",
            "001101001101010100001010111010001",
            "010001101111110110010011101010011",
            "001100001011001001111100110100110",
            "101010100000000101001001100010110",
            "010000011110000111000101110011010",
            "011010101010011001011110101011000",
            "011000010111110110100001100100100",
            "000010100100010111000111110011100",
            "110101001000100101101100110010010",
            "110000111001111100111001101010011",
            "101110010110010011010011010101110",
            "000011101100101011010111010101010",
            "001101011110011001111100111111011",
            "110011100101100101001110111110010",
            "000000001101001111100100100010000",
            "111111101011100100101000101010000",
            "100000100000111010010011100010000",
            "101110101010011110010010111110011",
            "101110100101000001111000011011010",
            "101110100110011100001011111010100",
            "100000100100011111000110101110000",
            "111111101011010001011111101111001",
        )
        assertEquals(33, q.size)
        val got = (0 until q.size).map { y -> (0 until q.size).joinToString("") { x -> if (q[x, y]) "1" else "0" } }
        assertEquals(expected, got)
    }

    @Test
    fun picksTheSmallestVersionThatFits() {
        assertEquals(21, QrCode.encode("hi").size) // version 1
        assertEquals(45, QrCode.encode("x".repeat(120)).size) // version 7 (with version info)
        assertEquals(57, QrCode.encode("y".repeat(200)).size) // version 10
    }

    @Test
    fun finderPatternsInThreeCorners() {
        val q = QrCode.encode(qrLink("abcdefghijkl", "send"))
        for ((cx, cy) in listOf(3 to 3, q.size - 4 to 3, 3 to q.size - 4)) {
            assertTrue(q[cx, cy])
            assertTrue(!q[cx + 2, cy])
            assertTrue(q[cx + 3, cy])
        }
    }

    @Test
    fun linksRoundTrip() {
        assertEquals("abc234xyz789" to "receive", parseQrLink(qrLink("abc234xyz789", "receive")))
        assertEquals("abc234xyz789" to "send", parseQrLink(" mobiledaw://qr/abc234xyz789/send\n"))
        // The FL Studio plugin's code (fl-plugin/src/link/QrReceiver.h, QrReceiver::link).
        assertEquals("4qckvi6e64tf" to "fl", parseQrLink("mobiledaw://qr/4qckvi6e64tf/fl"))
        assertNull(parseQrLink("https://example.com/"))
        assertNull(parseQrLink("mobiledaw://qr/abc234xyz789/steal"))
        assertNull(parseQrLink("mobiledaw://qr/../../send"))
    }
}
