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
        amplitude: Double = 0.004,
        rateSwing: Double = 0.05,
        heightSwing: Double = 0.3,
        /** The second ripple of each beat, as a share of its main swing. */
        ripple: Double = 0.35,
        /** How much each breath tints the skin, in the pulse's own colour, against one beat's swing. */
        tintSwing: Double = 0.0,
    ): List<RgbSample> {
        val random = Random(seed)
        val out = ArrayList<RgbSample>()
        var t = 0.0
        var phase = 0.0
        var last = 0.0
        while (t <= seconds) {
            val breath = sin(2 * PI * breathsPerMinute / 60.0 * t)
            if (heartRate != null) phase += 2 * PI * heartRate / 60.0 * (1 + rateSwing * breath) * (t - last)
            last = t
            val beat = if (heartRate == null) 0.0 else (sin(phase) + ripple * sin(2 * phase + 0.9)) * (1 + heightSwing * breath)
            val light = 1 + 0.03 * sin(2 * PI * 0.23 * t) + 0.01 * t / seconds +
                (if (flickerHz > 0) 0.02 * sin(2 * PI * flickerHz * t) else 0.0)
            val pulse = amplitude * (beat + tintSwing * breath)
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
    fun breathingNeedsTwoSignsToAgree() {
        // All three signs present: spacing, height and tint.
        val all = FaceScanMath.analyse(recording(62.0, breathsPerMinute = 13.0, noise = 0.03, tintSwing = 1.0))
        assertEquals(13.0, all.breathing!!, 1.5)
        assertEquals(3, all.breathingSigns)
        // Height and tint, with the heart itself beating evenly: two signs are enough. (A third can
        // still show, because taller and shorter beats cross zero a touch earlier and later.)
        val two = FaceScanMath.analyse(recording(62.0, breathsPerMinute = 16.0, noise = 0.03, rateSwing = 0.0, tintSwing = 1.0))
        assertEquals(16.0, two.breathing!!, 1.5)
        assertTrue(two.breathingSigns >= 2)
        // One sign alone gives no figure, whichever sign it is.
        assertNull(FaceScanMath.analyse(recording(62.0, noise = 0.03, rateSwing = 0.0, heightSwing = 0.0, tintSwing = 1.0)).breathing)
        assertNull(FaceScanMath.analyse(recording(62.0, noise = 0.03, rateSwing = 0.0, tintSwing = 0.0)).breathing)
        // No breathing in the recording at all. The light in every simulated recording drifts at 13.8
        // a minute, a breathing-like rate; it moves all colours alike and must not count as a sign.
        val none = FaceScanMath.analyse(recording(62.0, noise = 0.03, rateSwing = 0.0, heightSwing = 0.0))
        assertNull("read ${none.breathing}", none.breathing)
        assertEquals(0, none.breathingSigns)
        assertTrue(FaceScanText.breathingSigns(all).startsWith("3 of 3 signs of breathing agree"))
        assertTrue(FaceScanText.breathingSigns(none).contains("this time they didn't"))
    }

    @Test
    fun pulseShapeFollowsTheInjectedRipple() {
        for (ripple in listOf(0.10, 0.20, 0.35, 0.50)) {
            val shape = FaceScanMath.analyse(recording(60.0, ripple = ripple, noise = 0.01)).pulseShape
            assertNotNull("ripple $ripple", shape)
            assertEquals("ripple $ripple", ripple, shape!!, 0.06)
        }
        // A beat with no second ripple gives no figure, or one near nothing.
        val plain = FaceScanMath.analyse(recording(60.0, ripple = 0.0, noise = 0.01)).pulseShape
        assertTrue("plain beat read $plain", plain == null || plain < 0.05)
        // Under heavy noise the ripple is not claimed unless it stands clear of the noise.
        for (seed in 1L..4L) {
            val noisy = FaceScanMath.analyse(recording(60.0, ripple = 0.10, noise = 0.3, seed = seed)).pulseShape
            assertTrue("seed $seed read $noisy", noisy == null || noisy < 0.6)
        }
        // At a fast heart rate the ripple sits where noise is measured, so none is given.
        assertNull(FaceScanMath.analyse(recording(120.0, ripple = 0.35, noise = 0.01)).pulseShape)
    }

    @Test
    fun measuringStartsWhenThePictureIsSteadyOrAfterTheLongestWait() {
        fun history(from: Double, to: Double, level: (Double) -> Double) =
            generateSequence(from) { it + 0.1 }.takeWhile { it <= to + 1e-9 }.map { it to level(it) }.toList()
        // Still falling: exposure is settling.
        val falling = history(2.0, 4.0) { 120.0 - 3.0 * (it - 2.0) }
        assertEquals(false, ScanTiming.steady(falling, 4.0))
        assertEquals(false, ScanTiming.shouldStart(falling, 4.0, earliest = 3.0))
        // Flat for the last second: steady, but not before the earliest moment allowed.
        val settled = history(2.0, 4.5) { if (it < 3.4) 120.0 - 3.0 * (it - 2.0) else 115.8 + 0.1 * kotlin.math.sin(it * 6) }
        assertTrue(ScanTiming.steady(settled, 4.5))
        assertTrue(ScanTiming.shouldStart(settled, 4.5, earliest = 3.0))
        assertEquals(false, ScanTiming.shouldStart(settled, 4.5, earliest = 5.0))
        // Never steady: it starts anyway once the longest wait is up.
        val restless = history(2.0, 8.0) { 120.0 + 5.0 * kotlin.math.sin(it * 3) }
        assertEquals(false, ScanTiming.shouldStart(restless, 7.9, earliest = 3.0))
        assertTrue(ScanTiming.shouldStart(restless, 8.0, earliest = 3.0))
        // Too little history is never steady.
        assertEquals(false, ScanTiming.steady(history(3.6, 4.0) { 120.0 }, 4.0))
        assertEquals(false, ScanTiming.steady(emptyList(), 4.0))
    }

    @Test
    fun strapAgainstCameraOverRecentScans() {
        fun withStrap(i: Int, camera: Int, strap: Int?) = scan(now + i * 600L, camera, 104, 70).copy(strapHeartRate = strap)
        assertNull(FaceScanText.strapGap(listOf(withStrap(0, 56, 63), withStrap(1, 56, 60), withStrap(2, 57, null))))
        assertEquals(
            "Over your last 3 scans with a strap reading, the strap read 4.7 higher than the camera on average (from 3 higher to 7 higher). The gap is on the same side every time, so one of them reads consistently off. Try a scan with the strap arm resting on a table.",
            FaceScanText.strapGap(listOf(withStrap(0, 56, 63), withStrap(1, 56, 60), withStrap(2, 57, null), withStrap(3, 56, 59))),
        )
        val close = FaceScanText.strapGap(listOf(withStrap(0, 60, 61), withStrap(1, 62, 61), withStrap(2, 58, 59)))!!
        assertTrue(close, close.contains("from 1 lower to 1 higher") && close.endsWith("The two agree."))
        val mixed = FaceScanText.strapGap(listOf(withStrap(0, 60, 66), withStrap(1, 66, 61), withStrap(2, 58, 66)))!!
        assertTrue(mixed, mixed.endsWith("points to chance more than a fault."))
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

    @Test
    fun pulseStrengthFollowsTheSizeOfTheColourChange() {
        fun strength(amplitude: Double, noise: Double, seed: Long = 7) =
            FaceScanMath.analyse(recording(64.0, amplitude = amplitude, noise = noise, seed = seed)).pulseStrength!!
        // Doubling the injected colour change doubles the figure, three times over.
        val steps = listOf(0.003, 0.006, 0.012, 0.024).map { strength(it, noise = 0.03) }
        for (i in 1 until steps.size) assertEquals("step $i", 2.0, steps[i] / steps[i - 1], 0.2)
        // Heavy camera noise inflates it, by up to about a fifth here. That is why the baseline does not
        // flag a pulse strength within 30 percent of the usual.
        val clean = strength(0.006, noise = 0.02)
        for (seed in 1L..4L) {
            val noisy = strength(0.006, noise = 0.15, seed = seed)
            assertTrue("seed $seed read $noisy against $clean", noisy >= clean * 0.9 && noisy <= clean * 1.28)
        }
    }

    @Test
    fun aCameraClockThatDisagreesWithThePhoneIsFoundAndCorrected() {
        // A true 63 a minute, filmed by a camera whose frame times run at 9/8 of real time: the beats
        // seem further apart than they are, and the rate reads 56.
        val real = recording(63.0)
        val fast = real.map { it.copy(tMs = it.tMs * 9 / 8) }
        val wallSeconds = (real.last().tMs - real.first().tMs) / 1000.0
        assertEquals(56.0, FaceScanMath.analyse(fast).heartRate!!, 1.5)
        assertEquals(9.0 / 8.0, FaceScanMath.clockRatio(fast, wallSeconds)!!, 0.001)
        assertEquals(63.0, FaceScanMath.analyse(FaceScanMath.onPhoneClock(fast, wallSeconds)).heartRate!!, 1.5)
        // A camera clock within tolerance is left exactly as it is.
        assertEquals(real, FaceScanMath.onPhoneClock(real, wallSeconds * 1.02))
        assertEquals(real, FaceScanMath.onPhoneClock(real, 0.0))
    }

    @Test
    fun aSecondRateInTheSignalIsReported() {
        // Two pulses at once, the weaker at 78: the stronger is chosen and the other is named.
        val a = recording(60.0, amplitude = 0.006, noise = 0.05)
        val b = recording(78.0, amplitude = 0.004, noise = 0.0, seed = 7)
        val both = a.zip(b) { x, y -> x.copy(r = x.r + y.r - 150, g = x.g + y.g - 110, b = x.b + y.b - 90) }
        val reading = FaceScanMath.analyse(both)
        assertEquals(60.0, reading.heartRate!!, 2.0)
        assertTrue("others were ${reading.otherRates}", reading.otherRates.any { kotlin.math.abs(it.perMinute - 78.0) < 3.0 })
        // One clean pulse names no other rate.
        assertEquals(emptyList<OtherRate>(), FaceScanMath.analyse(recording(66.0, noise = 0.03)).otherRates)
        val detail = FaceScanText.detail(reading, 1.13)
        assertTrue(detail, detail.contains("camera clock ran at 1.13 of real time and was corrected") && detail.contains("other rates in the signal: "))
        assertTrue(FaceScanText.detail(FaceScanMath.analyse(recording(66.0, noise = 0.03)), 1.0).contains("camera clock 1.00. colour of the beat"))
    }

    @Test
    fun beatToBeatVariationFollowsWhatWasInjected() {
        // A beat rate swinging by a share m with 14 breaths a minute, around 60 beats a minute. Each
        // gap averages the swing over one beat, which leaves an RMSSD of about 0.86 * m seconds:
        // 17, 43 and 69 ms for 2, 5 and 8 percent.
        val found = listOf(0.02 to 17.0, 0.05 to 43.0, 0.08 to 69.0).map { (swing, expected) ->
            val reading = FaceScanMath.analyse(recording(60.0, rateSwing = swing, noise = 0.01))
            assertNotNull("swing $swing, floor ${reading.variationFloorMs}", reading.rmssdMs)
            assertEquals("swing $swing", expected, reading.rmssdMs!!, 8.0)
            reading.rmssdMs!!
        }
        assertTrue(found[0] < found[1] && found[1] < found[2])
        // A perfectly steady heart reads close to nothing.
        val steady = FaceScanMath.analyse(recording(60.0, rateSwing = 0.0, noise = 0.01))
        assertTrue("steady read ${steady.rmssdMs}", steady.rmssdMs!! < 8.0)
    }

    @Test
    fun variationIsWithheldWhenTimingNoiseWouldSwampIt() {
        // The floor is what a steady heart would read from noise alone. It must grow with the noise,
        // and the figure must be withheld once it passes the limit, however the heart is behaving.
        var last = 0.0
        for (noise in listOf(0.01, 0.03, 0.06, 0.12)) {
            val reading = FaceScanMath.analyse(recording(60.0, rateSwing = 0.05, noise = noise))
            val floor = reading.variationFloorMs!!
            assertTrue("floor $floor at noise $noise", floor > last)
            last = floor
            assertEquals("noise $noise", floor <= FaceScanMath.MAX_VARIATION_FLOOR_MS, reading.rmssdMs != null)
        }
        assertTrue("heaviest noise floor was $last", last > FaceScanMath.MAX_VARIATION_FLOOR_MS)
        // The floor predicts what a steady heart reads. Measured before the floor is taken out and
        // averaged over several scans, the two agree to within a fifth.
        for (noise in listOf(0.03, 0.06)) {
            val ratios = (1L..8L).map { seed ->
                val samples = recording(60.0, rateSwing = 0.0, noise = noise, seed = seed)
                val fps = (samples.size - 1) / ((samples.last().tMs - samples.first().tMs) / 1000.0)
                val (r, g, b) = FaceScanMath.resample(samples, fps)
                val raw = FaceScanMath.pos(r, g, b, fps)
                val peak = FaceScanMath.spectralPeak(FaceScanMath.bandpass(raw, fps, 0.7, 3.5), fps, 0.7, 3.5, 1.0 / 120.0, 0.1)!!
                val v = FaceScanMath.variation(raw, peak, fps)!!
                kotlin.math.sqrt(v.rmssdMs * v.rmssdMs + v.floorMs * v.floorMs) / v.floorMs
            }
            assertEquals("noise $noise: ratios $ratios", 1.0, ratios.average(), 0.2)
        }
        val shown = FaceScanText.variation(FaceScanMath.analyse(recording(60.0, noise = 0.01)))!!
        assertTrue(shown, shown.startsWith("Beat timing in this scan is good to about "))
        val withheld = FaceScanText.variation(FaceScanMath.analyse(recording(60.0, noise = 0.12)))!!
        assertTrue(withheld, withheld.startsWith("No daytime HRV this time"))
    }

    // --- skin colour ----------------------------------------------------------------------------

    /** A 640 by 480 frame coloured by a function of the pixel. */
    private fun skinFrame(colour: (col: Int, row: Int) -> Triple<Int, Int, Int>): Frame {
        val width = 640
        val height = 480
        val y = ByteBuffer.allocate(width * height)
        val u = ByteBuffer.allocate(width / 2 * (height / 2))
        val v = ByteBuffer.allocate(width / 2 * (height / 2))
        for (row in 0 until height) for (col in 0 until width) {
            val c = colour(col, row)
            y.put(row * width + col, c.first.toByte())
            u.put((row / 2) * (width / 2) + col / 2, c.second.toByte())
            v.put((row / 2) * (width / 2) + col / 2, c.third.toByte())
        }
        return Frame(y, u, v, width, height)
    }

    private fun skin(turn: Int = 0, colour: (col: Int, row: Int) -> Triple<Int, Int, Int>): SkinReading? {
        val f = skinFrame(colour)
        val accumulator = SkinAccumulator()
        repeat(3) { accumulator.add(f.y, f.u, f.v, f.width, f.width / 2, 1, f.width, f.height, turn) }
        return accumulator.reading()
    }

    private val plainSkin = Triple(150, 112, 150)

    @Test
    fun evenSkinReadsAsEvenAndWithoutShine() {
        for (turn in listOf(0, 90, 180, 270)) {
            val reading = skin(turn) { _, _ -> plainSkin }!!
            assertEquals(0.0, reading.evenness, 0.01)
            assertEquals(0.0, reading.shine, 0.0)
            assertTrue("redness ${reading.redness}", reading.redness > 5)
            assertEquals(SkinAccumulator.AREAS, reading.areas)
        }
    }

    @Test
    fun rednessAndYellownessFollowTheInjectedColour() {
        val base = skin { _, _ -> plainSkin }!!
        val redder = skin { _, _ -> Triple(150, 112, 158) }!!
        val reddest = skin { _, _ -> Triple(150, 112, 166) }!!
        assertTrue(redder.redness > base.redness + 2 && reddest.redness > redder.redness + 2)
        val yellower = skin { _, _ -> Triple(150, 102, 150) }!!
        assertTrue(yellower.yellowness > base.yellowness + 3)
        // A paler face, with less colour in it, reads lower on both.
        val paler = skin { _, _ -> Triple(150, 122, 138) }!!
        assertTrue(paler.redness < base.redness - 2 && paler.yellowness < base.yellowness - 2)
    }

    @Test
    fun brightnessAloneDoesNotMoveTheColourFigures() {
        val dim = SkinColour.atFixedBrightness(0.20, 0.12, 0.09)!!
        val bright = SkinColour.atFixedBrightness(0.60, 0.36, 0.27)!!
        assertEquals(dim.first, bright.first, 1e-9)
        assertEquals(dim.second, bright.second, 1e-9)
        val grey = SkinColour.atFixedBrightness(0.3, 0.3, 0.3)!!
        assertEquals(0.0, grey.first, 0.1)
        assertEquals(0.0, grey.second, 0.1)
        assertNull(SkinColour.atFixedBrightness(0.0, 0.0, 0.0))
    }

    @Test
    fun blotchesRaiseEvennessAndReflectionsRaiseShine() {
        // Redder on the picture's left half only.
        val blotchy = skin { col, _ -> if (col < 320) Triple(150, 112, 162) else plainSkin }!!
        assertTrue("evenness ${blotchy.evenness}", blotchy.evenness > 1.0)
        // One pixel in ten blown out to white, in a regular pattern.
        val shiny = skin { col, row -> if ((col / 3 + row / 3) % 10 == 0) Triple(255, 128, 128) else plainSkin }!!
        assertEquals(10.0, shiny.shine, 4.0)
        assertEquals(0.0, shiny.evenness, 0.3)
        assertEquals(skin { _, _ -> plainSkin }!!.redness, shiny.redness, 0.5)
    }

    @Test
    fun tooLittleSkinGivesNoColour() {
        assertNull(skin { _, _ -> Triple(20, 128, 128) })
        // Only the right half of the picture holds a face.
        assertNull(skin { col, _ -> if (col < 330) Triple(20, 128, 128) else plainSkin })
    }

    @Test
    fun areasCoverForeheadAndCheeksOnly() {
        assertEquals(0, SkinAccumulator.area(-0.44, -0.79))
        assertEquals(17, SkinAccumulator.area(0.44, -0.49))
        assertEquals(18, SkinAccumulator.area(-0.31, 0.03))
        assertEquals(27, SkinAccumulator.area(0.31, 0.03))
        assertEquals(35, SkinAccumulator.area(0.67, 0.37))
        assertEquals(-1, SkinAccumulator.area(0.0, -0.25)) // between the eyes
        assertEquals(-1, SkinAccumulator.area(0.0, 0.2)) // the nose
        assertEquals(-1, SkinAccumulator.area(0.0, 0.55)) // the mouth
        assertEquals(-1, SkinAccumulator.area(0.9, 0.2))
    }

    @Test
    fun roomLightShareComesFromDarkAndLitBrightness() {
        assertTrue(RoomLight.share(20.0, 150.0)!! < 0.05)
        assertEquals(1.0, RoomLight.share(150.0, 150.0)!!, 0.0)
        assertTrue(RoomLight.share(110.0, 150.0)!! > RoomLight.MAX_SHARE)
        assertNull(RoomLight.share(0.0, 0.0))
    }

    // --- against the usual -------------------------------------------------------------------------

    @Test
    fun aMeasureIsFlaggedOnlyOutsideItsUsualRange() {
        val usual = listOf(11.8, 12.4, 12.0, 12.6, 12.1, 12.3, 11.9, 12.2)
        assertEquals(BaselineStatus.BUILDING, FaceBaseline.compare(FaceMeasure.REDNESS, 14.0, usual.take(6)).status)
        assertEquals(BaselineStatus.USUAL, FaceBaseline.compare(FaceMeasure.REDNESS, 12.9, usual).status)
        assertEquals(BaselineStatus.HIGHER, FaceBaseline.compare(FaceMeasure.REDNESS, 14.0, usual).status)
        assertEquals(BaselineStatus.LOWER, FaceBaseline.compare(FaceMeasure.REDNESS, 10.5, usual).status)
        // Identical earlier scans leave no spread, so the measure's own floor decides.
        val flat = List(8) { 60.0 }
        assertEquals(BaselineStatus.USUAL, FaceBaseline.compare(FaceMeasure.HEART_RATE, 63.0, flat).status)
        assertEquals(BaselineStatus.HIGHER, FaceBaseline.compare(FaceMeasure.HEART_RATE, 65.0, flat).status)
        assertEquals(BaselineStatus.USUAL, FaceBaseline.compare(FaceMeasure.STRENGTH, 5.1, List(8) { 4.0 }).status)
        assertEquals(BaselineStatus.LOWER, FaceBaseline.compare(FaceMeasure.STRENGTH, 2.7, List(8) { 4.0 }).status)
    }

    @Test
    fun baselineLinesAndTheirWording() {
        val earlier = (0 until 8).map { scan(now + it * 86_400L, 60 + it % 2, 104, 70).copy(redness = 12.0 + 0.1 * it, strength = 4.0) }
        val latest = scan(now + 9 * 86_400L, 61, 104, 70).copy(redness = 15.0, strength = 4.1)
        val lines = FaceBaseline.lines(earlier + latest).associateBy { it.measure }
        assertEquals(BaselineStatus.HIGHER, lines.getValue(FaceMeasure.REDNESS).status)
        assertEquals(BaselineStatus.USUAL, lines.getValue(FaceMeasure.STRENGTH).status)
        assertNull(lines[FaceMeasure.SHINE])
        assertEquals(
            "Redness 15.0, usual 12.4 (11.4 to 13.4). Higher than your usual.",
            FaceBaseline.text(lines.getValue(FaceMeasure.REDNESS)),
        )
        assertEquals(
            "Heart rate 62 bpm. 2 of 7 earlier scans towards your usual.",
            FaceBaseline.text(FaceBaseline.compare(FaceMeasure.HEART_RATE, 62.0, listOf(60.0, 61.0))),
        )
        assertEquals(emptyList<BaselineLine>(), FaceBaseline.lines(emptyList()))
    }

    @Test
    fun historyNoteNamesTheNightAndTheDayBefore() {
        val yes = mapOf(
            "Did you drink any alcohol?" to setOf("2026-12-12"),
            "Did you use a sauna?" to setOf("2026-12-12", "2026-12-15"),
            "Did you feel sick or ill?" to setOf("2026-11-28"),
        )
        assertEquals(
            "Recovery 7 · HRV 30 · resting 58 · alcohol the day before · sauna the day before",
            FaceDay.note("2026-12-12", NightMetric(29.5, 58.0, 392.0, 95.0, 7.1), yes),
        )
        assertEquals("felt ill", FaceDay.note("2026-11-28", null, yes))
        assertEquals("", FaceDay.note("2026-12-20", null, yes))
    }

    @Test
    fun reasonsForNoSkinFigures() {
        assertTrue(FaceScanText.noSkin(colourFixed = false, roomShare = 0.1, measured = true)!!.contains("colour balance"))
        assertTrue(FaceScanText.noSkin(colourFixed = true, roomShare = null, measured = true)!!.contains("couldn't be checked"))
        assertTrue(FaceScanText.noSkin(colourFixed = true, roomShare = 0.6, measured = true)!!.contains("about 60%"))
        assertTrue(FaceScanText.noSkin(colourFixed = true, roomShare = 0.1, measured = false)!!.contains("Fill the oval"))
        assertNull(FaceScanText.noSkin(colourFixed = true, roomShare = 0.1, measured = true))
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
    fun aCuffReadingNearAScanMakesOnePairWhicheverCameFirst() {
        val scans = listOf(scan(now, 62, 105, 71), scan(now + 3_600, 64, 106, 71), scan(now + 7_200, 60, null, null), scan(now + 10_800, 61, 103, 70))
        val readings = listOf(
            CuffPoint(now + 300, 108, 72, 61), // five minutes after the first scan
            CuffPoint(now + 600, 110, 73, 61), // the first scan is already used
            CuffPoint(now + 3_600 + 1_500, 100, 68, 60), // 25 minutes after the second: too far
            CuffPoint(now + 7_300, 101, 69, 60), // the third scan carried no estimate
            CuffPoint(now + 10_800 - 600, 106, 71, 60), // ten minutes BEFORE the fourth scan
        )
        val pairs = FaceBp.pairs(scans, readings)
        assertEquals(listOf(108, 106), pairs.map { it.cuff.systolic })
        assertEquals(listOf(now, now + 10_800), pairs.map { it.scan.at })
        val accuracy = FaceBp.accuracy(pairs.take(1))!!
        assertEquals(3.0, accuracy.scanSystolicError, 0.0)
        assertEquals(4.0, accuracy.averageSystolicError, 0.0)
    }

    @Test
    fun aCuffReadingTakenJustBeforeAScanDoesNotFeedThatScansEstimate() {
        val older = listOf(cuff(1, 104, 70), cuff(2, 106, 72), cuff(3, 102, 68))
        val justNow = CuffPoint(now - 300, 140, 95, 60)
        assertEquals(FaceBp.basis(older, now), FaceBp.basis(older + justNow, now))
        // Once it is older than the pairing window it counts like any other.
        assertEquals(4, FaceBp.basis(older + justNow, now + 3_600)!!.readings)
    }

    @Test
    fun otherFrameRatesReadTheSameHeartRate() {
        for (fps in listOf(15.0, 24.0, 29.07, 30.93, 60.0)) {
            assertEquals("at $fps frames a second", 63.0, FaceScanMath.analyse(recording(63.0, fps = fps)).heartRate!!, 1.5)
            assertEquals("no pulse at $fps", ScanProblem.NO_PULSE, FaceScanMath.analyse(recording(null, fps = fps)).problem)
        }
    }

    @Test
    fun theColourOfABeatMarksItAsBlood() {
        val reading = FaceScanMath.analyse(recording(64.0, noise = 0.03))
        // The simulated pulse moves red, green and blue by 0.33, 0.77 and 0.53 of their levels.
        assertEquals(0.77 / 0.33, reading.greenToRed!!, 0.25)
        assertEquals(0.53 / 0.33, reading.blueToRed!!, 0.25)
        assertTrue(FaceScanText.detail(reading, 1.0).contains("colour of the beat: green 2."))
    }

    @Test
    fun rawNumbersExportCarriesTheReadingAndEveryFrame() {
        val samples = listOf(RgbSample(1000.0, 150.0, 110.0, 90.0), RgbSample(1033.5, 150.1, 110.2, 90.05))
        val reading = FaceScanMath.analyse(recording(64.0, noise = 0.03))
        val text = FaceScanExport.csv(samples, reading, 1.01, 63, dimRoom = true, build = 32)
        val lines = text.trim().lines()
        assertEquals("# NOOP face scan, build: 32", lines[0])
        assertTrue(lines.contains("# mode: dim room") && lines.contains("# strap heart rate: 63"))
        assertEquals(listOf("t_ms,r,g,b", "0.00,150.0000,110.0000,90.0000", "33.50,150.1000,110.2000,90.0500"), lines.takeLast(3))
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
        assertEquals("Your strap read 70, 9 away from the camera. One of the two is off. The scan is kept and marked.", FaceScanText.strap(StrapCheck.MISMATCH, 61, 70))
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
        val scans = listOf(
            scan(now, 62, 105, 71),
            scan(now + 60, 58, null, null, rise = null).copy(strapHeartRate = null, breathing = null),
            scan(now + 120, 61, 104, 70).copy(strength = 4.2, rmssd = 38.0, shape = 0.12, redness = 12.4, yellowness = 16.1, evenness = 0.8, shine = 2.5, dimRoom = true),
        )
        assertEquals(scans, FaceScanCodec.decode(FaceScanCodec.encode(scans)))
        assertEquals(emptyList<StoredScan>(), FaceScanCodec.decode("not json"))
        assertEquals(emptyList<StoredScan>(), FaceScanCodec.decode(null))
    }
}
