package com.noop.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

// Face scan, the blood-pressure half. A camera cannot measure blood pressure. What this does is
// start from the wearer's own recent cuff readings and move a few points with the scan, then keep
// score: every scan followed by a cuff reading is a pair, and the pairs say whether the scan's
// figure has been any closer to the cuff than simply quoting the cuff average would have been.
//
// The estimate is for interest. It is never written to the blood-pressure log, the weekly report or
// the AI export.

/** One cuff reading, as far as the estimate needs it. [takenAt] is epoch seconds. */
data class CuffPoint(val takenAt: Long, val systolic: Int, val diastolic: Int, val pulse: Int?)

/** The cuff figures an estimate starts from: medians of the latest readings. */
data class BpBasis(val systolic: Int, val diastolic: Int, val pulse: Int?, val readings: Int)

enum class BpMethod(val key: String) {
    /** The cuff figures unchanged: the cuff readings carried no pulse to compare the scan with. */
    CUFF_ONLY("cuff"),
    /** The cuff figures moved a little with how far the scan's heart rate is from the cuff pulse. */
    HEART_RATE("hr"),
    /** The cuff figures moved by a fit to the wearer's own scan-and-cuff pairs. */
    OWN_FIT("fit");

    companion object {
        fun fromKey(key: String?): BpMethod = entries.firstOrNull { it.key == key } ?: CUFF_ONLY
    }
}

data class BpEstimate(
    val systolic: Int,
    val diastolic: Int,
    val basis: BpBasis,
    val method: BpMethod,
)

enum class StrapCheck { MATCH, MISMATCH, UNCHECKED }

/** A scan that was kept. Times are epoch seconds; the basis figures are those used at scan time. */
data class StoredScan(
    val at: Long,
    val heartRate: Int,
    val strapHeartRate: Int?,
    val breathing: Double?,
    val quality: Double,
    val riseFraction: Double?,
    val systolic: Int?,
    val diastolic: Int?,
    val basisSystolic: Int?,
    val basisDiastolic: Int?,
    val basisPulse: Int?,
    val method: BpMethod,
    val strength: Double? = null,
    val rmssd: Double? = null,
    /** The pulse's second ripple against its main swing, as a share. */
    val shape: Double? = null,
    /** Skin figures, present only for a dim-room scan whose room-light check passed. */
    val redness: Double? = null,
    val yellowness: Double? = null,
    val evenness: Double? = null,
    val shine: Double? = null,
    val dimRoom: Boolean = false,
)

data class ScanPair(val scan: StoredScan, val cuff: CuffPoint)

/** How the scan's figure and the plain cuff average each compared with the cuff, over the pairs. */
data class ScanAccuracy(
    val pairs: Int,
    val scanSystolicError: Double,
    val averageSystolicError: Double,
    val scanDiastolicError: Double,
    val averageDiastolicError: Double,
)

object FaceBp {
    const val BASIS_DAYS = 90
    const val BASIS_READINGS = 10
    const val BASIS_MIN_READINGS = 3
    /** Within this the strap and the camera are said to agree. A scan outside it is kept and marked. */
    const val STRAP_TOLERANCE_BPM = 5
    /** A cuff reading this close to a scan, before or after it, makes a pair. */
    const val PAIR_WINDOW_SECONDS = 20 * 60L
    const val INTERIM_PAIRS = 5
    const val VERDICT_PAIRS = 20
    const val FIT_MIN_PAIRS = 12
    /** The fit is used only when, leaving each pair out in turn, it beats no adjustment by this much. */
    const val FIT_MIN_GAIN = 0.5

    // With no pairs yet, the figure moves this much per beat of difference from the cuff pulse, and
    // no further than the cap. A small, assumed slope: the pairs decide whether it helps.
    private const val SYSTOLIC_PER_BEAT = 0.25
    private const val DIASTOLIC_PER_BEAT = 0.15
    private const val SYSTOLIC_CAP = 6.0
    private const val DIASTOLIC_CAP = 4.0
    private const val RIDGE = 4.0
    private const val DAY_SECONDS = 86_400L

