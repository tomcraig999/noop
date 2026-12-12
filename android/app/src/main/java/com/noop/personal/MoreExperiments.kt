package com.noop.personal

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** One journal question's nights after a yes against its nights after a no. */
data class JournalExperiment(val question: String, val yesNights: Int, val noNights: Int, val rows: List<NightSplitRow>) {
    val ready: Boolean get() = yesNights >= MealInsights.MIN_GROUP && noNights >= MealInsights.MIN_GROUP
}

/** One overnight fast: the last meal of one day to the first meal of the next. */
data class Fast(
    /** The day the fast ended (the day of the first meal). */
    val day: String,
    val minutes: Int,
    /** The night AFTER the fast ended, stored under the following day; null when not recorded. */
    val nextNight: NightMetric?,
)

data class FastSplit(val medianMinutes: Int, val longer: Int, val shorter: Int, val rows: List<NightSplitRow>) {
    val ready: Boolean get() = longer >= MealInsights.MIN_GROUP && shorter >= MealInsights.MIN_GROUP
}

data class LateNightSplit(val lateFromMinute: Int, val late: Int, val usual: Int, val rows: List<NightSplitRow>) {
    val ready: Boolean get() = late >= MealInsights.MIN_GROUP && usual >= MealInsights.MIN_GROUP
}

/** How the morning rating has gone against that morning's Recovery. */
data class FeelComparison(
    val mornings: Int,
    /** Pearson correlation of rating against Recovery; null with too few mornings or no spread. */
    val correlation: Double?,
    /** Mean Recovery on mornings rated 4 or 5, and on mornings rated 1 or 2, with how many of each. */
    val goodRecovery: Double?,
    val goodCount: Int,
    val lowRecovery: Double?,
    val lowCount: Int,
)

/**
 * Days the wearer answered that they felt ill. A night's figures and the journal answers about the day
 * before share a day key, so the night stored under a sick day is the night of the illness.
 *
 * Four such nights on this wearer's history ran HRV down to 14 against a usual 50: enough to carry a
 * comparison of a dozen nights on their own. They are left out of every fork comparison, and each
 * screen says how many were.
 */
object SickDays {
    /** A journal question counts as the illness question when it asks about being sick or ill. */
    fun isSickQuestion(question: String): Boolean {
        val q = question.lowercase()
        return "sick" in q || Regex("\\bill\\b").containsMatchIn(q) || "illness" in q
    }

    /** [answers] is (day, question, yes). */
    fun from(answers: List<Triple<String, String, Boolean>>): Set<String> =
        answers.filter { it.third && isSickQuestion(it.second) }.map { it.first }.toSet()

    /** The same days read from the Insights screen's own model (behaviour -> yes days). */
    fun fromBehaviours(behaviours: Map<String, Set<String>>): Set<String> =
        behaviours.filterKeys { isSickQuestion(it) }.values.flatten().toSet()

    fun note(count: Int): String? = when (count) {
        0 -> null
        1 -> "1 night you answered that you felt ill is left out of these comparisons."
        else -> "$count nights you answered that you felt ill are left out of these comparisons."
    }
}

object MoreExperiments {
    /** At most this many journal questions are shown with a table; the rest are counted. */
    const val MAX_JOURNAL = 8
    /** A fast shorter or longer than this is a missed log, not a fast. */
    const val MIN_FAST_MINUTES = 8 * 60
    const val MAX_FAST_MINUTES = 26 * 60
    /** A night starting this long after the usual bedtime is a late night. */
    const val LATE_AFTER_MINUTES = 90
    const val FEEL_MIN_MORNINGS = 14

    /**
     * Every hand-answered journal question with at least one night on each side, strongest HRV
     * difference first. [yes] and [no] are question -> day keys; a night is read under the same day
     * key as the answer. [skip] holds questions another card already covers (the supplement ticks).
     */
    fun journal(
        yes: Map<String, Set<String>>,
        no: Map<String, Set<String>>,
        nightByDay: Map<String, NightMetric>,
        skip: Set<String> = emptySet(),
    ): List<JournalExperiment> {
        val out = ArrayList<JournalExperiment>()
        for (question in (yes.keys + no.keys)) {
            if (question in skip || SickDays.isSickQuestion(question)) continue
            val after = yes[question].orEmpty().mapNotNull { nightByDay[it] }
            val without = no[question].orEmpty().mapNotNull { nightByDay[it] }
            if (after.isEmpty() || without.isEmpty()) continue
            out.add(JournalExperiment(question, after.size, without.size, MealInsights.nightRows(after, without, withRecovery = true)))
        }
        fun hrvGap(e: JournalExperiment): Double {
            val row = e.rows.firstOrNull { it.label == "HRV" } ?: return 0.0
            val a = row.early ?: return 0.0
            val b = row.late ?: return 0.0
            return kotlin.math.abs(a - b)
        }
        return out.sortedWith(compareByDescending<JournalExperiment> { it.ready }.thenByDescending { hrvGap(it) }.thenBy { it.question })
    }

