package com.noop.personal

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.noop.analytics.LabMarkerCategory
import com.noop.data.DailyMetric
import com.noop.data.JournalEntry
import com.noop.data.WhoopRepository
import com.noop.data.WorkoutRow
import com.noop.ui.JOURNAL_DEVICE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Everything one export is built from, already read out of the database and the fork's stores. */
data class ExportInput(
    val generatedAt: LocalDateTime,
    val periodDays: Int,
    val age: Int,
    val sex: String,
    val days: List<DailyMetric>,
    val workouts: List<WorkoutRow>,
    val readings: List<BpReading>,
    val stack: MyDayConfig,
    val takenLog: Map<String, Map<String, Long>>,
    val moves: List<MoveEntry>,
    val meals: List<MealEvent>,
    val journal: List<JournalEntry>,
    /** The running part of each GPS workout, and the morning 1 to 5 rating by day. */
    val runs: List<PaceRun> = emptyList(),
    val feel: Map<String, Int> = emptyMap(),
    /** Plain-English lines already worked out elsewhere: this week's report and the meal findings. */
    val summaryLines: List<String>,
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Each night's main sleep: the day it ended, then start and end in epoch seconds. */
    val sleeps: List<Triple<String, Long, Long>> = emptyList(),
    /** Journal questions the app answers by itself. */
    val automaticQuestions: Set<String> = emptySet(),
    /**
     * Questions answered by hand on some days and by the app on others (a sauna with or without a
     * logged session, late eating with or without a logged meal), so the question alone does not say
     * who wrote an answer. [appWrittenAnswers] holds "day|question" for each one the app wrote.
     */
    val mixedQuestions: Set<String> = emptySet(),
    val appWrittenAnswers: Set<String> = emptySet(),
    /** The Effort log-map denominator in use, for the daily load figure. null leaves load out. */
    val loadDenominator: Double? = null,
    /** Imported scale readings by day, and the strength trainer's sessions with its exercise library. */
    val body: List<BodyDay> = emptyList(),
    val strength: List<DoneSession> = emptyList(),
    val exercises: List<Exercise> = emptyList(),
    val food: List<FoodEntry> = emptyList(),
    /** The dishes behind the food log, and what one dose of each supplement contains, for the finer breakdown. */
    val dishes: List<Dish> = emptyList(),
    val supplementContents: Map<String, SupplementContent> = emptyMap(),
)

/** One day's imported scale reading. Either figure may be missing. */
data class BodyDay(val day: String, val weightKg: Double?, val bodyFatPct: Double?)

/**
 * Builds the file an AI agent reads: a short guide in plain English, then every figure as one JSON
 * object. One file, in a format any agent can open, with nothing left for it to guess: every field
 * says what it is and in what unit, and the notes say which numbers are this app's own scores.
 */
object AiExportBuilder {
    const val FILE_NAME = "noop-export.md"
    val PERIODS: List<Int> = listOf(30, 90, 180, 365)
    const val DEFAULT_PERIOD = 90

    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private fun iso(seconds: Long, zone: ZoneId): String =
        Instant.ofEpochSecond(seconds).atZone(zone).toLocalDateTime().withNano(0).toString()

