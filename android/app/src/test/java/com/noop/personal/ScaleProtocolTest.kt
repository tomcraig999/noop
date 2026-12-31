package com.noop.personal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    private val man = ScaleBody.Profile(173.0, "male", 48)
    private fun weighIn(atMs: Long, kg: Double, r: Int) = ScaleProtocol.WeighIn(atMs, kg, r, r, 8, 0, 0)

    @Test fun bodyFiguresByThePublishedFormulas() {
        val w = weighIn(0L, 66.1, 501)
        // Sun 2003: -10.68 + 0.65 x 173^2/501 + 0.26 x 66.1 + 0.02 x 501 = 55.356 kg fat-free, so 16.25% fat.
        assertEquals(55.356, ScaleBody.fatFreeKg(66.1, 173.0, 501, "male"), 1e-3)
        val e = ScaleBody.estimate(w, man)!!
        assertEquals(16.254, e.bodyFatPct, 1e-3)
        assertEquals(e.bodyFatPct, e.formulaBodyFatPct, 1e-12)
        assertEquals(55.356, e.fatFreeKg, 1e-3)
        assertEquals(66.1 - 55.356, e.fatKg, 1e-3)
        assertEquals(40.410, e.waterKg, 1e-3)
        assertEquals(40.410 / 66.1 * 100, e.waterPct, 1e-2)
        assertEquals(2.768, e.boneKg, 1e-3)
        // Janssen 2000: 0.401 x 173^2/501 + 3.825 - 0.071 x 48 + 5.102 = 29.474 kg.
        assertEquals(29.474, e.skeletalMuscleKg!!, 1e-3)
        assertEquals(25.649, ScaleBody.skeletalMuscleKg(173.0, 501, "female", 48), 1e-3)
        assertEquals(1565.69, e.restingKcal, 1e-2)
        assertEquals(22.086, e.bmi, 1e-3)
        assertNull(ScaleBody.estimate(w, ScaleBody.Profile(173.0, "male"))!!.skeletalMuscleKg)
        // The figure follows the measurement: more resistance, more fat.
        assertTrue(ScaleBody.formulaBodyFatPct(weighIn(0L, 66.1, 600), man)!! > 16.254)
        assertTrue(ScaleBody.formulaBodyFatPct(weighIn(0L, 66.1, 420), man)!! < 16.254)
        assertNull(ScaleBody.estimate(weighIn(0L, 66.1, 0), man))
        assertNull(ScaleBody.estimate(weighIn(0L, 66.1, 5000), man))
        assertTrue(ScaleBody.fatFreeKg(66.1, 173.0, 501, "nonbinary") in ScaleBody.fatFreeKg(66.1, 173.0, 501, "female")..55.356)
    }

    @Test fun tapeMeasureGivesBodyFatAndTheWaistRatio() {
        // US Navy, men: 495 / (1.0324 - 0.19077 log10(80 - 38) + 0.15456 log10(173)) - 450 = 13.20.
        val tape = ScaleBody.Tape(0L, 80.0, 38.0)
        assertEquals(13.203, ScaleBody.navyBodyFatPct(tape, man)!!, 1e-3)
        assertEquals(0.4624, ScaleBody.waistToHeight(tape, man)!!, 1e-4)
        // Women: 495 / (1.29579 - 0.35004 log10(70 + 95 - 32) + 0.221 log10(165)) - 450 = 24.86, and the hips are needed.
        val woman = ScaleBody.Profile(165.0, "female", 40)
        assertEquals(24.856, ScaleBody.navyBodyFatPct(ScaleBody.Tape(0L, 70.0, 32.0, 95.0), woman)!!, 1e-3)
        assertNull(ScaleBody.navyBodyFatPct(ScaleBody.Tape(0L, 70.0, 32.0), woman))
        assertNull(ScaleBody.navyBodyFatPct(ScaleBody.Tape(0L, 38.0, 38.0), man))
        // A bigger waist reads as more fat.
        assertTrue(ScaleBody.navyBodyFatPct(ScaleBody.Tape(0L, 90.0, 38.0), man)!! > 13.203)
        assertEquals(ScaleBody.WaistBand.LOW, ScaleBody.waistBand(0.39))
        assertEquals(ScaleBody.WaistBand.HEALTHY, ScaleBody.waistBand(0.4624))
        assertEquals(ScaleBody.WaistBand.RAISED, ScaleBody.waistBand(0.5))
        assertEquals(ScaleBody.WaistBand.HIGH, ScaleBody.waistBand(0.6))
    }

    @Test fun aScanMovesTheScalesBodyFatToAgreeWithIt() {
        val day = 86_400_000L
        val near = weighIn(100 * day, 66.1, 501)
        val far = weighIn(10 * day, 66.1, 501)
        val scan = ScaleBody.Scan(102 * day, 14.0)
        val offset = ScaleBody.scanOffset(scan, listOf(far, near), man)!!
        assertEquals(14.0 - 16.254, offset, 1e-3)
        val e = ScaleBody.estimate(near, man, offset)!!
        assertEquals(14.0, e.bodyFatPct, 1e-9)
        assertEquals(16.254, e.formulaBodyFatPct, 1e-3)
        assertEquals(66.1 * 0.86, e.fatFreeKg, 1e-9)
        assertNull(ScaleBody.scanOffset(null, listOf(near), man))
        assertNull(ScaleBody.scanOffset(scan, listOf(far), man))
        assertNull(ScaleBody.scanOffset(scan, listOf(weighIn(100 * day, 66.1, 0)), man))
    }

    @Test fun weighInsAreSortedByTheirCircumstances() {
        val zone = java.time.ZoneId.of("UTC")
        val hour = 3_600_000L
        val eight = 8 * hour
        assertEquals(ScaleBody.Condition.MORNING, ScaleBody.condition(eight, zone, emptyList()))
        assertEquals(ScaleBody.Condition.MORNING_AFTER_EXERCISE, ScaleBody.condition(eight, zone, listOf(eight - hour)))
        assertEquals(ScaleBody.Condition.MORNING, ScaleBody.condition(eight, zone, listOf(eight - 4 * hour)))
        // A workout that ends after the weigh-in does not count.
        assertEquals(ScaleBody.Condition.MORNING, ScaleBody.condition(eight, zone, listOf(eight + hour)))
        assertEquals(ScaleBody.Condition.AFTER_EXERCISE, ScaleBody.condition(20 * hour, zone, listOf(19 * hour)))
        assertEquals(ScaleBody.Condition.OTHER, ScaleBody.condition(20 * hour, zone, emptyList()))
        assertEquals(ScaleBody.Condition.OTHER, ScaleBody.condition(11 * hour, zone, emptyList()))
    }

    @Test fun trendComparesLikeWithLike() {
        val day = 86_400_000L
        val now = 100 * day
        val mornings = setOf(99L, 97L, 95L, 70L, 68L)
        val list = listOf(
            weighIn(68 * day, 67.0, 510), weighIn(70 * day, 67.4, 512),
            weighIn(95 * day, 66.3, 500), weighIn(97 * day, 66.1, 501), weighIn(99 * day, 65.9, 503),
            // Evenings: heavier, and never mixed into the morning trend.
            weighIn(96 * day, 67.9, 480), weighIn(98 * day, 68.1, 478),
        )
        val conditionOf = { w: ScaleProtocol.WeighIn -> if (w.atMs / day in mornings) ScaleBody.Condition.MORNING_AFTER_EXERCISE else ScaleBody.Condition.OTHER }
        val t = ScaleBody.trend(list, man, null, now, conditionOf)!!
        assertEquals(ScaleBody.Condition.MORNING_AFTER_EXERCISE, t.condition)
        assertEquals(3, t.count)
        assertEquals(66.1, t.weightKg, 1e-9)
        assertEquals(ScaleBody.formulaBodyFatPct(weighIn(0L, 66.1, 501), man)!!, t.bodyFatPct!!, 0.3)
        assertEquals(66.1 - 67.2, t.weightChangeKg!!, 1e-9)
        assertTrue(t.bodyFatChange!! < 0)
        // With nothing from the weeks before there is a figure and no change.
        val fresh = ScaleBody.trend(list.filter { it.atMs > 90 * day }, man, null, now, conditionOf)!!
        assertNull(fresh.weightChangeKg)
        assertNull(fresh.bodyFatChange)
        // Weight-only weigh-ins still give a weight trend.
        val shoes = ScaleBody.trend(listOf(weighIn(99 * day, 66.0, 0)), man, null, now, conditionOf)!!
        assertEquals(66.0, shoes.weightKg, 1e-9)
        assertNull(shoes.bodyFatPct)
        assertNull(ScaleBody.trend(emptyList(), man, null, now, conditionOf))
    }

    @Test fun bodyScreenGetsThisAppsFiguresExceptWhereAnotherAppGaveThem() {
        val minute = 60_000L
        val shared = weighIn(100 * minute, 65.5, 500)
        val alone = weighIn(2000 * minute, 65.8, 510)
        val shoes = weighIn(3000 * minute, 66.9, 0)
        val renpho = listOf(
            BodyReading(BodyKind.WEIGHT, 96 * minute, 65.5, "com.qingniu.renpho"),
            BodyReading(BodyKind.BODY_FAT, 96 * minute, 13.4, "com.qingniu.renpho"),
        )
        val all = ScaleBody.withDirect(renpho, listOf(shared, alone, shoes), man)
        val estimates = all.filter { it.source == ScaleBody.ESTIMATE_SOURCE }
        assertEquals(setOf(BodyKind.BODY_FAT, BodyKind.LEAN_MASS, BodyKind.BODY_WATER, BodyKind.BONE_MASS, BodyKind.RESTING_ENERGY), estimates.map { it.kind }.toSet())
        assertTrue(estimates.all { it.atMs == alone.atMs })
        // No tuning to the other app: the figure is the formula's own.
        assertEquals(ScaleBody.formulaBodyFatPct(alone, man)!!, estimates.first { it.kind == BodyKind.BODY_FAT }.value, 1e-12)
        assertEquals(listOf(alone.atMs, shoes.atMs), all.filter { it.source == ScaleProtocol.DIRECT_SOURCE }.map { it.atMs })
        assertEquals("worked out from the scale's resistance", BodyLogic.sourceName(ScaleBody.ESTIMATE_SOURCE))
    }

    @Test fun everyLabelOnTheBodyPictureHasAPlaceAndAFigure() {
        assertEquals(8, ScaleBody.CALLOUTS.map { it.key }.toSet().size)
        for (left in listOf(true, false)) assertEquals((0 until ScaleBody.CALLOUT_ROWS).toList(), ScaleBody.CALLOUTS.filter { it.left == left }.map { it.row }.sorted())
        for (c in ScaleBody.CALLOUTS) {
            assertTrue(c.key, c.x in 0.0..1.0 && c.y in 0.0..1.0)
            // A label on the left points at the left half of the figure, and so on, so no line crosses the body.
            assertTrue(c.key, if (c.left) c.x < 0.5 else c.x > 0.5)
        }
        val e = ScaleBody.estimate(weighIn(0L, 66.1, 501), man)!!
        val values = BodyMapValues(e, 66.1, null, ScaleBody.Tape(0L, 80.0, 38.0)).byKey
        assertEquals(ScaleBody.CALLOUTS.map { it.key }.toSet(), values.keys)
        assertEquals("16.3%", values.getValue("fat").second)
        assertEquals("66.1 kg", values.getValue("weight").second)
        assertEquals("29.5 kg", values.getValue("muscle").second)
        assertEquals("80 cm", values.getValue("waist").second)
        // Another app's body fat fills in when this app has none of its own; everything else waits.
        val bare = BodyMapValues(null, 65.5, 13.4, null).byKey
        assertEquals("13.4%", bare.getValue("fat").second)
        assertEquals("–", bare.getValue("waist").second)
        assertEquals("–", bare.getValue("bone").second)
    }

    @Test fun theHeartBeatsAtTheLiveRateOrSaysItIsNotLive() {
        assertEquals(ScaleBody.Beat(58, true), ScaleBody.beat(58, bonded = true, worn = true, restingBpm = 50))
        // Not worn, not connected, or an impossible figure: the resting rate, marked as not live.
        assertEquals(ScaleBody.Beat(50, false), ScaleBody.beat(58, bonded = true, worn = false, restingBpm = 50))
        assertEquals(ScaleBody.Beat(50, false), ScaleBody.beat(58, bonded = false, worn = true, restingBpm = 50))
        assertEquals(ScaleBody.Beat(50, false), ScaleBody.beat(12, bonded = true, worn = true, restingBpm = 50))
        assertEquals(ScaleBody.Beat(50, false), ScaleBody.beat(null, bonded = true, worn = true, restingBpm = 50))
        assertNull(ScaleBody.beat(null, bonded = false, worn = false, restingBpm = null))
        // At 60 a minute one beat lasts a second.
        assertEquals(0.0, ScaleBody.beatPhase(0L, 60), 1e-12)
        assertEquals(0.25, ScaleBody.beatPhase(250_000_000L, 60), 1e-9)
        assertEquals(0.25, ScaleBody.beatPhase(3_250_000_000L, 60), 1e-9)
        assertEquals(0.5, ScaleBody.beatPhase(250_000_000L, 120), 1e-9)
        // Biggest at the start of the beat, a smaller second squeeze, still in between, and no jump where one beat meets the next.
        assertEquals(1.20, ScaleBody.beatScale(0.0), 0.005)
        assertEquals(1.10, ScaleBody.beatScale(0.22), 0.005)
        assertEquals(1.0, ScaleBody.beatScale(0.6), 0.001)
        assertEquals(ScaleBody.beatScale(0.001), ScaleBody.beatScale(0.999), 1e-6)
        assertTrue((0..100).all { ScaleBody.beatScale(it / 100.0) in 1.0..1.21 })
    }

    @Test fun theTapeBringsTheScalesBodyFatIntoLineUnlessThereIsAScan() {
        val day = 86_400_000L
        val morning = weighIn(100 * day, 66.1, 501)
        val later = weighIn(104 * day, 66.4, 512)
        val tape = ScaleBody.Tape(100 * day + 3_600_000L, 80.0, 38.0)
        val byTape = ScaleBody.correction(null, tape, listOf(morning, later), man)
        assertEquals(ScaleBody.Anchor.TAPE, byTape.anchor)
        // On the day of the tape the picture's body fat is the tape's 13.2%, and the formula's 16.3% is kept as a note.
        val e = ScaleBody.estimate(morning, man, byTape.offset)!!
        assertEquals(ScaleBody.navyBodyFatPct(tape, man)!!, e.bodyFatPct, 1e-9)
        assertEquals(16.254, e.formulaBodyFatPct, 1e-3)
        // Afterwards it still follows the scale: a higher resistance reads as more fat than on the tape day.
        assertTrue(ScaleBody.estimate(later, man, byTape.offset)!!.bodyFatPct > e.bodyFatPct)
        // A scan outranks the tape; with neither, or with no weigh-in to fix it on, nothing is applied.
        val byScan = ScaleBody.correction(ScaleBody.Scan(100 * day, 14.0), tape, listOf(morning), man)
        assertEquals(ScaleBody.Anchor.SCAN, byScan.anchor)
        assertEquals(14.0, ScaleBody.estimate(morning, man, byScan.offset)!!.bodyFatPct, 1e-9)
        assertEquals(ScaleBody.Correction(ScaleBody.Anchor.NONE, null), ScaleBody.correction(null, null, listOf(morning), man))
        assertEquals(ScaleBody.Anchor.NONE, ScaleBody.correction(null, tape, listOf(weighIn(100 * day, 66.1, 0)), man).anchor)
    }

    @Test fun theMuscleMapsCoverEveryMuscleTheLibraryNames() {
        fun asset(name: String) = listOf("src/main/assets/strength/$name", "app/src/main/assets/strength/$name").map { File(it) }.first { it.exists() }.readText()
        val named = (ExerciseLibrary.decode(asset("exercises.json")) + ExerciseLibrary.decode(asset("extra_exercises.json"))).flatMap { it.muscles + it.alsoWorks }.toSet()
        assertTrue("not on either picture: ${named - (BodyMuscles.FRONT + BodyMuscles.BACK).toSet()}", (BodyMuscles.FRONT + BodyMuscles.BACK).containsAll(named))
        for ((file, labels) in listOf("body_front_muscles.png" to BodyMuscles.FRONT, "body_back_muscles.png" to BodyMuscles.BACK)) {
            val grey = greyPng(listOf("src/main/res/drawable-nodpi/$file", "app/src/main/res/drawable-nodpi/$file").map { File(it) }.first { it.exists() }.readBytes())
            val counts = IntArray(labels.size)
            for (value in grey) {
                // Every pixel is exactly one of the map's numbers.
                assertEquals(file, 0, value % BodyMuscles.STEP)
                counts[BodyMuscles.index(value, labels)] += 1
            }
            assertEquals(237 * 600, grey.size)
            for (i in 1 until labels.size) assertTrue("$file has no ${labels[i]}", counts[i] > 300)
        }
        assertEquals(listOf(MuscleState.OFF, MuscleState.MAIN, MuscleState.OFF, MuscleState.ALSO), BodyMuscles.states(BodyMuscles.FRONT, listOf("Chest"), listOf("Quads")).take(4))
        assertEquals(3, BodyMuscles.index(60, BodyMuscles.FRONT))
        assertEquals(0, BodyMuscles.index(240, BodyMuscles.FRONT))
    }

    /** The pixels of an 8-bit grey PNG, read by hand because the test classpath has no image library. */
    private fun greyPng(bytes: ByteArray): IntArray {
        fun int(at: Int) = ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
        var at = 8
        var width = 0
        var height = 0
        val data = java.io.ByteArrayOutputStream()
        while (at < bytes.size) {
            val length = int(at)
            val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
            if (type == "IHDR") {
                width = int(at + 8); height = int(at + 12)
                assertEquals("bit depth", 8, bytes[at + 16].toInt())
                assertEquals("grey", 0, bytes[at + 17].toInt())
            }
            if (type == "IDAT") data.write(bytes, at + 8, length)
            at += length + 12
        }
        val raw = ByteArray((width + 1) * height)
        java.util.zip.Inflater().apply { setInput(data.toByteArray()); inflate(raw); end() }
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val filter = raw[y * (width + 1)].toInt()
            for (x in 0 until width) {
                val value = raw[y * (width + 1) + 1 + x].toInt() and 0xFF
                val left = if (x > 0) out[y * width + x - 1] else 0
                val up = if (y > 0) out[(y - 1) * width + x] else 0
                val corner = if (x > 0 && y > 0) out[(y - 1) * width + x - 1] else 0
                val predicted = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    else -> { val p = left + up - corner; val a = kotlin.math.abs(p - left); val b = kotlin.math.abs(p - up); val c = kotlin.math.abs(p - corner); if (a <= b && a <= c) left else if (b <= c) up else corner }
                }
                out[y * width + x] = (value + predicted) and 0xFF
            }
        }
        return out
    }

    @Test fun theRenderedHeartStepsThroughItsPicturesOncePerBeat() {
        assertEquals(0, ScaleBody.heartFrame(0.0))
        assertEquals(12, ScaleBody.heartFrame(0.5))
        assertEquals(ScaleBody.HEART_FRAMES - 1, ScaleBody.heartFrame(0.999))
        assertEquals(ScaleBody.HEART_FRAMES - 1, ScaleBody.heartFrame(1.0))
        // Every picture is shown, in order, over one beat.
        assertEquals((0 until ScaleBody.HEART_FRAMES).toList(), (0 until 240).map { ScaleBody.heartFrame(it / 240.0) }.distinct())
        // The sheet holds exactly the pictures the code steps through.
        assertEquals(0, ScaleBody.HEART_FRAMES % ScaleBody.HEART_COLUMNS)
        assertEquals(1000, ScaleBody.beatMillis(60))
        assertEquals(500, ScaleBody.beatMillis(120))
    }

    @Test fun theFigureTurnsThroughItsPicturesAndItsLabelsFollowTheBody() {
        // Turning wraps either way round the 24 pictures.
        assertEquals(0, ScaleBody.turnStep(0f))
        assertEquals(1, ScaleBody.turnStep(1.4f))
        assertEquals(23, ScaleBody.turnStep(-1f))
        assertEquals(0, ScaleBody.turnStep(24f))
        assertEquals(5, ScaleBody.turnStep(-43f))
        // A point on the figure's left is right of centre from the front, left of centre from behind,
        // and on the centre line from the side: it moves sideways only, never up or down.
        val p = ScaleBody.BodyPoint(0.10, 0.0, 1.0)
        val (fx, fy) = ScaleBody.project(p, 0)
        val (bx, by) = ScaleBody.project(p, 12)
        val (sx, sy) = ScaleBody.project(p, 6)
        assertTrue(fx > 0.5 && bx < 0.5)
        assertEquals(1.0, fx + bx, 1e-9)
        assertEquals(0.5, sx, 1e-9)
        assertEquals(fy, by, 1e-12); assertEquals(fy, sy, 1e-12)
        assertEquals((1.76 - 1.0) / 1.80, fy, 1e-12)
        // The heart is in the front of the chest: shown from the front, hidden from behind.
        assertTrue(ScaleBody.facing(ScaleBody.HEART_POINT, 0))
        assertFalse(ScaleBody.facing(ScaleBody.HEART_POINT, 12))
        // A tape round the waist shows its side-to-side width from the front and its depth from the side.
        assertEquals(ScaleBody.WAIST_BAND.halfWide / ScaleBody.FIGURE_WIDTH_M, ScaleBody.bandHalfWidth(ScaleBody.WAIST_BAND, 0), 1e-9)
        assertEquals(ScaleBody.WAIST_BAND.halfDeep / ScaleBody.FIGURE_WIDTH_M, ScaleBody.bandHalfWidth(ScaleBody.WAIST_BAND, 6), 1e-9)
        // Every label has a point on the model, and every point stays inside the picture at every angle.
        assertEquals(ScaleBody.CALLOUTS.map { it.key }.toSet(), ScaleBody.ANCHORS.keys)
        for (step in 0 until ScaleBody.TURN_STEPS) for (a in ScaleBody.ANCHORS.values) {
            val (x, y) = ScaleBody.project(a, step)
            assertTrue(x in 0.2..0.8 && y in 0.0..1.0)
        }
    }

    @Test fun everyPictureOfTheModelShipsWithTheApp() {
        val folder = listOf("src/main/assets/body3d", "app/src/main/assets/body3d").map { java.io.File(it) }.first { it.isDirectory }
        for (layer in ScaleBody.BodyLayer.entries) for (step in 0 until ScaleBody.TURN_STEPS) {
            val f = java.io.File(folder, BodyPictures.turnFile(layer, step))
            assertTrue("${f.name} is missing", f.length() > 2_000)
        }
        for (part in BodyPictures.TORSO_PARTS) assertTrue("torso_$part.webp is missing", java.io.File(folder, "torso_$part.webp").length() > 2_000)
        assertEquals(ScaleBody.BodyLayer.entries.size * ScaleBody.TURN_STEPS + BodyPictures.TORSO_PARTS.size, folder.listFiles()!!.size)
    }

    @Test fun theLungsFillAndEmptyOncePerBreath() {
        val perMinute = 15.0                       // one breath every four seconds
        assertEquals(0.0, ScaleBody.breath(0L, perMinute), 1e-9)
        assertEquals(1.0, ScaleBody.breath(2_000_000_000L, perMinute), 1e-6)
        assertEquals(0.0, ScaleBody.breath(4_000_000_000L, perMinute), 1e-6)
        assertEquals(0.5, ScaleBody.breath(1_000_000_000L, perMinute), 1e-6)
        // An impossible rate is held to a believable one, so the picture never flickers or freezes.
        assertEquals(ScaleBody.breath(1_000_000_000L, 60.0), ScaleBody.breath(1_000_000_000L, 500.0), 1e-12)
        // The boxes the organs are drawn in are inside the torso picture.
        for (b in listOf(ScaleBody.TORSO_LUNGS, ScaleBody.TORSO_HEART, ScaleBody.TORSO_GUT)) assertTrue(b.left in 0.0..b.right && b.right <= 1.0 && b.top in 0.0..b.bottom && b.bottom <= 1.0)
    }
}
