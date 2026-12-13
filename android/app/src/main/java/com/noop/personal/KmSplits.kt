package com.noop.personal

import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.runtime.remember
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

/** In the workout detail sheet: each kilometre's time and average heart rate, when they were recorded. */
@Composable
fun KmSplitsSection(row: WorkoutRow) {
    val context = LocalContext.current
    val splits = remember(row.startTs) { KmSplits.forWorkout(VoiceStore(context).splits(), row.startTs) }
    val run = remember(row.startTs) {
        VoiceStore(context).runs().firstOrNull { kotlin.math.abs(it.startMs / 1000L - row.startTs) <= KmSplits.START_MATCH_SECONDS }
    }
    if (splits.isEmpty() && run?.paceSecPerKm == null) return
    val fastest = KmSplits.fastest(splits)
    val slowestPace = splits.maxOfOrNull { it.paceSecPerKm } ?: 0.0
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = Palette.hairline)
        PersonalCardLabel("Each kilometre")
        for (s in splits) {
            val best = s == fastest
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text(KmSplits.label(s), style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.width(64.dp))
                // A longer bar is a faster kilometre: its length is the slowest pace over this pace.
                Box(modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.hairline)) {
                    val share = if (s.paceSecPerKm > 0 && slowestPace > 0) (KmSplitMath.barShare(s.paceSecPerKm, splits.map { it.paceSecPerKm })).toFloat() else 0f
                    Box(
                        modifier = Modifier.fillMaxWidth(share).height(6.dp).clip(RoundedCornerShape(3.dp))
                            .background(if (best) Palette.textPrimary else Palette.textTertiary),
                    )
                }
                Text(KmSplits.time(s), style = if (best) NoopType.headline else NoopType.subhead, color = Palette.textPrimary)
                Text(s.avgHr?.let { "$it bpm" } ?: "no HR", style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.width(64.dp))
            }
        }
        if (fastest != null && splits.count { it.full } > 1) {
            Text("Fastest: kilometre ${fastest.km}. A longer bar is a faster kilometre.", style = NoopType.caption, color = Palette.textTertiary)
        }
        run?.paceSecPerKm?.let { pace ->
            val km = String.format(java.util.Locale.US, "%.1f", run.runMetres / 1000.0)
            Text(
                "Running only: ${paceLabel(Math.round(pace).toInt())} per km over $km km. The kilometres above cover the whole workout, walking included.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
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
