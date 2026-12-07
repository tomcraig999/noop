package com.noop.personal

/** One measure set against published figures: the wearer's own value and what it is compared with. */
data class NormRow(val title: String, val yours: String, val lines: List<String>, val source: String)

/**
 * Published reference figures the wearer's own averages are set against. Only numbers printed in the
 * text of their source are held here. Each source's chart-only breakdowns, and one study appendix that
 * could not be read at its origin, are deliberately absent; where there is no printed figure for the
 * wearer's age, the card says so.
 *
 * Only raw measurements are compared. Recovery, the Sleep score and Effort are this app's own formulas,
 * so another product's averages for them would not be like for like.
 */
object Norms {
    const val WHOOP_AVERAGES = "WHOOP, \"Member averages for recovery, strain and sleep\" (whoop.com/thelocker)"
    const val WHOOP_HRV = "WHOOP, \"What is a good HRV?\" (whoop.com/thelocker)"
    const val SCRIPPS = "Quer et al., PLOS ONE 2020: 92,457 US adults wearing wrist trackers"

    /** Nights behind an average before it is compared with anything. */
    const val MIN_NIGHTS = 7

    // WHOOP member averages, overnight HRV in ms, as printed: all members by age, and by sex across all ages.
    private val HRV_BY_AGE: List<Pair<Int, Double>> = listOf(25 to 78.0, 35 to 60.0, 45 to 48.0, 55 to 44.0)
    const val HRV_MEN = 65
    const val HRV_WOMEN = 62

    /** The two age bands WHOOP prints a "middle 50%" range for. */
    private data class Band(val ages: IntRange, val low: Int, val high: Int)
    private val HRV_BANDS = listOf(Band(20..25, 55, 105), Band(60..65, 25, 45))

    // Resting heart rate, bpm.
    const val RHR_WHOOP_MEN = 55.2
    const val RHR_WHOOP_WOMEN = 58.8
    const val RHR_STUDY_MEAN = 65.5
    private val RHR_STUDY_MEN = 50..80
    private val RHR_STUDY_WOMEN = 53..82

    /** WHOOP members' average time asleep per night, minutes (7:11). */
    const val SLEEP_WHOOP_MINUTES = 431
    private val RESP_WHOOP = 13.0..18.0

    /**
     * WHOOP's member average HRV for [age]: the printed figure at 25, 35, 45 and 55, and a straight
     * line between neighbours for the ages in between. null outside 25 to 55, where nothing is printed.
     */
    fun whoopHrvForAge(age: Int): Double? {
        if (age < HRV_BY_AGE.first().first || age > HRV_BY_AGE.last().first) return null
        val upper = HRV_BY_AGE.first { it.first >= age }
        val lower = HRV_BY_AGE.last { it.first <= age }
        if (upper.first == lower.first) return lower.second
        val t = (age - lower.first).toDouble() / (upper.first - lower.first)
        return lower.second + (upper.second - lower.second) * t
    }

    /** The mean of [values] once there are [MIN_NIGHTS] of them, else null. */
    fun average(values: List<Double>): Double? = if (values.size >= MIN_NIGHTS) values.average() else null

    private fun isMale(sex: String) = sex.equals("male", ignoreCase = true)
    private fun isFemale(sex: String) = sex.equals("female", ignoreCase = true)

    private fun gap(yours: Double, reference: Double, unit: String): String {
        val d = Math.round(yours - reference).toInt()
        return when {
            d > 0 -> "$d $unit above"
            d < 0 -> "${-d} $unit below"
            else -> "level with"
        }
    }

