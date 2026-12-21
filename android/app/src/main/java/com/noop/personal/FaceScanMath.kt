package com.noop.personal

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// Face scan, the signal half. A front-camera video of the face carries the pulse as a colour change
// of a fraction of a percent. This file turns the per-frame average colour of the face into a heart
// rate, a rough breathing rate and one pulse-shape figure, and says when it found nothing.
//
// Everything here is pure, so it is tested on simulated signals with several injected heart rates and
// breathing rates, and on noise with no pulse in it, which must come back as "no reading".
// A reading is a camera estimate. The screen checks it against the strap's live heart rate before it
// is kept (see FaceBp.check).

/** The average colour of the face region in one camera frame. */
data class RgbSample(val tMs: Double, val r: Double, val g: Double, val b: Double)

enum class ScanProblem { TOO_SHORT, LOW_FRAME_RATE, NO_PULSE }

/**
 * What one scan found. [heartRate] is null whenever [problem] is set. [quality] is the share of the
 * pulse band's power that sits at the heart-rate peak, 0 to 1. [riseFraction] is the share of each
 * beat spent rising from foot to peak.
 */
data class ScanReading(
    val heartRate: Double?,
    val quality: Double,
    val breathing: Double?,
    val riseFraction: Double?,
    /**
     * Beat-to-beat variation (RMSSD) in milliseconds, with the scan's own timing noise taken out.
     * Null when that noise, [variationFloorMs], is above [FaceScanMath.MAX_VARIATION_FLOOR_MS].
     */
    val rmssdMs: Double? = null,
    /** What this figure would read from timing noise alone in this scan, in milliseconds. */
    val variationFloorMs: Double? = null,
    /** How big the colour change of a beat is, in thousandths of the skin's own colour. */
    val pulseStrength: Double? = null,
    val seconds: Double,
    val framesPerSecond: Double,
    val problem: ScanProblem?,
    /**
     * How much the chosen rhythm moves green, and blue, for each unit it moves red, each as a share of
     * that colour's own level. Blood moves green most and red least (about 2.3 and 1.6); a change in
     * the light moves all three alike (about 1 and 1). A clue to whether the rhythm is a pulse.
     */
    val greenToRed: Double? = null,
    val blueToRed: Double? = null,
    /** The next strongest rates in the signal, for telling a wrong pick from a wrong strap. */
    val otherRates: List<OtherRate> = emptyList(),
)

/** Another rate present in the pulse signal, and its power as a share of the chosen rate's. */
data class OtherRate(val perMinute: Double, val share: Double)

object FaceScanMath {
    private const val MAX_RATE_HZ = 60.0
    const val MIN_SECONDS = 20.0
    const val MIN_FRAMES_PER_SECOND = 12.0
    /** Below this share of band power at the peak, the scan is called "no pulse found". */
    const val MIN_QUALITY = 0.30
    const val MIN_BREATH_PROMINENCE = 0.45

    private const val PULSE_LOW_HZ = 0.7 // 42 bpm
    private const val PULSE_HIGH_HZ = 3.5 // 210 bpm
    private const val POS_WINDOW_SECONDS = 1.6
    private const val PEAK_HALF_WIDTH_HZ = 0.1
    private const val BREATH_LOW_HZ = 0.1 // 6 a minute
    private const val BREATH_HIGH_HZ = 0.5 // 30 a minute
    private const val BREATH_RATE_HZ = 4.0
    private const val BREATH_HALF_WIDTH_HZ = 0.035
    private const val MIN_BEATS = 10
    private const val STRENGTH_HALF_BAND_HZ = 0.3
    private const val OTHER_RATE_MIN_SHARE = 0.25
    private const val VARIATION_HALF_BAND_HZ = 0.7
    private const val NOISE_BAND_BOTTOM_HZ = 4.0
    private const val NOISE_BAND_TOP_HZ = 8.0
    private const val MIN_BEATS_FOR_VARIATION = 15
    private const val FLOOR_MARGIN = 1.1
    /** Beat-to-beat variation is shown only when timing noise alone would read no more than this. */
    const val MAX_VARIATION_FLOOR_MS = 15.0
    /** The camera's frame clock is trusted when it agrees with the phone's own clock this closely. */
    const val CLOCK_TOLERANCE = 0.03

