package com.noop.personal

import android.content.Context
import com.noop.analytics.LabMarkerCategory
import com.noop.data.WhoopRepository
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId

/**
 * The fork's addition to what the Coach is told: a short plain-text summary of the wearer's blood
 * pressure, supplement stack and after-meal movement.
 *
 * It rides inside the Coach's existing "on-device signals" block, so it is sent only when BOTH of the
 * Coach's own opt-ins are on (share data, and share on-device signals), and only to the provider the
 * wearer configured. Like the rest of that block it is a summary: averages, counts and the stack's
 * names and doses. No per-reading rows, no timestamps, no notes.
 */
object PersonalCoachContext {

    @Volatile
    private var appContext: Context? = null

    /** Called once from the Application. Until then [block] returns null, which is what unit tests see. */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** The summary, or null when nothing has been logged (or the app context is not bound). */
    suspend fun block(repo: WhoopRepository): String? {
        val app = appContext ?: return null
        val readings = runCatching {
            BpLogic.readings(repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
        }.getOrDefault(emptyList())
        val myDay = MyDayStore.get(app)
        val movement = MovementStore.get(app)
        // Meal figures, when enough meals have been logged for them to say anything.
        val mealLines = runCatching {
            val zone = ZoneId.systemDefault()
            val deviceId = (app as? com.noop.NoopApplication)?.activeDeviceId ?: BP_DEVICE_ID
            val days = kotlinx.coroutines.withTimeoutOrNull(4_000L) { repo.recentDaysMergedFlow(deviceId).first() }.orEmpty()
            val nights = PersonalData.nights(repo, deviceId, days, zone)
            val analysis = PersonalData.meals(repo, deviceId, movement.meals(), movement.entries(), nights, zone)
            mealLines(MealInsights.compare(analysis.responses), MealInsights.split(analysis.nights))
        }.getOrDefault(emptyList())
        return text(
            readings = readings,
            target = BpPrefs(app).target(),
            stack = myDay.config(),
            takenLog = myDay.log(),
            moveEntries = movement.entries(),
            today = LocalDate.now(),
            mealLines = mealLines,
        )
    }

    /**
     * The meal figures as plain lines, only where each side has enough behind it to be shown. Empty
     * when neither comparison is ready, so the Coach is never handed a figure the screen withholds.
     */
    fun mealLines(comparison: MealComparison, split: NightSplit?): List<String> {
        val lines = ArrayList<String>()
        if (comparison.ready) {
            lines.add(
                "Heart rate over the 2 hours after eating, against the half hour before: " +
                    "${MealInsights.signedBpm(comparison.movedRise!!)} when followed by movement (${comparison.movedCount} meals), " +
                    "${MealInsights.signedBpm(comparison.stillRise!!)} when not (${comparison.stillCount} meals).",
            )
        }
        if (split != null) {
            val gap = MealInsights.gapText(split.thresholdMinutes)
            for (row in split.rows.filter { it.ready }) {
                lines.add(
                    "${row.label}: ${MealInsights.figure(row.early, row.unit)} on nights the last meal ended $gap or more before sleep " +
                        "(${row.earlyCount} nights), ${MealInsights.figure(row.late, row.unit)} when it ended later (${row.lateCount} nights).",
                )
            }
        }
        return lines
    }

    /** Pure builder, so the wording and the arithmetic are unit-testable. */
    fun text(
        readings: List<BpReading>,
        target: BpTarget,
        stack: MyDayConfig,
        takenLog: Map<String, Map<String, Long>>,
        moveEntries: List<MoveEntry>,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        mealLines: List<String> = emptyList(),
    ): String? {
        val sections = ArrayList<String>()
        if (mealLines.isNotEmpty()) {
            sections.add(
                "Meals (times the user logged; these are averages over their own days and show association, not cause):\n" +
                    mealLines.joinToString("\n") { "  • $it" },
            )
        }

        // --- Blood pressure: 7-day morning / evening averages and a 30-day average ---
        val week = BpLogic.lastDays(today, 7).toSet()
        val month = BpLogic.lastDays(today, 30).toSet()
        val monthReadings = BpLogic.within(readings, month, zone)
        if (monthReadings.isNotEmpty()) {
            val sb = StringBuilder("Blood pressure (home readings the user typed in, mmHg):\n")
            val weekReadings = BpLogic.within(readings, week, zone)
            for (period in BpPeriod.entries) {
                val inPeriod = weekReadings.filter { BpLogic.period(it.takenAt, zone) == period }
                BpLogic.average(inPeriod)?.let {
                    sb.append("  • Last 7 days, ${period.label.lowercase()}: average ${it.first}/${it.second} over ${inPeriod.size} ${plural(inPeriod.size, "reading")}\n")
                }
            }
            BpLogic.average(monthReadings)?.let {
                sb.append("  • Last 30 days: average ${it.first}/${it.second} over ${monthReadings.size} ${plural(monthReadings.size, "reading")}\n")
            }
            val pulses = monthReadings.mapNotNull { it.pulse }
            if (pulses.isNotEmpty()) {
                sb.append("  • Pulse at those readings, last 30 days: average ${Math.round(pulses.average())} bpm\n")
            }
            if (target.isSet) {
                sb.append("  • The user's own target is at or under ${target.systolic}/${target.diastolic}. ")
                sb.append("Compare against that only; do not judge the readings against any other range.\n")
            } else {
                sb.append("  • The user has set no target. Do not assert whether these values are normal, high or low.\n")
            }
            sections.add(sb.toString().trimEnd())
        }

        // --- Supplements: the stack, and how much of it was taken over the previous 7 full days ---
        if (stack.supplements.isNotEmpty()) {
            val days = (7 downTo 1).map { today.minusDays(it.toLong()).toString() }
            val sb = StringBuilder("Supplements (the user's daily stack and how often each was ticked as taken, previous 7 days):\n")
            for (s in DaySlot.entries.flatMap { stack.inSlot(it) }) {
                val taken = days.count { takenLog[it]?.containsKey(s.id) == true }
                val dose = if (s.dose.isBlank()) "" else " ${s.dose}"
                sb.append("  • ${s.name}$dose, ${s.slot.label.lowercase()}: $taken of ${days.size} days\n")
            }
            MyDayLogic.adherencePercent(stack, takenLog, days)?.let { sb.append("  • Overall: $it% of doses taken\n") }
            sections.add(sb.toString().trimEnd())
        }

        // --- After-meal movement: meals followed by movement, the run, and quick-log totals ---
        val weekKeys = BpLogic.lastDays(today, 7)
        val recentMoves = moveEntries.filter { MovementLogic.dayKey(it.at, zone) in weekKeys }
        if (recentMoves.isNotEmpty()) {
            val sb = StringBuilder("Short movement bursts (logged by the user; their goal is to move after each of 3 daily meals):\n")
            val covered = weekKeys.sumOf { day -> MovementLogic.mealsCovered(MovementLogic.entriesOn(recentMoves, day, zone)).size }
            sb.append("  • Last 7 days: $covered of ${weekKeys.size * MovementLogic.DAILY_TARGET} meals were followed by movement\n")
            val streak = MovementLogic.streak(MovementLogic.daysWithAfterMeal(moveEntries, zone), today)
            if (streak > 0) sb.append("  • Current run: $streak ${plural(streak, "day")} in a row with at least one\n")
            val totals = recentMoves.groupBy { it.presetId }.map { (_, group) ->
                val first = group.first()
                // The label is "20-minute walk" / "30 squats": the activity is whatever follows the amount.
                val name = first.label.substringAfter(' ', first.label).removePrefix("minute ").trim()
                val sum = group.sumOf { it.amount }
                if (first.unit == MoveUnit.MINUTES) "$name $sum min" else "$name $sum"
            }
            sb.append("  • Totals, last 7 days: ${totals.sorted().joinToString(", ")}\n")
            sections.add(sb.toString().trimEnd())
        }

        if (sections.isEmpty()) return null
        return "PERSONAL LOG (entered by the user in this app; summaries only, not medical data from a device):\n" +
            sections.joinToString("\n")
    }

    private fun plural(n: Int, word: String): String = if (n == 1) word else word + "s"
}