    val NOTES: List<String> = listOf(
        "All data is one person's, recorded by a WHOOP strap and scored on their phone by the NOOP app, plus what they logged by hand.",
        "recovery_pct, effort and the sleep figures are NOOP's own calculations. They are not WHOOP's scores and should not be compared with WHOOP's published averages.",
        "effort is on a 0 to 100 scale, for a day and for a single workout alike. It is logarithmic: the first active minutes count for most of it, so days differ less in effort than in the work done.",
        "load is the same heart-rate work before that logarithm: twice the work is twice the load. Use load, not effort, to compare how hard two days or two workouts were. A day whose effort was imported from WHOOP has only a rough load.",
        "sleep_efficiency_pct is the share of time in bed spent asleep, as a percentage.",
        "The journal is grouped by question: yes_days and no_days list the days each answer is filed under. A day in neither list was not answered, which is not a no.",
        "written_by_app true means the app recorded every answer to that question itself (a ticked supplement, a logged walk); false means the person answered by hand; \"some\" means both happened, and app_written_days lists the days the app wrote. A supplement not yet ticked today has no entry until the day is over.",
        "runs holds the running part of each GPS workout: the walk before and after is left out, so running_pace_sec_per_km is the pace actually run. A workout's own minutes and distance_m cover the whole workout, walking included.",
        "morning_feel is the wearer's own 1 (rough) to 5 (great) rating of how they felt that morning, given before looking at Recovery.",
        "Meals are named by the slot they were logged in (Breakfast, Lunch, Dinner), not by what was eaten. last_of_day true marks the day's final meal: one logged as Dinner, or eaten from 14:00 on. A day with no such meal has no last_of_day entry, which means it was not logged, not that nothing was eaten.",
        "A night's figures (sleep, hrv_ms, resting_hr, recovery_pct) are filed under the day the night ended.",
        "A journal answer is filed under the day AFTER the thing it describes, which is the app's convention: something done on the 3rd appears under the 4th.",
        "Workouts named Sauna, Steam room or Hot bath are heat sessions. Their heart rate is left out of effort.",
        "body holds weigh-ins imported from a bathroom scale's app, one entry per day weighed. body_fat_pct is the scale's own estimate from a small current through the feet: it moves with hydration, so follow its trend over weeks, not single readings.",
        "strength holds sessions from the app's strength trainer, as the wearer logged them set by set. A set with no weight_kg was bodyweight. A set with seconds was a hold. The same session also appears in workouts, where its heart rate and load are.",
        "Times are local to the person. Empty or missing fields mean the app has no value, not zero.",
        "food is what the person logged eating, from their own list of usual dishes. Each dish's figures are an estimate for a usual portion (food tables, a product label, or an AI estimate from a photo), so treat totals as good to roughly 15 to 20 percent. A day with food logged may still be missing a meal.",
        "food.nutrients is a finer breakdown of the same day (amino acids, kinds of fat, sugars, vitamins, minerals), including supplements ticked that day. Keys end in their unit (g, mg, ug for micrograms). These are AI estimates from typical food composition and are rougher than the calorie and macro figures; nutrients_do_not_include names anything eaten or taken that is missing from them.",
    )

    /**
     * Whether the app wrote a journal answer. For a question answered both ways that is only true
     * where there is a record of the app writing it; every other answer was given by hand.
     */
    fun writtenByApp(day: String, question: String, input: ExportInput): Boolean =
        if (question in input.mixedQuestions) "$day|$question" in input.appWrittenAnswers
        else question in input.automaticQuestions

    private fun runsJson(input: ExportInput, cutoffKey: String, zone: ZoneId): JSONArray {
        val out = JSONArray()
        for (r in input.runs.sortedBy { it.startMs }) {
            val pace = r.paceSecPerKm ?: continue
            if (MealInsights.dayKey(r.startMs / 1000L, zone) < cutoffKey) continue
            val o = JSONObject().put("start", iso(r.startMs / 1000L, zone))
                .put("running_minutes", round1(r.runSeconds / 60.0))
                .put("running_km", Math.round(r.runMetres / 10.0) / 100.0)
                .put("running_pace_sec_per_km", Math.round(pace))
                .put("goal_pace_sec_per_km", r.targetSecPerKm)
            r.bestKmSeconds?.let { o.put("fastest_km_sec", it) }
            out.put(o)
        }
        return out
    }

    private fun bodyJson(input: ExportInput, cutoffKey: String): JSONArray {
        val out = JSONArray()
        for (b in input.body.sortedBy { it.day }) {
            if (b.day < cutoffKey || (b.weightKg == null && b.bodyFatPct == null)) continue
            val o = JSONObject().put("day", b.day)
            b.weightKg?.let { o.put("weight_kg", round1(it)) }
            b.bodyFatPct?.let { o.put("body_fat_pct", round1(it)) }
            out.put(o)
        }
        return out
    }

