package com.noop.personal

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.log10

/**
 * Body composition by this app's own method, from published formulas only. Nothing here is fitted
 * to another app's figures: a second scale's body fat is no nearer the truth than this one's, so
 * copying it would only copy its error.
 *
 * What is measured: weight and the body's resistance (the scale), waist and neck (a tape measure),
 * and optionally one body-fat figure from a DEXA scan. What is worked out, and from what:
 *  - fat-free mass: Sun and others, Am J Clin Nutr 2003, from height squared over resistance, weight
 *    and resistance. Body fat is the rest of the weight.
 *  - skeletal muscle: Janssen and others, J Appl Physiol 2000, from height squared over resistance,
 *    sex and age.
 *  - body water: 73% of fat-free mass, the long-standing hydration constant.
 *  - bone: about 5% of fat-free mass, a rule of thumb, shown as approximate.
 *  - resting energy: Katch and McArdle, from fat-free mass.
 *  - body fat from the tape: the US Navy circumference formula (Hodgdon and Beckett, 1984).
 *  - fat round the middle: waist divided by height, the accepted stand-in for fat round the organs,
 *    which no bathroom scale can measure.
 *
 * Both body-fat formulas were built on hand-to-foot or tape measurements of other people, so each
 * can sit a few points off for one person. The steady part is the change over time, which is why
 * weigh-ins are compared like with like (see [Condition]) and shown as a trend. A DEXA figure, if
 * one is ever entered, moves the scale's body fat to agree with it.
 *
 * Verified on the scale (2026-12-25): the weight matches the display, and the resistance drops to
 * zero in slippers, so it is a real measurement of the body.
 */
object ScaleBody {
    /** Resistances outside this range are not a foot-to-foot reading of a person; nothing is worked out from them. */
    const val MIN_RESISTANCE = 200
    const val MAX_RESISTANCE = 1200

    const val WATER_SHARE = 0.73
    const val BONE_SHARE = 0.05

    data class Profile(val heightCm: Double, val sex: String, val age: Int? = null)

    data class Estimate(
        val bodyFatPct: Double,
        val fatFreeKg: Double,
        val fatKg: Double,
        val waterKg: Double,
        val waterPct: Double,
        val boneKg: Double,
        /** Null when the profile has no age, which the formula needs. */
        val skeletalMuscleKg: Double?,
        val restingKcal: Double,
        val bmi: Double,
        /** What the formula gave before any DEXA figure was applied. */
        val formulaBodyFatPct: Double,
    )

    fun usable(w: ScaleProtocol.WeighIn): Boolean = w.resistanceA in MIN_RESISTANCE..MAX_RESISTANCE

    /** Fat-free mass in kg. Anyone not recorded as male or female gets the mean of the two. */
    fun fatFreeKg(weightKg: Double, heightCm: Double, resistance: Int, sex: String): Double {
        val index = heightCm * heightCm / resistance
        val male = -10.68 + 0.65 * index + 0.26 * weightKg + 0.02 * resistance
        val female = -9.53 + 0.69 * index + 0.17 * weightKg + 0.02 * resistance
        return when (sex) {
            "male" -> male
            "female" -> female
            else -> (male + female) / 2
        }
    }

    /** Skeletal muscle in kg. The formula's sex term is 1 for a man and 0 for a woman; anyone else gets one half. */
    fun skeletalMuscleKg(heightCm: Double, resistance: Int, sex: String, age: Int): Double {
        val term = when (sex) { "male" -> 1.0; "female" -> 0.0; else -> 0.5 }
        return 0.401 * heightCm * heightCm / resistance + 3.825 * term - 0.071 * age + 5.102
    }

    fun formulaBodyFatPct(w: ScaleProtocol.WeighIn, profile: Profile): Double? {
        if (!usable(w) || w.weightKg <= 0 || profile.heightCm <= 0) return null
        return (1 - fatFreeKg(w.weightKg, profile.heightCm, w.resistanceA, profile.sex) / w.weightKg) * 100
    }

