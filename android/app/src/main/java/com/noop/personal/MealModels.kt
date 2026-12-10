package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A meal the wearer said they ate, at the moment they ate it. One per meal per day. */
data class MealEvent(val at: Long, val meal: Meal) // at: epoch seconds

/** One minute of heart rate: the minute's start (epoch seconds) and its mean bpm. */
data class HrMinute(val ts: Long, val bpm: Double)

/** How heart rate behaved in the two hours after one meal. */
data class MealResponse(
    val event: MealEvent,
    /** Median heart rate over the half hour before eating. */
    val baseline: Double,
    /** Mean heart rate after eating, minus [baseline], with the minutes of any movement left out. */
    val rise: Double,
    /** Whether any movement was logged within the two hours after eating. */
    val moved: Boolean,
)

/** The average rise after meals that were followed by movement, against those that were not. */
data class MealComparison(val movedCount: Int, val movedRise: Double?, val stillCount: Int, val stillRise: Double?) {
    /** True once both kinds have enough meals behind them for the two averages to be worth showing. */
    val ready: Boolean get() = movedCount >= MealInsights.MIN_GROUP && stillCount >= MealInsights.MIN_GROUP
}

/** What a night looked like, as far as the meal analysis reads it. Any part may be missing. */
data class NightMetric(
    val hrv: Double?,
    val restingHr: Double?,
    val sleepMinutes: Double?,
    val efficiency: Double?,
    val recovery: Double? = null,
)

/** One evening's last meal joined to the night that followed. */
data class MealNight(
    /** The day the meal was eaten. The night's figures are stored under the following day. */
    val day: String,
    val lastMealAt: Long,
    /** Minutes from the last meal to falling asleep; null when that night's sleep start is unknown. */
    val gapMinutes: Int?,
    val night: NightMetric,
)

/** The mean of one figure across the earlier-eating and later-eating nights, with how many nights each rests on. */
data class NightSplitRow(val label: String, val unit: String, val early: Double?, val earlyCount: Int, val late: Double?, val lateCount: Int) {
    val ready: Boolean get() = earlyCount >= MealInsights.MIN_GROUP && lateCount >= MealInsights.MIN_GROUP
}

/** Nights divided by how long before sleep the last meal ended. */
data class NightSplit(
    /** The dividing gap, minutes: [MealInsights.DEFAULT_GAP_MINUTES], or the wearer's own median when that leaves a side too thin. */
    val thresholdMinutes: Int,
    val usesMedian: Boolean,
    val earlyNights: Int,
    val lateNights: Int,
    val rows: List<NightSplitRow>,
)

/**
 * The arithmetic behind the Meals screen. Everything here describes what happened on the wearer's own
 * logged days. It is observation, not an experiment: a late dinner often comes with a late night, a
 * drink or a hard day, and none of that is separated out. The screen says so.
 */
object MealInsights {

    const val BASELINE_MINUTES = 30
    const val AFTER_MINUTES = 120
    /** Fewest baseline minutes with a reading before a meal is scored. */
    const val MIN_BASELINE_READINGS = 10
    /** Fewest minutes with a reading after the meal, once movement is taken out. */
    const val MIN_AFTER_READINGS = 45
    /** Fewest meals (or nights) on each side before an average is shown against the other. */
    const val MIN_GROUP = 5
    /**
     * A meal before this minute of the day is not treated as the day's last unless it was logged as
     * dinner. 14:00 sits between the default lunch and dinner times, so it is also where a one-tap
     * meal stops being called lunch.
     */
    const val LAST_MEAL_EARLIEST_MINUTE = 14 * 60
    const val DEFAULT_GAP_MINUTES = 180
    /** Reps carry no duration, so a burst of them is taken to last this long. */
    private const val REPS_SECONDS = 180L
    /** Heart rate is still settling for a while after a burst; these minutes are left out as well. */
    private const val SETTLE_SECONDS = 600L
    private const val LEAD_SECONDS = 120L

