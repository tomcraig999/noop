package com.noop.personal

import com.noop.data.HrSample
import com.noop.data.JournalEntry
import com.noop.ui.JOURNAL_DEVICE_ID
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** Heat sessions: they raise heart rate, and they are recovery, not training. */
enum class RecoveryKind(val key: String, val label: String, val journalQuestion: String) {
    // The sauna question is upstream's own journal wording, so these sessions feed its insights too.
    SAUNA("sauna", "Sauna", "Did you use a sauna?"),
    STEAM("steam", "Steam room", "Did you use a steam room?"),
    BATH("bath", "Hot bath", "Did you take a hot bath?"),
    ;

    companion object {
        fun fromKey(key: String?): RecoveryKind? = entries.firstOrNull { it.key == key }
    }
}

/** One logged heat session. Times are epoch seconds. */
data class RecoverySession(val kind: RecoveryKind, val start: Long, val end: Long) {
    val minutes: Int get() = ((end - start) / 60L).toInt()
}

object RecoveryLogic {
    const val DEFAULT_MINUTES = 15
    const val STEP_MINUTES = 5
    const val MAX_MINUTES = 120

    /** A session that lasted [minutes] and ended [finishedAgoMinutes] before [nowSeconds], or null if it has no length. */
    fun session(kind: RecoveryKind, minutes: Int, finishedAgoMinutes: Int, nowSeconds: Long): RecoverySession? {
        if (minutes <= 0 || finishedAgoMinutes < 0) return null
        val end = nowSeconds - finishedAgoMinutes * 60L
        return RecoverySession(kind, end - minutes * 60L, end)
    }

    /**
     * The journal row for one kind on one day: yes with the day's total minutes, or no when the last
     * session of that kind was removed. Keyed to the following day, which is the journal's convention
     * for something done today.
     */
    fun journalRow(kind: RecoveryKind, sessions: List<RecoverySession>, day: String, zone: ZoneId = ZoneId.systemDefault()): JournalEntry {
        val minutes = sessions.filter { it.kind == kind && MealInsights.dayKey(it.start, zone) == day }.sumOf { it.minutes }
        return JournalEntry(
            deviceId = JOURNAL_DEVICE_ID,
            day = LocalDate.parse(day).plusDays(1).toString(),
            question = kind.journalQuestion,
            answeredYes = minutes > 0,
            numericValue = if (minutes > 0) minutes.toDouble() else null,
        )
    }

    /** "Sauna, 15 min, 18:40–18:55". */
    fun describe(s: RecoverySession, clock: (Long) -> String): String = "${s.kind.label}, ${s.minutes} min, ${clock(s.start)}–${clock(s.end)}"
}

