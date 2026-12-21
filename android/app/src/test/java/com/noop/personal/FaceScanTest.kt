package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The face scan's signal processing on simulated camera colour, and the cuff-anchored estimate.
 * The signal tests recover several injected heart rates and breathing rates, and check that a
 * recording with no pulse in it, including one whose lighting flickers at a pulse-like rate, comes
 * back as no reading.
 */
class FaceScanTest {

    /**
     * A face's average colour over [seconds] at roughly 30 frames a second with uneven frame timing.
     * The pulse changes the three channels in the proportions blood volume does; lighting changes all
     * three alike. Breathing speeds and slows the beats and makes them taller and shorter.
     */
    private fun recording(
        heartRate: Double?,
        breathsPerMinute: Double = 14.0,
        seconds: Double = 30.0,
        fps: Double = 30.0,
        noise: Double = 0.15,
        flickerHz: Double = 0.0,
        seed: Long = 7,
    ): List<RgbSample> {
        val random = Random(seed)
        val out = ArrayList<RgbSample>()
        var t = 0.0
        var phase = 0.0
        var last = 0.0
        while (t <= seconds) {
            val breath = sin(2 * PI * breathsPerMinute / 60.0 * t)
            if (heartRate != null) phase += 2 * PI * heartRate / 60.0 * (1 + 0.05 * breath) * (t - last)
            last = t
            val beat = if (heartRate == null) 0.0 else (sin(phase) + 0.35 * sin(2 * phase + 0.9)) * (1 + 0.3 * breath)
            val light = 1 + 0.03 * sin(2 * PI * 0.23 * t) + 0.01 * t / seconds +
                (if (flickerHz > 0) 0.02 * sin(2 * PI * flickerHz * t) else 0.0)
            val pulse = 0.004 * beat
            out.add(
                RgbSample(
                    tMs = t * 1000,
                    r = 150 * light * (1 + 0.33 * pulse) + noise * random.nextGaussian(),
                    g = 110 * light * (1 + 0.77 * pulse) + noise * random.nextGaussian(),
                    b = 90 * light * (1 + 0.53 * pulse) + noise * random.nextGaussian(),
                ),
            )
            // Frames arrive unevenly, and now and then one is dropped.
            t += (1 / fps) * (1 + 0.1 * (random.nextDouble() - 0.5)) * (if (random.nextInt(40) == 0) 2 else 1)
        }
        return out
    }

    @Test
    fun recoversEachInjectedHeartRate() {
        for (bpm in listOf(48.0, 57.0, 66.0, 78.0, 95.0, 120.0, 150.0)) {
            val reading = FaceScanMath.analyse(recording(bpm))
            assertNull("problem at $bpm", reading.problem)
            assertEquals("heart rate $bpm", bpm, reading.heartRate!!, 1.5)
            assertTrue("quality at $bpm was ${reading.quality}", reading.quality >= FaceScanMath.MIN_QUALITY)
        }
    }

    @Test
    fun heartRateHoldsAcrossSeedsAndHeavierNoise() {
        for (seed in 1L..6L) {
            val reading = FaceScanMath.analyse(recording(63.0, noise = 0.3, seed = seed))
            assertEquals("seed $seed", 63.0, reading.heartRate ?: 0.0, 2.0)
        }
    }

    @Test
    fun noPulseInTheRecordingGivesNoReading() {
        for (seed in 1L..8L) {
            val reading = FaceScanMath.analyse(recording(null, seed = seed))
            assertEquals("seed $seed read ${reading.heartRate}", ScanProblem.NO_PULSE, reading.problem)
            assertNull(reading.heartRate)
        }
    }

    @Test
    fun lightingThatFlickersAtAPulseRateIsNotReadAsAPulse() {
        // 1.2 Hz is 72 a minute. The flicker changes all three colours alike, which a pulse does not.
        val reading = FaceScanMath.analyse(recording(null, flickerHz = 1.2))
        assertEquals(ScanProblem.NO_PULSE, reading.problem)
    }

    @Test
    fun aRealPulseIsFoundBesideFlickerAtAnotherRate() {
        val reading = FaceScanMath.analyse(recording(58.0, flickerHz = 1.5))
        assertEquals(58.0, reading.heartRate!!, 1.5)
    }