    fun basis(cuff: List<CuffPoint>, nowSeconds: Long): BpBasis? {
        // A reading close enough to pair with this scan is left out, so the figure a scan is compared
        // with never helped to make that scan's estimate, whichever of the two came first.
        val recent = cuff
            .filter { it.takenAt <= nowSeconds - PAIR_WINDOW_SECONDS && nowSeconds - it.takenAt <= BASIS_DAYS * DAY_SECONDS }
            .sortedByDescending { it.takenAt }
            .take(BASIS_READINGS)
        if (recent.size < BASIS_MIN_READINGS) return null
        return BpBasis(
            systolic = median(recent.map { it.systolic.toDouble() }).roundToInt(),
            diastolic = median(recent.map { it.diastolic.toDouble() }).roundToInt(),
            pulse = recent.mapNotNull { it.pulse?.toDouble() }.takeIf { it.isNotEmpty() }?.let { median(it).roundToInt() },
            readings = recent.size,
        )
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    fun check(cameraHeartRate: Double, strapHeartRate: Double?): StrapCheck = when {
        strapHeartRate == null -> StrapCheck.UNCHECKED
        abs(cameraHeartRate - strapHeartRate) <= STRAP_TOLERANCE_BPM -> StrapCheck.MATCH
        else -> StrapCheck.MISMATCH
    }

    fun estimate(basis: BpBasis, heartRate: Double, riseFraction: Double?, pairs: List<ScanPair>): BpEstimate {
        val beats = if (basis.pulse == null) 0.0 else heartRate - basis.pulse
        val fit = fit(pairs)
        if (fit != null) {
            val rise = if (riseFraction == null) 0.0 else riseFraction - fit.meanRise
            return BpEstimate(
                systolic = (basis.systolic + fit.systolic.predict(beats, rise)).roundToInt(),
                diastolic = (basis.diastolic + fit.diastolic.predict(beats, rise)).roundToInt(),
                basis = basis,
                method = BpMethod.OWN_FIT,
            )
        }
        if (basis.pulse == null) return BpEstimate(basis.systolic, basis.diastolic, basis, BpMethod.CUFF_ONLY)
        return BpEstimate(
            systolic = (basis.systolic + (beats * SYSTOLIC_PER_BEAT).coerceIn(-SYSTOLIC_CAP, SYSTOLIC_CAP)).roundToInt(),
            diastolic = (basis.diastolic + (beats * DIASTOLIC_PER_BEAT).coerceIn(-DIASTOLIC_CAP, DIASTOLIC_CAP)).roundToInt(),
            basis = basis,
            method = BpMethod.HEART_RATE,
        )
    }

    /** Scans that carried an estimate, each matched to the cuff reading nearest it in time, either side. */
    fun pairs(scans: List<StoredScan>, cuff: List<CuffPoint>): List<ScanPair> {
        val usable = scans.filter { it.systolic != null && it.diastolic != null && it.basisSystolic != null && it.basisDiastolic != null }
            .sortedBy { it.at }
        val out = ArrayList<ScanPair>()
        val used = HashSet<Long>()
        for (reading in cuff.sortedBy { it.takenAt }) {
            val scan = usable
                .filter { it.at !in used && abs(reading.takenAt - it.at) <= PAIR_WINDOW_SECONDS }
                .minByOrNull { abs(reading.takenAt - it.at) } ?: continue
            used.add(scan.at)
            out.add(ScanPair(scan, reading))
        }
        return out
    }

    fun accuracy(pairs: List<ScanPair>): ScanAccuracy? {
        if (pairs.isEmpty()) return null
        return ScanAccuracy(
            pairs = pairs.size,
            scanSystolicError = pairs.map { abs(it.scan.systolic!! - it.cuff.systolic).toDouble() }.average(),
            averageSystolicError = pairs.map { abs(it.scan.basisSystolic!! - it.cuff.systolic).toDouble() }.average(),
            scanDiastolicError = pairs.map { abs(it.scan.diastolic!! - it.cuff.diastolic).toDouble() }.average(),
            averageDiastolicError = pairs.map { abs(it.scan.basisDiastolic!! - it.cuff.diastolic).toDouble() }.average(),
        )
    }

    // --- the wearer's own fit ---------------------------------------------------------------

    /** Two slopes: points per beat of heart-rate difference, and per unit of rise-share difference. */
    class Slopes(val perBeat: Double, val perRise: Double) {
        fun predict(beats: Double, rise: Double): Double = beats * perBeat + rise * perRise
    }

    class Fit(val systolic: Slopes, val diastolic: Slopes, val meanRise: Double)

    /** Null until there are enough pairs and the fit has earned its place on both figures' average. */
    fun fit(pairs: List<ScanPair>): Fit? {
        if (pairs.size < FIT_MIN_PAIRS) return null
        val rises = pairs.mapNotNull { it.scan.riseFraction }
        val meanRise = if (rises.isEmpty()) 0.0 else rises.average()
        val rows = pairs.map { p ->
            val beats = if (p.scan.basisPulse == null) 0.0 else (p.scan.heartRate - p.scan.basisPulse).toDouble()
            // Rise share is a small number; scaled so both inputs are of similar size for the ridge.
            val rise = if (p.scan.riseFraction == null) 0.0 else (p.scan.riseFraction - meanRise) * RISE_SCALE
            Triple(beats, rise, p)
        }
        val xs = rows.map { doubleArrayOf(it.first, it.second) }
        val sys = rows.map { (it.third.cuff.systolic - it.third.scan.basisSystolic!!).toDouble() }
        val dia = rows.map { (it.third.cuff.diastolic - it.third.scan.basisDiastolic!!).toDouble() }
        val gain = (leftOutGain(xs, sys) + leftOutGain(xs, dia)) / 2
        if (gain < FIT_MIN_GAIN) return null
        val s = ridge(xs, sys)
        val d = ridge(xs, dia)
        return Fit(Slopes(s[0], s[1] * RISE_SCALE), Slopes(d[0], d[1] * RISE_SCALE), meanRise)
    }

    private const val RISE_SCALE = 100.0

    /** How much closer the fit gets than no adjustment, on pairs it was not fitted to. */
    private fun leftOutGain(xs: List<DoubleArray>, ys: List<Double>): Double {
        var fitError = 0.0
        var plainError = 0.0
        for (i in xs.indices) {
            val w = ridge(xs.filterIndexed { k, _ -> k != i }, ys.filterIndexed { k, _ -> k != i })
            fitError += abs(ys[i] - (w[0] * xs[i][0] + w[1] * xs[i][1]))
            plainError += abs(ys[i])
        }
        return (plainError - fitError) / xs.size
    }

    /** Two-input least squares through the origin, pulled towards zero so few pairs cannot swing it. */
    private fun ridge(xs: List<DoubleArray>, ys: List<Double>): DoubleArray {
        var a = RIDGE
        var b = 0.0
        var d = RIDGE
        var p = 0.0
        var q = 0.0
        for (i in xs.indices) {
            a += xs[i][0] * xs[i][0]
            b += xs[i][0] * xs[i][1]
            d += xs[i][1] * xs[i][1]
            p += xs[i][0] * ys[i]
            q += xs[i][1] * ys[i]
        }
        val determinant = a * d - b * b
        if (determinant == 0.0) return doubleArrayOf(0.0, 0.0)
        return doubleArrayOf((d * p - b * q) / determinant, (a * q - b * p) / determinant)
    }
}

/** The sentences the screen shows. Kept here so their wording is tested with the numbers. */
object FaceScanText {
    fun problem(problem: ScanProblem): String = when (problem) {
        ScanProblem.TOO_SHORT -> "The scan stopped early. Keep the screen open until it finishes."
        ScanProblem.LOW_FRAME_RATE -> "The camera was too slow to read a pulse. Close other apps and try again."
        ScanProblem.NO_PULSE -> "No steady pulse found. Try even light on your face, hold still, and rest the phone on something."
    }

