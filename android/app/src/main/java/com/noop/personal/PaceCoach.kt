package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject

/** What changed on a tick of the run tracker. */
enum class RunEvent { NONE, STARTED, STOPPED }

/** The running part of one workout, with the walk to and from it left out. */
data class PaceRun(
    val startMs: Long,
    val runSeconds: Long,
    val runMetres: Double,
    val bestKmSeconds: Long?,
    val targetSecPerKm: Int,
) {
    /** Seconds per kilometre over the running part, or null when there was too little of it to say. */
    val paceSecPerKm: Double? get() = if (runMetres >= 200.0 && runSeconds > 0) runSeconds / (runMetres / 1000.0) else null
}

/**
 * Splits a GPS workout into running and not running, from distance against time alone.
 *
 * A workout that starts at the front door holds a walk to the track, the run, and a walk home; its
 * overall pace describes none of them. Here running begins once the pace over the last [WINDOW_SECONDS]
 * has stayed at or under [startPace] for [START_HOLD_SECONDS], and ends once it has stayed over
 * [stopPace] for [STOP_HOLD_SECONDS]. The two thresholds are apart on purpose, so a pace hovering at
 * the line does not switch back and forth, and the holds keep a dash across a road or a pause at a
 * kerb from counting as either.
 *
 * Each stretch is credited from where the fast (or slow) spell began, not from the moment it was
 * confirmed, so the hold time is not lost from a run or added to one.
 */
class RunTracker(private val startPace: Int, private val stopPace: Int = startPace + STOP_MARGIN) {
    private data class Sample(val t: Long, val d: Double)

    private val window = ArrayDeque<Sample>()
    private var fastSince: Sample? = null
    private var slowSince: Sample? = null
    private var segmentStart: Sample? = null
    private var last: Sample? = null
    private var closedSeconds = 0L
    private var closedMetres = 0.0
    private var kmDone = 0
    private var kmMarkSeconds = 0L

    var bestKmSeconds: Long? = null
        private set

    val running: Boolean get() = segmentStart != null

    /** True while a run is open but the pace has dropped past the stop line and is not yet confirmed either way. */
    val slowing: Boolean get() = segmentStart != null && slowSince != null

    /** Seconds per kilometre over the last [WINDOW_SECONDS], or null with too little to measure. */
    var rollingPace: Double? = null
        private set

    /** Running time so far. While a slow spell is unconfirmed the count holds at where it began. */
    val runSeconds: Long
        get() {
            val start = segmentStart ?: return closedSeconds
            val end = slowSince ?: last ?: start
            return closedSeconds + (end.t - start.t).coerceAtLeast(0)
        }

    val runMetres: Double
        get() {
            val start = segmentStart ?: return closedMetres
            val end = slowSince ?: last ?: start
            return closedMetres + (end.d - start.d).coerceAtLeast(0.0)
        }

    fun add(activeSeconds: Long, distanceM: Double): RunEvent {
        val now = Sample(activeSeconds, distanceM)
        last = now
        window.addLast(now)
        while (window.size > 1 && now.t - window[1].t >= WINDOW_SECONDS) window.removeFirst()
        val oldest = window.first()
        val span = now.t - oldest.t
        val moved = now.d - oldest.d
        rollingPace = when {
            span < MIN_SPAN_SECONDS -> null
            moved < 1.0 -> Double.POSITIVE_INFINITY
            else -> span / (moved / 1000.0)
        }
        val pace = rollingPace ?: return RunEvent.NONE

        var event = RunEvent.NONE
        if (!running) {
            if (pace <= startPace) {
                val since = fastSince ?: oldest.also { fastSince = it }
                if (now.t - since.t >= START_HOLD_SECONDS) {
                    segmentStart = since
                    fastSince = null
                    slowSince = null
                    event = RunEvent.STARTED
                }
            } else {
                fastSince = null
            }
        } else {
            if (pace > stopPace) {
                val since = slowSince ?: oldest.also { slowSince = it }
                if (now.t - since.t >= STOP_HOLD_SECONDS) {
                    close(since)
                    event = RunEvent.STOPPED
                }
            } else {
                slowSince = null
            }
        }
        trackKilometres()
        return event
    }

