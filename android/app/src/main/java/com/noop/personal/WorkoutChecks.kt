package com.noop.personal

import com.noop.data.WorkoutRow

/** A workout that looks as though it was never ended, and where the effort seems to have stopped. */
data class SuspectWorkout(
    val row: WorkoutRow,
    /** Where heart rate settled, epoch seconds; null when the strap's heart rate cannot say. */
    val suggestedEnd: Long?,
)

/**
 * Finds workouts that were left running. A session logged as lasting many hours is almost always one
 * that was started and forgotten, and it distorts every total built on workouts. The suggested end is
 * the start of the first stretch of [QUIET_MINUTES] in which heart rate stayed at a resting level (or
 * the strap recorded nothing), provided some real effort came before it.
 */
object WorkoutGuard {
    const val LONG_SECONDS = 4 * 3600L
    const val QUIET_MINUTES = 15
    const val MIN_ACTIVE_MINUTES = 5

    fun isSuspect(row: WorkoutRow): Boolean = row.endTs - row.startTs >= LONG_SECONDS

    /** Heart rate below this counts as resting: 20 above resting heart rate, and never under 75. */
    fun quietThreshold(restingHr: Int?): Int = maxOf(75, (restingHr ?: 55) + 20)

    /**
     * Walks the workout a minute at a time. [minutes] holds the strap's one-minute heart rate; a
     * minute with no reading counts as quiet. Returns null when there was never [MIN_ACTIVE_MINUTES]
     * of effort to end, or when the effort ran to the logged end.
     */
    fun suggestedEnd(startTs: Long, endTs: Long, minutes: List<HrMinute>, threshold: Int): Long? {
        val byMinute = minutes.associate { (it.ts - startTs) / 60L to it.bpm }
        val total = (endTs - startTs) / 60L
        var active = 0
        var quietFrom = -1L
        for (m in 0L until total) {
            val bpm = byMinute[m]
            if (bpm != null && bpm >= threshold) {
                active++
                quietFrom = -1L
            } else {
                if (quietFrom < 0) quietFrom = m
                if (active >= MIN_ACTIVE_MINUTES && m - quietFrom + 1 >= QUIET_MINUTES) return startTs + quietFrom * 60L
            }
        }
        return null
    }

    /** [row] cut to end at [end]. Figures that described the whole stretch are cleared so they are worked out again. */
    fun trimmed(row: WorkoutRow, end: Long): WorkoutRow = row.copy(
        endTs = end,
        durationS = (end - row.startTs).toDouble(),
        avgHr = null, maxHr = null, strain = null, energyKcal = null, distanceM = null, zonesJSON = null, steps = null,
    )

    fun key(row: WorkoutRow): String = "${row.startTs}|${row.sport}"

    /** "47h 52m" / "43m". */
    fun duration(seconds: Long): String = MealInsights.gapText((seconds / 60L).toInt())
}

/** One run of a repeated route. */
data class RouteRun(val endTs: Long, val sport: String, val distanceM: Double, val minutes: Double, val avgHr: Int) {
    /** Ground covered per heartbeat. Higher means the same run cost the heart less. */
    val metresPerBeat: Double get() = distanceM / (avgHr * minutes)
}

/** The same route done several times, newest first. */
data class RouteGroup(val sport: String, val distanceM: Double, val runs: List<RouteRun>)

/** The latest run of a route against the wearer's usual for it. */
data class RouteComparison(
    val latest: RouteRun,
    val usualHr: Double,
    val usualMinutes: Double,
    /** Change in metres per heartbeat against usual, in percent. Negative means the run cost more. */
    val efficiencyChangePct: Double,
    val earlierRuns: Int,
)

/**
 * A route run again and again is a fitness test that needs no formula: the same ground, covered in
 * about the same time, at whatever heart rate it took that day. This groups workouts of one activity
 * whose distances agree to within [TOLERANCE], and sets the latest against the middle of the earlier ones.
 */
object RouteBenchmark {
    const val TOLERANCE = 0.06
    const val MIN_RUNS = 4
    const val BASELINE_RUNS = 10
    private const val MIN_DISTANCE_M = 1000.0

    fun runs(rows: List<WorkoutRow>): List<RouteRun> = rows.mapNotNull { r ->
        val distance = r.distanceM ?: return@mapNotNull null
        val hr = r.avgHr ?: return@mapNotNull null
        val seconds = r.endTs - r.startTs
        if (distance < MIN_DISTANCE_M || hr <= 0 || seconds < 300L || WorkoutGuard.isSuspect(r)) return@mapNotNull null
        if (RecoveryActivities.isRecovery(r.sport)) return@mapNotNull null
        RouteRun(r.endTs, r.sport, distance, seconds / 60.0, hr)
    }

    /** Groups of at least [MIN_RUNS] runs, the most-run route first. */
    fun groups(runs: List<RouteRun>): List<RouteGroup> {
        val out = ArrayList<RouteGroup>()
        for ((sport, list) in runs.groupBy { it.sport }) {
            var current = ArrayList<RouteRun>()
            for (run in list.sortedBy { it.distanceM }) {
                if (current.isNotEmpty() && run.distanceM > current.first().distanceM * (1 + TOLERANCE)) {
                    if (current.size >= MIN_RUNS) out.add(group(sport, current))
                    current = ArrayList()
                }
                current.add(run)
            }
            if (current.size >= MIN_RUNS) out.add(group(sport, current))
        }
        return out.sortedByDescending { it.runs.size }
    }