    /** [offset] is the DEXA correction in percentage points of body fat, or null when no scan has been entered. */
    fun estimate(w: ScaleProtocol.WeighIn, profile: Profile, offset: Double? = null): Estimate? {
        val formula = formulaBodyFatPct(w, profile) ?: return null
        val fat = (formula + (offset ?: 0.0)).coerceIn(3.0, 60.0)
        val fatFree = w.weightKg * (1 - fat / 100)
        val metres = profile.heightCm / 100
        return Estimate(
            bodyFatPct = fat,
            fatFreeKg = fatFree,
            fatKg = w.weightKg - fatFree,
            waterKg = fatFree * WATER_SHARE,
            waterPct = fatFree * WATER_SHARE / w.weightKg * 100,
            boneKg = fatFree * BONE_SHARE,
            skeletalMuscleKg = profile.age?.let { skeletalMuscleKg(profile.heightCm, w.resistanceA, profile.sex, it) },
            restingKcal = 370 + 21.6 * fatFree,
            bmi = w.weightKg / (metres * metres),
            formulaBodyFatPct = formula,
        )
    }

    // ── The tape measure ──

    /** One set of tape measurements in centimetres. The hip is only used by the formula for women. */
    data class Tape(val atMs: Long, val waistCm: Double, val neckCm: Double, val hipCm: Double? = null)

    /** Body fat by the US Navy circumference formula, or null when a measurement it needs is missing or impossible. */
    fun navyBodyFatPct(tape: Tape, profile: Profile): Double? {
        if (profile.heightCm <= 0) return null
        val value = when (profile.sex) {
            "female" -> {
                val hip = tape.hipCm ?: return null
                val girth = tape.waistCm + hip - tape.neckCm
                if (girth <= 0) return null
                495 / (1.29579 - 0.35004 * log10(girth) + 0.22100 * log10(profile.heightCm)) - 450
            }
            else -> {
                val girth = tape.waistCm - tape.neckCm
                if (girth <= 0) return null
                495 / (1.0324 - 0.19077 * log10(girth) + 0.15456 * log10(profile.heightCm)) - 450
            }
        }
        return value.takeIf { it in 2.0..65.0 }
    }

    fun waistToHeight(tape: Tape, profile: Profile): Double? = if (profile.heightCm > 0) tape.waistCm / profile.heightCm else null

    /** The usual reading of waist divided by height: under a half is the aim. */
    enum class WaistBand(val label: String) {
        LOW("below the usual range"),
        HEALTHY("in the healthy range"),
        RAISED("above a half: more fat round the middle than is healthy"),
        HIGH("well above a half: a lot of fat round the middle"),
    }

    fun waistBand(ratio: Double): WaistBand = when {
        ratio < 0.4 -> WaistBand.LOW
        ratio < 0.5 -> WaistBand.HEALTHY
        ratio < 0.6 -> WaistBand.RAISED
        else -> WaistBand.HIGH
    }

    // ── A DEXA scan, if there ever is one ──

    data class Scan(val atMs: Long, val bodyFatPct: Double)

    /** How long either side of a scan a weigh-in still counts as the same body. */
    const val SCAN_DAYS = 14L

    /**
     * Percentage points to add to the scale's body fat so that it agrees with the scan: the scan's
     * figure less the formula's for the weigh-in nearest the scan, within [SCAN_DAYS] days. Null when
     * there is no scan or no weigh-in near enough to compare it with.
     */
    fun scanOffset(scan: Scan?, direct: List<ScaleProtocol.WeighIn>, profile: Profile): Double? {
        scan ?: return null
        val near = direct.filter { usable(it) && abs(it.atMs - scan.atMs) <= SCAN_DAYS * DAY_MS }.minByOrNull { abs(it.atMs - scan.atMs) } ?: return null
        return formulaBodyFatPct(near, profile)?.let { scan.bodyFatPct - it }
    }

    /** What the scale's body fat is being kept in line with. */
    enum class Anchor { NONE, TAPE, SCAN }

    data class Correction(val anchor: Anchor, val offset: Double?)

    /**
     * The correction applied to the scale's body fat. The scale's formula was built on hand-to-foot
     * measurements, and on a foot-to-foot scale it can sit a few points off for one person, always in
     * the same direction. So where there is something better to hold it against, it is moved to agree:
     * a DEXA scan if one has been entered, otherwise the latest tape measurement (the Navy formula).
     * The correction is fixed on the weigh-in nearest that measurement; from then on body fat still
     * moves with the scale's reading day by day, and the screen shows one body-fat figure, not two.
     */
    fun correction(scan: Scan?, tape: Tape?, direct: List<ScaleProtocol.WeighIn>, profile: Profile): Correction {
        scanOffset(scan, direct, profile)?.let { return Correction(Anchor.SCAN, it) }
        if (tape != null) {
            val navy = navyBodyFatPct(tape, profile)
            val near = direct.filter { usable(it) }.minByOrNull { abs(it.atMs - tape.atMs) }
            val formula = near?.let { formulaBodyFatPct(it, profile) }
            if (navy != null && formula != null) return Correction(Anchor.TAPE, navy - formula)
        }
        return Correction(Anchor.NONE, null)
    }

