package com.noop.personal

import kotlin.math.abs

/**
 * Body composition worked out from a weigh-in read straight from the scale: its weight, its
 * resistance, and the height and sex in the profile.
 *
 * The scale measures two things only, weight and the resistance of the body to a small current.
 * The maker's app turns those into body fat with formulas it does not publish. This uses a
 * published one instead (Sun and others, American Journal of Clinical Nutrition, 2003), which gives
 * fat-free mass from height squared over resistance, weight and resistance. That formula was built
 * on hand-to-foot measurements and this scale measures foot to foot, so its answer is an estimate
 * that can sit a little off. Where the same weigh-in was also taken in the Renpho app, the gap
 * between the two is learnt and applied: see [pairs] and [offset].
 *
 * Verified on the scale (2026-12-25): the weight matches the display, and the resistance drops to
 * zero in slippers, so it is a real measurement of the body and not a filler value.
 */
object ScaleBody {
    /** Resistances outside this range are not a foot-to-foot reading of a person; nothing is worked out from them. */
    const val MIN_RESISTANCE = 200
    const val MAX_RESISTANCE = 1200

    /** Share of fat-free mass that is water. The standard figure is 0.73; the Renpho app's own readings work out at 0.722. */
    const val WATER_SHARE = 0.722

    /**
     * How the Renpho app splits fat-free mass and body fat into its other figures. These are the
     * ratios in two of the user's own Renpho readings (athlete mode, 2026-12-25 and 26), which agreed
     * with each other to three figures: bone 4.95 and 4.97% of fat-free mass, skeletal muscle 64.55 and
     * 64.58%, fat under the skin 88.1 and 88.2% of body fat. Muscle mass is fat-free mass less bone,
     * and protein is what is left of the body after fat, water and bone; both matched exactly.
     */
    const val BONE_SHARE = 0.0496
    const val SKELETAL_MUSCLE_SHARE = 0.6457
    const val SUBCUTANEOUS_SHARE = 0.8815

    /** How close in time a Renpho reading must be to count as the same weigh-in. */
    const val PAIR_MINUTES = 30L
    const val PAIR_KG = 0.4

    /** At most this many of the latest pairs set the tuning, so it follows the body as it changes. */
    const val PAIRS_USED = 10

    data class Profile(val heightCm: Double, val sex: String)

    data class Estimate(
        val bodyFatPct: Double,
        val fatFreeKg: Double,
        val fatKg: Double,
        val waterKg: Double,
        val restingKcal: Double,
        val bmi: Double,
        /** What the formula gave before any tuning. */
        val untunedBodyFatPct: Double,
        val boneKg: Double,
        /** Fat-free mass less bone, as the Renpho app counts muscle. */
        val muscleKg: Double,
        val skeletalMusclePct: Double,
        val subcutaneousFatPct: Double,
        val waterPct: Double,
        val proteinPct: Double,
    )

    /** A weigh-in taken here and in the Renpho app within minutes of each other. */
    data class Pair(val weighIn: ScaleProtocol.WeighIn, val renphoBodyFatPct: Double)

    fun usable(w: ScaleProtocol.WeighIn): Boolean = w.resistanceA in MIN_RESISTANCE..MAX_RESISTANCE

    /** Fat-free mass in kg by the published formula. Anyone not recorded as male or female gets the mean of the two. */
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

    fun untunedBodyFatPct(w: ScaleProtocol.WeighIn, profile: Profile): Double? {
        if (!usable(w) || w.weightKg <= 0 || profile.heightCm <= 0) return null
        return (1 - fatFreeKg(w.weightKg, profile.heightCm, w.resistanceA, profile.sex) / w.weightKg) * 100
    }

