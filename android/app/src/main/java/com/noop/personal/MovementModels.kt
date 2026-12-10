package com.noop.personal

import com.noop.data.JournalEntry
import com.noop.ui.JOURNAL_DEVICE_ID
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * MovementModels.kt — the pure model behind the fork-only Movement screen.
 *
 * Two separate things live here:
 *
 *  1. QUICK MOVEMENT: short bursts (a ten-minute walk, thirty squats) that are deliberately NOT
 *     workouts. They are kept in their own log so they never touch strain or workout history, and the
 *     goal they serve is "move after each meal".
 *
 *  2. A SESSION in progress: a start time and a sport, nothing more. Finishing one writes an ordinary
 *     manual workout through the app's existing retroactive-workout path, which scores it from the
 *     strap's stored heart rate. So a session needs no live tracking and survives the app being closed.
 *
 * Nothing here touches Android, so the whole file runs in the plain-JVM unit suite.
 */

enum class MoveUnit(val key: String) {
    MINUTES("min"),
    REPS("reps");

    companion object {
        fun fromKey(key: String?): MoveUnit = entries.firstOrNull { it.key == key } ?: REPS
    }
}

/** A one-tap movement type. [id] is the stable key the log stores. */
data class MovePreset(
    val id: String,
    val name: String,
    val unit: MoveUnit,
    val defaultAmount: Int,
    val step: Int,
    val builtIn: Boolean = false,
) {
    /** "20-minute walk" / "30 squats". */
    fun describe(amount: Int): String = when (unit) {
        MoveUnit.MINUTES -> "$amount-minute ${name.lowercase()}"
        MoveUnit.REPS -> "$amount ${name.lowercase()}"
    }

    /** Short button label at the preset's current amount: "Walk · 10 min" / "Squats · 30". */
    fun buttonLabel(amount: Int): String = when (unit) {
        MoveUnit.MINUTES -> "$name · $amount min"
        MoveUnit.REPS -> "$name · $amount"
    }
}

/**
 * The day's three meal slots. The default times are the wearer's own pattern (a last meal in
 * mid-afternoon), so a meal eaten around 15:00 is the day's dinner and not a late lunch. Each is
 * adjustable in Movement settings.
 */
enum class Meal(val key: String, val label: String, val defaultMinute: Int) {
    BREAKFAST("breakfast", "Breakfast", 8 * 60 + 30),
    LUNCH("lunch", "Lunch", 12 * 60 + 45),
    DINNER("dinner", "Dinner", 15 * 60 + 15);

    companion object {
        fun fromKey(key: String?): Meal? = entries.firstOrNull { it.key == key }
    }
}

/** One logged burst. [meal] is the meal it followed, or null for "some other time". */
data class MoveEntry(
    val id: String,
    val presetId: String,
    val label: String,
    val unit: MoveUnit,
    val amount: Int,
    val at: Long, // epoch seconds
    val meal: Meal?,
)

/** A session in progress. [native] marks one started with the app's own live workout tracker, which
 *  this fork only watches (to remind) and never ends itself. */
data class RunningSession(val startMs: Long, val sport: String, val native: Boolean = false)

data class MovementConfig(
    val customPresets: List<MovePreset> = emptyList(),
    /** The amount last logged per preset, so the adjuster opens where the wearer left it. */
    val lastAmounts: Map<String, Int> = emptyMap(),
    val mealMinutes: Map<Meal, Int> = emptyMap(),
    val nudgesEnabled: Boolean = true,
    val nudgeDelayMinutes: Int = DEFAULT_NUDGE_DELAY,
    val sessionReminderMinutes: Int = DEFAULT_SESSION_REMINDER,
) {
    val presets: List<MovePreset> get() = MovementLogic.BUILT_IN + customPresets

    fun preset(id: String): MovePreset? = presets.firstOrNull { it.id == id }

    fun amountFor(preset: MovePreset): Int = (lastAmounts[preset.id] ?: preset.defaultAmount).coerceIn(1, MovementLogic.MAX_AMOUNT)

    /** The usual time of a meal, minute-of-day. */
    fun usualMinute(meal: Meal): Int = (mealMinutes[meal] ?: meal.defaultMinute).coerceIn(0, 24 * 60 - 1)

    companion object {
        const val DEFAULT_NUDGE_DELAY = 15
        const val DEFAULT_SESSION_REMINDER = 90
    }
}