    private fun strengthJson(input: ExportInput, cutoffKey: String, zone: ZoneId): JSONArray {
        val byId = input.exercises.associateBy { it.id }
        val out = JSONArray()
        for (s in input.strength.sortedBy { it.startMs }) {
            if (MealInsights.dayKey(s.startMs / 1000L, zone) < cutoffKey) continue
            val list = JSONArray()
            // Exercises in the order they were first done; a set keeps its place within its exercise.
            for ((id, sets) in s.sets.groupBy { it.exerciseId }) {
                val exercise = byId[id]
                val setsJson = JSONArray()
                for (set in sets) {
                    val o = JSONObject()
                    set.weightKg?.let { o.put("weight_kg", it) }
                    o.put(if (exercise?.timed == true) "seconds" else "reps", set.reps)
                    setsJson.put(o)
                }
                val e = JSONObject().put("exercise", exercise?.name ?: id)
                exercise?.let { e.put("area", it.slot.area.label).put("movement", it.slot.label).put("each_side", it.oneSided) }
                list.put(e.put("sets", setsJson))
            }
            out.put(
                JSONObject().put("start", iso(s.startMs / 1000L, zone)).put("end", iso(s.endMs / 1000L, zone))
                    .put("place", s.place.label).put("focus", s.focus.label).put("planned_minutes", s.minutes)
                    .put("exercises", list),
            )
        }
        return out
    }

    /** One plain line on the newest weigh-in and its change over about a month, or null with no weight. */
    fun bodyLine(body: List<BodyDay>): String? {
        val weights = body.filter { it.weightKg != null }.sortedBy { it.day }
        val newest = weights.lastOrNull() ?: return null
        val date = runCatching { LocalDate.parse(newest.day) }.getOrNull() ?: return null
        val earlier = weights.dropLast(1).mapNotNull { b -> runCatching { LocalDate.parse(b.day) }.getOrNull()?.let { it to b } }
            .minByOrNull { Math.abs(java.time.temporal.ChronoUnit.DAYS.between(it.first, date) - 30L) }
            ?.takeIf { Math.abs(java.time.temporal.ChronoUnit.DAYS.between(it.first, date) - 30L) <= 10L }
        val sb = StringBuilder("Body: weight ${BodyLogic.number(newest.weightKg!!)} kg on ${newest.day}")
        if (earlier != null) {
            val days = java.time.temporal.ChronoUnit.DAYS.between(earlier.first, date)
            sb.append(" (${BodyLogic.signed(newest.weightKg - earlier.second.weightKg!!)} kg in $days days)")
        }
        sb.append('.')
        body.filter { it.bodyFatPct != null }.maxByOrNull { it.day }?.let { sb.append(" Body fat ${BodyLogic.number(it.bodyFatPct!!)}% on ${it.day}.") }
        return sb.toString()
    }

    private fun feelJson(input: ExportInput, cutoffKey: String): JSONArray {
        val out = JSONArray()
        for ((day, rating) in input.feel.toSortedMap()) if (day >= cutoffKey) out.put(JSONObject().put("day", day).put("rating", rating))
        return out
    }