    @Test
    fun recoversEachInjectedBreathingRate() {
        for (breaths in listOf(9.0, 12.0, 15.0, 19.0)) {
            val reading = FaceScanMath.analyse(recording(62.0, breathsPerMinute = breaths, noise = 0.05))
            assertNotNull("breathing $breaths not read", reading.breathing)
            assertEquals("breathing $breaths", breaths, reading.breathing!!, 2.0)
        }
    }

    @Test
    fun shortOrSlowRecordingsAreRefused() {
        assertEquals(ScanProblem.TOO_SHORT, FaceScanMath.analyse(recording(70.0, seconds = 12.0)).problem)
        assertEquals(ScanProblem.LOW_FRAME_RATE, FaceScanMath.analyse(recording(70.0, fps = 8.0)).problem)
        assertEquals(ScanProblem.TOO_SHORT, FaceScanMath.analyse(emptyList()).problem)
    }

    @Test
    fun riseShareIsReportedForACleanPulse() {
        val rise = FaceScanMath.analyse(recording(66.0, noise = 0.02)).riseFraction
        assertNotNull(rise)
        assertTrue("rise share $rise", rise!! > 0.15 && rise < 0.85)
    }

    // --- the camera frame ---------------------------------------------------------------------

    private class Frame(val y: ByteBuffer, val u: ByteBuffer, val v: ByteBuffer, val width: Int, val height: Int)

    /** A frame whose centre block has one colour and the rest another. Chroma planes are half size. */
    private fun frame(width: Int, height: Int, centre: Triple<Int, Int, Int>, edge: Triple<Int, Int, Int>): Frame {
        val y = ByteBuffer.allocate(width * height)
        val u = ByteBuffer.allocate(width / 2 * (height / 2))
        val v = ByteBuffer.allocate(width / 2 * (height / 2))
        for (row in 0 until height) for (col in 0 until width) {
            val inside = abs(col - width / 2) < width * 0.4 && abs(row - height / 2) < height * 0.4
            val c = if (inside) centre else edge
            y.put(row * width + col, c.first.toByte())
            u.put((row / 2) * (width / 2) + col / 2, c.second.toByte())
            v.put((row / 2) * (width / 2) + col / 2, c.third.toByte())
        }
        return Frame(y, u, v, width, height)
    }

    private fun mean(f: Frame, rotation: Int) =
        FaceRegion.mean(f.y, f.u, f.v, f.width, f.width / 2, 1, f.width, f.height, rotation)

    @Test
    fun frameAverageReadsOnlyTheCentreAndConvertsColour() {
        val skin = Triple(140, 110, 150)
        val f = frame(640, 480, centre = skin, edge = Triple(20, 128, 128))
        for (rotation in listOf(0, 90, 180, 270)) {
            val m = mean(f, rotation)!!
            assertEquals(140 + 1.402 * 22, m.r, 0.01)
            assertEquals(140 - 0.344 * -18 - 0.714 * 22, m.g, 0.01)
            assertEquals(140 + 1.772 * -18, m.b, 0.01)
            assertEquals(1.0, m.skinShare, 0.0)
            assertEquals(140.0, m.brightness, 0.01)
        }
    }

    @Test
    fun previewStandsUprightForEachCameraTurn() {
        // A grey frame, white in the sensor's top-left corner only.
        val w = 8
        val h = 4
        val y = ByteBuffer.allocate(w * h)
        val u = ByteBuffer.allocate(w / 2 * (h / 2))
        val v = ByteBuffer.allocate(w / 2 * (h / 2))
        for (i in 0 until w * h) y.put(i, 60.toByte())
        for (i in 0 until w / 2 * (h / 2)) { u.put(i, 128.toByte()); v.put(i, 128.toByte()) }
        y.put(0, 255.toByte())
        fun whiteAt(turn: Int, mirror: Boolean): Pair<Int, Int> {
            val p = FacePreview.picture(y, u, v, w, w / 2, 1, w, h, turn, mirror, 1)!!
            val index = p.argb.indexOfFirst { it == 0xFFFFFFFF.toInt() }
            assertEquals(if (turn % 180 == 0) w else h, p.width)
            return index % p.width to index / p.width
        }
        assertEquals(0 to 0, whiteAt(0, false))
        assertEquals(h - 1 to 0, whiteAt(90, false)) // top-left turns clockwise to top-right
        assertEquals(w - 1 to h - 1, whiteAt(180, false))
        assertEquals(0 to w - 1, whiteAt(270, false)) // and anticlockwise to bottom-left
        assertEquals(h - 1 to w - 1, whiteAt(270, true)) // mirrored: bottom-right
        assertEquals(w - 1 to 0, whiteAt(0, true))
    }