    fun dayKey(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(at).atZone(zone).toLocalDate().toString()

    /** The stretch of time a logged burst occupied, widened by a short lead-in and the settling time. */
    fun moveWindow(entry: MoveEntry): LongRange {
        val seconds = if (entry.unit == MoveUnit.MINUTES) entry.amount.coerceAtLeast(1) * 60L else REPS_SECONDS
        return (entry.at - seconds - LEAD_SECONDS)..(entry.at + SETTLE_SECONDS)
    }

    /** The bursts logged within the two hours after [mealAt]. */
    fun movesAfter(mealAt: Long, entries: List<MoveEntry>): List<MoveEntry> =
        entries.filter { it.at in mealAt..(mealAt + AFTER_MINUTES * 60L) }

    /**
     * Scores one meal, or returns null when the strap did not record enough around it. The baseline is
     * the median of the half hour before eating. The rise is the mean of the two hours after, less that
     * baseline, leaving out the minutes spent moving and settling: exercise raises heart rate by itself,
     * and counting it would make a walk look worse than sitting still.
     */
    fun response(event: MealEvent, minutes: List<HrMinute>, entries: List<MoveEntry>): MealResponse? {
        val at = event.at
        val before = minutes.filter { it.ts >= at - BASELINE_MINUTES * 60L && it.ts < at }.map { it.bpm }
        if (before.size < MIN_BASELINE_READINGS) return null
        val moves = movesAfter(at, entries)
        val windows = moves.map { moveWindow(it) }
        val after = minutes
            .filter { it.ts >= at && it.ts < at + AFTER_MINUTES * 60L }
            .filterNot { m -> windows.any { m.ts in it } }
            .map { it.bpm }
        if (after.size < MIN_AFTER_READINGS) return null
        val baseline = median(before)
        return MealResponse(event, baseline, after.average() - baseline, moved = moves.isNotEmpty())
    }

    fun compare(responses: List<MealResponse>): MealComparison {
        val moved = responses.filter { it.moved }.map { it.rise }
        val still = responses.filterNot { it.moved }.map { it.rise }
        return MealComparison(moved.size, moved.takeIf { it.isNotEmpty() }?.average(), still.size, still.takeIf { it.isNotEmpty() }?.average())
    }

    fun minuteOfDay(at: Long, zone: ZoneId = ZoneId.systemDefault()): Int =
        Instant.ofEpochSecond(at).atZone(zone).toLocalTime().toSecondOfDay() / 60

    /**
     * The latest meal logged on [day], provided it was logged as dinner or eaten from
     * [LAST_MEAL_EARLIEST_MINUTE] on. A day with only a breakfast and a lunch has no last meal here:
     * the wearer may simply not have logged the final one, and guessing would file a lunch as it.
     */
    fun lastMeal(events: List<MealEvent>, day: String, zone: ZoneId = ZoneId.systemDefault()): MealEvent? =
        events.filter { dayKey(it.at, zone) == day }
            .filter { it.meal == Meal.DINNER || minuteOfDay(it.at, zone) >= LAST_MEAL_EARLIEST_MINUTE }
            .maxByOrNull { it.at }

    /**
     * Joins each day's last meal to the night after it. A night's figures are stored under the day it
     * ends on, so the meal eaten on a day is read against the following day's row. [sleepStartByDay]
     * maps that following day to the moment sleep began. Days with no stored night are left out.
     */
    fun nights(
        events: List<MealEvent>,
        nightByDay: Map<String, NightMetric>,
        sleepStartByDay: Map<String, Long>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<MealNight> =
        events.map { dayKey(it.at, zone) }.distinct().sorted().mapNotNull { day ->
            val meal = lastMeal(events, day, zone) ?: return@mapNotNull null
            val next = runCatching { LocalDate.parse(day).plusDays(1).toString() }.getOrNull() ?: return@mapNotNull null
            val night = nightByDay[next] ?: return@mapNotNull null
            val gap = sleepStartByDay[next]?.let { ((it - meal.at) / 60L).toInt() }?.takeIf { it in 0..(12 * 60) }
            MealNight(day, meal.at, gap, night)
        }

    /**
     * Divides nights into those where eating finished at least [DEFAULT_GAP_MINUTES] before sleep and
     * those where it did not. When that leaves either side with fewer than [MIN_GROUP] nights, the
     * wearer's own median gap is used as the divide instead. null when no night has a known gap.
     */
    fun split(nights: List<MealNight>): NightSplit? {
        val known = nights.filter { it.gapMinutes != null }
        if (known.isEmpty()) return null
        fun sides(threshold: Int) = known.partition { it.gapMinutes!! >= threshold }
        var threshold = DEFAULT_GAP_MINUTES
        var usesMedian = false
        var (early, late) = sides(threshold)
        if (early.size < MIN_GROUP || late.size < MIN_GROUP) {
            val med = median(known.map { it.gapMinutes!!.toDouble() }).toInt()
            val (e, l) = sides(med)
            if (minOf(e.size, l.size) > minOf(early.size, late.size)) {
                threshold = med
                usesMedian = true
                early = e
                late = l
            }
        }
        return NightSplit(threshold, usesMedian, early.size, late.size, nightRows(early.map { it.night }, late.map { it.night }))
    }

    /**
     * The mean of each night figure across two groups of nights, side by side. [withRecovery] adds the
     * Recovery score as a first row.
     */
    fun nightRows(first: List<NightMetric>, second: List<NightMetric>, withRecovery: Boolean = false): List<NightSplitRow> {
        fun row(label: String, unit: String, pick: (NightMetric) -> Double?): NightSplitRow {
            val a = first.mapNotNull { pick(it) }
            val b = second.mapNotNull { pick(it) }
            return NightSplitRow(label, unit, a.takeIf { it.isNotEmpty() }?.average(), a.size, b.takeIf { it.isNotEmpty() }?.average(), b.size)
        }
        return (if (withRecovery) listOf(row("Recovery", "%") { it.recovery }) else emptyList()) + listOf(
            row("HRV", "ms") { it.hrv },
            row("Resting HR", "bpm") { it.restingHr },
            row("Sleep", "min") { it.sleepMinutes },
            row("Efficiency", "%") { it.efficiency },
        )
    }

    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
    }

    // Wording

    /** "+9 bpm" / "-2 bpm" / "+0 bpm". */
    fun signedBpm(rise: Double): String {
        val r = Math.round(rise).toInt()
        return (if (r >= 0) "+$r" else "$r") + " bpm"
    }

    /** "3h 10m" / "45m". */
    fun gapText(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    /** "7h 24m" for sleep, a whole number for everything else. */
    fun figure(value: Double?, unit: String): String = when {
        value == null -> "–"
        unit == "min" -> gapText(Math.round(value).toInt())
        unit == "%" -> "${Math.round(value)}%"
        else -> "${Math.round(value)} $unit"
    }

    /** One sentence on the comparison, or what is still needed before there is one. */
    fun comparisonText(c: MealComparison): String {
        if (!c.ready) {
            return "Needs $MIN_GROUP meals of each kind. So far: ${c.movedCount} followed by movement, ${c.stillCount} not."
        }
        val diff = Math.round(c.stillRise!! - c.movedRise!!).toInt()
        return when {
            diff >= 1 -> "On your logged meals, heart rate ran $diff bpm lower after eating when you moved."
            diff <= -1 -> "On your logged meals, heart rate ran ${-diff} bpm higher after eating when you moved."
            else -> "On your logged meals, moving after eating made no difference to heart rate."
        }
    }
}

/** JSON for the meal log, kept beside the movement log. */
object MealCodec {
    fun encode(events: List<MealEvent>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val cutoff = today.minusDays(MovementCodec.LOG_RETENTION_DAYS.toLong()).atStartOfDay(zone).toEpochSecond()
        val arr = JSONArray()
        for (e in events.filter { it.at >= cutoff }.sortedBy { it.at }) {
            arr.put(JSONObject().put("at", e.at).put("meal", e.meal.key))
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<MealEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<MealEvent>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val at = o.optLong("at", 0L)
                val meal = Meal.fromKey(o.optString("meal")) ?: continue
                if (at > 0L) out.add(MealEvent(at, meal))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * The log with every lunch eaten from [MealInsights.LAST_MEAL_EARLIEST_MINUTE] on renamed dinner,
     * on days that have no dinner. Before build 19 the slots were fixed at 13:00 and 19:30, so a last
     * meal at 15:00 was filed as lunch. Times are untouched; only the name changes.
     */
    fun relabelLateLunches(events: List<MealEvent>, zone: ZoneId = ZoneId.systemDefault()): List<MealEvent> {
        val daysWithDinner = events.filter { it.meal == Meal.DINNER }.map { MealInsights.dayKey(it.at, zone) }.toSet()
        return events.map { e ->
            val late = e.meal == Meal.LUNCH && MealInsights.minuteOfDay(e.at, zone) >= MealInsights.LAST_MEAL_EARLIEST_MINUTE
            if (late && MealInsights.dayKey(e.at, zone) !in daysWithDinner) e.copy(meal = Meal.DINNER) else e
        }
    }

    /** [events] with [event] in place of any earlier entry for the same meal on the same day. */
    fun upsert(events: List<MealEvent>, event: MealEvent, zone: ZoneId = ZoneId.systemDefault()): List<MealEvent> {
        val day = MealInsights.dayKey(event.at, zone)
        return events.filterNot { it.meal == event.meal && MealInsights.dayKey(it.at, zone) == day } + event
    }
}
