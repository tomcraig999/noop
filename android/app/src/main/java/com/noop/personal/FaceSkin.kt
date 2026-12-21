package com.noop.personal

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

// Face scan, the skin half. Colour is read from three patches that are skin when the face fills the
// oval: the forehead and both cheeks. It only means something when every scan sees the same light,
// so it is measured only in dim-room mode, where the white screen is the lamp, the camera's colour
// balance is fixed, and a check during the scan confirms the room itself was dark enough.
//
// The figures are for comparing one person with themselves. They are not a skin assessment.

/**
 * Skin colour over one scan. [redness] and [yellowness] are CIELAB a* and b* with brightness set to
 * a fixed level, so how close the face was to the screen does not move them. [evenness] is how much
 * redness differs between small areas of the patches (higher is blotchier). [shine] is the share of
 * the patches reflecting the light, as a percentage.
 */
data class SkinReading(val redness: Double, val yellowness: Double, val evenness: Double, val shine: Double, val areas: Int)

/** Adds up the patches frame by frame. One per scan; used from the camera thread only. */
class SkinAccumulator {
    private val r = DoubleArray(AREAS)
    private val g = DoubleArray(AREAS)
    private val b = DoubleArray(AREAS)
    private val n = IntArray(AREAS)
    private var patchPixels = 0L
    private var shinePixels = 0L
    private var lastMeanY = 0.0

    fun add(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer,
        yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        width: Int, height: Int, rotationDegrees: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val turn = ((rotationDegrees % 360) + 360) % 360
        val sideways = turn == 90 || turn == 270
        val uprightWidth = if (sideways) height else width
        val uprightHeight = if (sideways) width else height
        val guideX = FaceRegion.GUIDE_HALF_WIDTH * uprightWidth
        val guideY = FaceRegion.GUIDE_HALF_HEIGHT * uprightHeight
        // The oval's reach along the sensor's own axes.
        val reachX = if (sideways) guideY else guideX
        val reachY = if (sideways) guideX else guideY
        val cx = width / 2.0
        val cy = height / 2.0
        var sumY = 0.0
        var countY = 0
        var py = (cy - reachY).toInt().coerceAtLeast(0)
        val yEnd = (cy + reachY).toInt().coerceAtMost(height - 1)
        val xStart = (cx - reachX).toInt().coerceAtLeast(0)
        val xEnd = (cx + reachX).toInt().coerceAtMost(width - 1)
        while (py <= yEnd) {
            var px = xStart
            while (px <= xEnd) {
                val dx = px - cx
                val dy = py - cy
                // The sensor's picture turned clockwise by [turn] to stand upright.
                val upX: Double
                val upY: Double
                when (turn) {
                    90 -> { upX = -dy; upY = dx }
                    180 -> { upX = -dx; upY = -dy }
                    270 -> { upX = dy; upY = -dx }
                    else -> { upX = dx; upY = dy }
                }
                val area = area(upX / guideX, upY / guideY)
                if (area >= 0) {
                    val yIndex = py * yRowStride + px
                    val uvIndex = (py / 2) * uvRowStride + (px / 2) * uvPixelStride
                    if (yIndex < y.limit() && uvIndex < u.limit() && uvIndex < v.limit()) {
                        val yy = y.get(yIndex).toInt() and 0xFF
                        val uu = (u.get(uvIndex).toInt() and 0xFF) - 128.0
                        val vv = (v.get(uvIndex).toInt() and 0xFF) - 128.0
                        sumY += yy
                        countY++
                        if (lastMeanY > 0) {
                            patchPixels++
                            val shiny = yy >= SATURATED || (yy > SHINE_FACTOR * lastMeanY && yy > SHINE_FLOOR)
                            if (shiny) shinePixels++
                            // Hair, brows and shadow are left out of the colour, as is reflected light.
                            if (!shiny && yy >= DARK) {
                                r[area] += linear(yy + 1.402 * vv)
                                g[area] += linear(yy - 0.344 * uu - 0.714 * vv)
                                b[area] += linear(yy + 1.772 * uu)
                                n[area]++
                            }
                        }
                    }
                }
                px += STEP
            }
            py += STEP
        }
        if (countY > 0) lastMeanY = sumY / countY
    }