object RecoveryCodec {
    fun encode(sessions: List<RecoverySession>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val cutoff = today.minusDays(MovementCodec.LOG_RETENTION_DAYS.toLong()).atStartOfDay(zone).toEpochSecond()
        val arr = JSONArray()
        for (s in sessions.filter { it.end >= cutoff }.sortedBy { it.start }) {
            arr.put(JSONObject().put("kind", s.kind.key).put("start", s.start).put("end", s.end))
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<RecoverySession> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<RecoverySession>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = RecoveryKind.fromKey(o.optString("kind")) ?: continue
                val start = o.optLong("start", 0L)
                val end = o.optLong("end", 0L)
                if (start > 0L && end > start) out.add(RecoverySession(kind, start, end))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/**
 * Keeps logged heat sessions out of Effort. Effort is worked out from heart rate alone, so a sauna
 * that holds heart rate at 120 scores like a brisk walk. While this mask holds a session, every
 * heart-rate sample inside it is read as no higher than resting heart rate, which contributes
 * nothing under either Effort recipe. The samples themselves are untouched in the database, and the
 * session's real heart rate still shows on every chart.
 *
 * Empty until the app loads the wearer's log, so unit tests and a wearer with no sessions get
 * upstream's Effort exactly.
 */
object RecoveryMask {
    @Volatile
    private var saved: List<LongRange> = emptyList()

    /** Start (epoch seconds) of a heat session being tracked right now; it runs to the latest sample. */
    @Volatile
    private var liveFrom: Long? = null

    private val windows: List<LongRange>
        get() = liveFrom?.let { saved + listOf(it..Long.MAX_VALUE) } ?: saved

    fun set(sessions: List<RecoverySession>) {
        saved = sessions.map { it.start..it.end }
    }

    /** Replaces the saved sessions; true when the set actually changed. */
    fun replace(sessions: List<RecoverySession>): Boolean {
        val next = sessions.map { it.start..it.end }
        val changed = next.toSet() != saved.toSet()
        saved = next
        return changed
    }

    fun add(session: RecoverySession) {
        saved = saved + listOf(session.start..session.end)
    }

    fun setLive(startSeconds: Long?) {
        liveFrom = startSeconds
    }

    fun overlaps(start: Long, end: Long): Boolean = windows.any { it.first <= end && it.last >= start }

    /** [hr] with the samples inside a logged session capped at [restingHR]; the same list when none apply. */
    fun apply(hr: List<HrSample>, restingHR: Double): List<HrSample> {
        val w = windows
        if (w.isEmpty() || hr.isEmpty()) return hr
        val first = hr.first().ts
        val last = hr.last().ts
        val live = w.filter { it.first <= last && it.last >= first }
        if (live.isEmpty()) return hr
        val cap = restingHR.toInt()
        return hr.map { s -> if (s.bpm > cap && live.any { s.ts in it }) s.copy(bpm = cap) else s }
    }
}

/** A nap given as "woke N minutes ago, slept for M minutes". */
object NapLogic {
    const val DEFAULT_MINUTES = 20
    const val STEP_MINUTES = 5
    const val MAX_MINUTES = 180

    /** Start and end (epoch seconds), or null when the nap has no length. */
    fun window(sleptMinutes: Int, wokeAgoMinutes: Int, nowSeconds: Long): Pair<Long, Long>? {
        if (sleptMinutes <= 0 || wokeAgoMinutes < 0) return null
        val end = nowSeconds - wokeAgoMinutes * 60L
        return (end - sleptMinutes * 60L) to end
    }
}

/** One heart-rate reading: epoch seconds and bpm. */
data class HrPoint(val ts: Long, val bpm: Int)

/** Heart rate recovery after one workout. */
data class HrrResult(
    /** The highest smoothed heart rate close to the end of the workout. */
    val peak: Int,
    /** The last moment heart rate was still at that peak: where the fall is measured from. */
    val anchor: Long,
    /** How far heart rate had fallen from the peak 60, 120 and 180 seconds later; null where the strap has no reading. */
    val drop60: Int?,
    val drop120: Int?,
    val drop180: Int?,
)

/**
 * Heart rate recovery: how many beats heart rate falls in the minutes after stopping.
 *
 * The logged end of a workout is rarely the second the effort stopped, so the fall is not measured
 * from it. Instead the peak is the highest heart rate in the last three minutes of the workout (or
 * the minute after its logged end), and the starting point is the LAST moment heart rate was still
 * within [NEAR_PEAK] beats of that peak, which is where the final fall begins. Every reading is the
 * median of the eleven seconds around its moment, so one stray beat cannot make or break a result.
 */
object HrrLogic {
    const val SEARCH_BEFORE = 180L
    const val SEARCH_AFTER = 60L
    const val HALF_WINDOW = 5L
    const val MIN_READINGS = 3
    const val NEAR_PEAK = 3.0
    /** A workout whose peak is under this share of maximum heart rate is too easy for the figure to mean much. */
    const val CARDIO_SHARE = 0.65
    /** Shortest workout considered. */
    const val MIN_WORKOUT_SECONDS = 300L

    /** The median heart rate in the eleven seconds around [t], or null with fewer than [MIN_READINGS] readings there. */
    fun smoothed(samples: List<HrPoint>, t: Long): Double? {
        val near = samples.filter { it.ts >= t - HALF_WINDOW && it.ts <= t + HALF_WINDOW }.map { it.bpm.toDouble() }
        return if (near.size >= MIN_READINGS) MealInsights.median(near) else null
    }

    /** null when the strap recorded too little around the end, or nothing a minute after the peak. */
    fun compute(samples: List<HrPoint>, endTs: Long): HrrResult? {
        val sorted = samples.sortedBy { it.ts }
        val candidates = sorted.map { it.ts }.filter { it >= endTs - SEARCH_BEFORE && it <= endTs + SEARCH_AFTER }.distinct()
        val levels = candidates.mapNotNull { t -> smoothed(sorted, t)?.let { t to it } }
        if (levels.isEmpty()) return null
        val peak = levels.maxOf { it.second }
        val anchor = levels.last { it.second >= peak - NEAR_PEAK }.first
        fun drop(after: Long): Int? = smoothed(sorted, anchor + after)?.let { Math.round(peak - it).toInt() }
        val d60 = drop(60) ?: return null
        return HrrResult(Math.round(peak).toInt(), anchor, d60, drop(120), drop(180))
    }

    fun isCardio(peak: Int, hrMax: Int): Boolean = hrMax > 0 && peak >= hrMax * CARDIO_SHARE

    /**
     * The latest results against the ones before them, newest first in [drops]: the mean of the most
     * recent [TREND_GROUP] against the mean of the [TREND_GROUP] before. null until there are that many of each.
     */
    fun trendText(drops: List<Int>): String? {
        if (drops.size < TREND_GROUP * 2) return null
        val recent = drops.take(TREND_GROUP).average()
        val before = drops.drop(TREND_GROUP).take(TREND_GROUP).average()
        val diff = Math.round(recent - before).toInt()
        return when {
            diff >= 2 -> "Your last $TREND_GROUP sessions recovered $diff bpm faster in the first minute than the $TREND_GROUP before."
            diff <= -2 -> "Your last $TREND_GROUP sessions recovered ${-diff} bpm slower in the first minute than the $TREND_GROUP before."
            else -> "Your last $TREND_GROUP sessions recovered about as fast as the $TREND_GROUP before."
        }
    }

    const val TREND_GROUP = 3
}