    fun json(input: ExportInput): JSONObject {
        val zone = input.zone
        val cutoffDay = input.generatedAt.toLocalDate().minusDays(input.periodDays.toLong())
        val cutoffKey = cutoffDay.toString()
        val cutoffTs = cutoffDay.atStartOfDay(zone).toEpochSecond()

        val sleepByDay = input.sleeps.associate { it.first to (it.second to it.third) }
        val daily = JSONArray()
        for (d in input.days.filter { it.day >= cutoffKey }.sortedBy { it.day }) {
            val o = JSONObject().put("day", d.day)
            d.recovery?.let { o.put("recovery_pct", round1(it)) }
            d.strain?.let { o.put("effort", round1(it)) }
            input.loadDenominator?.let { den -> d.strain?.let { o.put("load", Math.round(LoadMath.fromEffort(it, den))) } }
            d.totalSleepMin?.let { o.put("sleep_min", Math.round(it)) }
            PersonalData.efficiencyPercent(d.efficiency)?.let { o.put("sleep_efficiency_pct", round1(it)) }
            sleepByDay[d.day]?.let { (start, end) -> o.put("sleep_start", iso(start, zone)).put("sleep_end", iso(end, zone)) }
            d.deepMin?.let { o.put("deep_min", Math.round(it)) }
            d.remMin?.let { o.put("rem_min", Math.round(it)) }
            d.lightMin?.let { o.put("light_min", Math.round(it)) }
            d.restingHr?.let { o.put("resting_hr", it) }
            d.avgHrv?.let { o.put("hrv_ms", round1(it)) }
            d.respRateBpm?.let { o.put("breaths_per_min", round1(it)) }
            d.skinTempDevC?.let { o.put("skin_temp_deviation_c", round1(it)) }
            d.steps?.let { o.put("steps", it) }
            daily.put(o)
        }

        val workouts = JSONArray()
        for (w in input.workouts.filter { it.endTs >= cutoffTs }.sortedBy { it.startTs }) {
            val o = JSONObject()
                .put("start", iso(w.startTs, zone))
                .put("end", iso(w.endTs, zone))
                .put("activity", w.sport)
                .put("minutes", Math.round((w.endTs - w.startTs) / 60.0))
                .put("heat_session", RecoveryActivities.isRecovery(w.sport))
            w.avgHr?.let { o.put("avg_hr", it) }
            w.maxHr?.let { o.put("max_hr", it) }
            w.strain?.let { o.put("effort", round1(it)) }
            input.loadDenominator?.let { den -> w.strain?.let { o.put("load", Math.round(LoadMath.fromEffort(it, den))) } }
            w.energyKcal?.let { o.put("kcal", Math.round(it)) }
            w.distanceM?.let { o.put("distance_m", Math.round(it)) }
            workouts.put(o)
        }

        val bp = JSONArray()
        for (r in input.readings.filter { it.takenAt >= cutoffTs }.sortedBy { it.takenAt }) {
            val o = JSONObject().put("at", iso(r.takenAt, zone)).put("systolic", r.systolic).put("diastolic", r.diastolic)
            r.pulse?.let { o.put("pulse", it) }
            r.note?.takeIf { it.isNotBlank() }?.let { o.put("note", it) }
            bp.put(o)
        }

        val names = input.stack.supplements.associate { it.id to it.name }
        val stack = JSONArray()
        for (s in input.stack.supplements) {
            stack.put(JSONObject().put("name", s.name).put("dose", s.dose).put("when", s.slot.label))
        }
        val taken = JSONObject()
        for ((day, ticks) in input.takenLog.filterKeys { it >= cutoffKey }.toSortedMap()) {
            val list = JSONArray()
            ticks.keys.mapNotNull { names[it] }.sorted().forEach { list.put(it) }
            if (list.length() > 0) taken.put(day, list)
        }

        val moves = JSONArray()
        for (m in input.moves.filter { it.at >= cutoffTs }.sortedBy { it.at }) {
            val o = JSONObject().put("at", iso(m.at, zone)).put("what", m.label).put("amount", m.amount)
                .put("unit", if (m.unit == MoveUnit.MINUTES) "minutes" else "reps")
            m.meal?.let { o.put("after_meal", it.label) }
            moves.put(o)
        }

        val meals = JSONArray()
        for (e in input.meals.filter { it.at >= cutoffTs }.sortedBy { it.at }) {
            val o = JSONObject().put("at", iso(e.at, zone)).put("meal", e.meal.label)
            if (MealInsights.lastMeal(input.meals, MealInsights.dayKey(e.at, zone), zone) == e) o.put("last_of_day", true)
            meals.put(o)
        }

        // One object per question, with the days it was answered yes and no, in place of one object
        // per answer: the same information in about a fifth of the space, which matters to an agent
        // reading the whole file.
        val journal = JSONArray()
        for ((question, rows) in input.journal.filter { it.day >= cutoffKey }.groupBy { it.question }.toSortedMap()) {
            val sorted = rows.sortedBy { it.day }
            val o = JSONObject().put("question", question)
            o.put("yes_days", JSONArray(sorted.filter { it.answeredYes }.map { it.day }))
            o.put("no_days", JSONArray(sorted.filterNot { it.answeredYes }.map { it.day }))
            val byApp = sorted.filter { writtenByApp(it.day, question, input) }.map { it.day }
            when {
                byApp.isEmpty() -> o.put("written_by_app", false)
                byApp.size == sorted.size -> o.put("written_by_app", true)
                else -> o.put("written_by_app", "some").put("app_written_days", JSONArray(byApp))
            }
            val numbers = JSONObject()
            sorted.forEach { r -> r.numericValue?.let { numbers.put(r.day, it) } }
            if (numbers.length() > 0) o.put("numbers", numbers)
            journal.put(o)
        }

        val notes = JSONArray()
        NOTES.forEach { notes.put(it) }
        return JSONObject()
            .put("generated", input.generatedAt.format(STAMP))
            .put("period_days", input.periodDays)
            .put("notes", notes)
            .put("person", JSONObject().put("age", input.age).put("sex", input.sex))
            .put("daily", daily)
            .put("workouts", workouts)
            .put("blood_pressure", bp)
            .put("supplements", JSONObject().put("stack", stack).put("taken_by_day", taken))
            .put("movement", moves)
            .put("meals", meals)
            .put("runs", runsJson(input, cutoffKey, zone))
            .put("morning_feel", feelJson(input, cutoffKey))
            .put("body", bodyJson(input, cutoffKey))
            .put("strength", strengthJson(input, cutoffKey, zone))
            .put("food", foodJson(input, cutoffKey, zone))
            .put("journal", journal)
    }