    fun reading(): SkinReading? {
        val reds = ArrayList<Double>()
        val yellows = ArrayList<Double>()
        for (i in 0 until AREAS) {
            if (n[i] < MIN_SAMPLES_PER_AREA) continue
            val lab = SkinColour.atFixedBrightness(r[i] / n[i], g[i] / n[i], b[i] / n[i]) ?: continue
            reds.add(lab.first)
            yellows.add(lab.second)
        }
        if (reds.size < MIN_AREAS || patchPixels == 0L) return null
        val redness = median(reds)
        return SkinReading(
            redness = redness,
            yellowness = median(yellows),
            evenness = 1.4826 * median(reds.map { abs(it - redness) }),
            shine = 100.0 * shinePixels / patchPixels,
            areas = reds.size,
        )
    }

    companion object {
        /** 18 areas on the forehead, 9 on each cheek. */
        const val AREAS = 36
        const val MIN_AREAS = 20
        private const val MIN_SAMPLES_PER_AREA = 40
        private const val STEP = 3
        private const val DARK = 45
        private const val SATURATED = 250
        private const val SHINE_FACTOR = 1.4
        private const val SHINE_FLOOR = 150

        /**
         * Which area a point belongs to, or -1. [x] and [y] are in units of the on-screen oval's half
         * width and half height, from its centre, with y growing downwards.
         */
        fun area(x: Double, y: Double): Int {
            if (abs(x) <= 0.45 && y >= -0.80 && y < -0.48) {
                val column = ((x + 0.45) / 0.90 * 6).toInt().coerceIn(0, 5)
                val row = ((y + 0.80) / 0.32 * 3).toInt().coerceIn(0, 2)
                return row * 6 + column
            }
            val side = abs(x)
            if (side >= 0.30 && side <= 0.68 && y >= 0.02 && y < 0.38) {
                val column = ((side - 0.30) / 0.38 * 3).toInt().coerceIn(0, 2)
                val row = ((y - 0.02) / 0.36 * 3).toInt().coerceIn(0, 2)
                return 18 + (if (x > 0) 9 else 0) + row * 3 + column
            }
            return -1
        }

        private val table = DoubleArray(256) {
            val c = it / 255.0
            if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }

        /** A camera colour value (0 to 255, gamma-encoded) as linear light. */
        fun linear(value: Double): Double = table[value.roundToInt().coerceIn(0, 255)]

        fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }
    }
}

object SkinColour {
    private const val FIXED_LUMINANCE = 0.30

    /** CIELAB (a*, b*) of a linear sRGB colour after scaling it to a fixed brightness. Null for black. */
    fun atFixedBrightness(r: Double, g: Double, b: Double): Pair<Double, Double>? {
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        if (luminance <= 1e-6) return null
        val k = FIXED_LUMINANCE / luminance
        val x = (0.4124 * r + 0.3576 * g + 0.1805 * b) * k / 0.95047
        val z = (0.0193 * r + 0.1192 * g + 0.9505 * b) * k / 1.08883
        val fy = f(FIXED_LUMINANCE)
        return 500 * (f(x) - fy) to 200 * (fy - f(z))
    }

    private fun f(t: Double): Double = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116.0
}

/** How much of the light on the face was the room's own, from a dark-screen and a white-screen moment. */
object RoomLight {
    /** Above this share the room is too bright for colour to be compared between days. */
    const val MAX_SHARE = 0.35

    /** [darkBrightness] and [litBrightness] are camera brightness (0 to 255) with exposure held. */
    fun share(darkBrightness: Double, litBrightness: Double): Double? {
        val lit = SkinAccumulator.linear(litBrightness)
        if (lit <= 0) return null
        return (SkinAccumulator.linear(darkBrightness) / lit).coerceIn(0.0, 1.0)
    }
}

enum class FaceMeasure(
    val label: String,
    val unit: String,
    val decimals: Int,
    /** A difference smaller than this, or than [relativeFloor] of the usual value, is not flagged. */
    val floor: Double,
    val relativeFloor: Double,
    val colour: Boolean,
) {
    HEART_RATE("Heart rate", "bpm", 0, 4.0, 0.0, false),
    STRENGTH("Pulse strength", "", 1, 0.0, 0.30, false),
    VARIATION("Daytime HRV", "ms", 0, 12.0, 0.25, false),
    RISE("Pulse rise", "%", 0, 4.0, 0.0, false),
    REDNESS("Redness", "", 1, 1.0, 0.0, true),
    YELLOWNESS("Yellowness", "", 1, 1.0, 0.0, true),
    EVENNESS("Blotchiness", "", 1, 0.4, 0.3, true),
    SHINE("Shine", "%", 1, 1.0, 0.5, true);

    fun value(scan: StoredScan): Double? = when (this) {
        HEART_RATE -> scan.heartRate.toDouble()
        STRENGTH -> scan.strength
        VARIATION -> scan.rmssd
        RISE -> scan.riseFraction?.let { it * 100 }
        REDNESS -> scan.redness
        YELLOWNESS -> scan.yellowness
        EVENNESS -> scan.evenness
        SHINE -> scan.shine
    }
}