    @Test
    fun hintsFollowThePicture() {
        assertEquals("Waiting for the camera", FaceRegion.hint(null))
        assertTrue(FaceRegion.hint(FrameMean(30.0, 30.0, 30.0, 0.9, 30.0))!!.startsWith("Too dark"))
        assertTrue(FaceRegion.hint(FrameMean(250.0, 250.0, 250.0, 0.9, 240.0))!!.startsWith("Too bright"))
        assertEquals("Fill the oval with your face", FaceRegion.hint(FrameMean(120.0, 120.0, 120.0, 0.1, 120.0)))
        assertNull(FaceRegion.hint(FrameMean(160.0, 120.0, 100.0, 0.8, 130.0)))
    }

    // --- the estimate ---------------------------------------------------------------------------

    private val now = 1_800_000_000L
    private fun cuff(daysAgo: Int, sys: Int, dia: Int, pulse: Int? = 60) = CuffPoint(now - daysAgo * 86_400L, sys, dia, pulse)

    @Test
    fun basisIsTheMedianOfRecentReadingsAndNeedsThree() {
        assertNull(FaceBp.basis(listOf(cuff(1, 104, 70), cuff(2, 106, 72)), now))
        val basis = FaceBp.basis(listOf(cuff(1, 104, 70, 58), cuff(2, 88, 59, 77), cuff(3, 106, 72, 60), cuff(200, 150, 95)), now)!!
        assertEquals(3, basis.readings)
        assertEquals(104, basis.systolic)
        assertEquals(70, basis.diastolic)
        assertEquals(60, basis.pulse)
    }

    @Test
    fun withoutPairsTheFigureMovesALittleWithHeartRateAndIsCapped() {
        val basis = BpBasis(104, 70, 60, 5)
        val same = FaceBp.estimate(basis, 60.0, null, emptyList())
        assertEquals(104, same.systolic)
        assertEquals(BpMethod.HEART_RATE, same.method)
        val up = FaceBp.estimate(basis, 68.0, null, emptyList())
        assertEquals(106, up.systolic)
        assertEquals(71, up.diastolic)
        val far = FaceBp.estimate(basis, 120.0, null, emptyList())
        assertEquals(110, far.systolic)
        assertEquals(74, far.diastolic)
        val noPulse = FaceBp.estimate(BpBasis(104, 70, null, 5), 90.0, null, emptyList())
        assertEquals(104, noPulse.systolic)
        assertEquals(BpMethod.CUFF_ONLY, noPulse.method)
    }

    @Test
    fun strapCheckKeepsOnlyScansThatAgree() {
        assertEquals(StrapCheck.MATCH, FaceBp.check(61.2, 64.0))
        assertEquals(StrapCheck.MISMATCH, FaceBp.check(61.2, 70.0))
        assertEquals(StrapCheck.UNCHECKED, FaceBp.check(61.2, null))
    }

    private fun scan(at: Long, hr: Int, sys: Int?, dia: Int?, rise: Double? = 0.3) = StoredScan(
        at = at, heartRate = hr, strapHeartRate = hr, breathing = 14.0, quality = 0.6, riseFraction = rise,
        systolic = sys, diastolic = dia, basisSystolic = sys?.let { 104 }, basisDiastolic = dia?.let { 70 }, basisPulse = 60,
        method = BpMethod.HEART_RATE,
    )

    @Test
    fun aCuffReadingSoonAfterAScanMakesOnePair() {
        val scans = listOf(scan(now, 62, 105, 71), scan(now + 3_600, 64, 106, 71), scan(now + 7_200, 60, null, null))
        val readings = listOf(
            CuffPoint(now + 300, 108, 72, 61), // pairs with the first scan
            CuffPoint(now + 600, 110, 73, 61), // the first scan is already used
            CuffPoint(now + 3_600 + 1_500, 100, 68, 60), // 25 minutes after the second: too late
            CuffPoint(now + 7_300, 101, 69, 60), // the third scan carried no estimate
        )
        val pairs = FaceBp.pairs(scans, readings)
        assertEquals(1, pairs.size)
        assertEquals(108, pairs[0].cuff.systolic)
        val accuracy = FaceBp.accuracy(pairs)!!
        assertEquals(3.0, accuracy.scanSystolicError, 0.0)
        assertEquals(4.0, accuracy.averageSystolicError, 0.0)
    }

