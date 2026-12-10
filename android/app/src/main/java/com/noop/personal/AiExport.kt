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
    /** Plain-English lines already worked out elsewhere: this week's report and the meal findings. */
    val summaryLines: List<String>,
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Each night's main sleep: the day it ended, then start and end in epoch seconds. */
    val sleeps: List<Triple<String, Long, Long>> = emptyList(),
    /** Journal questions the app answers by itself. */
    val automaticQuestions: Set<String> = emptySet(),
    /**
     * Heat-session questions (sauna, steam room, hot bath) are also answered by hand on days with no
     * logged session, so for those the question alone does not say who wrote the answer. This holds
     * "day|question" for each answer a logged session stands behind.
     */
    val heatQuestions: Set<String> = emptySet(),
    val heatAnswersFromSessions: Set<String> = emptySet(),
)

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
        "effort is on a 0 to 100 scale, for a day and for a single workout alike.",
        "sleep_efficiency_pct is the share of time in bed spent asleep, as a percentage.",
        "In journal entries, written_by_app true means the app recorded the answer itself (a ticked supplement, a logged walk, a heat session logged as a workout); false means the person answered it by hand. A supplement not yet ticked today has no entry until the day is over.",
        "Meals are named by the slot they were logged in (Breakfast, Lunch, Dinner), not by what was eaten. last_of_day true marks the day's final meal: one logged as Dinner, or eaten from 14:00 on. A day with no such meal has no last_of_day entry, which means it was not logged, not that nothing was eaten.",
        "A night's figures (sleep, hrv_ms, resting_hr, recovery_pct) are filed under the day the night ended.",
        "A journal answer is filed under the day AFTER the thing it describes, which is the app's convention: something done on the 3rd appears under the 4th.",
        "Workouts named Sauna, Steam room or Hot bath are heat sessions. Their heart rate is left out of effort.",
        "Times are local to the person. Empty or missing fields mean the app has no value, not zero.",
    )

    /**
     * Whether the app wrote a journal answer. For a heat question that is only true where a logged
     * session stands behind the answer; every other sauna answer was given by hand.
     */
    fun writtenByApp(day: String, question: String, input: ExportInput): Boolean =
        if (question in input.heatQuestions) "$day|$question" in input.heatAnswersFromSessions
        else question in input.automaticQuestions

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

        val journal = JSONArray()
        for (j in input.journal.filter { it.day >= cutoffKey }.sortedWith(compareBy({ it.day }, { it.question }))) {
            val o = JSONObject().put("filed_under_day", j.day).put("question", j.question).put("yes", j.answeredYes)
                .put("written_by_app", writtenByApp(j.day, j.question, input))
            j.numericValue?.let { o.put("number", it) }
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
        for (key in listOf("daily", "workouts", "blood_pressure", "movement", "meals", "journal")) {
            sb.append("- `").append(key).append("`: ").append(data.getJSONArray(key).length()).append(" entries\n")
        }
        sb.append("- `supplements`: a stack of ").append(input.stack.supplements.size).append(", with what was ticked each day\n\n")
        sb.append("## Data\n\n```json\n").append(data.toString(1)).append("\n```\n")
        return sb.toString()
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0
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

        AiExportBuilder.build(
            ExportInput(
                generatedAt = LocalDateTime.now(), periodDays = period, age = profile.age, sex = profile.sex,
                days = days, workouts = workouts, readings = readings, stack = myDay.config(), takenLog = myDay.log(),
                moves = movement.entries(), meals = movement.meals(), journal = journal, summaryLines = summary, zone = zone,
                sleeps = PersonalData.sleepTimes(repo, deviceId, zone),
                automaticQuestions = PersonalJournal.automaticQuestions(app),
                heatQuestions = RecoveryKind.entries.map { it.journalQuestion }.toSet(),
                heatAnswersFromSessions = PersonalJournal.heatAnswers(RecoveryActivities.sessions(workouts), zone),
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
        val stack = runCatching { MyDayStore.get(context).config().supplements.map { it.journalQuestion } }.getOrDefault(emptyList())
        return automaticQuestions(stack)
    }

    fun automaticQuestions(supplementQuestions: List<String>): Set<String> =
        supplementQuestions.toSet() + MovementLogic.JOURNAL_QUESTION + RecoveryKind.entries.map { it.journalQuestion }

    /** "journal day|question" for every heat answer that a logged session accounts for. */
    fun heatAnswers(sessions: List<RecoverySession>, zone: ZoneId = ZoneId.systemDefault()): Set<String> =
        sessions.map { s ->
            val day = LocalDate.parse(MealInsights.dayKey(s.start, zone)).plusDays(1).toString()
            "$day|${s.kind.journalQuestion}"
        }.toSet()

    /** The entries the wearer answered by hand. */
    fun byHand(entries: List<JournalEntry>, automatic: Set<String>): List<JournalEntry> =
        entries.filterNot { it.question in automatic }
}
