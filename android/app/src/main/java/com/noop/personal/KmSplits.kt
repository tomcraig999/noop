package com.noop.personal

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.data.WorkoutRow
import com.noop.ui.NoopType
import com.noop.ui.Palette
import org.json.JSONArray
import org.json.JSONObject

/**
 * One stretch of a workout: normally a whole kilometre. [metres] is 1000 for a full one, less for the
 * part-kilometre a workout ends on, and more when a gap in the GPS readings carried the distance over
 * several marks at once (the time then belongs to all of them together, and the row says so).
 */
data class KmSplit(val km: Int, val seconds: Long, val metres: Double, val avgHr: Int?) {
    val full: Boolean get() = metres in 999.0..1001.0
    /** Seconds per kilometre over this stretch. */
    val paceSecPerKm: Double get() = if (metres > 0) seconds / (metres / 1000.0) else 0.0
}

/**
 * Times each kilometre of a GPS workout as it happens, with the average heart rate over it.
 *
 * It has to be done live: a saved workout keeps its route as a line with no times on it, so the
 * kilometres of a finished run cannot be worked out afterwards. The moment a mark is crossed is placed
 * between the two readings either side of it, in proportion to the distance, so a reading every two
 * seconds still times a kilometre to about a second.
 *
 * A recorder that joins a workout already under way (the app was restarted mid-run) does not time the
 * kilometre it joined in the middle of: it never saw that kilometre begin.
 */
class SplitRecorder {
    private val done = ArrayList<KmSplit>()
    private var started = false
    private var skipCurrent = false
    private var kmIndex = 1
    private var kmStart = 0.0
    private var hrSum = 0L
    private var hrCount = 0
    private var lastT = 0L
    private var lastD = 0.0

    val splits: List<KmSplit> get() = done

    fun tick(activeSeconds: Long, distanceM: Double, bpm: Int?) {
        if (!started) {
            started = true
            kmIndex = (distanceM / 1000.0).toInt() + 1
            skipCurrent = distanceM > JOINED_LATE_METRES
            kmStart = activeSeconds.toDouble()
            lastT = activeSeconds
            lastD = distanceM
        }
        val reached = (distanceM / 1000.0).toInt()
        if (reached >= kmIndex) {
            val boundary = reached * 1000.0
            val moved = distanceM - lastD
            val crossedAt = if (moved > 0) lastT + (activeSeconds - lastT) * ((boundary - lastD) / moved) else activeSeconds.toDouble()
            if (!skipCurrent) {
                val metres = (reached - kmIndex + 1) * 1000.0
                done.add(KmSplit(reached, Math.round(crossedAt - kmStart), metres, average()))
            }
            skipCurrent = false
            kmIndex = reached + 1
            kmStart = crossedAt
            hrSum = 0
            hrCount = 0
        }
        if (bpm != null) {
            hrSum += bpm
            hrCount++
        }
        lastT = activeSeconds
        lastD = distanceM
    }

    /** The splits with the part-kilometre the workout stands on added, when it is long enough to mean anything. */
    fun withPartial(): List<KmSplit> {
        val partial = lastD - (kmIndex - 1) * 1000.0
        if (!started || skipCurrent || partial < MIN_PARTIAL_METRES) return done
        return done + KmSplit(kmIndex, Math.round(lastT - kmStart), partial, average())
    }

    private fun average(): Int? = if (hrCount > 0) Math.round(hrSum.toDouble() / hrCount).toInt() else null

    companion object {
        const val MIN_PARTIAL_METRES = 50.0
        const val JOINED_LATE_METRES = 30.0
    }
}

object KmSplitCodec {
    const val KEEP_WORKOUTS = 150

    fun encode(byStart: Map<Long, List<KmSplit>>): String {
        val root = JSONObject()
        for ((start, splits) in byStart.toSortedMap().entries.toList().takeLast(KEEP_WORKOUTS)) {
            val array = JSONArray()
            for (s in splits) array.put(JSONArray().put(s.km).put(s.seconds).put(s.metres).put(s.avgHr ?: JSONObject.NULL))
            root.put(start.toString(), array)
        }
        return root.toString()
    }

    fun decode(raw: String?): Map<Long, List<KmSplit>> = runCatching {
        val root = JSONObject(raw ?: return emptyMap())
        root.keys().asSequence().associate { key ->
            val array = root.getJSONArray(key)
            key.toLong() to (0 until array.length()).map { i ->
                val a = array.getJSONArray(i)
                KmSplit(a.getInt(0), a.getLong(1), a.getDouble(2), if (a.isNull(3)) null else a.getInt(3))
            }
        }
    }.getOrDefault(emptyMap())
}