    /** Ends the workout: a run still in progress is closed where it stands. */
    fun finish() {
        val start = segmentStart ?: return
        close(slowSince ?: last ?: start)
    }

    private fun close(at: Sample) {
        val start = segmentStart ?: return
        closedSeconds += (at.t - start.t).coerceAtLeast(0)
        closedMetres += (at.d - start.d).coerceAtLeast(0.0)
        segmentStart = null
        slowSince = null
        fastSince = null
    }

    private fun trackKilometres() {
        val done = (runMetres / 1000.0).toInt()
        if (done > kmDone) {
            // More than one mark at once means a gap in the readings, so no single kilometre was timed.
            if (done == kmDone + 1) {
                val split = runSeconds - kmMarkSeconds
                if (split > 0 && (bestKmSeconds == null || split < bestKmSeconds!!)) bestKmSeconds = split
            }
            kmDone = done
            kmMarkSeconds = runSeconds
        }
    }

    companion object {
        const val WINDOW_SECONDS = 30L
        const val MIN_SPAN_SECONDS = 20L
        const val START_HOLD_SECONDS = 45L
        const val STOP_HOLD_SECONDS = 60L
        /** Running ends only once the pace is this much slower than the pace that starts it. */
        const val STOP_MARGIN = 60
    }
}

/**
 * The pace coach: while the wearer is running, says the current pace and how far it is from the goal.
 * Pure, like [VoiceCoach]: fed one moment at a time, it returns the sentences that have become due.
 *
 * It is silent while the pace is within [TOLERANCE_SECONDS] of the goal or ahead of it, apart from a
 * confirmation every [ON_PACE_EVERY] readings, because a voice that speaks every minute regardless is
 * one the runner stops hearing.
 */
class PaceCoach(private val settings: VoiceSettings, private val startMs: Long = 0L) {
    private val tracker = RunTracker(settings.runPaceSecPerKm)
    private var nextSayAt = 0L
    private var quiet = 0
    private var summarisedSeconds = 0L

    fun tick(activeSeconds: Long, distanceM: Double, gps: Boolean): List<String> {
        if (!gps) return emptyList()
        // The running part is measured on every GPS workout; only the speaking depends on the switch.
        val event = tracker.add(activeSeconds, distanceM)
        if (!settings.paceCoach) return emptyList()
        val out = ArrayList<String>()
        when (event) {
            RunEvent.STARTED -> {
                out.add(PacePhrases.started(settings.targetPaceSecPerKm))
                nextSayAt = tracker.runSeconds + settings.paceEverySeconds
                quiet = 0
            }
            RunEvent.STOPPED -> summary()?.let { out.add(it) }
            RunEvent.NONE -> Unit
        }
        val pace = tracker.rollingPace
        // Nothing is said while the pace has just dropped to a walk: within a minute that is either the
        // end of the run, which gets its summary, or a pause, after which the readings carry on.
        if (tracker.running && !tracker.slowing && pace != null && pace.isFinite() && tracker.runSeconds >= nextSayAt) {
            nextSayAt = tracker.runSeconds + settings.paceEverySeconds
            val behind = Math.round(pace).toInt() - settings.targetPaceSecPerKm
            if (behind > TOLERANCE_SECONDS) {
                out.add(PacePhrases.behind(pace, behind))
                quiet = 0
            } else if (++quiet >= ON_PACE_EVERY) {
                out.add(PacePhrases.onPace(pace, behind))
                quiet = 0
            }
        }
        return out
    }

    /** The workout ended. Returns the closing summary if there is running not yet summed up. */
    fun finish(): String? {
        tracker.finish()
        return if (settings.paceCoach) summary() else null
    }

