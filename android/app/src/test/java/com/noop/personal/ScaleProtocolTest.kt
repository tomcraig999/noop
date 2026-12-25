package com.noop.personal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The byte rules, held against the worked examples in the published protocol write-ups. */
class ScaleProtocolTest {
    private fun h(s: String) = ScaleProtocol.unhex(s)

    @Test fun liveWeightMessageFromTheWriteUp() {
        // Documented as 81.10 kg, locked, resistances 533 and 484, checksum fa.
        val live = ScaleProtocol.live(h("10 0b 15 1f ae 01 02 15 01 e4 00 fa"))!!
        assertEquals(81.10, live.weightKg, 1e-9)
        assertTrue(live.settled)
        assertEquals(533, live.resistanceA)
        assertEquals(484, live.resistanceB)
        assertEquals(0x15, live.protocolByte)
        assertTrue(live.checksumOk)
        val moving = ScaleProtocol.live(h("10 0b 15 1f b8 00 00 00 00 00 00 00"))!!
        assertEquals(81.20, moving.weightKg, 1e-9)
        assertFalse(moving.settled)
        assertFalse(moving.checksumOk)
        assertNull(ScaleProtocol.live(h("12 0f 15")))
    }

    @Test fun helloChecksumAndTheSettingsMessage() {
        assertTrue(ScaleProtocol.checksumOk(h("12 0f 15 33 22 11 cc bb aa 31 05 31 00 05 39")))
        assertFalse(ScaleProtocol.checksumOk(h("12 0f 15 33 22 11 cc bb aa 31 05 31 00 05 3a")))
        assertArrayEquals(h("13 09 15 01 10 00 00 00 42"), ScaleProtocol.config(0x15))
        assertTrue(ScaleProtocol.checksumOk(ScaleProtocol.config(0xFF)))
    }

    @Test fun clockMessages() {
        // 2026-12-25 00:00:00 UTC is 1,798,156,800 s; less the scale's epoch offset = 851,454,000 = 0x32c02830.
        val now = 1_798_156_800_000L
        assertEquals(851_454_000L, ScaleProtocol.scaleSeconds(now))
        assertArrayEquals(h("02 30 28 c0 32"), ScaleProtocol.time(now))
        val sync = ScaleProtocol.timeSync(0x15, now)
        assertEquals(8, sync.size)
        assertArrayEquals(h("20 08 15 30 28 c0 32"), sync.copyOfRange(0, 7))
        assertTrue(ScaleProtocol.checksumOk(sync))
    }

    @Test fun protocolBytesToTry() {
        assertEquals(listOf(0x89, 0xFF, 0x00, 0x15), ScaleProtocol.protocolCandidates(h("12 12 89 8e 2a 00 03 ff")))
        assertEquals(listOf(0xFF, 0x00, 0x15), ScaleProtocol.protocolCandidates(h("12 12 ff 03 00 2a 8e 89")))
        assertEquals(listOf(0xFF, 0x00, 0x15), ScaleProtocol.protocolCandidates(null))
    }

    @Test fun broadcastFromThePublishedExample() {
        // The tail of a published settled frame: status 23, weight 58 1b = 7000 = 70.00 kg, then 88 13 03 b3 12.
        val settled = h("aa bb 89 8e 2a 00 03 ff 00 00 00 6a ff ff ff 23 a0 58 1b 88 13 03 b3 12")
        assertEquals(24, settled.size)
        val b = ScaleProtocol.broadcast(settled)!!
        assertEquals(70.00, b.weightKg, 1e-9)
        assertTrue(b.settled)
        assertEquals(0x23, b.status)
        assertEquals(5000, b.tail)
        assertEquals("88 13 03 b3 12", b.trailer)
        assertTrue(ScaleProtocol.sameAddress(b.addressEcho, "FF:03:00:2A:8E:89"))
        assertTrue(ScaleProtocol.sameAddress(b.addressEcho, "89:8e:2a:00:03:ff"))
        assertFalse(ScaleProtocol.sameAddress(b.addressEcho, "FF:03:00:2A:8E:88"))
        val moving = ScaleProtocol.broadcast(h("aa bb 89 8e 2a 00 03 ff 00 00 00 6a ff ff ff 02 a0 6c 1b 88 13 03 8c 12"))!!
        assertEquals(70.20, moving.weightKg, 1e-9)
        assertFalse(moving.settled)
        assertTrue(ScaleProtocol.broadcast(h("aa bb 89 8e 2a 00 03 ff 00 00 00 6a ff ff ff 15 a0 58 1b"))!!.settled)
        assertFalse(ScaleProtocol.broadcast(h("aa bb 89 8e 2a 00 03 ff 00 00 00 6a ff ff ff 14 a0 58 1b"))!!.settled)
        assertNull(ScaleProtocol.broadcast(h("aa bb 01 02")))
        assertNull(ScaleProtocol.broadcast(h("04 65 01 00 00 89 8e 2a 00 03 ff 00 00 00 00 00 00 00 00 00")))
    }

    @Test fun weightUsesTenthsOnlyWhenHundredthsIsNotAHumanWeight() {
        assertEquals(81.10, ScaleProtocol.weightKg(8110), 1e-9)
        assertEquals(81.1, ScaleProtocol.weightKg(811), 1e-9)
        assertEquals(0.0, ScaleProtocol.weightKg(0), 1e-9)
    }

    @Test fun pickingOutAScaleAndTidyingAnAddress() {
        assertTrue(ScaleProtocol.looksLikeScale("QN-Scale", emptyMap(), emptyList()))
        assertTrue(ScaleProtocol.looksLikeScale(null, mapOf(0xFFFF to h("aa bb 89 8e 2a 00 03 ff 00 00 00 6a ff ff ff 15 a0 58 1b")), emptyList()))
        assertTrue(ScaleProtocol.looksLikeScale(null, emptyMap(), listOf("0000ffe0-0000-1000-8000-00805f9b34fb")))
        assertFalse(ScaleProtocol.looksLikeScale("WHOOP 4A0934182", mapOf(0x004C to h("10 05")), listOf("61080001-8d6d-82b8-614a-1c8cb0f8dcc6")))
        assertEquals("FF:03:00:2A:8E:89", ScaleProtocol.cleanAddress("ff:03:00:2a:8e: 89"))
        assertEquals("FF:03:00:2A:8E:89", ScaleProtocol.cleanAddress("FF03002A8E89"))
        assertNull(ScaleProtocol.cleanAddress("FF:03:00"))
    }

    @Test fun logLinesSayWhatTheBytesReadAs() {
        val line = ScaleProtocol.describe(h("10 0b 15 1f ae 01 02 15 01 e4 00 fa"))
        assertTrue(line, line.contains("81.10 kg") && line.contains("settled") && line.contains("533 / 484") && line.contains("checksum ok"))
        assertTrue(ScaleProtocol.describe(h("12 0f 15 33 22 11 cc bb aa 31 05 31 00 05 39")).contains("hello (15 bytes), checksum ok"))
        assertNotNull(ScaleProtocol.describe(ByteArray(0)))
    }
}
