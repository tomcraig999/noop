package com.noop.personal

import android.content.Context
import android.content.SharedPreferences
import com.noop.data.WhoopRepository
import com.noop.data.WorkoutRow
import com.noop.ui.WorkoutEditing
import java.time.LocalDate
import java.time.LocalTime

/**
 * Persistence for Movement: config, the quick-movement log, today's "I've just eaten" times and the
 * session in progress, in their own SharedPreferences file. Not in Room and not in the `.noopbak`
 * whitelist, for the reasons given in MyDayStore. Finished sessions are ordinary workout rows in the
 * shared database, so those are in the backup.
 */
class MovementStore(private val prefs: SharedPreferences) {

    fun config(): MovementConfig = MovementCodec.decodeConfig(prefs.getString(KEY_CONFIG, null))

    fun saveConfig(config: MovementConfig) {
        prefs.edit().putString(KEY_CONFIG, MovementCodec.encodeConfig(config)).apply()
    }

    fun entries(): List<MoveEntry> = MovementCodec.decodeEntries(prefs.getString(KEY_LOG, null))

    private fun saveEntries(entries: List<MoveEntry>) {
        // commit(): a notification action finishes its broadcast right after this.
        prefs.edit().putString(KEY_LOG, MovementCodec.encodeEntries(entries, LocalDate.now())).commit()
    }

    fun add(entry: MoveEntry) = saveEntries(entries().filterNot { it.id == entry.id } + entry)

    fun remove(id: String) = saveEntries(entries().filterNot { it.id == id })

    /** Today's "I've just eaten" times. Yesterday's are ignored and overwritten. */
    fun overrides(day: String = LocalDate.now().toString()): Map<Meal, Int> =
        MovementCodec.decodeOverrides(prefs.getString(KEY_OVERRIDES, null), day)

    fun setOverride(meal: Meal, minute: Int, day: String = LocalDate.now().toString()) {
        prefs.edit().putString(KEY_OVERRIDES, MovementCodec.encodeOverrides(day, overrides(day) + (meal to minute))).commit()
        // Every "I've just eaten" is also kept in the lasting meal log that the Meals screen reads.
        runCatching {
            val at = LocalDate.parse(day).atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond() + minute * 60L
            saveMeal(MealEvent(at, meal))
        }
    }

    /** Every meal the wearer has logged, kept for [MovementCodec.LOG_RETENTION_DAYS] days. */
    fun meals(): List<MealEvent> = MealCodec.decode(prefs.getString(KEY_MEALS, null))

    /**
     * One-time repair of the meal log written before build 19, when an afternoon meal took the Lunch
     * slot: see [MealCodec.relabelLateLunches]. Runs once, then never again, so a lunch the wearer
     * later logs late on purpose keeps its name.
     */
    fun repairMealLabels() {
        if (prefs.getBoolean(KEY_MEALS_RELABELLED, false)) return
        val fixed = MealCodec.relabelLateLunches(meals())
        prefs.edit().putString(KEY_MEALS, MealCodec.encode(fixed, LocalDate.now())).putBoolean(KEY_MEALS_RELABELLED, true).commit()
    }

    /** Adds a meal, replacing an earlier entry for the same meal on the same day. */
    fun saveMeal(event: MealEvent) {
        prefs.edit().putString(KEY_MEALS, MealCodec.encode(MealCodec.upsert(meals(), event), LocalDate.now())).commit()
    }

    /** Removes today's time for [meal], so its nudge goes back to the usual time. */
    fun clearOverride(meal: Meal, day: String = LocalDate.now().toString()) {
        prefs.edit().putString(KEY_OVERRIDES, MovementCodec.encodeOverrides(day, overrides(day) - meal)).commit()
    }

    /** Every heat session the wearer has logged. */
    fun recoveries(): List<RecoverySession> = RecoveryCodec.decode(prefs.getString(KEY_RECOVERY, null))

    /** Long workouts the wearer has said are right as logged. */
    fun leftAlone(): Set<String> = prefs.getStringSet(KEY_GUARD_LEFT, emptySet()).orEmpty()

    fun leaveAlone(key: String) {
        prefs.edit().putStringSet(KEY_GUARD_LEFT, leftAlone() + key).apply()
    }

    /** Empties the old preferences list once its sessions have been moved into the workout table. */
    fun clearRecoveries() {
        prefs.edit().remove(KEY_RECOVERY).commit()
    }

    fun removeMeal(event: MealEvent) {
        prefs.edit().putString(KEY_MEALS, MealCodec.encode(meals().filterNot { it == event }, LocalDate.now())).commit()
    }

    fun session(): RunningSession? = MovementCodec.decodeSession(prefs.getString(KEY_SESSION, null))

    /** Start, replace or clear the session. Always resets the next-check time (see [sessionNextCheckMs]). */
    fun saveSession(session: RunningSession?) {
        val edit = prefs.edit().remove(KEY_SESSION_NEXT)
        if (session == null) edit.remove(KEY_SESSION) else edit.putString(KEY_SESSION, MovementCodec.encodeSession(session))
        edit.commit()
    }

