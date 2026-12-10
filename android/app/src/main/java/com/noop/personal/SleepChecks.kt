package com.noop.personal

import com.noop.analytics.StageSegment
import com.noop.data.DismissedSleep
import java.time.Instant
import java.time.ZoneId

/** A night that began well before the wearer's usual bedtime, with the start the app would put in its place. */
data class EarlyStart(val recordedStart: Long, val suggestedStart: Long, val usualMinute: Int, val fromStages: Boolean)

/**
 * Two checks on the Sleep screen.
 *
 * 1. A night recorded as starting in the late afternoon or early evening. On this wearer's history four
 *    nights began between 17:18 and 19:37 against a usual 21:30, each scored as ten hours in bed at a
 *    low efficiency: evening rest read as sleep. The app cannot know which it was, so it only asks, and
 *    changes nothing until the wearer taps.
 * 2. The list of deleted sleep windows, which upstream keeps on screen until each is hidden by hand.
 */
object SleepStartCheck {
    /** A start from this minute of the day... */
    const val EARLIEST_MINUTE = 14 * 60
    /** ...up to this one is early enough to ask about. */
    const val LATEST_MINUTE = 20 * 60
    /** Only a main sleep is checked; a nap is short and starts whenever it starts. */
    const val MIN_NIGHT_SECONDS = 4 * 3600L
    /** A start this far ahead of the usual bedtime is asked about, whatever the clock says. */
    const val AHEAD_OF_USUAL_MINUTES = 90
    const val MIN_USUAL_NIGHTS = 5
    /** A waking spell at least this long, just before the usual bedtime, is taken as going to bed. */
    const val WAKE_SPELL_SECONDS = 5 * 60L
    /** How far either side of the usual bedtime such a spell is looked for. */
    private const val SEARCH_BEFORE_SECONDS = 150 * 60L
    private const val SEARCH_AFTER_SECONDS = 60 * 60L
    /** A deleted window older than this has nothing left to manage and is not listed. */
    const val DELETED_LISTED_DAYS = 3L

    fun minuteOfDay(at: Long, zone: ZoneId = ZoneId.systemDefault()): Int =
        Instant.ofEpochSecond(at).atZone(zone).toLocalTime().toSecondOfDay() / 60

    /** Minutes after noon, so 21:30 (570) sorts before 00:30 (750) and a median across midnight works. */
    private fun sinceNoon(minute: Int): Int = (minute - 12 * 60 + 24 * 60) % (24 * 60)

    /**
     * The wearer's usual bedtime as a minute of the day: the middle start of the main sleeps given,
     * leaving out any that themselves began in the early window. null with fewer than [MIN_USUAL_NIGHTS].
     */
    fun usualBedtimeMinute(nights: List<Pair<Long, Long>>, zone: ZoneId = ZoneId.systemDefault()): Int? {
        val starts = nights
            .filter { (start, end) -> end - start >= MIN_NIGHT_SECONDS }
            .map { minuteOfDay(it.first, zone) }
            .filterNot { it in EARLIEST_MINUTE until LATEST_MINUTE }
        if (starts.size < MIN_USUAL_NIGHTS) return null
        val median = MealInsights.median(starts.map { sinceNoon(it).toDouble() })
        return (Math.round(median).toInt() + 12 * 60) % (24 * 60)
    }

    /**
     * Whether the night [start]..[end] began early enough to ask about, and where it more likely began.
     * The suggestion is the end of the last waking spell of [WAKE_SPELL_SECONDS] or more near the usual
     * bedtime, when the night's stages show one; otherwise the usual bedtime itself. null when the night
     * is not early, is not a main sleep, or no usual bedtime is known yet.
     */
    fun check(
        start: Long,
        end: Long,
        stages: List<StageSegment>,
        usualMinute: Int?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): EarlyStart? {
        usualMinute ?: return null
        if (end - start < MIN_NIGHT_SECONDS) return null
        val startMinute = minuteOfDay(start, zone)
        if (startMinute !in EARLIEST_MINUTE until LATEST_MINUTE) return null
        val ahead = sinceNoon(usualMinute) - sinceNoon(startMinute)
        if (ahead < AHEAD_OF_USUAL_MINUTES) return null
        // The usual bedtime on this night: the first moment after [start] whose clock reads usualMinute.
        val usualAt = start + ahead * 60L
        if (usualAt >= end - MIN_NIGHT_SECONDS / 2) return null
        val spell = stages
            .filter { it.stage == "wake" && it.end - it.start >= WAKE_SPELL_SECONDS }
            .filter { it.end > start && it.end in (usualAt - SEARCH_BEFORE_SECONDS)..(usualAt + SEARCH_AFTER_SECONDS) }
            .maxByOrNull { it.end }
        val suggested = spell?.end ?: usualAt
        if (suggested <= start + 30 * 60L || suggested >= end) return null
        return EarlyStart(start, suggested, usualMinute, fromStages = spell != null)
    }

    fun key(deviceId: String, startTs: Long): String = "$deviceId|$startTs"

    /** The deleted windows worth listing: those that ended within the last [DELETED_LISTED_DAYS]. */
    fun listedDeleted(windows: List<DismissedSleep>, nowSeconds: Long): List<DismissedSleep> =
        windows.filter { nowSeconds - it.endTs <= DELETED_LISTED_DAYS * 86_400L }
}