    /** The whole file: a guide a person or an agent can read, then the data. */
    fun build(input: ExportInput): String {
        val data = json(input)
        val sb = StringBuilder()
        sb.append("# NOOP data export\n\n")
        sb.append("Generated ${input.generatedAt.format(STAMP)}. Covers the last ${input.periodDays} days.\n\n")
        sb.append("## How to read this\n\n")
        NOTES.forEach { sb.append("- ").append(it).append('\n') }
        sb.append('\n')
        if (input.summaryLines.isNotEmpty()) {
            sb.append("## What the app already worked out\n\n")
            input.summaryLines.forEach { sb.append("- ").append(it).append('\n') }
            sb.append('\n')
        }
        sb.append("## What is in the data\n\n")
        for (key in listOf("daily", "workouts", "blood_pressure", "movement", "meals", "body", "strength", "food", "journal")) {
            sb.append("- `").append(key).append("`: ").append(data.getJSONArray(key).length())
                .append(if (key == "journal") " questions\n" else " entries\n")
        }
        sb.append("- `supplements`: a stack of ").append(input.stack.supplements.size).append(", with what was ticked each day\n\n")
        sb.append("## Data\n\n```json\n").append(data.toString(1)).append("\n```\n")
        return sb.toString()
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

    /** One object per day with food logged: the day's totals, the energy split, and what was eaten when. */
    internal fun foodJson(input: ExportInput, cutoffKey: String, zone: ZoneId): JSONArray {
        val out = JSONArray()
        val byDay = input.food.groupBy { java.time.Instant.ofEpochSecond(it.at).atZone(zone).toLocalDate().toString() }
        for (day in byDay.keys.filter { it >= cutoffKey }.sorted()) {
            val d = FoodLogic.day(input.food, day, zone)
            val o = JSONObject().put("day", day).put("kcal", Math.round(d.total.kcal)).put("protein_g", round1(d.total.protein))
                .put("carbs_g", round1(d.total.carbs)).put("fat_g", round1(d.total.fat)).put("fibre_g", round1(d.total.fibre))
            d.split?.let { (p, c, f) -> o.put("protein_pct_of_energy", p).put("carbs_pct_of_energy", c).put("fat_pct_of_energy", f) }
            val items = JSONArray()
            for (e in d.entries) {
                items.put(
                    JSONObject().put("time", java.time.Instant.ofEpochSecond(e.at).atZone(zone).toLocalTime().withSecond(0).withNano(0).toString())
                        .put("what", e.name).put("eaten_as", e.slot.key).put("portions", e.amount).put("kcal", Math.round(e.macros.kcal)),
                )
            }
            // Amino acids, fats, sugars, vitamins and minerals: food by its dish's breakdown, plus one dose of each supplement ticked that day.
            val taken = input.takenLog[day]?.keys.orEmpty()
            val detail = FoodNutrients.day(d.entries, input.dishes, input.stack.supplements.filter { it.id in taken }.map { it.name to FoodNutrients.contentFor(it, input.supplementContents) })
            if (detail.totals.isNotEmpty()) {
                val nutrients = JSONObject()
                for (n in FoodNutrients.ALL) detail.totals[n.key]?.let { nutrients.put(n.key, Math.round(it * 100.0) / 100.0) }
                o.put("nutrients", nutrients)
                if (detail.fromSupplements.isNotEmpty()) o.put("of_which_supplements", JSONObject().apply { for ((k, v) in detail.fromSupplements) put(k, Math.round(v * 100.0) / 100.0) })
                val left = detail.foodsWithout + detail.supplementsWithout
                if (left.isNotEmpty()) o.put("nutrients_do_not_include", org.json.JSONArray(left))
            }
            out.put(o.put("items", items))
        }
        return out
    }
}

/** Where the export goes and how the last attempt went. Kept in the fork's own preferences. */
class AiExportStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("personal_export", Context.MODE_PRIVATE)