    /**
     * The earliest moment the "still exercising?" check may next appear, epoch millis, or 0 when none
     * has been asked yet. Set each time the question is shown or answered "Still going", so that
     * re-arming the alarm (on app start or boot) does not ask again straight away.
     */
    fun sessionNextCheckMs(): Long = prefs.getLong(KEY_SESSION_NEXT, 0L)

    fun setSessionNextCheckMs(atMs: Long) {
        prefs.edit().putLong(KEY_SESSION_NEXT, atMs).commit()
    }

    companion object {
        private const val FILE = "personal_movement"
        private const val KEY_CONFIG = "config"
        private const val KEY_LOG = "log"
        private const val KEY_OVERRIDES = "mealOverrides"
        private const val KEY_MEALS = "mealLog"
        private const val KEY_MEALS_RELABELLED = "mealLogRelabelled19"
        private const val KEY_RECOVERY = "recoveryLog"
        private const val KEY_GUARD_LEFT = "guardLeftAlone"
        private const val KEY_SESSION = "session"
        private const val KEY_SESSION_NEXT = "sessionNextCheckMs"

        fun get(context: Context): MovementStore =
            MovementStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
                .also { store -> runCatching { store.repairMealLabels() } }
    }
}

/** The write paths shared by the screens and the notification actions. */
object MovementActions {

    /**
     * Log one burst of [preset] at [amount], remember the amount for next time, and mirror the day's
     * after-meal count into the journal. Returns the entry.
     */
    suspend fun log(
        store: MovementStore,
        repo: WhoopRepository?,
        preset: MovePreset,
        amount: Int,
        meal: Meal?,
        at: Long = System.currentTimeMillis() / 1000L,
    ): MoveEntry {
        val entry = MovementLogic.entry(preset, amount, at, meal)
        store.add(entry)
        val config = store.config()
        store.saveConfig(config.copy(lastAmounts = config.lastAmounts + (preset.id to amount)))
        syncJournal(store, repo)
        return entry
    }

    suspend fun remove(store: MovementStore, repo: WhoopRepository?, id: String) {
        store.remove(id)
        syncJournal(store, repo)
    }

    /** One row for today's after-meal movement, filed under tomorrow (the journal's convention). */
    suspend fun syncJournal(store: MovementStore, repo: WhoopRepository?, today: LocalDate = LocalDate.now()) {
        if (repo == null) return
        val covered = MovementLogic.mealsCovered(MovementLogic.entriesOn(store.entries(), today.toString())).size
        runCatching { repo.upsertJournal(listOf(MovementLogic.journalRow(covered, today.plusDays(1).toString()))) }
    }

    /** Record that the wearer has just eaten: moves that meal's time to now for today. Returns the meal. */
    fun justEaten(store: MovementStore, now: LocalTime = LocalTime.now()): Meal {
        val minute = now.toSecondOfDay() / 60
        val meal = MovementLogic.mealJustEaten(minute, store.config(), store.overrides())
        store.setOverride(meal, minute)
        return meal
    }

    /** What a one-tap "just eaten" recorded, for the confirmation line and its undo. */
    data class Eaten(val meal: Meal, val minute: Int, val event: MealEvent)

    /**
     * The whole of "I've just eaten" in one call, for every one-tap surface (Today, the Quick Settings
     * tile, the launcher shortcut): records the meal at this minute and re-times its after-meal nudge.
     */
    fun justEatenNow(context: android.content.Context, now: LocalTime = LocalTime.now()): Eaten {
        val store = MovementStore.get(context)
        val meal = justEaten(store, now)
        runCatching { MovementReminder.scheduleMeals(context) }
        val minute = now.toSecondOfDay() / 60
        val at = LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond() + minute * 60L
        return Eaten(meal, minute, MealEvent(at, meal))
    }

    /** Moves the meal just recorded [minutes] earlier (never before midnight). */
    fun shiftEaten(context: android.content.Context, eaten: Eaten, minutes: Int): Eaten {
        val store = MovementStore.get(context)
        val minute = (eaten.minute - minutes).coerceAtLeast(0)
        store.setOverride(eaten.meal, minute)
        runCatching { MovementReminder.scheduleMeals(context) }
        return Eaten(eaten.meal, minute, MealEvent(eaten.event.at - (eaten.minute - minute) * 60L, eaten.meal))
    }

    fun undoEaten(context: android.content.Context, eaten: Eaten) {
        val store = MovementStore.get(context)
        store.removeMeal(eaten.event)
        store.clearOverride(eaten.meal)
        runCatching { MovementReminder.scheduleMeals(context) }
    }

    /**
     * The workout row for a finished session, or null when the span is not a valid workout (under a
     * minute, over a day, or ending in the future), which is the app's own rule for typed-in workouts.
     * Stored under the strap source exactly as the Workouts screen's manual entry does.
     */
    fun workoutRow(session: RunningSession, endMs: Long, nowMs: Long = System.currentTimeMillis()): WorkoutRow? =
        WorkoutEditing.buildManualRowFromSpan(
            deviceId = "my-whoop",
            startSeconds = session.startMs / 1000L,
            endSeconds = endMs / 1000L,
            sport = session.sport,
            avgHr = null,
            energyKcal = null,
            nowSeconds = nowMs / 1000L,
        )
}