object MovementLogic {

    const val MAX_AMOUNT = 999
    /** How long after a meal a burst still counts as "after" it when guessing the tag. */
    const val AFTER_MEAL_WINDOW_MINUTES = 180
    /** How long to wait before asking again once the wearer says a session is still going. */
    const val STILL_GOING_SNOOZE_MINUTES = 30
    const val DAILY_TARGET = 3

    val BUILT_IN: List<MovePreset> = listOf(
        MovePreset("walk", "Walk", MoveUnit.MINUTES, defaultAmount = 10, step = 5, builtIn = true),
        MovePreset("squats", "Squats", MoveUnit.REPS, defaultAmount = 30, step = 5, builtIn = true),
        MovePreset("push-ups", "Push-ups", MoveUnit.REPS, defaultAmount = 20, step = 5, builtIn = true),
        MovePreset("stairs", "Stairs", MoveUnit.MINUTES, defaultAmount = 5, step = 1, builtIn = true),
    )

    /** Sports offered for a session. Every name is one the app's workout list already knows. */
    val SESSION_SPORTS: List<String> = listOf(
        "Walking", "Running", "Strength", "Cycling", "Yoga", "HIIT", "Stretching", "Other",
    )

    fun dayKey(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(at).atZone(zone).toLocalDate().toString()

    /** Step an amount, never below one step and never above [MAX_AMOUNT]. */
    fun stepAmount(amount: Int, step: Int, up: Boolean): Int {
        val s = step.coerceAtLeast(1)
        return (if (up) amount + s else amount - s).coerceIn(s.coerceAtMost(MAX_AMOUNT), MAX_AMOUNT)
    }

    /**
     * Today's meal times: the usual time, replaced for any meal the wearer said they had just eaten
     * ([overrides] is that day's map of meal -> minute-of-day).
     */
    fun mealTimes(config: MovementConfig, overrides: Map<Meal, Int>): Map<Meal, Int> =
        Meal.entries.associateWith { overrides[it] ?: config.usualMinute(it) }

    /**
     * The meal a burst logged at [nowMinute] most plausibly followed: the latest meal that has already
     * happened today, provided it was within [AFTER_MEAL_WINDOW_MINUTES]. null when none qualifies.
     */
    fun guessMeal(nowMinute: Int, times: Map<Meal, Int>): Meal? =
        times.filter { (_, minute) -> minute <= nowMinute && nowMinute - minute <= AFTER_MEAL_WINDOW_MINUTES }
            .maxByOrNull { it.value }?.key

    /** A second tap this soon after a meal's logged time corrects that meal; later than this it is a new meal. */
    const val SAME_MEAL_MINUTES = 60

    /**
     * Which meal "I've just eaten" refers to: the one whose usual time is closest to now. When that
     * meal was already logged today more than [SAME_MEAL_MINUTES] ago ([loggedToday] is meal ->
     * minute-of-day), this is a new meal and takes the next slot that is still free, so a second meal
     * never overwrites the first. With no free later slot the closest one is kept.
     */
    fun mealJustEaten(nowMinute: Int, config: MovementConfig, loggedToday: Map<Meal, Int> = emptyMap()): Meal {
        val nearest = Meal.entries.minByOrNull { kotlin.math.abs(config.usualMinute(it) - nowMinute) } ?: Meal.LUNCH
        val logged = loggedToday[nearest] ?: return nearest
        if (nowMinute - logged < SAME_MEAL_MINUTES) return nearest
        return Meal.entries.firstOrNull { it.ordinal > nearest.ordinal && it !in loggedToday } ?: nearest
    }

    /** Meals with at least one tagged burst among [entries] (already filtered to one day). */
    fun mealsCovered(entries: List<MoveEntry>): Set<Meal> = entries.mapNotNull { it.meal }.toSet()

    /**
     * Consecutive days with at least one after-meal burst, counted back from [today]. Today counts
     * once it has one; a today that has none yet does not break a run that reached yesterday.
     */
    fun streak(daysWithAfterMeal: Set<String>, today: LocalDate): Int {
        var day = if (today.toString() in daysWithAfterMeal) today else today.minusDays(1)
        var count = 0
        while (day.toString() in daysWithAfterMeal) {
            count++
            day = day.minusDays(1)
        }
        return count
    }

    /** Day keys that have at least one after-meal burst. */
    fun daysWithAfterMeal(entries: List<MoveEntry>, zone: ZoneId = ZoneId.systemDefault()): Set<String> =
        entries.filter { it.meal != null }.map { dayKey(it.at, zone) }.toSet()

    fun entriesOn(entries: List<MoveEntry>, day: String, zone: ZoneId = ZoneId.systemDefault()): List<MoveEntry> =
        entries.filter { dayKey(it.at, zone) == day }.sortedBy { it.at }

    /** A new entry for [preset] at [amount]. The id is the instant plus the preset, unique in practice. */
    fun entry(preset: MovePreset, amount: Int, at: Long, meal: Meal?): MoveEntry =
        MoveEntry("$at-${preset.id}", preset.id, preset.describe(amount), preset.unit, amount, at, meal)

    /** A stable id for a custom preset, never colliding with an existing one. */
    fun newPresetId(existing: Set<String>, name: String): String = MyDayLogic.newId(existing, name)

    /** "47:18" under an hour, "1:02:05" from an hour up. */
    fun formatElapsed(elapsedSeconds: Long): String {
        val s = elapsedSeconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /**
     * The journal row that summarises a day's after-meal movement, filed under the following day by
     * the journal's own convention (see MyDayActions.syncJournal). The count rides in `numericValue`.
     */
    fun journalRow(mealsCoveredCount: Int, journalDay: String): JournalEntry =
        JournalEntry(
            deviceId = JOURNAL_DEVICE_ID,
            day = journalDay,
            question = JOURNAL_QUESTION,
            answeredYes = mealsCoveredCount > 0,
            // The journal's numeric convention: a number accompanies a yes, never a no.
            numericValue = if (mealsCoveredCount > 0) mealsCoveredCount.toDouble() else null,
        )

    const val JOURNAL_QUESTION = "Did you move after meals?"

    /** What the after-meal nudge says. */
    fun nudgeTitle(meal: Meal): String = "Time to move after ${meal.label.lowercase()}"

    fun nudgeBody(streak: Int): String = when {
        streak >= 2 -> "A few minutes keeps your $streak-day run going."
        streak == 1 -> "A few minutes makes it two days in a row."
        else -> "A ten-minute walk or a set of squats is enough."
    }
}

/** JSON encode/decode for the movement config, the log, the day's meal overrides and the session. */
object MovementCodec {

    const val LOG_RETENTION_DAYS = 400

    fun encodeConfig(c: MovementConfig): String {
        val presets = JSONArray()
        for (p in c.customPresets) {
            presets.put(
                JSONObject().put("id", p.id).put("name", p.name).put("unit", p.unit.key)
                    .put("default", p.defaultAmount).put("step", p.step),
            )
        }
        val last = JSONObject()
        for ((id, amount) in c.lastAmounts) last.put(id, amount)
        val meals = JSONObject()
        for ((meal, minute) in c.mealMinutes) meals.put(meal.key, minute)
        return JSONObject()
            .put("presets", presets)
            .put("lastAmounts", last)
            .put("mealMinutes", meals)
            .put("nudgesEnabled", c.nudgesEnabled)
            .put("nudgeDelay", c.nudgeDelayMinutes)
            .put("sessionReminder", c.sessionReminderMinutes)
            .toString()
    }

    fun decodeConfig(raw: String?): MovementConfig {
        if (raw.isNullOrBlank()) return MovementConfig()
        return try {
            val o = JSONObject(raw)
            val presets = ArrayList<MovePreset>()
            val arr = o.optJSONArray("presets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val name = row.optString("name")
                if (id.isBlank() || name.isBlank()) continue
                presets.add(
                    MovePreset(
                        id, name, MoveUnit.fromKey(row.optString("unit")),
                        row.optInt("default", 10).coerceIn(1, MovementLogic.MAX_AMOUNT),
                        row.optInt("step", 5).coerceIn(1, 100),
                    ),
                )
            }
            val last = HashMap<String, Int>()
            o.optJSONObject("lastAmounts")?.let { l -> for (k in l.keys()) last[k] = l.optInt(k, 0) }
            val meals = HashMap<Meal, Int>()
            o.optJSONObject("mealMinutes")?.let { m ->
                for (meal in Meal.entries) if (m.has(meal.key)) meals[meal] = m.optInt(meal.key, meal.defaultMinute)
            }
            MovementConfig(
                customPresets = presets,
                lastAmounts = last.filterValues { it > 0 },
                mealMinutes = meals,
                nudgesEnabled = o.optBoolean("nudgesEnabled", true),
                nudgeDelayMinutes = o.optInt("nudgeDelay", MovementConfig.DEFAULT_NUDGE_DELAY).coerceIn(0, 120),
                sessionReminderMinutes = o.optInt("sessionReminder", MovementConfig.DEFAULT_SESSION_REMINDER).coerceIn(15, 600),
            )
        } catch (_: Exception) {
            MovementConfig()
        }
    }

    fun encodeEntries(entries: List<MoveEntry>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val cutoff = today.minusDays(LOG_RETENTION_DAYS.toLong()).atStartOfDay(zone).toEpochSecond()
        val arr = JSONArray()
        for (e in entries.filter { it.at >= cutoff }.sortedBy { it.at }) {
            val o = JSONObject().put("id", e.id).put("preset", e.presetId).put("label", e.label)
                .put("unit", e.unit.key).put("amount", e.amount).put("at", e.at)
            if (e.meal != null) o.put("meal", e.meal.key)
            arr.put(o)
        }
        return arr.toString()
    }

    fun decodeEntries(raw: String?): List<MoveEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<MoveEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val at = o.optLong("at", 0L)
                if (id.isBlank() || at <= 0L) continue
                out.add(
                    MoveEntry(
                        id, o.optString("preset"), o.optString("label"), MoveUnit.fromKey(o.optString("unit")),
                        o.optInt("amount", 0), at, Meal.fromKey(o.optString("meal")),
                    ),
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** One day's "I've just eaten" times: "yyyy-MM-dd|breakfast=495,lunch=790". Another day decodes empty. */
    fun encodeOverrides(day: String, overrides: Map<Meal, Int>): String =
        day + "|" + overrides.entries.joinToString(",") { "${it.key.key}=${it.value}" }

    fun decodeOverrides(raw: String?, day: String): Map<Meal, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        val parts = raw.split("|", limit = 2)
        if (parts.size != 2 || parts[0] != day) return emptyMap()
        val out = HashMap<Meal, Int>()
        for (pair in parts[1].split(",")) {
            val kv = pair.split("=")
            if (kv.size != 2) continue
            val meal = Meal.fromKey(kv[0]) ?: continue
            val minute = kv[1].toIntOrNull() ?: continue
            if (minute in 0 until 24 * 60) out[meal] = minute
        }
        return out
    }

    fun encodeSession(s: RunningSession): String =
        JSONObject().put("startMs", s.startMs).put("sport", s.sport).put("native", s.native).toString()

    fun decodeSession(raw: String?): RunningSession? {
        if (raw.isNullOrBlank()) return null
        return try {
            val o = JSONObject(raw)
            val start = o.optLong("startMs", 0L)
            val sport = o.optString("sport")
            if (start <= 0L || sport.isBlank()) null else RunningSession(start, sport, o.optBoolean("native", false))
        } catch (_: Exception) {
            null
        }
    }
}