enum class BaselineStatus { BUILDING, USUAL, HIGHER, LOWER }

data class BaselineLine(
    val measure: FaceMeasure,
    val value: Double,
    val status: BaselineStatus,
    val usual: Double?,
    val low: Double?,
    val high: Double?,
    val earlier: Int,
)

/** Each measure of the latest scan against the scans before it. A person against themselves. */
object FaceBaseline {
    const val WINDOW = 14
    const val MIN_EARLIER = 7
    private const val SPREADS = 2.5

    fun lines(scans: List<StoredScan>): List<BaselineLine> {
        val latest = scans.maxByOrNull { it.at } ?: return emptyList()
        val before = scans.filter { it.at < latest.at }.sortedBy { it.at }
        return FaceMeasure.entries.mapNotNull { measure ->
            val value = measure.value(latest) ?: return@mapNotNull null
            compare(measure, value, before.mapNotNull { measure.value(it) }.takeLast(WINDOW))
        }
    }

    fun compare(measure: FaceMeasure, value: Double, earlier: List<Double>): BaselineLine {
        if (earlier.size < MIN_EARLIER) {
            return BaselineLine(measure, value, BaselineStatus.BUILDING, null, null, null, earlier.size)
        }
        val usual = SkinAccumulator.median(earlier)
        val spread = 1.4826 * SkinAccumulator.median(earlier.map { abs(it - usual) })
        val band = maxOf(SPREADS * spread, measure.floor, measure.relativeFloor * abs(usual))
        val status = when {
            value > usual + band -> BaselineStatus.HIGHER
            value < usual - band -> BaselineStatus.LOWER
            else -> BaselineStatus.USUAL
        }
        return BaselineLine(measure, value, status, usual, usual - band, usual + band, earlier.size)
    }

    fun text(line: BaselineLine): String {
        val m = line.measure
        fun n(v: Double) = String.format(java.util.Locale.US, "%.${m.decimals}f", v)
        val unit = if (m.unit.isEmpty()) "" else if (m.unit == "%") "%" else " ${m.unit}"
        val now = "${m.label} ${n(line.value)}$unit"
        if (line.status == BaselineStatus.BUILDING) {
            return "$now. ${line.earlier} of $MIN_EARLIER earlier scans towards your usual."
        }
        val range = "usual ${n(line.usual!!)} (${n(maxOf(line.low!!, 0.0))} to ${n(line.high!!)})"
        return when (line.status) {
            BaselineStatus.HIGHER -> "$now, $range. Higher than your usual."
            BaselineStatus.LOWER -> "$now, $range. Lower than your usual."
            else -> "$now, $range."
        }
    }
}

/** What else the app knows about the morning of a scan, for the history list. */
object FaceDay {
    /**
     * [day] is the scan's day. Journal answers are filed under the day after the thing they describe,
     * so a yes under [day] is about the day before.
     */
    fun note(day: String, night: NightMetric?, yes: Map<String, Set<String>>): String {
        val parts = ArrayList<String>()
        night?.recovery?.let { parts.add("Recovery ${it.roundToInt()}") }
        night?.hrv?.let { parts.add("HRV ${it.roundToInt()}") }
        night?.restingHr?.let { parts.add("resting ${it.roundToInt()}") }
        fun answered(test: (String) -> Boolean) = yes.any { (question, days) -> day in days && test(question.lowercase()) }
        if (answered { "alcohol" in it }) parts.add("alcohol the day before")
        if (answered { "sauna" in it }) parts.add("sauna the day before")
        if (yes.any { (question, days) -> day in days && SickDays.isSickQuestion(question) }) parts.add("felt ill")
        return parts.joinToString(" · ")
    }
}