    var target: String?
        get() = prefs.getString("target", null)
        set(v) = prefs.edit().putString("target", v).apply()
    var daily: Boolean
        get() = prefs.getBoolean("daily", true)
        set(v) = prefs.edit().putBoolean("daily", v).apply()
    var periodDays: Int
        get() = prefs.getInt("period", AiExportBuilder.DEFAULT_PERIOD)
        set(v) = prefs.edit().putInt("period", v).apply()
    var lastSavedMs: Long
        get() = prefs.getLong("lastSaved", 0L)
        set(v) = prefs.edit().putLong("lastSaved", v).apply()
    var lastSavedDay: String?
        get() = prefs.getString("lastSavedDay", null)
        set(v) = prefs.edit().putString("lastSavedDay", v).apply()
    /** Why the last write to the chosen file failed; null after a success. */
    var lastError: String?
        get() = prefs.getString("lastError", null)
        set(v) = prefs.edit().putString("lastError", v).apply()
}

/** What happened when the export was written to the chosen file. */
sealed class ExportResult {
    data class Saved(val bytes: Int) : ExportResult()
    data class Failed(val reason: String) : ExportResult()
    data object NoTarget : ExportResult()
}

object AiExporter {

    /** Reads everything and builds the file's text. */
    suspend fun generate(context: Context, repo: WhoopRepository): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val zone = ZoneId.systemDefault()
        val store = AiExportStore(app)
        val period = store.periodDays
        val today = LocalDate.now()
        val from = today.minusDays(period.toLong())
        val now = System.currentTimeMillis() / 1000L
        val deviceId = (app as? com.noop.NoopApplication)?.activeDeviceId ?: BP_DEVICE_ID
        val days = withTimeoutOrNull(5_000L) { repo.recentDaysMergedFlow(deviceId).first() }.orEmpty()
        val workouts = runCatching { repo.workoutsUnion(deviceId, from.atStartOfDay(zone).toEpochSecond(), now) }.getOrDefault(emptyList())
        val readings = runCatching {
            BpLogic.readings(repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
        }.getOrDefault(emptyList())
        val journal = runCatching { repo.journal(JOURNAL_DEVICE_ID, from.toString(), today.plusDays(1).toString()) }.getOrDefault(emptyList())
        val myDay = MyDayStore.get(app)
        val movement = MovementStore.get(app)
        val profile = com.noop.ui.ProfileStore.from(app)

        val summary = ArrayList<String>()
        runCatching {
            PersonalWeekNotifier.sections(app, repo, today).forEach { s ->
                summary.add("This week, ${s.title.lowercase()}: ${s.headline}. " + s.lines.joinToString(" "))
            }
        }
        runCatching {
            val nights = PersonalData.nights(repo, deviceId, days, zone)
            val analysis = PersonalData.meals(repo, deviceId, movement.meals(), movement.entries(), nights, zone)
            summary.addAll(PersonalCoachContext.mealLines(MealInsights.compare(analysis.responses), MealInsights.split(analysis.nights)))
        }

        // Imported scale readings: weight sits on the imported daily rows, body fat in the metric series.
        val body = runCatching {
            val weights = LinkedHashMap<String, Double>()
            val fat = LinkedHashMap<String, Double>()
            val direct = LinkedHashMap<String, Double>()
            for (source in listOf("health-connect", "apple-health")) {
                repo.appleDaily(source, "0000-01-01", "9999-12-31").forEach { r -> r.weightKg?.let { weights.putIfAbsent(r.day, it) } }
                repo.metricSeries(source, "body_fat", "0000-00-00", "9999-99-99").forEach { fat.putIfAbsent(it.day, it.value) }
            }
            // Weigh-ins read straight from the scale fill days no other app reported; the last of a day stands for it.
            for (w in ScaleStore(context).weighIns()) {
                direct[java.time.Instant.ofEpochMilli(w.atMs).atZone(ZoneId.systemDefault()).toLocalDate().toString()] = w.weightKg
            }
            for ((day, kg) in direct) weights.putIfAbsent(day, kg)
            // Body fat worked out from the scale's resistance, for days no other app gave one: the same
            // figure the Body screen shows, DEXA correction included.
            val scaleStore = ScaleStore(context)
            val profile = com.noop.ui.ProfileStore.from(context).let { ScaleBody.Profile(it.heightCm, it.sex) }
            val scaleOffset = ScaleBody.correction(scaleStore.scan, scaleStore.tapes().lastOrNull(), scaleStore.weighIns(), profile).offset
            for (w in scaleStore.weighIns()) {
                val e = ScaleBody.estimate(w, profile, scaleOffset) ?: continue
                fat.putIfAbsent(java.time.Instant.ofEpochMilli(w.atMs).atZone(ZoneId.systemDefault()).toLocalDate().toString(), e.bodyFatPct)
            }
            (weights.keys + fat.keys).toSortedSet().map { BodyDay(it, weights[it], fat[it]) }
        }.getOrDefault(emptyList())
        AiExportBuilder.bodyLine(body.filter { it.day >= from.toString() })?.let { summary.add(it) }
        val strengthStore = StrengthStore(app)

        AiExportBuilder.build(
            ExportInput(
                generatedAt = LocalDateTime.now(), periodDays = period, age = profile.age, sex = profile.sex,
                days = days, workouts = workouts, readings = readings, stack = myDay.config(), takenLog = myDay.log(),
                moves = movement.entries(), meals = movement.meals(), journal = journal, summaryLines = summary, zone = zone,
                runs = VoiceStore(app).runs(), feel = FeelStore(app).ratings(),
                sleeps = PersonalData.sleepTimes(repo, deviceId, zone),
                automaticQuestions = PersonalJournal.automaticQuestions(app),
                // Questions answered by hand on some days and by the app on others. Each answer is
                // marked as the app's only where there is a record that the app wrote it.
                mixedQuestions = RecoveryKind.entries.map { it.journalQuestion }.toSet() +
                    PersonalJournalAuto.LATE_EATING_QUESTION + PersonalJournalAuto.MAGNESIUM_QUESTION,
                appWrittenAnswers = PersonalJournal.heatAnswers(RecoveryActivities.sessions(workouts), zone) +
                    PersonalJournalAuto.lateEatingAnswers(app) +
                    (PersonalJournalAuto.magnesiumFrom(app)?.let { from ->
                        journal.filter { it.question == PersonalJournalAuto.MAGNESIUM_QUESTION && it.day >= from }
                            .map { "${it.day}|${it.question}" }
                    } ?: emptyList()),
                loadDenominator = com.noop.analytics.StrainScorer.logMapDenominator(com.noop.ui.NoopPrefs.effortMethod(app), profile.sex),
                body = body, strength = strengthStore.sessions(), exercises = strengthStore.library(),
                food = FoodStore(app).entries(), dishes = FoodStore(app).dishes(), supplementContents = FoodStore(app).supplementContents(),
            ),
        )
    }