    private fun pairsFollowing(perBeat: Double, count: Int, seed: Long): List<ScanPair> {
        val random = Random(seed)
        return (0 until count).map { i ->
            val hr = 52 + random.nextInt(24)
            val wobble = (random.nextGaussian() * 1.5)
            val cuffSys = (104 + perBeat * (hr - 60) + wobble).toInt()
            val cuffDia = (70 + perBeat * 0.6 * (hr - 60) + wobble).toInt()
            ScanPair(scan(now + i * 86_400L, hr, 104, 70), CuffPoint(now + i * 86_400L + 300, cuffSys, cuffDia, hr))
        }
    }

    @Test
    fun ownFitIsUsedOnlyWhenThePairsShowARelation() {
        // Pressure that rises with heart rate: the fit finds the slope and the estimate follows it.
        val related = pairsFollowing(perBeat = 0.6, count = 16, seed = 3)
        assertNotNull(FaceBp.fit(related))
        val estimate = FaceBp.estimate(BpBasis(104, 70, 60, 8), 70.0, 0.3, related)
        assertEquals(BpMethod.OWN_FIT, estimate.method)
        assertEquals(110.0, estimate.systolic.toDouble(), 2.0)
        // Pressure that falls as heart rate rises is followed too, in the other direction.
        val inverse = pairsFollowing(perBeat = -0.6, count = 16, seed = 4)
        assertEquals(98.0, FaceBp.estimate(BpBasis(104, 70, 60, 8), 70.0, 0.3, inverse).systolic.toDouble(), 2.0)
        // No relation: the fit is not used, however many pairs there are.
        assertNull(FaceBp.fit(pairsFollowing(perBeat = 0.0, count = 30, seed = 5)))
        // Too few pairs: not used even when the relation is plain.
        assertNull(FaceBp.fit(pairsFollowing(perBeat = 0.6, count = 8, seed = 6)))
    }

    @Test
    fun wordingFollowsTheNumbers() {
        assertEquals(
            "Starts from your last 5 cuff readings (104/70), moved up 2 for your heart rate against your usual at the cuff.",
            FaceScanText.basis(BpEstimate(106, 71, BpBasis(104, 70, 60, 5), BpMethod.HEART_RATE)),
        )
        assertTrue(FaceScanText.basis(BpEstimate(104, 70, BpBasis(104, 70, null, 5), BpMethod.CUFF_ONLY)).contains("no pulse logged"))
        assertEquals("Your strap read 70. The camera is 9 away from it, so this scan isn't kept.", FaceScanText.strap(StrapCheck.MISMATCH, 61, 70))
        assertEquals("About 14 a minute", FaceScanText.breathing(13.6))
        assertEquals("Not clear enough to read", FaceScanText.breathing(null))
        assertTrue(FaceScanText.noBasis(1).contains("you have 1"))

        assertTrue(FaceScanText.accuracy(null).single().startsWith("No pairs yet"))
        assertEquals("2 pairs so far. Figures appear from 5.", FaceScanText.accuracy(ScanAccuracy(2, 3.0, 4.0, 2.0, 2.0)).single())
        val interim = FaceScanText.accuracy(ScanAccuracy(8, 3.2, 4.1, 2.0, 2.5))
        assertTrue(interim[0].contains("3.2 from the cuff") && interim[0].contains("4.1 away"))
        assertTrue(interim.last().startsWith("Too few pairs"))
        assertEquals("So far the scan has been closer than your cuff average.", FaceScanText.accuracy(ScanAccuracy(20, 2.0, 4.1, 2.0, 2.5)).last())
        assertEquals("So far the scan has been further out than your cuff average.", FaceScanText.accuracy(ScanAccuracy(20, 5.5, 4.1, 2.0, 2.5)).last())
        assertEquals("So far the scan has added nothing over quoting your cuff average.", FaceScanText.accuracy(ScanAccuracy(20, 4.0, 4.1, 2.0, 2.5)).last())
    }

    @Test
    fun scansSurviveStorage() {
        val scans = listOf(scan(now, 62, 105, 71), scan(now + 60, 58, null, null, rise = null).copy(strapHeartRate = null, breathing = null))
        assertEquals(scans, FaceScanCodec.decode(FaceScanCodec.encode(scans)))
        assertEquals(emptyList<StoredScan>(), FaceScanCodec.decode("not json"))
        assertEquals(emptyList<StoredScan>(), FaceScanCodec.decode(null))
    }
}