    fun analyse(samples: List<RgbSample>): ScanReading {
        if (samples.size < 2) return failed(0.0, 0.0, ScanProblem.TOO_SHORT)
        val seconds = (samples.last().tMs - samples.first().tMs) / 1000.0
        val fps = if (seconds > 0) (samples.size - 1) / seconds else 0.0
        if (seconds < MIN_SECONDS) return failed(seconds, fps, ScanProblem.TOO_SHORT)
        if (fps < MIN_FRAMES_PER_SECOND) return failed(seconds, fps, ScanProblem.LOW_FRAME_RATE)

        // Everything runs at the camera's own average frame rate. Moving the frames onto a different
        // fixed rate would let the two rates beat against each other at a steady frequency of their own.
        val hz = fps.coerceAtMost(MAX_RATE_HZ)
        val (r, g, b) = resample(samples, hz)
        val raw = pos(r, g, b, hz)
        val pulse = bandpass(raw, hz, PULSE_LOW_HZ, PULSE_HIGH_HZ)
        val peak = spectralPeak(pulse, hz, PULSE_LOW_HZ, PULSE_HIGH_HZ, 1.0 / 120.0, PEAK_HALF_WIDTH_HZ)
            ?: return failed(seconds, fps, ScanProblem.NO_PULSE)
        if (peak.share < MIN_QUALITY) {
            return ScanReading(null, peak.share, null, null, seconds = seconds, framesPerSecond = fps, problem = ScanProblem.NO_PULSE)
        }
        val heartRate = peak.hz * 60.0
        val beats = beats(pulse, hz, heartRate)
        val colour = colourOfBeat(r, g, b, hz, peak.hz)
        val variation = variation(raw, peak, hz)
        return ScanReading(
            heartRate = heartRate,
            quality = peak.share,
            breathing = breathing(beats),
            riseFraction = riseFraction(beats),
            rmssdMs = variation?.takeIf { it.floorMs <= MAX_VARIATION_FLOOR_MS }?.rmssdMs,
            variationFloorMs = variation?.floorMs,
            pulseStrength = strength(raw, peak, hz),
            greenToRed = colour?.first,
            blueToRed = colour?.second,
            seconds = seconds,
            framesPerSecond = fps,
            problem = null,
            otherRates = peak.others.map { OtherRate(it.first * 60.0, it.second) },
        )
    }

    /**
     * How fast the camera's frame clock ran against the phone's own: the span of the frames' own
     * times over the span of real time between the first and last frame arriving. 1.0 is agreement.
     */
    fun clockRatio(samples: List<RgbSample>, wallSeconds: Double): Double? {
        if (samples.size < 2 || wallSeconds <= 0) return null
        return (samples.last().tMs - samples.first().tMs) / 1000.0 / wallSeconds
    }

    /**
     * The samples with their times stretched onto the phone's clock when the camera's clock disagrees
     * with it by more than [CLOCK_TOLERANCE]. A heart rate is beats over time, so a frame clock that
     * runs slow or fast moves the rate by the same share.
     */
    fun onPhoneClock(samples: List<RgbSample>, wallSeconds: Double): List<RgbSample> {
        val ratio = clockRatio(samples, wallSeconds) ?: return samples
        if (abs(ratio - 1.0) <= CLOCK_TOLERANCE || ratio <= 0) return samples
        val start = samples.first().tMs
        return samples.map { it.copy(tMs = start + (it.tMs - start) / ratio) }
    }

    /** The size of the rhythm at [beatHz] in green and in blue, each against its size in red. */
    fun colourOfBeat(r: DoubleArray, g: DoubleArray, b: DoubleArray, hz: Double, beatHz: Double): Pair<Double, Double>? {
        fun size(x: DoubleArray): Double {
            val mean = x.average()
            if (mean <= 0 || x.size < 8) return 0.0
            val w = 2 * PI * beatHz / hz
            var re = 0.0
            var im = 0.0
            for (i in x.indices) {
                val v = (x[i] / mean - 1) * (0.5 - 0.5 * cos(2 * PI * i / (x.size - 1)))
                re += v * cos(w * i)
                im -= v * sin(w * i)
            }
            return sqrt(re * re + im * im)
        }
        val red = size(r)
        if (red <= 0) return null
        return size(g) / red to size(b) / red
    }