    /**
     * Overwrites the file the wearer chose. The outcome is recorded, so the screen can say when the
     * file was last written, or exactly why it could not be: a cloud provider may withdraw the access
     * it granted, and that must not pass silently as "saved".
     */
    suspend fun save(context: Context, repo: WhoopRepository): ExportResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = AiExportStore(app)
        val target = store.target ?: return@withContext ExportResult.NoTarget
        try {
            val bytes = generate(app, repo).toByteArray(Charsets.UTF_8)
            val uri = Uri.parse(target)
            // "wt" truncates, so a shorter export does not leave the tail of a longer one behind. Some
            // providers only accept "w"; fall back to it.
            val stream = runCatching { app.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: app.contentResolver.openOutputStream(uri, "w")
                ?: return@withContext fail(store, "the chosen file could not be opened")
            stream.use { it.write(bytes) }
            store.lastSavedMs = System.currentTimeMillis()
            store.lastSavedDay = LocalDate.now().toString()
            store.lastError = null
            ExportResult.Saved(bytes.size)
        } catch (e: SecurityException) {
            fail(store, "access to the chosen file was withdrawn. Choose it again.")
        } catch (e: Exception) {
            fail(store, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fail(store: AiExportStore, reason: String): ExportResult {
        store.lastError = reason
        return ExportResult.Failed(reason)
    }

    /** Whether the daily write is due: switched on, a file chosen, and not yet written today. */
    fun dailyDue(daily: Boolean, hasTarget: Boolean, lastSavedDay: String?, today: String): Boolean =
        daily && hasTarget && lastSavedDay != today

    /** Called from the fork's half-hourly background wake-up. */
    suspend fun maybeDaily(context: Context) {
        val app = context.applicationContext
        val store = AiExportStore(app)
        if (!dailyDue(store.daily, store.target != null, store.lastSavedDay, LocalDate.now().toString())) return
        val repo = (app as? com.noop.NoopApplication)?.repository ?: return
        save(app, repo)
    }

    /** Writes the export to the app's cache and returns a share intent for it. */
    suspend fun shareIntent(context: Context, repo: WhoopRepository): Intent = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, AiExportBuilder.FILE_NAME)
        file.writeText(generate(context, repo), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND)
            .setType("text/markdown")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "NOOP data export")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/**
 * Which journal questions the fork answers by itself. The morning prompt and the Today reminder ask
 * whether the journal has been filled in, and an answer the app wrote on the wearer's behalf (a ticked
 * supplement, a logged walk, a sauna) is not the wearer filling it in.
 */
object PersonalJournal {
    fun automaticQuestions(context: Context): Set<String> {
        val config = runCatching { MyDayStore.get(context).config() }.getOrNull()
        return automaticQuestions(config?.supplements?.map { it.journalQuestion }.orEmpty()) +
            (config?.let { PersonalJournalAuto.questions(it) } ?: emptySet()) +
            runCatching { MyDayStore.get(context).pastQuestions() }.getOrDefault(emptySet())
    }

    /**
     * The entries the wearer answered by hand, for the morning prompt and the Today reminder. On top of
     * [automaticQuestions] this leaves out a checklist answer whose supplement has since been renamed or
     * removed: a "Did you take ...?" question that the journal's form does not hold cannot have been
     * answered on the form.
     */
    fun byHand(context: Context, entries: List<JournalEntry>): List<JournalEntry> {
        val form = runCatching {
            com.noop.ui.STARTER_JOURNAL_GROUPS.keys + com.noop.ui.loadJournalCatalogItems(context).filter { it.custom }.map { it.canonical }
        }.getOrDefault(emptySet())
        return byHand(entries, automaticQuestions(context)).filterNot { leftByChecklist(it.question, form) }
    }

    /** True for a supplement-checklist question ("Did you take X?") that is not one of the form's own. */
    fun leftByChecklist(question: String, formQuestions: Collection<String>): Boolean {
        val q = norm(question)
        return q.startsWith("did you take ") && q.endsWith("?") && formQuestions.none { norm(it) == q }
    }

    fun automaticQuestions(supplementQuestions: List<String>): Set<String> =
        supplementQuestions.toSet() + MovementLogic.JOURNAL_QUESTION + RecoveryKind.entries.map { it.journalQuestion }

    /** "journal day|question" for every heat answer that a logged session accounts for. */
    fun heatAnswers(sessions: List<RecoverySession>, zone: ZoneId = ZoneId.systemDefault()): Set<String> =
        sessions.map { s ->
            val day = LocalDate.parse(MealInsights.dayKey(s.start, zone)).plusDays(1).toString()
            "$day|${s.kind.journalQuestion}"
        }.toSet()

    /**
     * Questions the morning pre-fill leaves alone: the ones the app answers, and any taken off the
     * form. Compared without regard to case or surrounding space, as the journal's own catalog does.
     */
    fun notCopiedForward(context: Context, hiddenQuestions: List<String>): Set<String> =
        (automaticQuestions(context) + hiddenQuestions).map { norm(it) }.toSet()

    private fun norm(question: String): String = question.trim().lowercase()

    /** True when today holds no answer the wearer gave: only then is yesterday copied forward. */
    fun needsPrefill(todayQuestions: Set<String>, notCopied: Set<String>): Boolean =
        todayQuestions.none { norm(it) !in notCopied }

    /** Yesterday's hand-given answers, which become today's starting point. */
    fun copiedForward(yesterday: Map<String, Boolean>, notCopied: Set<String>): Map<String, Boolean> =
        yesterday.filterKeys { norm(it) !in notCopied }

    /** The entries the wearer answered by hand. */
    fun byHand(entries: List<JournalEntry>, automatic: Set<String>): List<JournalEntry> =
        entries.filterNot { it.question in automatic }
}