    fun strap(check: StrapCheck, camera: Int, strap: Int?): String = when (check) {
        StrapCheck.MATCH -> "Your strap read $strap, so the camera agrees with it."
        StrapCheck.MISMATCH -> "Your strap read $strap, ${abs(camera - (strap ?: camera))} away from the camera. One of the two is off. The scan is kept and marked."
        StrapCheck.UNCHECKED -> "No live heart rate from the strap, so this wasn't checked against it."
    }

    /** The line of detail under a result that helps find out why camera and strap disagree. */
    fun detail(reading: ScanReading, clockRatio: Double?): String {
        val parts = arrayListOf(
            "Signal ${(reading.quality * 100).roundToInt()} of 100",
            "${reading.framesPerSecond.roundToInt()} frames a second",
        )
        if (clockRatio != null) {
            val clock = String.format(java.util.Locale.US, "%.2f", clockRatio)
            parts += if (abs(clockRatio - 1.0) > FaceScanMath.CLOCK_TOLERANCE) {
                "camera clock ran at $clock of real time and was corrected"
            } else {
                "camera clock $clock"
            }
        }
        val green = reading.greenToRed
        val blue = reading.blueToRed
        if (green != null && blue != null) {
            parts += String.format(java.util.Locale.US, "colour of the beat: green %.1f, blue %.1f against red", green, blue)
        }
        if (reading.otherRates.isNotEmpty()) {
            parts += "other rates in the signal: " + reading.otherRates.joinToString(", ") {
                "${it.perMinute.roundToInt()} (${(it.share * 100).roundToInt()}% as strong)"
            }
        }
        return parts.joinToString(". ") + "."
    }