object KmSplits {
    /** A saved workout's start and the live workout's start are the same moment, give or take rounding. */
    const val START_MATCH_SECONDS = 120L

    /** The splits recorded for the workout that began at [startTs] (epoch seconds), if any. */
    fun forWorkout(byStart: Map<Long, List<KmSplit>>, startTs: Long): List<KmSplit> =
        byStart.entries.filter { kotlin.math.abs(it.key / 1000L - startTs) <= START_MATCH_SECONDS }
            .minByOrNull { kotlin.math.abs(it.key / 1000L - startTs) }?.value.orEmpty()

    /** The fastest full kilometre, which the table marks. */
    fun fastest(splits: List<KmSplit>): KmSplit? = splits.filter { it.full }.minByOrNull { it.seconds }

    fun label(s: KmSplit): String = when {
        s.full -> "${s.km}"
        s.metres < 1000.0 -> String.format(java.util.Locale.US, "%.2f km", s.metres / 1000.0)
        else -> "${s.km - Math.round(s.metres / 1000.0).toInt() + 1} to ${s.km}"
    }

    /** "6:24", or for a stretch that is not one kilometre its pace: "6:24 /km". */
    fun time(s: KmSplit): String =
        if (s.full) paceLabel(s.seconds.toInt()) else "${paceLabel(Math.round(s.paceSecPerKm).toInt())} /km"
}

/** The running kilometres of a workout, first half against second half. */
data class HalfComparison(val paceDiff: Int, val hrDiff: Int?, val kilometresEach: Int)

/** The figures the workout detail sheet adds to a workout, worked out from what was recorded for it. */
object WorkoutDetailMath {
    /** Kilometres needed before a first half and a second half mean anything. */
    const val MIN_RUNNING_KM = 4
    const val SAME_PACE_SECONDS = 4
    const val SAME_ROUTE_TOLERANCE = 0.06
    const val USUAL_WORKOUTS = 10
    const val MIN_USUAL_WORKOUTS = 3

    /** The full kilometres run at or faster than [slowestRunPace]: a walked kilometre is not one. */
    fun runningKm(splits: List<KmSplit>, slowestRunPace: Int): List<KmSplit> =
        splits.filter { it.full && it.paceSecPerKm <= slowestRunPace }

    /**
     * Second half of the running against the first: the change in pace (seconds per km, positive is
     * slower) and in heart rate. With an odd count the middle kilometre belongs to neither half.
     * null with fewer than [MIN_RUNNING_KM] running kilometres.
     */
    fun halves(splits: List<KmSplit>, slowestRunPace: Int): HalfComparison? {
        val km = runningKm(splits, slowestRunPace)
        if (km.size < MIN_RUNNING_KM) return null
        val n = km.size / 2
        val first = km.take(n)
        val second = km.takeLast(n)
        val pace = Math.round(second.map { it.seconds }.average() - first.map { it.seconds }.average()).toInt()
        val hr = if ((first + second).all { it.avgHr != null }) {
            Math.round(second.map { it.avgHr!! }.average() - first.map { it.avgHr!! }.average()).toInt()
        } else null
        return HalfComparison(pace, hr, n)
    }

    fun halvesText(c: HalfComparison): String {
        val pace = when {
            kotlin.math.abs(c.paceDiff) < SAME_PACE_SECONDS -> "the same pace"
            c.paceDiff > 0 -> "${c.paceDiff} seconds per km slower"
            else -> "${-c.paceDiff} seconds per km quicker"
        }
        val hr = when {
            c.hrDiff == null -> ""
            c.hrDiff == 0 -> ", heart rate the same"
            c.hrDiff > 0 -> ", heart rate ${c.hrDiff} bpm higher"
            else -> ", heart rate ${-c.hrDiff} bpm lower"
        }
        return "Second half of the running against the first (${c.kilometresEach} km each): $pace$hr."
    }