    fun journalStatus(e: JournalExperiment): String =
        if (e.ready) "${e.yesNights} nights after yes, ${e.noNights} after no."
        else "Needs ${MealInsights.MIN_GROUP} nights on each side. So far: ${e.yesNights} after yes, ${e.noNights} after no."

    /**
     * Each overnight fast, from a day's last meal (see [MealInsights.lastMeal]) to the first meal logged
     * the next day. The fast is read against the night that FOLLOWS it, stored two days after the last
     * meal: the night during the fast cannot be used, because sleeping in is itself what makes a
     * breakfast late and a fast long, and the table would then only show that long sleeps are long.
     */
    fun fasts(events: List<MealEvent>, nightByDay: Map<String, NightMetric>, zone: ZoneId = ZoneId.systemDefault()): List<Fast> {
        val days = events.map { MealInsights.dayKey(it.at, zone) }.distinct().sorted()
        val out = ArrayList<Fast>()
        for (day in days) {
            val last = MealInsights.lastMeal(events, day, zone) ?: continue
            val next = runCatching { LocalDate.parse(day).plusDays(1) }.getOrNull() ?: continue
            val first = events.filter { MealInsights.dayKey(it.at, zone) == next.toString() }.minByOrNull { it.at } ?: continue
            val minutes = ((first.at - last.at) / 60L).toInt()
            if (minutes !in MIN_FAST_MINUTES..MAX_FAST_MINUTES) continue
            out.add(Fast(next.toString(), minutes, nightByDay[next.plusDays(1).toString()]))
        }
        return out
    }

    /** Fasts divided at the wearer's own median length, each read against the night that followed. */
    fun fastSplit(fasts: List<Fast>): FastSplit? {
        val known = fasts.filter { it.nextNight != null }
        if (known.isEmpty()) return null
        val median = MealInsights.median(known.map { it.minutes.toDouble() })
        val (longer, shorter) = known.partition { it.minutes > median }
        return FastSplit(
            Math.round(median).toInt(), longer.size, shorter.size,
            MealInsights.nightRows(longer.map { it.nextNight!! }, shorter.map { it.nextNight!! }),
        )
    }

    /** Minutes after noon, so a bedtime after midnight still sorts later than one before it. */
    private fun sinceNoon(minute: Int): Int = (minute - 12 * 60 + 24 * 60) % (24 * 60)

    fun isLate(startMinute: Int, usualMinute: Int): Boolean =
        sinceNoon(startMinute) - sinceNoon(usualMinute) >= LATE_AFTER_MINUTES

    /**
     * Nights that began [LATE_AFTER_MINUTES] or more after the usual bedtime, against the rest.
     * [starts] is day a night ended -> the minute of the day it began. Nights that began before noon
     * or in the early window the Sleep screen asks about are not counted either way.
     */
    fun lateNights(starts: Map<String, Int>, nightByDay: Map<String, NightMetric>, usualMinute: Int): LateNightSplit {
        val late = ArrayList<NightMetric>()
        val usual = ArrayList<NightMetric>()
        for ((day, minute) in starts) {
            val night = nightByDay[day] ?: continue
            if (minute in SleepStartCheck.EARLIEST_MINUTE until SleepStartCheck.LATEST_MINUTE) continue
            if (isLate(minute, usualMinute)) late.add(night) else usual.add(night)
        }
        val from = (usualMinute + LATE_AFTER_MINUTES) % (24 * 60)
        return LateNightSplit(from, late.size, usual.size, MealInsights.nightRows(late, usual, withRecovery = true))
    }

    /** How many of [days] were late nights, for the weekly report. */
    fun lateCount(starts: Map<String, Int>, days: List<String>, usualMinute: Int): Int =
        days.count { day -> starts[day]?.let { isLate(it, usualMinute) && it !in SleepStartCheck.EARLIEST_MINUTE until SleepStartCheck.LATEST_MINUTE } == true }