    fun breathing(perMinute: Double?): String =
        if (perMinute == null) "Not clear enough to read" else "About ${perMinute.roundToInt()} a minute"

    /** The note under the breathing figure. */
    fun breathingSigns(reading: ScanReading): String = if (reading.breathing == null) {
        "Breathing shows in the spacing of the beats, their height and the skin's tint. A figure needs two of the three to agree, and this time they didn't."
    } else {
        "${reading.breathingSigns} of 3 signs of breathing agree: the spacing of the beats, their height and the skin's tint."
    }

    /**
     * How the strap's live heart rate has compared with the camera's over recent scans, or null with
     * fewer than [STRAP_GAP_MIN] scans that have both.
     */
    fun strapGap(scans: List<StoredScan>): String? {
        val gaps = scans.sortedBy { it.at }.mapNotNull { s -> s.strapHeartRate?.let { it - s.heartRate } }.takeLast(STRAP_GAP_SCANS)
        if (gaps.size < STRAP_GAP_MIN) return null
        val mean = gaps.average()
        fun side(beats: Int) = when {
            beats > 0 -> "$beats higher"
            beats < 0 -> "${-beats} lower"
            else -> "the same"
        }
        val average = when {
            mean >= 0.5 -> "${one(mean)} higher than"
            mean <= -0.5 -> "${one(-mean)} lower than"
            else -> "the same as"
        }
        val verdict = when {
            abs(mean) <= 2.0 -> "The two agree."
            gaps.all { it > 0 } || gaps.all { it < 0 } -> "The gap is on the same side every time, so one of them reads consistently off. Try a scan with the strap arm resting on a table."
            else -> "The gap changes side from scan to scan, which points to chance more than a fault."
        }
        return "Over your last ${gaps.size} scans with a strap reading, the strap read $average the camera on average (from ${side(gaps.min())} to ${side(gaps.max())}). $verdict"
    }

    const val STRAP_GAP_SCANS = 10
    const val STRAP_GAP_MIN = 3

    fun basis(estimate: BpEstimate): String {
        val b = estimate.basis
        val from = "Starts from your last ${b.readings} cuff readings (${b.systolic}/${b.diastolic})"
        val moved = estimate.systolic - b.systolic
        return when (estimate.method) {
            BpMethod.CUFF_ONLY -> "$from. Those readings have no pulse logged, so the scan doesn't move it."
            BpMethod.HEART_RATE -> "$from, ${movedText(moved)} for your heart rate against your usual at the cuff."
            BpMethod.OWN_FIT -> "$from, ${movedText(moved)} by a fit to your own scan-and-cuff pairs."
        }
    }