    // ── Like with like ──

    /** The circumstances of a weigh-in that move the reading: resistance shifts with the time of day and with exercise. */
    enum class Condition(val label: String) {
        MORNING_AFTER_EXERCISE("morning, after exercise"),
        MORNING("morning"),
        AFTER_EXERCISE("after exercise"),
        OTHER("later in the day"),
    }

    const val MORNING_ENDS_HOUR = 11
    const val AFTER_EXERCISE_MINUTES = 180L

    /** [workoutEndsMs] are the times workouts finished, from the strap's own record. */
    fun condition(atMs: Long, zone: ZoneId, workoutEndsMs: List<Long>): Condition {
        val morning = Instant.ofEpochMilli(atMs).atZone(zone).hour < MORNING_ENDS_HOUR
        val exercised = workoutEndsMs.any { it <= atMs && atMs - it <= AFTER_EXERCISE_MINUTES * 60_000L }
        return when {
            morning && exercised -> Condition.MORNING_AFTER_EXERCISE
            morning -> Condition.MORNING
            exercised -> Condition.AFTER_EXERCISE
            else -> Condition.OTHER
        }
    }

    /** The middle of the recent like-for-like weigh-ins, and how it has moved against the weeks before. */
    data class Trend(
        val condition: Condition,
        /** How many weigh-ins the current figures are the middle of. */
        val count: Int,
        val weightKg: Double,
        val bodyFatPct: Double?,
        /** Change against the middle of the like-for-like weigh-ins three to seven weeks earlier; null without any. */
        val weightChangeKg: Double?,
        val bodyFatChange: Double?,
    )

    const val TREND_DAYS = 14L
    const val EARLIER_FROM_DAYS = 21L
    const val EARLIER_TO_DAYS = 49L

    /**
     * The trend among weigh-ins taken in the user's most usual circumstances, so that a reading after
     * a run is never set against one from an evening. Null with no weigh-ins.
     */
    fun trend(direct: List<ScaleProtocol.WeighIn>, profile: Profile, offset: Double?, nowMs: Long, conditionOf: (ScaleProtocol.WeighIn) -> Condition): Trend? {
        if (direct.isEmpty()) return null
        val tagged = direct.map { it to conditionOf(it) }
        // The most common circumstances; a tie goes to whichever was used most recently.
        val usual = tagged.groupBy { it.second }.maxWithOrNull(compareBy({ it.value.size }, { e -> e.value.maxOf { it.first.atMs } }))!!.key
        val like = tagged.filter { it.second == usual }.map { it.first }
        val recent = like.filter { nowMs - it.atMs <= TREND_DAYS * DAY_MS }.ifEmpty { listOf(like.maxBy { it.atMs }) }
        val earlier = like.filter { nowMs - it.atMs in EARLIER_FROM_DAYS * DAY_MS..EARLIER_TO_DAYS * DAY_MS }
        fun fats(list: List<ScaleProtocol.WeighIn>) = list.mapNotNull { estimate(it, profile, offset)?.bodyFatPct }
        val weight = median(recent.map { it.weightKg })!!
        val fat = median(fats(recent))
        val weightBefore = median(earlier.map { it.weightKg })
        val fatBefore = median(fats(earlier))
        return Trend(usual, recent.size, weight, fat, weightBefore?.let { weight - it }, if (fat != null && fatBefore != null) fat - fatBefore else null)
    }

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private const val DAY_MS = 86_400_000L

    /** The source shown for figures this app worked out from the scale's resistance. */
    const val ESTIMATE_SOURCE = "scale-estimate"

    /**
     * The readings with the scale's own weigh-ins and the figures worked out from them. Where another
     * app reported a body-fat figure for the same weigh-in (within ten minutes), that app's figures
     * stand for it and none are added, so two body-fat figures for one step on the scale never sit
     * side by side.
     */
    fun withDirect(readings: List<BodyReading>, direct: List<ScaleProtocol.WeighIn>, profile: Profile, offset: Double? = null): List<BodyReading> {
        val out = ScaleProtocol.withDirect(readings, direct).toMutableList()
        val theirs = readings.filter { it.kind == BodyKind.BODY_FAT && it.source != ESTIMATE_SOURCE }
        for (w in direct) {
            if (theirs.any { abs(it.atMs - w.atMs) <= ScaleProtocol.SAME_MINUTES * 60_000L }) continue
            val e = estimate(w, profile, offset) ?: continue
            out.add(BodyReading(BodyKind.BODY_FAT, w.atMs, e.bodyFatPct, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.LEAN_MASS, w.atMs, e.fatFreeKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.BODY_WATER, w.atMs, e.waterKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.BONE_MASS, w.atMs, e.boneKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.RESTING_ENERGY, w.atMs, e.restingKcal, ESTIMATE_SOURCE))
        }
        return out
    }