    /**
     * The morning rating against that morning's Recovery. A correlation is given only from
     * [FEEL_MIN_MORNINGS] mornings on, and only when both the ratings and the scores vary.
     */
    fun feel(ratings: Map<String, Int>, recoveryByDay: Map<String, Double?>): FeelComparison {
        val pairs = ratings.mapNotNull { (day, rating) -> recoveryByDay[day]?.let { rating.toDouble() to it } }
        val good = pairs.filter { it.first >= 4 }.map { it.second }
        val low = pairs.filter { it.first <= 2 }.map { it.second }
        return FeelComparison(
            mornings = pairs.size,
            correlation = if (pairs.size >= FEEL_MIN_MORNINGS) pearson(pairs) else null,
            goodRecovery = good.takeIf { it.isNotEmpty() }?.average(), goodCount = good.size,
            lowRecovery = low.takeIf { it.isNotEmpty() }?.average(), lowCount = low.size,
        )
    }

    fun pearson(pairs: List<Pair<Double, Double>>): Double? {
        if (pairs.size < 3) return null
        val mx = pairs.map { it.first }.average()
        val my = pairs.map { it.second }.average()
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for ((x, y) in pairs) {
            sxy += (x - mx) * (y - my)
            sxx += (x - mx) * (x - mx)
            syy += (y - my) * (y - my)
        }
        if (sxx <= 0.0 || syy <= 0.0) return null
        return sxy / kotlin.math.sqrt(sxx * syy)
    }

    /** What the comparison amounts to, in a sentence the card leads with. */
    fun feelHeadline(c: FeelComparison): String {
        if (c.mornings < FEEL_MIN_MORNINGS) {
            val left = FEEL_MIN_MORNINGS - c.mornings
            return if (c.mornings == 0) "No mornings rated yet" else "$left more ${if (left == 1) "morning" else "mornings"} to go"
        }
        val r = c.correlation ?: return "Your ratings have all been the same so far"
        return when {
            r >= 0.5 -> "Recovery matches how you feel"
            r >= 0.25 -> "Recovery loosely matches how you feel"
            r > -0.25 -> "Recovery has not matched how you feel"
            else -> "Recovery has run against how you feel"
        }
    }

    fun feelDetail(c: FeelComparison): String {
        val parts = ArrayList<String>()
        parts.add("${c.mornings} ${if (c.mornings == 1) "morning" else "mornings"} rated with a Recovery score.")
        if (c.goodCount >= 3 && c.lowCount >= 3) {
            parts.add("Recovery averaged ${Math.round(c.goodRecovery!!)}% on mornings you rated 4 or 5 (${c.goodCount}), and ${Math.round(c.lowRecovery!!)}% on mornings you rated 1 or 2 (${c.lowCount}).")
        } else if (c.mornings >= FEEL_MIN_MORNINGS) {
            parts.add("Too few mornings at either end of the scale to compare their Recovery directly.")
        }
        return parts.joinToString(" ")
    }
}

/** When to nudge for an evening blood pressure reading, so mornings and evenings can be compared. */
object BpReminderLogic {
    const val FROM_HOUR = 18
    const val UNTIL_HOUR = 21
    /** An evening reading is one taken from this hour on. */
    const val EVENING_FROM_HOUR = 17
    const val WANTED_PER_WEEK = 2
    const val MIN_DAYS_BETWEEN = 3L

    /**
     * True when it is evening, reminders are on, fewer than [WANTED_PER_WEEK] evening readings were
     * taken in the last seven days, none today, and the last reminder was at least
     * [MIN_DAYS_BETWEEN] days ago. [eveningReadings] holds the local time of each reading.
     */
    fun due(now: LocalDateTime, eveningReadings: List<LocalDateTime>, lastSentDay: String?, enabled: Boolean): Boolean {
        if (!enabled || now.hour !in FROM_HOUR until UNTIL_HOUR) return false
        val today = now.toLocalDate()
        val evenings = eveningReadings.filter { it.hour >= EVENING_FROM_HOUR }
        if (evenings.any { it.toLocalDate() == today }) return false
        if (evenings.count { !it.toLocalDate().isBefore(today.minusDays(6)) } >= WANTED_PER_WEEK) return false
        val last = lastSentDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return last == null || !last.isAfter(today.minusDays(MIN_DAYS_BETWEEN))
    }
}