    private fun movedText(points: Int): String = when {
        points > 0 -> "moved up $points"
        points < 0 -> "moved down ${-points}"
        else -> "not moved"
    }

    /** The note under the daytime HRV figure, or the reason there is none. Null when nothing can be said. */
    fun variation(reading: ScanReading): String? {
        val floor = reading.variationFloorMs ?: return null
        return if (reading.rmssdMs != null) {
            "Beat timing in this scan is good to about ${floor.roundToInt()} ms, and that much has been taken out. Awake and sitting, so not the same thing as the strap's overnight HRV."
        } else {
            "No daytime HRV this time: beat timing was only good to about ${floor.roundToInt()} ms, and it is shown at ${FaceScanMath.MAX_VARIATION_FLOOR_MS.roundToInt()} or better. More light and a steadier phone help."
        }
    }

    /** Why a dim-room scan carries no skin figures, or null when it does. */
    fun noSkin(colourFixed: Boolean, roomShare: Double?, measured: Boolean): String? = when {
        !colourFixed -> "This phone's front camera can't hold its colour balance fixed, so skin colour isn't measured."
        roomShare == null -> "The room's light couldn't be checked, so skin colour isn't kept."
        roomShare > RoomLight.MAX_SHARE ->
            "The room was too bright for colour: about ${(roomShare * 100).roundToInt()}% of the light on your face wasn't from the screen. Try a darker room."
        !measured -> "Too little of the forehead and cheeks was in view to read skin colour. Fill the oval with your face."
        else -> null
    }

    fun noBasis(readings: Int): String =
        "No estimate yet. It needs ${FaceBp.BASIS_MIN_READINGS} cuff readings from the last ${FaceBp.BASIS_DAYS} days to start from, and you have $readings."

    fun accuracy(a: ScanAccuracy?): List<String> {
        if (a == null) {
            return listOf("No pairs yet. A cuff reading within ${FaceBp.PAIR_WINDOW_SECONDS / 60} minutes of a scan, before or after, makes one.")
        }
        val counted = if (a.pairs == 1) "1 pair" else "${a.pairs} pairs"
        if (a.pairs < FaceBp.INTERIM_PAIRS) {
            return listOf("$counted so far. Figures appear from ${FaceBp.INTERIM_PAIRS}.")
        }
        val lines = arrayListOf(
            "Over $counted, the scan's systolic was ${one(a.scanSystolicError)} from the cuff on average. Quoting your cuff average would have been ${one(a.averageSystolicError)} away.",
            "Diastolic: scan ${one(a.scanDiastolicError)} away, cuff average ${one(a.averageDiastolicError)} away.",
        )
        val gain = a.averageSystolicError - a.scanSystolicError
        lines += when {
            a.pairs < FaceBp.VERDICT_PAIRS -> "Too few pairs for a verdict. That comes at ${FaceBp.VERDICT_PAIRS}."
            gain >= 1.0 -> "So far the scan has been closer than your cuff average."
            gain <= -1.0 -> "So far the scan has been further out than your cuff average."
            else -> "So far the scan has added nothing over quoting your cuff average."
        }
        return lines
    }

    private fun one(value: Double): String = String.format(java.util.Locale.US, "%.1f", value)
}

/** Kept scans, newest last, in their own small preferences file. */
class FaceScanStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun scans(): List<StoredScan> = FaceScanCodec.decode(prefs.getString(KEY, null))

    /** Whether the last scan was started in dim-room mode, so the choice is remembered. */
    var dimRoom: Boolean
        get() = prefs.getBoolean("dim", false)
        set(value) = prefs.edit().putBoolean("dim", value).apply()

    fun add(scan: StoredScan) {
        prefs.edit().putString(KEY, FaceScanCodec.encode((scans() + scan).takeLast(KEEP))).apply()
    }

    companion object {
        const val FILE = "personal_face"
        private const val KEY = "scans"
        private const val KEEP = 300
    }
}

object FaceScanCodec {
    private fun number(o: JSONObject, key: String): Double? = if (o.has(key)) o.getDouble(key) else null