    // ── The body picture ──

    /**
     * One label on the body picture: which side it sits, which row, and the point on the figure its
     * line runs to, as fractions of the picture's width and height (0, 0 is the top left).
     */
    data class Callout(val key: String, val left: Boolean, val row: Int, val x: Double, val y: Double)

    // ── The figure that turns ──
    //
    // The body is drawn from pictures rendered once from a model: one for every 15 degrees round it, in
    // four layers. The camera has no perspective, so a point on the body lands at the same height in
    // every picture and moves only sideways as the figure turns, which is what lets the labels follow it.

    const val TURN_STEPS = 24

    /** The picture's width and height in metres of the model, and the height its top edge is at. */
    const val FIGURE_WIDTH_M = 0.85263
    const val FIGURE_HEIGHT_M = 1.80
    const val FIGURE_TOP_M = 1.76

    enum class BodyLayer(val file: String, val label: String) {
        SKIN("skin", "Skin"), MUSCLE("muscle", "Muscle"), SKELETON("bone", "Skeleton"), ORGANS("organ", "Organs"),
    }

    /** Which of the [TURN_STEPS] pictures shows the figure after turning by [steps] (any size, either way). */
    fun turnStep(steps: Float): Int = Math.floorMod(Math.round(steps), TURN_STEPS)

    /** A point on the model, in metres: [x] toward the figure's left, [y] toward its back, [z] up from the floor. */
    data class BodyPoint(val x: Double, val y: Double, val z: Double)

    private fun turnRadians(step: Int) = step * 2 * Math.PI / TURN_STEPS

    /** Where [p] lands in picture [step], as fractions of the picture's width and height. */
    fun project(p: BodyPoint, step: Int): Pair<Double, Double> {
        val a = turnRadians(step)
        return (0.5 + (p.x * Math.cos(a) + p.y * Math.sin(a)) / FIGURE_WIDTH_M) to ((FIGURE_TOP_M - p.z) / FIGURE_HEIGHT_M)
    }

    /** True when [p] is on the side of the figure that picture [step] shows. */
    fun facing(p: BodyPoint, step: Int): Boolean {
        val a = turnRadians(step)
        return p.x * Math.sin(a) - p.y * Math.cos(a) > 0
    }

    /** A tape held round the body at one height: its middle, and half its width side to side and front to back. */
    data class BodyBand(val centre: BodyPoint, val halfWide: Double, val halfDeep: Double)

    /** Half the width the band shows in picture [step], as a fraction of the picture's width. */
    fun bandHalfWidth(band: BodyBand, step: Int): Double {
        val a = turnRadians(step)
        return Math.hypot(band.halfWide * Math.cos(a), band.halfDeep * Math.sin(a)) / FIGURE_WIDTH_M
    }

    val WAIST_BAND = BodyBand(BodyPoint(0.0, -0.005, 1.06), 0.148, 0.108)
    val NECK_BAND = BodyBand(BodyPoint(0.0, -0.005, 1.475), 0.060, 0.064)
    val HEART_POINT = BodyPoint(0.02, -0.05, 1.30)

    /** Where each label's line ends on the model. Labels on the left of the picture point to the figure's right side. */
    val ANCHORS: Map<String, BodyPoint> = mapOf(
        "neck" to BodyPoint(-0.03, -0.035, 1.475),
        "fat" to BodyPoint(-0.07, -0.095, 1.10),
        "muscle" to BodyPoint(-0.10, -0.075, 1.30),
        "bone" to BodyPoint(-0.08, -0.02, 0.30),
        "water" to BodyPoint(0.06, -0.085, 1.20),
        "waist" to BodyPoint(0.135, -0.005, 1.06),
        "fatFree" to BodyPoint(0.09, -0.075, 0.62),
        "weight" to BodyPoint(0.08, -0.03, 0.10),
    )

    // ── The inside of the torso ──

