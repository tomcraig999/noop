package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.noop.data.WorkoutRow
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.WorkoutEditing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What saving a heat cut writes: [replacement] takes the original's place, [added] are new rows. */
data class HeatCutPlan(val replacement: WorkoutRow, val added: List<WorkoutRow>)

/**
 * Turning a saved workout into a sauna, steam room or hot bath, or cutting one out of it.
 *
 * A heat session saved inside a generic "Workout" has its raised heart rate scored as training. Once
 * the stretch is its own row named Sauna, the mask in RecoveryActivities reads it as rest. Nothing is
 * lost: the time either side stays a workout under its old name, and the rows are ordinary workout
 * rows that can be edited or deleted in the list like any other.
 */
object HeatCut {
    /** A piece of the original shorter than this either side of the heat is not worth keeping as a row. */
    const val MIN_PIECE_SECONDS = 5 * 60L
    const val DEFAULT_HEAT_SECONDS = 20 * 60L
    const val STEP_SECONDS = 5 * 60L

    /** Only a workout the list lets the wearer edit can be changed: a detected or hand-logged one. */
    fun canCut(row: WorkoutRow): Boolean {
        if (RecoveryActivities.isRecovery(row.sport)) return false
        return when (WorkoutEditing.classify(row.source)) {
            com.noop.ui.WorkoutSource.DETECTED, com.noop.ui.WorkoutSource.MANUAL -> true
            else -> false
        }
    }

    /** Where the dialog opens: the last twenty minutes, or the whole of a short workout. */
    fun defaultWindow(row: WorkoutRow): Pair<Long, Long> =
        if (row.endTs - row.startTs <= DEFAULT_HEAT_SECONDS + MIN_PIECE_SECONDS) row.startTs to row.endTs
        else (row.endTs - DEFAULT_HEAT_SECONDS) to row.endTs

    /** [from]..[to] kept inside the workout, in order, and at least a minute long. */
    fun clamp(row: WorkoutRow, from: Long, to: Long): Pair<Long, Long> {
        val a = from.coerceIn(row.startTs, row.endTs - 60L)
        val b = to.coerceIn(a + 60L, row.endTs)
        return a to b
    }

    private fun piece(row: WorkoutRow, start: Long, end: Long, sport: String, now: Long): WorkoutRow? =
        WorkoutEditing.buildManualRowFromSpan(
            deviceId = row.deviceId, startSeconds = start, endSeconds = end, sport = sport,
            avgHr = null, energyKcal = null, nowSeconds = now,
        )?.copy(notes = row.notes)

    /**
     * The rows that replace [row] when [from]..[to] of it becomes a [kind] session. Figures that
     * described the whole stretch (heart rate, effort, calories) are left empty on every piece, and the
     * app works them out again from the strap's heart rate for each piece's own window. null when the
     * window is not a valid span.
     */
    fun plan(row: WorkoutRow, kind: RecoveryKind, from: Long, to: Long, nowSeconds: Long = System.currentTimeMillis() / 1000L): HeatCutPlan? {
        val (a, b) = clamp(row, from, to)
        val heat = piece(row, a, b, kind.label, nowSeconds) ?: return null
        val before = if (a - row.startTs >= MIN_PIECE_SECONDS) piece(row, row.startTs, a, WorkoutEditing.displaySport(row.sport), nowSeconds) else null
        val after = if (row.endTs - b >= MIN_PIECE_SECONDS) piece(row, b, row.endTs, WorkoutEditing.displaySport(row.sport), nowSeconds) else null
        // The piece that starts where the original did takes its place, so the save path retires the
        // original exactly once; with no "before" piece that is the heat session itself.
        return if (before != null) HeatCutPlan(before, listOfNotNull(heat, after)) else HeatCutPlan(heat, listOfNotNull(after))
    }

    /** "Sauna 15:41 to 16:01. Workout stays 14:28 to 15:41." */
    fun summary(plan: HeatCutPlan, clock: (Long) -> String): String =
        (listOf(plan.replacement) + plan.added).sortedBy { it.startTs }.joinToString(". ") { r ->
            "${r.sport} ${clock(r.startTs)} to ${clock(r.endTs)}"
        } + "."
}

/** The workout whose heat dialog is open. One at a time; set by the row menu, cleared by the dialog. */
object HeatCutTarget {
    var row by mutableStateOf<WorkoutRow?>(null)
}

/** Drawn once by the Workouts screen. [onSave] is the list's own save, called once per row. */
@Composable
fun HeatCutDialogHost(onSave: (row: WorkoutRow, replacing: WorkoutRow?) -> Unit) {
    val row = HeatCutTarget.row ?: return
    val zone = remember { ZoneId.systemDefault() }
    val clockFormat = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val clock: (Long) -> String = { Instant.ofEpochSecond(it).atZone(zone).format(clockFormat) }
    var kind by remember(row) { mutableStateOf(RecoveryKind.SAUNA) }
    var window by remember(row) { mutableStateOf(HeatCut.defaultWindow(row)) }
    val plan = HeatCut.plan(row, kind, window.first, window.second)

    Dialog(onDismissRequest = { HeatCutTarget.row = null }) {
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                PersonalCardLabel("Heat session in this workout")
                Text(
                    "${WorkoutEditing.displaySport(row.sport)}, ${clock(row.startTs)} to ${clock(row.endTs)}. " +
                        "Mark the part that was heat. Its heart rate then counts as rest, not effort.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for (option in RecoveryKind.entries) {
                        PersonalChip(option.label, selected = option == kind, modifier = Modifier.weight(1f)) { kind = option }
                    }
                }
                StepRow("From", clock(window.first)) { delta ->
                    window = HeatCut.clamp(row, window.first + delta, window.second)
                }
                StepRow("To", clock(window.second)) { delta ->
                    window = HeatCut.clamp(row, window.first, window.second + delta)
                }
                NoopButton(text = "Whole workout", kind = NoopButtonKind.Secondary, fullWidth = true) {
                    window = row.startTs to row.endTs
                }
                if (plan != null) {
                    Text("This saves: " + HeatCut.summary(plan, clock), style = NoopType.subhead, color = Palette.textPrimary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) { HeatCutTarget.row = null }
                    NoopButton(text = "Save", modifier = Modifier.weight(1f)) {
                        if (plan != null) {
                            onSave(plan.replacement, row)
                            plan.added.forEach { onSave(it, null) }
                        }
                        HeatCutTarget.row = null
                    }
                }
            }
        }
    }
}

@Composable
private fun StepRow(label: String, value: String, onStep: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = NoopType.caption, color = Palette.textTertiary)
            Text(value, style = NoopType.headline, color = Palette.textPrimary)
        }
        NoopButton(text = "−5 min", kind = NoopButtonKind.Secondary) { onStep(-HeatCut.STEP_SECONDS) }
        NoopButton(text = "+5 min", kind = NoopButtonKind.Secondary) { onStep(HeatCut.STEP_SECONDS) }
    }
}