    private fun failed(seconds: Double, fps: Double, problem: ScanProblem) =
        ScanReading(null, 0.0, null, null, seconds = seconds, framesPerSecond = fps, problem = problem)

    /** The three channels on an even clock, by straight-line interpolation between frames. */
    fun resample(samples: List<RgbSample>, hz: Double): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val start = samples.first().tMs
        val count = ((samples.last().tMs - start) / 1000.0 * hz).toInt() + 1
        val r = DoubleArray(count)
        val g = DoubleArray(count)
        val b = DoubleArray(count)
        var j = 0
        for (i in 0 until count) {
            val t = start + i * 1000.0 / hz
            while (j < samples.size - 2 && samples[j + 1].tMs < t) j++
            val a = samples[j]
            val c = samples[j + 1]
            val span = c.tMs - a.tMs
            val w = if (span <= 0) 0.0 else ((t - a.tMs) / span).coerceIn(0.0, 1.0)
            r[i] = a.r + (c.r - a.r) * w
            g[i] = a.g + (c.g - a.g) * w
            b[i] = a.b + (c.b - a.b) * w
        }
        return Triple(r, g, b)
    }

    /**
     * Plane-orthogonal-to-skin pulse extraction (Wang et al., 2017). Each short window is divided by
     * its own mean colour, projected onto two axes that cancel brightness changes, and the two are
     * combined so that what remains is the colour change blood volume makes. Windows are overlap-added.
     */
    fun pos(r: DoubleArray, g: DoubleArray, b: DoubleArray, hz: Double): DoubleArray {
        val n = r.size
        val window = (POS_WINDOW_SECONDS * hz).roundToInt()
        val out = DoubleArray(n)
        if (n < window) return out
        val s1 = DoubleArray(window)
        val s2 = DoubleArray(window)
        for (end in window - 1 until n) {
            val start = end - window + 1
            var mr = 0.0
            var mg = 0.0
            var mb = 0.0
            for (i in start..end) {
                mr += r[i]; mg += g[i]; mb += b[i]
            }
            mr /= window; mg /= window; mb /= window
            if (mr <= 0 || mg <= 0 || mb <= 0) continue
            for (k in 0 until window) {
                val rn = r[start + k] / mr
                val gn = g[start + k] / mg
                val bn = b[start + k] / mb
                s1[k] = gn - bn
                s2[k] = gn + bn - 2 * rn
            }
            val sd2 = deviation(s2)
            val alpha = if (sd2 > 0) deviation(s1) / sd2 else 0.0
            var mean = 0.0
            for (k in 0 until window) mean += s1[k] + alpha * s2[k]
            mean /= window
            for (k in 0 until window) out[start + k] += s1[k] + alpha * s2[k] - mean
        }
        // Each sample was added to by one window per sample of window length; dividing by that makes
        // the result a share of the skin's colour, whatever the window length.
        val share = 1.0 / window
        for (i in 0 until n) out[i] = out[i] * share
        return out
    }

    private fun deviation(x: DoubleArray): Double {
        val mean = x.average()
        var sum = 0.0
        for (v in x) sum += (v - mean) * (v - mean)
        return sqrt(sum / x.size)
    }

    /** Second-order high-pass then low-pass, each run forwards and backwards so peaks keep their timing. */
    fun bandpass(x: DoubleArray, hz: Double, lowHz: Double, highHz: Double): DoubleArray {
        val mean = if (x.isEmpty()) 0.0 else x.average()
        var y = DoubleArray(x.size) { x[it] - mean }
        y = bothWays(y, biquad(hz, lowHz, highPass = true))
        y = bothWays(y, biquad(hz, highHz, highPass = false))
        return y
    }

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    private fun biquad(hz: Double, cutoff: Double, highPass: Boolean): Biquad {
        val k = tan(PI * cutoff / hz)
        val q = 1 / sqrt(2.0)
        val norm = 1 / (1 + k / q + k * k)
        return if (highPass) {
            Biquad(norm, -2 * norm, norm, 2 * (k * k - 1) * norm, (1 - k / q + k * k) * norm)
        } else {
            Biquad(k * k * norm, 2 * k * k * norm, k * k * norm, 2 * (k * k - 1) * norm, (1 - k / q + k * k) * norm)
        }
    }

    private fun bothWays(x: DoubleArray, f: Biquad): DoubleArray = once(once(x, f).reversedArray(), f).reversedArray()

    private fun once(x: DoubleArray, f: Biquad): DoubleArray {
        val y = DoubleArray(x.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in x.indices) {
            val v = f.b0 * x[i] + f.b1 * x1 + f.b2 * x2 - f.a1 * y1 - f.a2 * y2
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v
            y[i] = v
        }
        return y
    }

    /** The strongest frequency in a band, and the share of the band's power within [halfWidth] of it. */
    class Peak(val hz: Double, val share: Double, val others: List<Pair<Double, Double>> = emptyList())

    fun spectralPeak(x: DoubleArray, hz: Double, lowHz: Double, highHz: Double, stepHz: Double, halfWidth: Double): Peak? {
        val n = x.size
        if (n < 8) return null
        val steps = ((highHz - lowHz) / stepHz).roundToInt() + 1
        val power = DoubleArray(steps)
        val window = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }
        for (s in 0 until steps) {
            val w = 2 * PI * (lowHz + s * stepHz) / hz
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val v = x[i] * window[i]
                re += v * cos(w * i)
                im -= v * sin(w * i)
            }
            power[s] = re * re + im * im
        }
        val total = power.sum()
        if (total <= 0) return null
        var best = 0
        for (s in 1 until steps) if (power[s] > power[best]) best = s
        val reach = (halfWidth / stepHz).roundToInt()
        var near = 0.0
        for (s in maxOf(0, best - reach)..minOf(steps - 1, best + reach)) near += power[s]
        // A parabola through the peak and its neighbours places it between two steps.
        var offset = 0.0
        if (best in 1 until steps - 1) {
            val denominator = power[best - 1] - 2 * power[best] + power[best + 1]
            if (denominator != 0.0) offset = (0.5 * (power[best - 1] - power[best + 1]) / denominator).coerceIn(-0.5, 0.5)
        }
        // Other humps in the band: local tops outside the chosen one's reach, strongest first.
        val others = ArrayList<Pair<Double, Double>>()
        for (s in 1 until steps - 1) {
            if (abs(s - best) > 2 * reach && power[s] > power[s - 1] && power[s] >= power[s + 1]) {
                others.add(lowHz + s * stepHz to power[s] / power[best])
            }
        }
        val strongest = others.sortedByDescending { it.second }.filter { it.second >= OTHER_RATE_MIN_SHARE }.take(2)
        return Peak(lowHz + (best + offset) * stepHz, near / total, strongest)
    }

    /** One heartbeat in the filtered signal: when it peaked, how tall, and when the foot before it was. */
    class Beat(val peakSeconds: Double, val footSeconds: Double, val height: Double)

    fun beats(pulse: DoubleArray, hz: Double, heartRate: Double): List<Beat> {
        val minGap = (0.6 * 60.0 / heartRate * hz).toInt().coerceAtLeast(1)
        val peaks = ArrayList<Int>()
        var i = 1
        while (i < pulse.size - 1) {
            if (pulse[i] > 0 && pulse[i] >= pulse[i - 1] && pulse[i] > pulse[i + 1]) {
                if (peaks.isEmpty() || i - peaks.last() >= minGap) {
                    peaks.add(i)
                } else if (pulse[i] > pulse[peaks.last()]) {
                    peaks[peaks.size - 1] = i
                }
            }
            i++
        }
        val out = ArrayList<Beat>()
        for (p in 1 until peaks.size) {
            var foot = peaks[p - 1]
            for (k in peaks[p - 1]..peaks[p]) if (pulse[k] < pulse[foot]) foot = k
            out.add(Beat(refine(pulse, peaks[p]) / hz, refine(pulse, foot) / hz, pulse[peaks[p]] - pulse[foot]))
        }
        return out
    }

    /** A turning point placed between samples by a parabola through it and its neighbours. */
    private fun refine(x: DoubleArray, i: Int): Double {
        if (i <= 0 || i >= x.size - 1) return i.toDouble()
        val denominator = x[i - 1] - 2 * x[i] + x[i + 1]
        if (denominator == 0.0) return i.toDouble()
        return i + (0.5 * (x[i - 1] - x[i + 1]) / denominator).coerceIn(-0.5, 0.5)
    }

    class Variation(val rmssdMs: Double, val floorMs: Double)

    /**
     * Beat-to-beat variation, with a measure of how far it can be trusted.
     *
     * Each beat is timed where its upstroke crosses zero, in a band around the heart rate wide enough
     * to carry the speeding and slowing that breathing causes. Camera noise shifts those crossings.
     * How much is worked out from the scan itself: the noise is measured in a band above any pulse
     * (4 Hz and up), taken to be as strong at the heart rate, and divided by the upstroke's steepness.
     * Three crossings go into each difference of two gaps, which makes the floor the square root of
     * six times that timing error. On simulated scans the floor so predicted matches, on average, what
     * a perfectly steady heart reads; one scan can be a third either side of it. The floor is taken out
     * of the figure in quadrature; the caller shows the figure only when the floor is small, so what is
     * left over from noise in a single scan is of the order of the floor itself.
     */
    fun variation(raw: DoubleArray, peak: Peak, hz: Double): Variation? {
        val edge = (2 * hz).toInt()
        if (raw.size < 6 * edge) return null
        val noiseTop = minOf(NOISE_BAND_TOP_HZ, 0.45 * hz)
        if (noiseTop - NOISE_BAND_BOTTOM_HZ < 1.0) return null
        val low = (peak.hz - VARIATION_HALF_BAND_HZ).coerceAtLeast(0.5)
        val high = peak.hz + VARIATION_HALF_BAND_HZ
        val narrow = bandpass(raw, hz, low, high)
        val noise = bandpass(raw, hz, NOISE_BAND_BOTTOM_HZ, noiseTop)
        var signalPower = 0.0
        var noisePower = 0.0
        for (i in edge until raw.size - edge) {
            signalPower += narrow[i] * narrow[i]
            noisePower += noise[i] * noise[i]
        }
        val count = raw.size - 2 * edge
        val amplitude = sqrt(2 * signalPower / count)
        if (amplitude <= 0) return null
        val noiseInBand = sqrt(noisePower / count / (noiseTop - NOISE_BAND_BOTTOM_HZ) * (high - low))
        // Across simulated scans the plain prediction came out about a tenth low, so it is raised by that.
        val floorMs = FLOOR_MARGIN * sqrt(6.0) * noiseInBand / (amplitude * 2 * PI * peak.hz) * 1000.0

        val minGap = 0.6 / peak.hz
        val beats = ArrayList<Double>()
        for (i in maxOf(1, edge) until raw.size - edge) {
            if (narrow[i - 1] < 0 && narrow[i] >= 0) {
                val at = (i - 1 + narrow[i - 1] / (narrow[i - 1] - narrow[i])) / hz
                if (beats.isEmpty() || at - beats.last() >= minGap) beats.add(at)
            }
        }
        if (beats.size < MIN_BEATS_FOR_VARIATION) return null
        val gaps = DoubleArray(beats.size - 1) { beats[it + 1] - beats[it] }
        val median = gaps.sorted()[gaps.size / 2]
        // A gap more than a quarter from the median is a missed or doubled beat; it and its neighbours go.
        fun sound(gap: Double) = abs(gap - median) <= 0.25 * median
        var sum = 0.0
        var used = 0
        for (i in 1 until gaps.size) {
            if (sound(gaps[i]) && sound(gaps[i - 1])) {
                val d = (gaps[i] - gaps[i - 1]) * 1000.0
                sum += d * d
                used++
            }
        }
        if (used < MIN_BEATS_FOR_VARIATION - 3) return null
        val measured = sum / used
        return Variation(sqrt((measured - floorMs * floorMs).coerceAtLeast(0.0)), floorMs)
    }

    /**
     * The size of a beat's colour change, peak to trough, in thousandths of the skin's own colour.
     * Taken from a narrow band around the heart rate so that camera noise, which is spread across all
     * rates, adds little to it.
     */
    fun strength(raw: DoubleArray, peak: Peak, hz: Double): Double {
        val narrow = bandpass(raw, hz, (peak.hz - STRENGTH_HALF_BAND_HZ).coerceAtLeast(0.5), peak.hz + STRENGTH_HALF_BAND_HZ)
        // The filter's ends ring, so the first and last two seconds are left out.
        val skip = (2 * hz).toInt().coerceAtMost(narrow.size / 4)
        var sum = 0.0
        for (i in skip until narrow.size - skip) sum += narrow[i] * narrow[i]
        val rms = sqrt(sum / (narrow.size - 2 * skip).coerceAtLeast(1))
        return 2 * sqrt(2.0) * rms * 1000.0
    }

    fun riseFraction(beats: List<Beat>): Double? {
        if (beats.size < MIN_BEATS) return null
        val shares = ArrayList<Double>()
        for (k in 1 until beats.size) {
            val period = beats[k].peakSeconds - beats[k - 1].peakSeconds
            val rise = beats[k].peakSeconds - beats[k].footSeconds
            if (period > 0 && rise > 0 && rise < period) shares.add(rise / period)
        }
        if (shares.size < MIN_BEATS - 2) return null
        return shares.sorted()[shares.size / 2]
    }

    /**
     * Breaths a minute, read from how breathing changes the beats: it speeds and slows them, and it
     * makes them taller and shorter. Whichever of the two shows the clearer rhythm is used, and null
     * is returned when neither is clear. Half a minute holds only a handful of breaths, so this is rough.
     */
    fun breathing(beats: List<Beat>): Double? {
        if (beats.size < MIN_BEATS) return null
        val times = DoubleArray(beats.size - 1) { beats[it + 1].peakSeconds }
        val gaps = DoubleArray(beats.size - 1) { beats[it + 1].peakSeconds - beats[it].peakSeconds }
        val heights = DoubleArray(beats.size - 1) { beats[it + 1].height }
        val candidates = listOfNotNull(breathPeak(times, gaps), breathPeak(times, heights))
        val best = candidates.maxByOrNull { it.share } ?: return null
        return if (best.share >= MIN_BREATH_PROMINENCE) best.hz * 60.0 else null
    }

    private fun breathPeak(times: DoubleArray, values: DoubleArray): Peak? {
        val span = times.last() - times.first()
        if (span < 15.0) return null
        val count = (span * BREATH_RATE_HZ).toInt() + 1
        val even = DoubleArray(count)
        var j = 0
        for (i in 0 until count) {
            val t = times.first() + i / BREATH_RATE_HZ
            while (j < times.size - 2 && times[j + 1] < t) j++
            val gap = times[j + 1] - times[j]
            val w = if (gap <= 0) 0.0 else ((t - times[j]) / gap).coerceIn(0.0, 1.0)
            even[i] = values[j] + (values[j + 1] - values[j]) * w
        }
        // Take out the mean and any straight-line drift, which would otherwise read as a slow breath.
        val mid = (count - 1) / 2.0
        val mean = even.average()
        var top = 0.0
        var bottom = 0.0
        for (i in 0 until count) {
            top += (i - mid) * (even[i] - mean)
            bottom += (i - mid) * (i - mid)
        }
        val slope = if (bottom > 0) top / bottom else 0.0
        for (i in 0 until count) even[i] -= mean + slope * (i - mid)
        if (even.all { abs(it) < 1e-12 }) return null
        return spectralPeak(even, BREATH_RATE_HZ, BREATH_LOW_HZ, BREATH_HIGH_HZ, 1.0 / 240.0, BREATH_HALF_WIDTH_HZ)
    }
}