    private fun group(sport: String, runs: List<RouteRun>) =
        RouteGroup(sport, MealInsights.median(runs.map { it.distanceM }), runs.sortedByDescending { it.endTs })

    fun compare(group: RouteGroup): RouteComparison? {
        val latest = group.runs.firstOrNull() ?: return null
        val earlier = group.runs.drop(1).take(BASELINE_RUNS)
        if (earlier.size < MIN_RUNS - 1) return null
        val usualEfficiency = MealInsights.median(earlier.map { it.metresPerBeat })
        return RouteComparison(
            latest,
            MealInsights.median(earlier.map { it.avgHr.toDouble() }),
            MealInsights.median(earlier.map { it.minutes }),
            (latest.metresPerBeat - usualEfficiency) / usualEfficiency * 100.0,
            earlier.size,
        )
    }

    /**
     * The latest run of a route as running only, against the same for its earlier runs. [paceByStart]
     * is a workout's start (epoch seconds) -> its running-only pace in seconds per kilometre, from the
     * pace coach's records. null until the latest run has one.
     */
    fun runningLine(group: RouteGroup, paceByStart: Map<Long, Double>): String? {
        // A saved workout keeps its end and its length; the record keeps the start. The two are matched
        // within a couple of minutes, which no two workouts of one route can share.
        fun paceOf(run: RouteRun): Double? {
            val start = run.endTs - Math.round(run.minutes * 60.0)
            return paceByStart.entries.firstOrNull { kotlin.math.abs(it.key - start) <= START_MATCH_SECONDS }?.value
        }
        val latest = group.runs.firstOrNull()?.let { paceOf(it) } ?: return null
        val earlier = group.runs.drop(1).take(BASELINE_RUNS).mapNotNull { paceOf(it) }
        val now = paceLabel(Math.round(latest).toInt())
        if (earlier.size < 3) return "Running only, walking left out: $now per km."
        val usual = MealInsights.median(earlier)
        val diff = Math.round(latest - usual).toInt()
        val against = when {
            diff <= -3 -> "${-diff} seconds quicker than"
            diff >= 3 -> "$diff seconds slower than"
            else -> "about the same as"
        }
        return "Running only, walking left out: $now per km, $against your usual ${paceLabel(Math.round(usual).toInt())}."
    }

    const val START_MATCH_SECONDS = 120L

    /** How many of the latest runs are read together as "lately". */
    const val RECENT_RUNS = 4
    /** A change in heart rate smaller than this is not called a change. */
    const val TREND_BPM = 4
    /** Pace must be within this share for the two sets of runs to be called the same pace. */
    const val SAME_PACE = 0.04

    /**
     * Whether the last [RECENT_RUNS] runs of a route, taken together, cost a different heart rate from
     * the runs before them at the same pace. One run above usual is noise; four in a row is the thing
     * the card tells the wearer to look for, so the card should be the one to find it. null when there
     * are too few runs either side, the pace changed too, or the heart rate did not move.
     */
    fun trend(group: RouteGroup): String? {
        val recent = group.runs.take(RECENT_RUNS)
        val before = group.runs.drop(RECENT_RUNS).take(BASELINE_RUNS)
        if (recent.size < RECENT_RUNS || before.size < MIN_RUNS) return null
        val hrNow = MealInsights.median(recent.map { it.avgHr.toDouble() })
        val hrThen = MealInsights.median(before.map { it.avgHr.toDouble() })
        val paceNow = MealInsights.median(recent.map { it.minutes / it.distanceM })
        val paceThen = MealInsights.median(before.map { it.minutes / it.distanceM })
        if (paceThen <= 0.0 || kotlin.math.abs(paceNow - paceThen) / paceThen > SAME_PACE) return null
        val diff = Math.round(hrNow - hrThen).toInt()
        if (kotlin.math.abs(diff) < TREND_BPM) return null
        val direction = if (diff > 0) "higher" else "lower"
        val reading = if (diff > 0) "The same run is costing your heart more than it did." else "The same run is costing your heart less than it did."
        return "Your last $RECENT_RUNS runs here averaged ${Math.round(hrNow)} bpm, ${kotlin.math.abs(diff)} $direction than the ${before.size} before them (${Math.round(hrThen)} bpm), at the same pace. $reading"
    }

    /** One sentence on the latest run. A change under 2% either way is called level. */
    fun verdict(c: RouteComparison): String {
        val hr = Math.round(c.latest.avgHr - c.usualHr).toInt()
        val pct = Math.round(c.efficiencyChangePct).toInt()
        val heart = when {
            hr > 0 -> "$hr bpm higher than your usual"
            hr < 0 -> "${-hr} bpm lower than your usual"
            else -> "level with your usual"
        }
        val cost = when {
            pct <= -2 -> "You covered ${-pct}% less ground per heartbeat, so the run cost more than it normally does."
            pct >= 2 -> "You covered $pct% more ground per heartbeat, so the run cost less than it normally does."
            else -> "Ground covered per heartbeat was level with your usual."
        }
        return "Heart rate was $heart. $cost"
    }
}