    /** A box in the torso picture, as fractions of its width and height. */
    data class Box(val left: Double, val right: Double, val top: Double, val bottom: Double) {
        val centreX get() = (left + right) / 2
        val centreY get() = (top + bottom) / 2
    }

    val TORSO_LUNGS = Box(0.202, 0.7951, 0.1236, 0.4903)
    val TORSO_HEART = Box(0.4164, 0.6871, 0.2434, 0.3934)
    val TORSO_GUT = Box(0.2228, 0.7854, 0.5235, 0.9935)
    const val TORSO_ASPECT = 528f / 864f

    /** How far the lungs are through a breath at [nanos] when breathing [perMinute] times a minute: 0 empty, 1 full. */
    fun breath(nanos: Long, perMinute: Double): Double {
        val period = 60e9 / perMinute.coerceIn(4.0, 60.0)
        return 0.5 - 0.5 * Math.cos(2 * Math.PI * ((nanos % period.toLong()) / period))
    }

    const val CALLOUT_ROWS = 4

    val CALLOUTS = listOf(
        Callout("neck", true, 0, 0.47, 0.185),
        Callout("fat", true, 1, 0.44, 0.40),
        Callout("muscle", true, 2, 0.40, 0.60),
        Callout("bone", true, 3, 0.41, 0.80),
        Callout("water", false, 0, 0.64, 0.30),
        Callout("waist", false, 1, 0.60, 0.425),
        Callout("fatFree", false, 2, 0.60, 0.60),
        Callout("weight", false, 3, 0.60, 0.945),
    )

    /** Where the heart sits on the front view, and where the tape goes: fractions of the picture, as above. */
    const val HEART_X = 0.545
    const val HEART_Y = 0.275
    const val WAIST_Y = 0.425
    const val WAIST_LEFT = 0.385
    const val WAIST_RIGHT = 0.615
    const val NECK_Y = 0.185
    const val NECK_LEFT = 0.455
    const val NECK_RIGHT = 0.545

    /** The heart rate the picture's heart beats at, and whether it is the strap's reading at this moment. */
    data class Beat(val bpm: Int, val live: Boolean)

    /**
     * The strap's live reading when it is connected, worn and plausible; otherwise the latest resting
     * rate, marked as not live, so the picture never passes off a remembered figure as a live one.
     */
    fun beat(liveBpm: Int?, bonded: Boolean, worn: Boolean, restingBpm: Int?): Beat? = when {
        liveBpm != null && bonded && worn && liveBpm in 30..230 -> Beat(liveBpm, true)
        restingBpm != null && restingBpm in 30..120 -> Beat(restingBpm, false)
        else -> null
    }

    /** How far through the current beat the heart is, 0 to 1, [elapsedNanos] after it started beating at [bpm]. */
    fun beatPhase(elapsedNanos: Long, bpm: Int): Double {
        val beatNanos = 60_000_000_000.0 / bpm.coerceIn(30, 230)
        return (elapsedNanos % beatNanos) / beatNanos
    }

    /** The rendered heart's beat: [HEART_FRAMES] pictures of one beat, laid out in a sheet [HEART_COLUMNS] across. */
    const val HEART_FRAMES = 24
    const val HEART_COLUMNS = 6
    const val HEART_FRAME_WIDTH = 360
    const val HEART_FRAME_HEIGHT = 420

    /** Which picture of the beat to show at [phase] (0 to 1). The squeeze starts at the first, as [beatScale]'s does. */
    fun heartFrame(phase: Double): Int = (phase.coerceIn(0.0, 1.0) * HEART_FRAMES).toInt().coerceAtMost(HEART_FRAMES - 1)

    /** The time between beats at [bpm], in milliseconds. */
    fun beatMillis(bpm: Int): Int = (60_000.0 / bpm.coerceIn(30, 230)).let { Math.round(it).toInt() }

    /**
     * The heart's size through one beat, 1 at rest: a strong squeeze at the start and a smaller one
     * close behind, the two sounds of a heartbeat, then still until the next.
     */
    fun beatScale(phase: Double): Double {
        fun bump(at: Double, width: Double): Double {
            // The distance round the beat, so the squeeze at the very start also shows just before it.
            val d = minOf(kotlin.math.abs(phase - at), 1 - kotlin.math.abs(phase - at))
            return kotlin.math.exp(-(d / width) * (d / width))
        }
        return 1.0 + 0.20 * bump(0.0, 0.07) + 0.10 * bump(0.22, 0.06)
    }
}