    /**
     * The splits of the most recent earlier workout of the same sport and near enough the same
     * distance to be the same route, or empty when there is none with splits recorded.
     */
    fun previousOnRoute(row: WorkoutRow, rows: List<WorkoutRow>, byStart: Map<Long, List<KmSplit>>): List<KmSplit> {
        val distance = row.distanceM ?: return emptyList()
        if (distance <= 0) return emptyList()
        return rows.asSequence()
            .filter { it.startTs < row.startTs && it.sport.equals(row.sport, ignoreCase = true) }
            .filter { other -> other.distanceM?.let { kotlin.math.abs(it - distance) / distance <= SAME_ROUTE_TOLERANCE } == true }
            .sortedByDescending { it.startTs }
            .map { KmSplits.forWorkout(byStart, it.startTs) }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }

    /**
     * The line under a kilometre: how it went against the same kilometre last time, and against the
     * goal pace when that kilometre was run and not walked. null when there is nothing to say.
     */
    fun rowNote(split: KmSplit, previous: List<KmSplit>, goal: Int?, slowestRunPace: Int): String? {
        if (!split.full) return null
        val parts = ArrayList<String>()
        previous.firstOrNull { it.km == split.km && it.full }?.let { last ->
            val diff = (split.seconds - last.seconds).toInt()
            parts.add(
                when {
                    diff <= -1 -> "${seconds(-diff)} quicker than last time"
                    diff >= 1 -> "${seconds(diff)} slower than last time"
                    else -> "same as last time"
                },
            )
        }
        if (goal != null && split.paceSecPerKm <= slowestRunPace) {
            val diff = split.seconds.toInt() - goal
            parts.add(
                when {
                    diff <= -1 -> "${seconds(-diff)} ahead of goal"
                    diff >= 1 -> "${seconds(diff)} behind goal"
                    else -> "on goal"
                },
            )
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun seconds(n: Int): String = if (n == 1) "1 second" else "$n seconds"

    /**
     * This workout's Load, and how it stands against the middle of the wearer's last few workouts of
     * the same sport. null when the workout has no Effort to read it from.
     */
    fun loadLine(row: WorkoutRow, rows: List<WorkoutRow>, denominator: Double): String? {
        val load = row.strain?.let { LoadMath.fromEffort(it, denominator) }?.takeIf { it > 0 } ?: return null
        val earlier = rows.filter { it.startTs < row.startTs && it.sport.equals(row.sport, ignoreCase = true) }
            .sortedByDescending { it.startTs }
            .mapNotNull { it.strain }.take(USUAL_WORKOUTS).map { LoadMath.fromEffort(it, denominator) }
        if (earlier.size < MIN_USUAL_WORKOUTS) return "Load ${Math.round(load)}."
        val usual = MealInsights.median(earlier)
        if (usual <= 0) return "Load ${Math.round(load)}."
        val ratio = load / usual
        val against = if (ratio in 0.9..1.1) "about your usual" else String.format(java.util.Locale.US, "%.1f× your usual", ratio)
        return "Load ${Math.round(load)}, $against for this activity (${Math.round(usual)})."
    }

    /** Running against the rest of the workout. null without a running record or the workout's length. */
    fun runWalkLine(run: PaceRun?, row: WorkoutRow): String? {
        val pace = run?.paceSecPerKm ?: return null
        val total = (row.durationS?.toLong() ?: (row.endTs - row.startTs)).coerceAtLeast(0)
        val runKm = String.format(java.util.Locale.US, "%.1f", run.runMetres / 1000.0)
        val running = "Running: ${VoicePhrases.duration(run.runSeconds)}, $runKm km at ${paceLabel(Math.round(pace).toInt())} per km."
        val rest = total - run.runSeconds
        if (rest < 60) return "$running All of it was running."
        val restMetres = (row.distanceM ?: 0.0) - run.runMetres
        val walking = if (restMetres >= 100.0) {
            val km = String.format(java.util.Locale.US, "%.1f", restMetres / 1000.0)
            " Walking: ${VoicePhrases.duration(rest)}, $km km at ${paceLabel(Math.round(rest / (restMetres / 1000.0)).toInt())} per km."
        } else " Not running: ${VoicePhrases.duration(rest)}."
        return running + walking
    }
}

/**
 * In the workout detail sheet: each kilometre's time and average heart rate when they were recorded,
 * then the lines that describe the workout as a whole. [rows] is the workout list, for comparisons.
 */
@Composable
fun KmSplitsSection(row: WorkoutRow, rows: List<WorkoutRow> = emptyList()) {
    val context = LocalContext.current
    val store = remember { VoiceStore(context) }
    val allSplits = remember(row.startTs) { store.splits() }
    val splits = remember(row.startTs) { KmSplits.forWorkout(allSplits, row.startTs) }
    val run = remember(row.startTs) {
        store.runs().firstOrNull { kotlin.math.abs(it.startMs / 1000L - row.startTs) <= KmSplits.START_MATCH_SECONDS }
    }
    val settings = remember { store.settings() }
    val slowestRun = settings.runPaceSecPerKm + RunTracker.STOP_MARGIN
    val goal = run?.targetSecPerKm?.takeIf { settings.paceCoach }
    val previous = remember(row.startTs, rows.size) { WorkoutDetailMath.previousOnRoute(row, rows, allSplits) }
    val load = remember(row.startTs, rows.size) {
        val denominator = com.noop.analytics.StrainScorer.logMapDenominator(
            com.noop.ui.NoopPrefs.effortMethod(context), com.noop.ui.ProfileStore.from(context).sex,
        )
        WorkoutDetailMath.loadLine(row, rows, denominator)
    }
    val halves = WorkoutDetailMath.halves(splits, slowestRun)
    val runWalk = WorkoutDetailMath.runWalkLine(run, row)
    val hasRoute = !row.routePolyline.isNullOrEmpty()
    if (splits.isEmpty() && load == null && runWalk == null && !hasRoute) return

    val fastest = KmSplits.fastest(splits)
    // The kilometre tapped in the list, picked out on the route. Tapping it again lets go.
    var selectedKm by remember(row.startTs) { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        if (hasRoute) {
            HorizontalDivider(color = Palette.hairline)
            RouteMapSection(row, splits, slowestRun, selectedKm)
        }
        if (splits.isNotEmpty()) {
            HorizontalDivider(color = Palette.hairline)
            PersonalCardLabel("Each kilometre")
            for (s in splits) {
                val best = s == fastest
                val picked = s.full && selectedKm == s.km
                Row(
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (picked) Palette.hairline else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable(enabled = s.full && hasRoute) { selectedKm = if (picked) null else s.km },
                ) {
                    Text(KmSplits.label(s), style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.width(64.dp))
                    // A longer bar is a faster kilometre.
                    Box(modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.hairline)) {
                        val share = KmSplitMath.barShare(s.paceSecPerKm, splits.map { it.paceSecPerKm }).toFloat()
                        Box(
                            modifier = Modifier.fillMaxWidth(share).height(6.dp).clip(RoundedCornerShape(3.dp))
                                .background(if (best) Palette.textPrimary else Palette.textTertiary),
                        )
                    }
                    Text(KmSplits.time(s), style = if (best) NoopType.headline else NoopType.subhead, color = Palette.textPrimary)
                    Text(s.avgHr?.let { "$it bpm" } ?: "no HR", style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.width(64.dp))
                }
                WorkoutDetailMath.rowNote(s, previous, goal, slowestRun)?.let {
                    Text(it, style = NoopType.caption, color = Palette.textTertiary)
                }
            }
            val notes = listOfNotNull(
                if (fastest != null && splits.count { it.full } > 1) "Fastest: kilometre ${fastest.km}. A longer bar is a faster kilometre." else null,
                if (previous.isNotEmpty()) "Last time is your previous workout of this activity over the same distance." else null,
                if (goal != null) "Goal: ${paceLabel(goal)} per km, the coach's goal when this was recorded." else null,
            )
            if (notes.isNotEmpty()) Text(notes.joinToString(" "), style = NoopType.caption, color = Palette.textTertiary)
        }
        val lines = listOfNotNull(halves?.let { WorkoutDetailMath.halvesText(it) }, runWalk, load)
        if (lines.isNotEmpty()) {
            HorizontalDivider(color = Palette.hairline)
            PersonalCardLabel("This workout")
            for (line in lines) Text(line, style = NoopType.subhead, color = Palette.textSecondary)
            if (load != null) {
                Text("Load doubles when the work doubles; Effort is the same work on a compressed scale.", style = NoopType.caption, color = Palette.textTertiary)
            }
        }
    }
}

object KmSplitMath {
    /** Bar length from 0.35 (slowest) to 1.0 (fastest), so even the slowest kilometre shows a bar. */
    fun barShare(pace: Double, all: List<Double>): Double {
        val fastest = all.filter { it > 0 }.minOrNull() ?: return 0.0
        val slowest = all.maxOrNull() ?: return 0.0
        if (slowest - fastest < 1.0) return 1.0
        return 1.0 - 0.65 * ((pace - fastest) / (slowest - fastest)).coerceIn(0.0, 1.0)
    }
}