    fun encode(scans: List<StoredScan>): String {
        val array = JSONArray()
        for (s in scans) {
            val o = JSONObject().put("at", s.at).put("hr", s.heartRate).put("q", s.quality).put("m", s.method.key)
            s.strapHeartRate?.let { o.put("strap", it) }
            s.breathing?.let { o.put("br", it) }
            s.riseFraction?.let { o.put("rise", it) }
            s.systolic?.let { o.put("sys", it) }
            s.diastolic?.let { o.put("dia", it) }
            s.basisSystolic?.let { o.put("bsys", it) }
            s.basisDiastolic?.let { o.put("bdia", it) }
            s.basisPulse?.let { o.put("bpulse", it) }
            s.strength?.let { o.put("str", it) }
            s.rmssd?.let { o.put("rmssd", it) }
            s.shape?.let { o.put("shape", it) }
            s.redness?.let { o.put("red", it) }
            s.yellowness?.let { o.put("yel", it) }
            s.evenness?.let { o.put("even", it) }
            s.shine?.let { o.put("shine", it) }
            if (s.dimRoom) o.put("dim", true)
            array.put(o)
        }
        return array.toString()
    }

    fun decode(raw: String?): List<StoredScan> = try {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            if (!o.has("at") || !o.has("hr")) return@mapNotNull null
            StoredScan(
                at = o.getLong("at"),
                heartRate = o.getInt("hr"),
                strapHeartRate = if (o.has("strap")) o.getInt("strap") else null,
                breathing = if (o.has("br")) o.getDouble("br") else null,
                quality = o.optDouble("q", 0.0),
                riseFraction = if (o.has("rise")) o.getDouble("rise") else null,
                systolic = if (o.has("sys")) o.getInt("sys") else null,
                diastolic = if (o.has("dia")) o.getInt("dia") else null,
                basisSystolic = if (o.has("bsys")) o.getInt("bsys") else null,
                basisDiastolic = if (o.has("bdia")) o.getInt("bdia") else null,
                basisPulse = if (o.has("bpulse")) o.getInt("bpulse") else null,
                method = BpMethod.fromKey(o.optString("m")),
                strength = number(o, "str"),
                rmssd = number(o, "rmssd"),
                shape = number(o, "shape"),
                redness = number(o, "red"),
                yellowness = number(o, "yel"),
                evenness = number(o, "even"),
                shine = number(o, "shine"),
                dimRoom = o.optBoolean("dim", false),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}

/** One scan's raw numbers as text, for looking into a reading that seems wrong. No picture is in it. */
object FaceScanExport {
    fun csv(samples: List<RgbSample>, reading: ScanReading, clockRatio: Double?, strapHeartRate: Int?, dimRoom: Boolean, build: Int): String {
        val out = StringBuilder()
        fun line(key: String, value: Any?) = out.append("# ").append(key).append(": ").append(value ?: "").append('\n')
        line("NOOP face scan, build", build)
        line("mode", if (dimRoom) "dim room" else "normal light")
        line("camera heart rate", reading.heartRate)
        line("strap heart rate", strapHeartRate)
        line("quality", reading.quality)
        line("frames per second", reading.framesPerSecond)
        line("camera clock against phone clock", clockRatio)
        line("daytime hrv ms", reading.rmssdMs)
        line("beat timing floor ms", reading.variationFloorMs)
        line("breathing", reading.breathing)
        line("breathing signs agreeing", reading.breathingSigns)
        line("pulse shape", reading.pulseShape)
        line("green to red", reading.greenToRed)
        line("blue to red", reading.blueToRed)
        line("other rates", reading.otherRates.joinToString("; ") { "${it.perMinute} x ${it.share}" })
        line("problem", reading.problem)
        out.append("t_ms,r,g,b\n")
        val start = samples.firstOrNull()?.tMs ?: 0.0
        for (s in samples) {
            out.append(String.format(java.util.Locale.US, "%.2f,%.4f,%.4f,%.4f\n", s.tMs - start, s.r, s.g, s.b))
        }
        return out.toString()
    }
}