    /**
     * Weigh-ins that the Renpho app also took: for each one read here with a usable resistance, the
     * nearest body-fat reading from another app within [PAIR_MINUTES], provided that app's weight at
     * that moment agrees to within [PAIR_KG]. Estimates this app worked out itself never count.
     * [typed] holds Renpho body-fat figures the user entered by hand, keyed by the weigh-in's time.
     */
    fun pairs(direct: List<ScaleProtocol.WeighIn>, readings: List<BodyReading>, typed: Map<Long, Double> = emptyMap()): List<Pair> {
        val theirs = readings.filter { it.source != ScaleProtocol.DIRECT_SOURCE && it.source != ESTIMATE_SOURCE }
        val fats = theirs.filter { it.kind == BodyKind.BODY_FAT }
        val weights = theirs.filter { it.kind == BodyKind.WEIGHT }
        return direct.filter { usable(it) }.mapNotNull { w ->
            // A figure the user typed in for this weigh-in stands in for one read from the other app.
            typed[w.atMs]?.let { return@mapNotNull Pair(w, it) }
            val fat = fats.filter { abs(it.atMs - w.atMs) <= PAIR_MINUTES * 60_000L }.minByOrNull { abs(it.atMs - w.atMs) } ?: return@mapNotNull null
            val weight = weights.filter { abs(it.atMs - fat.atMs) <= 60_000L }.minByOrNull { abs(it.atMs - fat.atMs) }
            if (weight != null && abs(weight.value - w.weightKg) > PAIR_KG) return@mapNotNull null
            Pair(w, fat.value)
        }
    }

    /** Percentage points to add to the formula's body fat so it agrees with the Renpho app, or null with no pairs. */
    fun offset(pairs: List<Pair>, profile: Profile): Double? {
        val gaps = pairs.sortedBy { it.weighIn.atMs }.takeLast(PAIRS_USED).mapNotNull { p -> untunedBodyFatPct(p.weighIn, profile)?.let { p.renphoBodyFatPct - it } }
        return if (gaps.isEmpty()) null else gaps.average()
    }

    fun estimate(w: ScaleProtocol.WeighIn, profile: Profile, offset: Double?): Estimate? {
        val untuned = untunedBodyFatPct(w, profile) ?: return null
        val fat = (untuned + (offset ?: 0.0)).coerceIn(3.0, 60.0)
        val fatFree = w.weightKg * (1 - fat / 100)
        val metres = profile.heightCm / 100
        return Estimate(
            bodyFatPct = fat,
            fatFreeKg = fatFree,
            fatKg = w.weightKg - fatFree,
            waterKg = fatFree * WATER_SHARE,
            // Katch and McArdle: resting energy from fat-free mass.
            restingKcal = 370 + 21.6 * fatFree,
            bmi = w.weightKg / (metres * metres),
            untunedBodyFatPct = untuned,
            boneKg = fatFree * BONE_SHARE,
            muscleKg = fatFree * (1 - BONE_SHARE),
            skeletalMusclePct = fatFree * SKELETAL_MUSCLE_SHARE / w.weightKg * 100,
            subcutaneousFatPct = fat * SUBCUTANEOUS_SHARE,
            waterPct = fatFree * WATER_SHARE / w.weightKg * 100,
            proteinPct = 100 - fat - fatFree * (WATER_SHARE + BONE_SHARE) / w.weightKg * 100,
        )
    }

    /** The source shown for figures this app worked out from the scale's resistance. */
    const val ESTIMATE_SOURCE = "scale-estimate"

    /**
     * The readings with the scale's own weigh-ins and the figures worked out from them. A weigh-in
     * the Renpho app also took keeps Renpho's body figures and gains none of these, so two body-fat
     * figures for one step on the scale never sit side by side. [rememberedOffset] is the tuning last
     * worked out, used when the other app's readings cannot be read this time, so the figure shown
     * here and the one in the export are the same figure.
     */
    fun withDirect(
        readings: List<BodyReading>,
        direct: List<ScaleProtocol.WeighIn>,
        profile: Profile,
        rememberedOffset: Double? = null,
        typed: Map<Long, Double> = emptyMap(),
    ): List<BodyReading> {
        val out = ScaleProtocol.withDirect(readings, direct).toMutableList()
        val paired = pairs(direct, readings)
        val tuning = offset(pairs(direct, readings, typed), profile) ?: rememberedOffset
        val pairedTimes = paired.map { it.weighIn.atMs }.toSet()
        for (w in direct) {
            if (w.atMs in pairedTimes) continue
            val e = estimate(w, profile, tuning) ?: continue
            out.add(BodyReading(BodyKind.BODY_FAT, w.atMs, e.bodyFatPct, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.LEAN_MASS, w.atMs, e.fatFreeKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.BODY_WATER, w.atMs, e.waterKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.BONE_MASS, w.atMs, e.boneKg, ESTIMATE_SOURCE))
            out.add(BodyReading(BodyKind.RESTING_ENERGY, w.atMs, e.restingKcal, ESTIMATE_SOURCE))
        }
        return out
    }
}