    /** The running part so far, for the saved record. null until something has been run. */
    fun record(): PaceRun? =
        if (tracker.runSeconds <= 0L) null
        else PaceRun(startMs, tracker.runSeconds, tracker.runMetres, tracker.bestKmSeconds, settings.targetPaceSecPerKm)

    private fun summary(): String? {
        if (tracker.runSeconds - summarisedSeconds < MIN_SUMMARY_SECONDS) return null
        val run = record() ?: return null
        val pace = run.paceSecPerKm ?: return null
        summarisedSeconds = tracker.runSeconds
        return PacePhrases.summary(run, pace)
    }

    companion object {
        const val TOLERANCE_SECONDS = 10
        const val ON_PACE_EVERY = 3
        /** A stop after less running than this since the last summary is not worth a summary. */
        const val MIN_SUMMARY_SECONDS = 120L
    }
}

object PacePhrases {
    /** A pace as a runner says it: 340 seconds is "5 40", 305 is "5 05". */
    fun pace(secPerKm: Double): String {
        val total = Math.round(secPerKm).toInt()
        return "${total / 60} %02d".format(total % 60)
    }

    fun started(target: Int): String = "Running. Goal ${pace(target.toDouble())} per kilometre."

    fun behind(current: Double, seconds: Int): String {
        val push = when {
            seconds <= 15 -> "A little quicker."
            seconds <= 40 -> "Quicker."
            else -> "Much quicker."
        }
        return "Pace ${pace(current)}. ${secondsText(seconds)} slower than goal. $push"
    }

    fun onPace(current: Double, behind: Int): String =
        if (behind < -PaceCoach.TOLERANCE_SECONDS) "Pace ${pace(current)}. ${secondsText(-behind)} ahead of goal."
        else "On pace. ${pace(current)}."

    fun summary(run: PaceRun, pace: Double): String {
        val km = String.format(java.util.Locale.US, "%.1f", run.runMetres / 1000.0)
        val diff = Math.round(pace).toInt() - run.targetSecPerKm
        val against = when {
            diff > 2 -> "${secondsText(diff)} slower than goal."
            diff < -2 -> "${secondsText(-diff)} ahead of goal."
            else -> "On goal."
        }
        val best = run.bestKmSeconds?.let { " Fastest kilometre ${pace(it.toDouble())}." } ?: ""
        return "Run finished. $km kilometres in ${VoicePhrases.duration(run.runSeconds)}. Average pace ${pace(pace)}. $against$best"
    }

    private fun secondsText(seconds: Int): String = if (seconds == 1) "1 second" else "$seconds seconds"
}

/** Saved runs, newest first, as JSON in the fork's voice preferences. */
object PaceRunCodec {
    const val KEEP = 200

    fun encode(runs: List<PaceRun>): String {
        val array = JSONArray()
        for (r in runs.sortedByDescending { it.startMs }.take(KEEP)) {
            val o = JSONObject().put("start", r.startMs).put("seconds", r.runSeconds).put("metres", r.runMetres).put("target", r.targetSecPerKm)
            r.bestKmSeconds?.let { o.put("bestKm", it) }
            array.put(o)
        }
        return array.toString()
    }

    fun decode(raw: String?): List<PaceRun> = runCatching {
        val array = JSONArray(raw ?: return emptyList())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            PaceRun(
                startMs = o.getLong("start"), runSeconds = o.getLong("seconds"), runMetres = o.getDouble("metres"),
                bestKmSeconds = if (o.has("bestKm")) o.getLong("bestKm") else null, targetSecPerKm = o.getInt("target"),
            )
        }.sortedByDescending { it.startMs }
    }.getOrDefault(emptyList())

    /** [runs] with [run] in place of any earlier record of the same workout. */
    fun upsert(runs: List<PaceRun>, run: PaceRun): List<PaceRun> =
        (runs.filterNot { it.startMs == run.startMs } + run).sortedByDescending { it.startMs }.take(KEEP)
}
