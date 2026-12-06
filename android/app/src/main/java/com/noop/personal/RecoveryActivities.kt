package com.noop.personal

import android.content.Context
import com.noop.data.WhoopRepository
import com.noop.data.WorkoutRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/**
 * Sauna, steam room and hot bath as activities in the app's own Start workout flow.
 *
 * They are picked, started and ended exactly like a workout and saved as an ordinary workout row, so
 * the session and its heart rate are recorded and listed where every other session is. What makes
 * them different is decided here, by name: heart rate inside one is left out of Effort (through
 * [RecoveryMask]), and each answers a journal question.
 *
 * The workout table is the one record of these sessions. The mask is rebuilt from it every time the
 * workout list loads, so editing or deleting a session in Workouts changes Effort to match.
 */
object RecoveryActivities {
    /** The activity names, exactly as they appear in the picker and on the saved row. */
    val NAMES: List<String> = RecoveryKind.entries.map { it.label }

    fun kindOf(sport: String?): RecoveryKind? =
        RecoveryKind.entries.firstOrNull { it.label.equals(sport?.trim(), ignoreCase = true) }

    fun isRecovery(sport: String?): Boolean = kindOf(sport) != null

    /** The stored sessions among [rows], as the mask and the journal read them. */
    fun sessions(rows: List<WorkoutRow>): List<RecoverySession> =
        rows.mapNotNull { row -> kindOf(row.sport)?.let { RecoverySession(it, row.startTs, row.endTs) } }

    /**
     * A recovery activity has started being tracked. From this moment its heart rate is read as
     * resting, so Today's Effort does not climb during the session and fall back when it is saved.
     */
    fun onStarted(sport: String, startMs: Long) {
        if (isRecovery(sport)) RecoveryMask.setLive(startMs / 1000L)
    }

    /**
     * A tracked or typed-in session is about to be scored and saved. Adds its window to the mask first,
     * so the session's own Effort is worked out with the heat left out.
     */
    fun onSaving(sport: String, startSeconds: Long, endSeconds: Long) {
        RecoveryMask.setLive(null)
        val kind = kindOf(sport) ?: return
        RecoveryMask.add(RecoverySession(kind, startSeconds, endSeconds))
    }

    /** The tracked session was ended without being kept (too short, or no readings). */
    fun onDiscarded() = RecoveryMask.setLive(null)

    /**
     * The workout list has just been read: rebuild the mask from it and bring the journal answers for
     * today and yesterday in line. Returns true when the set of masked sessions changed, which is the
     * caller's cue to re-score.
     */
    suspend fun sync(context: Context, repo: WhoopRepository, rows: List<WorkoutRow>): Boolean {
        val found = sessions(rows)
        val changed = RecoveryMask.replace(found)
        runCatching { syncJournal(context, repo, found) }
        return changed
    }

    private const val PREFS = "personal_movement"
    private const val KEY_ANSWERED = "recoveryJournalDays"

    /**
     * Writes a yes for each kind done today or yesterday, and turns an earlier yes into a no when the
     * session behind it has since been deleted. A day that never had a session is never written to.
     */
    private suspend fun syncJournal(context: Context, repo: WhoopRepository, found: List<RecoverySession>, zone: ZoneId = ZoneId.systemDefault()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val answered = HashSet(prefs.getStringSet(KEY_ANSWERED, emptySet()).orEmpty())
        val today = LocalDate.now(zone)
        val days = listOf(today.toString(), today.minusDays(1).toString())
        var touched = false
        for (day in days) for (kind in RecoveryKind.entries) {
            val key = "$day|${kind.key}"
            val row = RecoveryLogic.journalRow(kind, found, day, zone)
            if (row.answeredYes || key in answered) {
                repo.upsertJournal(listOf(row))
                touched = if (row.answeredYes) answered.add(key) || touched else answered.remove(key) || touched
            }
        }
        if (touched) prefs.edit().putStringSet(KEY_ANSWERED, answered.filter { k -> days.any { k.startsWith(it) } }.toSet()).apply()
    }

    /**
     * One-time move of the sessions build 13 kept in the fork's own preferences into the workout table,
     * so there is a single record. Safe to call on every start: it does nothing once the old list is empty.
     */
    suspend fun migrate(context: Context, repo: WhoopRepository) {
        val store = MovementStore.get(context)
        val old = store.recoveries()
        if (old.isEmpty()) return
        val now = System.currentTimeMillis() / 1000L
        val rows = old.mapNotNull { row(it, now) }
        runCatching { repo.upsertWorkouts(rows) }.onSuccess { store.clearRecoveries() }
    }

    /** Reads the stored sessions into the mask when the app starts, off the main thread. */
    fun loadAtStart(context: Context, repo: () -> WhoopRepository, deviceId: () -> String) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val r = repo()
                migrate(context, r)
                val now = System.currentTimeMillis() / 1000L
                RecoveryMask.replace(sessions(r.workoutsUnion(deviceId(), now - 400L * 86_400L, now)))
            }
        }
    }

    /** The workout row for a session logged after the fact, or null when it is not a valid span. */
    fun row(session: RecoverySession, nowSeconds: Long = System.currentTimeMillis() / 1000L): WorkoutRow? =
        com.noop.ui.WorkoutEditing.buildManualRowFromSpan(
            deviceId = BP_DEVICE_ID,
            startSeconds = session.start,
            endSeconds = session.end,
            sport = session.kind.label,
            avgHr = null,
            energyKcal = null,
            nowSeconds = nowSeconds,
        )
}
