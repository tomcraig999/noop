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
        assertEquals(listOf(0x00, 0x33, 0xFF, 0x15), ScaleProtocol.protocolCandidates(h("12 12 33 22 11 cc bb aa")))
        assertEquals(listOf(0x00, 0xFF, 0x15), ScaleProtocol.protocolCandidates(h("12 11 ff 33 22 11 cc bb aa 03 03 05 00 00 05 07 d0")))
        assertEquals(listOf(0x00, 0xFF, 0x15), ScaleProtocol.protocolCandidates(null))
        assertEquals(listOf(0x15, 0x00, 0xFF), ScaleProtocol.protocolCandidates(null, remembered = 0x15))
    }

    // Messages below are from the ES-26M-W's own log of 2026-12-25 (build 43's scale test).
    @Test fun theScalesOwnMessagesRead() {
        assertTrue(ScaleProtocol.checksumOk(h("12 11 ff 33 22 11 cc bb aa 03 03 05 00 00 05 07 d0")))
        assertTrue(ScaleProtocol.checksumOk(h("14 0b ff 00 00 01 00 00 00 00 1f")))
        assertArrayEquals(h("13 09 00 01 10 00 00 00 2d"), ScaleProtocol.config(0x00))
        val settled = ScaleProtocol.live(h("10 0b ff 1a 40 01 01 fe 01 f6 6b"))!!
        assertEquals(67.20, settled.weightKg, 1e-9)
        assertTrue(settled.settled && settled.checksumOk)
        assertEquals(510, settled.resistanceA)
        assertEquals(502, settled.resistanceB)
        // The same weight, no resistance: states 0x00 and 0x11 are not a finished reading.
        assertFalse(ScaleProtocol.live(h("10 0b ff 1a 40 00 00 00 00 00 74"))!!.settled)
        assertFalse(ScaleProtocol.live(h("10 0b ff 1a 40 11 00 00 00 00 85"))!!.settled)
    }

    @Test fun captureWaitsForEightSettledMessagesAndTakesTheMiddleResistance() {
        val frames = listOf("01 fe 01 f6 6b", "01 fd 01 f5 69", "01 f3 01 fa 64", "01 fc 01 f6 69", "01 f6 01 f7 64", "01 f8 01 f6 65", "01 fd 01 f2 66", "01 f1 01 f4 5c")
            .map { h("10 0b ff 1a 40 01 $it") }
        val capture = ScaleProtocol.Capture()
        for (f in frames.dropLast(1)) assertNull(capture.feed(f, 1L))
        assertEquals(7, capture.gathered)
        val w = capture.feed(frames.last(), 42L)!!
        assertEquals(42L, w.atMs)
        assertEquals(67.20, w.weightKg, 1e-9)
        assertEquals(8, w.frames)
        // A: 497 499 502 504 508 509 509 510 -> (504 + 508 + 1) / 2 = 506. B: 498 500 501 502 502 502 503 506 -> 502.
        assertEquals(506, w.resistanceA)
        assertEquals(502, w.resistanceB)
        assertEquals(13, w.spreadA)
        assertEquals(8, w.spreadB)
    }

    @Test fun captureStartsAgainWhenTheReadingIsInterrupted() {
        val settled = h("10 0b ff 1a 40 01 01 fe 01 f6 6b")
        val capture = ScaleProtocol.Capture()
        repeat(5) { assertNull(capture.feed(settled, 1L)) }
        assertNull(capture.feed(h("10 0b ff 1a 40 00 00 00 00 00 74"), 1L))
        assertEquals(0, capture.gathered)
        repeat(3) { assertNull(capture.feed(settled, 1L)) }
        assertEquals(3, capture.gathered)
        // A different weight starts the count again; a bad checksum is ignored outright.
        assertNull(capture.feed(h("10 0b ff 1a 4a 01 01 fe 01 f6 75"), 1L))
        assertEquals(1, capture.gathered)
        assertNull(capture.feed(h("10 0b ff 1a 4a 01 01 fe 01 f6 00"), 1L))
        assertEquals(1, capture.gathered)
        assertNull(capture.feed(h("12 11 ff 33 22 11 cc bb aa 03 03 05 00 00 05 07 d0"), 1L))
    }

    @Test fun weighInsSurviveSavingAndAreNotCountedTwice() {
        val w = ScaleProtocol.WeighIn(1_000_000L, 67.2, 506, 502, 8, 13, 8)
        assertEquals(listOf(w), ScaleProtocol.decode(ScaleProtocol.encode(listOf(w))))
        assertEquals(emptyList<ScaleProtocol.WeighIn>(), ScaleProtocol.decode("nonsense"))
        val fromApp = BodyReading(BodyKind.WEIGHT, 1_000_000L + 4 * 60_000L, 67.2, "com.qingniu.renpho")
        val fat = BodyReading(BodyKind.BODY_FAT, 1_000_000L, 18.0, "com.qingniu.renpho")
        assertEquals(listOf(fromApp, fat), ScaleProtocol.withDirect(listOf(fromApp, fat), listOf(w)))
        val later = w.copy(atMs = 1_000_000L + 60 * 60_000L)
        val merged = ScaleProtocol.withDirect(listOf(fromApp, fat), listOf(w, later))
        assertEquals(3, merged.size)
        assertEquals(ScaleProtocol.DIRECT_SOURCE, merged.last().source)
        assertEquals("the scale, over Bluetooth", BodyLogic.sourceName(merged.last().source))
        // A different weight minutes apart is a different weigh-in.
        assertEquals(3, ScaleProtocol.withDirect(listOf(fromApp, fat), listOf(w.copy(weightKg = 68.0))).size)
    }

    @Test fun broadcastFromThePublishedExample() {
        // The tail of a published settled frame: status 23, weight 58 1b = 7000 = 70.00 kg, then 88 13 03 b3 12.
        val settled = h("aa bb 33 22 11 cc bb aa 00 00 00 6a ff ff ff 23 a0 58 1b 88 13 03 b3 12")
        assertEquals(24, settled.size)
        val b = ScaleProtocol.broadcast(settled)!!
        assertEquals(70.00, b.weightKg, 1e-9)
        assertTrue(b.settled)
        assertEquals(0x23, b.status)
        assertEquals(5000, b.tail)
        assertEquals("88 13 03 b3 12", b.trailer)
        assertTrue(ScaleProtocol.sameAddress(b.addressEcho, "AA:BB:CC:11:22:33"))
        assertTrue(ScaleProtocol.sameAddress(b.addressEcho, "33:22:11:cc:bb:aa"))
        assertFalse(ScaleProtocol.sameAddress(b.addressEcho, "AA:BB:CC:11:22:34"))
        val moving = ScaleProtocol.broadcast(h("aa bb 33 22 11 cc bb aa 00 00 00 6a ff ff ff 02 a0 6c 1b 88 13 03 8c 12"))!!
        assertEquals(70.20, moving.weightKg, 1e-9)
        assertFalse(moving.settled)
        assertTrue(ScaleProtocol.broadcast(h("aa bb 33 22 11 cc bb aa 00 00 00 6a ff ff ff 15 a0 58 1b"))!!.settled)
        assertFalse(ScaleProtocol.broadcast(h("aa bb 33 22 11 cc bb aa 00 00 00 6a ff ff ff 14 a0 58 1b"))!!.settled)
        assertNull(ScaleProtocol.broadcast(h("aa bb 01 02")))
        assertNull(ScaleProtocol.broadcast(h("04 65 01 00 00 33 22 11 cc bb aa 00 00 00 00 00 00 00 00 00")))
    }

    @Test fun weightUsesTenthsOnlyWhenHundredthsIsNotAHumanWeight() {
        assertEquals(81.10, ScaleProtocol.weightKg(8110), 1e-9)
        assertEquals(81.1, ScaleProtocol.weightKg(811), 1e-9)
        assertEquals(0.0, ScaleProtocol.weightKg(0), 1e-9)
    }

    @Test fun pickingOutAScaleAndTidyingAnAddress() {
        assertTrue(ScaleProtocol.looksLikeScale("QN-Scale", emptyMap(), emptyList()))
        assertTrue(ScaleProtocol.looksLikeScale(null, mapOf(0xFFFF to h("aa bb 33 22 11 cc bb aa 00 00 00 6a ff ff ff 15 a0 58 1b")), emptyList()))
        assertTrue(ScaleProtocol.looksLikeScale(null, emptyMap(), listOf("0000ffe0-0000-1000-8000-00805f9b34fb")))
        assertFalse(ScaleProtocol.looksLikeScale("WHOOP 4A0934182", mapOf(0x004C to h("10 05")), listOf("61080001-8d6d-82b8-614a-1c8cb0f8dcc6")))
        assertEquals("AA:BB:CC:11:22:33", ScaleProtocol.cleanAddress("aa:bb:cc:11:22: 33"))
        assertEquals("AA:BB:CC:11:22:33", ScaleProtocol.cleanAddress("AABBCC112233"))
        assertNull(ScaleProtocol.cleanAddress("FF:03:00"))
    }

    @Test fun logLinesSayWhatTheBytesReadAs() {
        val line = ScaleProtocol.describe(h("10 0b 15 1f ae 01 02 15 01 e4 00 fa"))
        assertTrue(line, line.contains("81.10 kg") && line.contains("settled") && line.contains("533 / 484") && line.contains("checksum ok"))
        assertTrue(ScaleProtocol.describe(h("12 0f 15 33 22 11 cc bb aa 31 05 31 00 05 39")).contains("hello (15 bytes), checksum ok"))
        assertNotNull(ScaleProtocol.describe(ByteArray(0)))
    }

    @Test fun shoesOnGivesTheWeightAloneAfterALongWait() {
        val weighing = h("10 0b ff 1a 40 00 00 00 00 00 74")
        val measuring = h("10 0b ff 1a 40 11 00 00 00 00 85")
        val capture = ScaleProtocol.Capture()
        // The longest run seen before the body figures arrived was 29 messages; that must not end the wait.
        repeat(17) { assertNull(capture.feed(weighing, 1L)) }
        repeat(12) { assertNull(capture.feed(measuring, 1L)) }
        repeat(15) { assertNull(capture.feed(weighing, 1L)) }
        val w = capture.feed(weighing, 9L)!!
        assertEquals(67.20, w.weightKg, 1e-9)
        assertEquals(0, w.resistanceA)
        assertFalse(ScaleBody.usable(w))
        // A settled message with zero resistance (slippers) is not a body reading either.
        val zero = ScaleProtocol.Capture()
        repeat(44) { assertNull(zero.feed(h("10 0b ff 1a 40 01 00 00 00 00 75"), 1L)) }
        assertEquals(0, zero.feed(h("10 0b ff 1a 40 01 00 00 00 00 75"), 1L)!!.resistanceB)
    }

    @Test fun bodyFatByThePublishedFormula() {
        val w = ScaleProtocol.WeighIn(0L, 65.5, 500, 500, 8, 0, 0)
        val man = ScaleBody.Profile(173.0, "male")
        // 173^2 / 500 = 59.858; -10.68 + 0.65 x 59.858 + 0.26 x 65.5 + 0.02 x 500 = 55.2577 kg fat-free.
        assertEquals(55.2577, ScaleBody.fatFreeKg(65.5, 173.0, 500, "male"), 1e-4)
        assertEquals(15.637, ScaleBody.untunedBodyFatPct(w, man)!!, 1e-3)
        // -9.53 + 0.69 x 59.858 + 0.17 x 65.5 + 10 = 52.907
        assertEquals(52.907, ScaleBody.fatFreeKg(65.5, 173.0, 500, "female"), 1e-3)
        assertEquals((55.2577 + 52.907) / 2, ScaleBody.fatFreeKg(65.5, 173.0, 500, "nonbinary"), 1e-3)
        val e = ScaleBody.estimate(w, man, null)!!
        assertEquals(15.637, e.bodyFatPct, 1e-3)
        assertEquals(55.2577, e.fatFreeKg, 1e-3)
        assertEquals(65.5 - 55.2577, e.fatKg, 1e-3)
        assertEquals(55.2577 * 0.722, e.waterKg, 1e-3)
        assertEquals(370 + 21.6 * 55.2577, e.restingKcal, 1e-2)
        assertEquals(21.885, e.bmi, 1e-3)
        // More resistance means less fat-free mass and more fat: the figure follows the measurement.
        assertTrue(ScaleBody.untunedBodyFatPct(w.copy(resistanceA = 600), man)!! > 15.637)
        assertTrue(ScaleBody.untunedBodyFatPct(w.copy(resistanceA = 420), man)!! < 15.637)
        assertNull(ScaleBody.estimate(w.copy(resistanceA = 0), man, null))
        assertNull(ScaleBody.estimate(w.copy(resistanceA = 5000), man, null))
    }

    @Test fun tuningComesFromWeighInsAlsoTakenInRenpho() {
        val man = ScaleBody.Profile(173.0, "male")
        val minute = 60_000L
        val here = ScaleProtocol.WeighIn(100 * minute, 65.5, 500, 500, 8, 0, 0)
        val renphoWeight = BodyReading(BodyKind.WEIGHT, 96 * minute, 65.5, "com.qingniu.renpho")
        val renphoFat = BodyReading(BodyKind.BODY_FAT, 96 * minute, 13.4, "com.qingniu.renpho")
        val pairs = ScaleBody.pairs(listOf(here), listOf(renphoWeight, renphoFat))
        assertEquals(1, pairs.size)
        val offset = ScaleBody.offset(pairs, man)!!
        assertEquals(13.4 - 15.637, offset, 1e-3)
        assertEquals(13.4, ScaleBody.estimate(here, man, offset)!!.bodyFatPct, 1e-3)
        assertEquals(15.637, ScaleBody.estimate(here, man, offset)!!.untunedBodyFatPct, 1e-3)
        // Not a pair: too far apart, a different weight, a weigh-in without the body measured, or this app's own estimate.
        assertTrue(ScaleBody.pairs(listOf(here.copy(atMs = 200 * minute)), listOf(renphoWeight, renphoFat)).isEmpty())
        assertTrue(ScaleBody.pairs(listOf(here.copy(weightKg = 66.4)), listOf(renphoWeight, renphoFat)).isEmpty())
        assertTrue(ScaleBody.pairs(listOf(here.copy(resistanceA = 0)), listOf(renphoWeight, renphoFat)).isEmpty())
        assertTrue(ScaleBody.pairs(listOf(here), listOf(renphoFat.copy(source = ScaleBody.ESTIMATE_SOURCE))).isEmpty())
        assertNull(ScaleBody.offset(emptyList(), man))
    }

    @Test fun bodyScreenGetsEstimatesExceptWhereRenphoAlreadyGaveThem() {
        val man = ScaleBody.Profile(173.0, "male")
        val minute = 60_000L
        val paired = ScaleProtocol.WeighIn(100 * minute, 65.5, 500, 500, 8, 0, 0)
        val alone = ScaleProtocol.WeighIn(2000 * minute, 65.8, 510, 505, 8, 0, 0)
        val shoes = ScaleProtocol.WeighIn(3000 * minute, 66.9, 0, 0, 45, 0, 0)
        val renpho = listOf(
            BodyReading(BodyKind.WEIGHT, 96 * minute, 65.5, "com.qingniu.renpho"),
            BodyReading(BodyKind.BODY_FAT, 96 * minute, 13.4, "com.qingniu.renpho"),
        )
        val all = ScaleBody.withDirect(renpho, listOf(paired, alone, shoes), man)
        val estimates = all.filter { it.source == ScaleBody.ESTIMATE_SOURCE }
        assertEquals(setOf(BodyKind.BODY_FAT, BodyKind.LEAN_MASS, BodyKind.BODY_WATER, BodyKind.BONE_MASS, BodyKind.RESTING_ENERGY), estimates.map { it.kind }.toSet())
        assertTrue(estimates.all { it.atMs == alone.atMs })
        val fat = estimates.first { it.kind == BodyKind.BODY_FAT }.value
        val gap = 13.4 - ScaleBody.untunedBodyFatPct(paired, man)!!
        assertEquals(ScaleBody.untunedBodyFatPct(alone, man)!! + gap, fat, 1e-9)
        // The paired weigh-in is Renpho's own (same weight within minutes), so it is not added twice; the other two are.
        assertEquals(listOf(alone.atMs, shoes.atMs), all.filter { it.source == ScaleProtocol.DIRECT_SOURCE }.map { it.atMs })
        // With Renpho's readings out of reach, the remembered tuning gives the same figure.
        val offline = ScaleBody.withDirect(emptyList(), listOf(alone), man, rememberedOffset = gap)
        assertEquals(fat, offline.first { it.kind == BodyKind.BODY_FAT }.value, 1e-9)
        assertEquals("worked out from the scale's resistance", BodyLogic.sourceName(ScaleBody.ESTIMATE_SOURCE))
    }

    // The user's paired weigh-in of 2026-12-26: this app read 66.10 kg and 501 / 496; Renpho showed the figures below.
    @Test fun tunedToRenphoTheOtherFiguresComeOutAsRenphoShowsThem() {
        val man = ScaleBody.Profile(172.9, "male")
        val here = ScaleProtocol.WeighIn(5_000L, 66.10, 501, 496, 8, 0, 0)
        val pairs = ScaleBody.pairs(listOf(here), emptyList(), typed = mapOf(5_000L to 13.6))
        assertEquals(1, pairs.size)
        val e = ScaleBody.estimate(here, man, ScaleBody.offset(pairs, man))!!
        assertEquals(13.6, e.bodyFatPct, 1e-9)
        assertTrue("formula alone gave ${e.untunedBodyFatPct}", e.untunedBodyFatPct in 16.0..16.6)
        assertEquals(57.11, e.fatFreeKg, 0.005)
        assertEquals(54.27, e.muscleKg, 0.02)
        assertEquals(2.84, e.boneKg, 0.01)
        assertEquals(55.8, e.skeletalMusclePct, 0.05)
        assertEquals(12.0, e.subcutaneousFatPct, 0.05)
        assertEquals(62.4, e.waterPct, 0.05)
        assertEquals(19.7, e.proteinPct, 0.05)
        assertEquals(22.1, e.bmi, 0.05)
        // Resting energy is a standard formula, not Renpho's: 1,604 against Renpho's 1,596.
        assertEquals(1596.0, e.restingKcal, 10.0)
        // The day before (65.50 kg, Renpho 13.4%) the same shares give Renpho's figures too.
        val before = ScaleBody.estimate(ScaleProtocol.WeighIn(0L, 65.50, 500, 500, 8, 0, 0), man, 13.4 - ScaleBody.untunedBodyFatPct(ScaleProtocol.WeighIn(0L, 65.50, 500, 500, 8, 0, 0), man)!!)!!
        assertEquals(56.72, before.fatFreeKg, 0.005)
        assertEquals(2.81, before.boneKg, 0.01)
        assertEquals(53.91, before.muscleKg, 0.02)
        assertEquals(11.8, before.subcutaneousFatPct, 0.05)
        assertEquals(62.5, before.waterPct, 0.05)
        // A typed figure tunes the Body screen's readings as well, bone included.
        val all = ScaleBody.withDirect(emptyList(), listOf(here), man, typed = mapOf(5_000L to 13.6))
        assertEquals(13.6, all.first { it.kind == BodyKind.BODY_FAT }.value, 1e-9)
        assertEquals(2.84, all.first { it.kind == BodyKind.BONE_MASS }.value, 0.01)
    }
}