/** The face region of one camera frame, averaged. [skinShare] and [brightness] only drive the on-screen hint. */
data class FrameMean(val r: Double, val g: Double, val b: Double, val skinShare: Double, val brightness: Double)

/**
 * Reads a YUV 4:2:0 camera frame. The region is an ellipse at the centre of the frame, a little
 * inside the oval drawn on screen, so with the face in the oval it holds forehead, nose and cheeks.
 */
object FaceRegion {
    /** The on-screen oval, as a share of the upright picture's width and height. */
    const val GUIDE_HALF_WIDTH = 0.27
    const val GUIDE_HALF_HEIGHT = 0.31
    private const val INNER = 0.78
    private const val STEP = 3

    fun mean(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
        yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        width: Int, height: Int, rotationDegrees: Int,
    ): FrameMean? {
        if (width <= 0 || height <= 0) return null
        val sideways = rotationDegrees % 180 != 0
        // The upright picture's width runs along the sensor's height when the frame is sideways.
        val rx = (if (sideways) GUIDE_HALF_HEIGHT else GUIDE_HALF_WIDTH) * INNER * width
        val ry = (if (sideways) GUIDE_HALF_WIDTH else GUIDE_HALF_HEIGHT) * INNER * height
        val cx = width / 2.0
        val cy = height / 2.0
        var sumY = 0.0
        var sumU = 0.0
        var sumV = 0.0
        var count = 0
        var skin = 0
        var py = (cy - ry).toInt().coerceAtLeast(0)
        val yEnd = (cy + ry).toInt().coerceAtMost(height - 1)
        val xStart = (cx - rx).toInt().coerceAtLeast(0)
        val xEnd = (cx + rx).toInt().coerceAtMost(width - 1)
        while (py <= yEnd) {
            val dy = (py - cy) / ry
            var px = xStart
            while (px <= xEnd) {
                val dx = (px - cx) / rx
                if (dx * dx + dy * dy <= 1.0) {
                    val yIndex = py * yRowStride + px
                    val uvIndex = (py / 2) * uvRowStride + (px / 2) * uvPixelStride
                    if (yIndex < y.limit() && uvIndex < u.limit() && uvIndex < v.limit()) {
                        val yy = y.get(yIndex).toInt() and 0xFF
                        val uu = u.get(uvIndex).toInt() and 0xFF
                        val vv = v.get(uvIndex).toInt() and 0xFF
                        sumY += yy; sumU += uu; sumV += vv
                        count++
                        if (yy > 40 && uu in 77..127 && vv in 133..173) skin++
                    }
                }
                px += STEP
            }
            py += STEP
        }
        if (count == 0) return null
        val my = sumY / count
        val mu = sumU / count - 128.0
        val mv = sumV / count - 128.0
        return FrameMean(
            r = my + 1.402 * mv,
            g = my - 0.344 * mu - 0.714 * mv,
            b = my + 1.772 * mu,
            skinShare = skin.toDouble() / count,
            brightness = my,
        )
    }