    fun hrv(yours: Double?, age: Int, sex: String): NormRow {
        if (yours == null) return NormRow("HRV", "–", listOf("Needs $MIN_NIGHTS nights of HRV in the last 30 days."), WHOOP_HRV)
        val lines = ArrayList<String>()
        val forAge = whoopHrvForAge(age)
        val band = HRV_BANDS.firstOrNull { age in it.ages }
        when {
            forAge != null -> {
                val exact = HRV_BY_AGE.any { it.first == age }
                lines.add(
                    "WHOOP members aged $age average ${if (exact) "" else "about "}${Math.round(forAge)} ms. " +
                        "You are ${gap(yours, forAge, "ms")} that.",
                )
            }
            band == null -> lines.add("WHOOP prints no HRV figure for age $age.")
        }
        if (band != null) {
            val where = when {
                yours < band.low -> "below"
                yours > band.high -> "above"
                else -> "inside"
            }
            lines.add("The middle half of members aged ${band.ages.first} to ${band.ages.last} sit between ${band.low} and ${band.high} ms. You are $where that range.")
        }
        when {
            isMale(sex) -> lines.add("Across all ages, men on WHOOP average $HRV_MEN ms.")
            isFemale(sex) -> lines.add("Across all ages, women on WHOOP average $HRV_WOMEN ms.")
        }
        return NormRow("HRV", "${Math.round(yours)} ms", lines, WHOOP_HRV)
    }

    fun restingHr(yours: Double?, sex: String): NormRow {
        val source = "$WHOOP_AVERAGES; $SCRIPPS"
        if (yours == null) return NormRow("Resting heart rate", "–", listOf("Needs $MIN_NIGHTS nights in the last 30 days."), source)
        val lines = ArrayList<String>()
        when {
            isMale(sex) -> lines.add("Men on WHOOP average $RHR_WHOOP_MEN bpm. You are ${gap(yours, RHR_WHOOP_MEN, "bpm")} that.")
            isFemale(sex) -> lines.add("Women on WHOOP average $RHR_WHOOP_WOMEN bpm. You are ${gap(yours, RHR_WHOOP_WOMEN, "bpm")} that.")
        }
        lines.add("In a study of 92,457 US adults wearing wrist trackers the average was $RHR_STUDY_MEAN bpm. You are ${gap(yours, RHR_STUDY_MEAN, "bpm")} that.")
        val range = when {
            isMale(sex) -> RHR_STUDY_MEN to "men"
            isFemale(sex) -> RHR_STUDY_WOMEN to "women"
            else -> null
        }
        if (range != null) {
            val r = range.first
            val where = when {
                yours < r.first -> "below"
                yours > r.last -> "above"
                else -> "inside"
            }
            lines.add("95% of ${range.second} in that study were between ${r.first} and ${r.last} bpm. You are $where that range.")
        }
        return NormRow("Resting heart rate", "${Math.round(yours)} bpm", lines, source)
    }

    fun sleep(yoursMinutes: Double?): NormRow {
        if (yoursMinutes == null) return NormRow("Time asleep", "–", listOf("Needs $MIN_NIGHTS nights in the last 30 days."), WHOOP_AVERAGES)
        val diff = Math.round(yoursMinutes - SLEEP_WHOOP_MINUTES).toInt()
        val versus = when {
            diff > 0 -> "${MealInsights.gapText(diff)} more than"
            diff < 0 -> "${MealInsights.gapText(-diff)} less than"
            else -> "the same as"
        }
        return NormRow(
            "Time asleep",
            MealInsights.gapText(Math.round(yoursMinutes).toInt()),
            listOf("WHOOP members average ${MealInsights.gapText(SLEEP_WHOOP_MINUTES)} asleep a night. You sleep $versus that."),
            WHOOP_AVERAGES,
        )
    }

    /** null when the strap has not reported breathing rate on enough nights. */
    fun breathing(yours: Double?): NormRow? {
        if (yours == null) return null
        val where = when {
            yours < RESP_WHOOP.start -> "below"
            yours > RESP_WHOOP.endInclusive -> "above"
            else -> "inside"
        }
        return NormRow(
            "Breathing rate asleep",
            String.format(java.util.Locale.US, "%.1f a minute", yours),
            listOf("Most WHOOP members are between 13 and 18 breaths a minute. You are $where that range."),
            WHOOP_AVERAGES,
        )
    }
}