    /** What to tell the wearer while they line up, or null when the picture looks usable. */
    fun hint(frame: FrameMean?): String? = when {
        frame == null -> "Waiting for the camera"
        frame.brightness < 55 -> "Too dark. Face a window or a lamp."
        frame.brightness > 225 -> "Too bright. Turn away from the light a little."
        frame.skinShare < 0.35 -> "Fill the oval with your face"
        else -> null
    }
}

/** The camera frame as a small upright picture for the screen, so the wearer can line their face up. */
object FacePreview {
    class Picture(val argb: IntArray, val width: Int, val height: Int)

    /**
     * Every [step]th pixel, turned clockwise by [rotationDegrees] to stand upright and flipped left to
     * right when [mirror] is set, as a front camera's picture is expected to look.
     */
    fun picture(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
        yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        width: Int, height: Int, rotationDegrees: Int, mirror: Boolean, step: Int,
    ): Picture? {
        val ws = width / step
        val hs = height / step
        if (ws <= 0 || hs <= 0) return null
        val turn = ((rotationDegrees % 360) + 360) % 360
        val sideways = turn == 90 || turn == 270
        val outWidth = if (sideways) hs else ws
        val outHeight = if (sideways) ws else hs
        val out = IntArray(outWidth * outHeight)
        for (oy in 0 until outHeight) {
            for (column in 0 until outWidth) {
                val ox = if (mirror) outWidth - 1 - column else column
                val sx: Int
                val sy: Int
                when (turn) {
                    90 -> { sx = oy; sy = hs - 1 - ox }
                    180 -> { sx = ws - 1 - ox; sy = hs - 1 - oy }
                    270 -> { sx = ws - 1 - oy; sy = ox }
                    else -> { sx = ox; sy = oy }
                }
                val px = sx * step
                val py = sy * step
                val yIndex = py * yRowStride + px
                val uvIndex = (py / 2) * uvRowStride + (px / 2) * uvPixelStride
                if (yIndex >= y.limit() || uvIndex >= u.limit() || uvIndex >= v.limit()) continue
                val yy = (y.get(yIndex).toInt() and 0xFF).toDouble()
                val uu = (u.get(uvIndex).toInt() and 0xFF) - 128.0
                val vv = (v.get(uvIndex).toInt() and 0xFF) - 128.0
                val r = (yy + 1.402 * vv).toInt().coerceIn(0, 255)
                val g = (yy - 0.344 * uu - 0.714 * vv).toInt().coerceIn(0, 255)
                val b = (yy + 1.772 * uu).toInt().coerceIn(0, 255)
                out[oy * outWidth + column] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Picture(out, outWidth, outHeight)
    }
}
