package com.noop.personal

import com.noop.data.DailyMetric
import com.noop.data.JournalEntry
import com.noop.data.WorkoutRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The AI export file, and which journal answers count as the wearer's own. */
class AiExportTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int): Long = LocalDateTime.of(2026, 11, day, hour, 0).atZone(zone).toEpochSecond()
    private val zinc = Supplement("zn", "Zinc", "25 mg", DaySlot.MIDDAY)

    private fun input(period: Int = 30) = ExportInput(
        generatedAt = LocalDateTime.of(2026, 11, 20, 6, 10),
        periodDays = period,
        age = 52,
        sex = "male",
        days = listOf(
            DailyMetric(deviceId = "d", day = "2026-11-19", totalSleepMin = 431.4, efficiency = 91.26, restingHr = 52, avgHrv = 58.04, recovery = 72.0, strain = 9.44),
            DailyMetric(deviceId = "d", day = "2026-09-01", restingHr = 60),
        ),
        workouts = listOf(
            WorkoutRow(deviceId = "d", startTs = at(18, 7), endTs = at(18, 8), sport = "Running", source = "manual", avgHr = 140, maxHr = 165, strain = 11.2),
            WorkoutRow(deviceId = "d", startTs = at(18, 18), endTs = at(18, 19), sport = "Sauna", source = "manual"),
        ),
        readings = listOf(BpReading(at(19, 8), 122, 78, 58, null, emptyList())),
        stack = MyDayConfig(supplements = listOf(zinc)),
        takenLog = mapOf("2026-11-19" to mapOf("zn" to 1L, "gone" to 1L), "2026-09-01" to mapOf("zn" to 1L)),
        moves = listOf(MoveEntry("a", "walk", "Walk", MoveUnit.MINUTES, 10, at(19, 20), Meal.DINNER)),
        meals = listOf(MealEvent(at(19, 19), Meal.DINNER)),
        journal = listOf(JournalEntry(deviceId = "j", day = "2026-11-20", question = "Did you take Zinc?", answeredYes = true)),
        summaryLines = listOf("This week, blood pressure: 122/78."),
        zone = zone,
    )

    @Test
    fun theDataCarriesEveryKindOfRecordWithNamedUnits() {
        val data = AiExportBuilder.json(input())
        assertEquals(30, data.getInt("period_days"))
        assertEquals(52, data.getJSONObject("person").getInt("age"))
        val day = data.getJSONArray("daily").getJSONObject(0)
        assertEquals("2026-11-19", day.getString("day"))
        assertEquals(431L, day.getLong("sleep_min"))
        assertEquals(91.3, day.getDouble("sleep_efficiency_pct"), 1e-9)
        assertEquals(58.0, day.getDouble("hrv_ms"), 1e-9)
        assertEquals(9.4, day.getDouble("effort"), 1e-9)
        assertFalse("a figure the app does not have is left out, not written as zero", day.has("steps"))
        val bp = data.getJSONArray("blood_pressure").getJSONObject(0)
        assertEquals(122, bp.getInt("systolic"))
        assertEquals("2026-11-19T08:00", bp.getString("at"))
        assertEquals("Dinner", data.getJSONArray("meals").getJSONObject(0).getString("meal"))
        assertEquals("minutes", data.getJSONArray("movement").getJSONObject(0).getString("unit"))
        val zincAnswers = data.getJSONArray("journal").getJSONObject(0)
        assertEquals("Did you take Zinc?", zincAnswers.getString("question"))
        assertEquals("2026-11-20", zincAnswers.getJSONArray("yes_days").getString(0))
        assertEquals(0, zincAnswers.getJSONArray("no_days").length())
    }

    @Test
    fun theJournalIsGroupedByQuestionAndSaysWhoWroteEachAnswer() {
        val sauna = RecoveryKind.SAUNA.journalQuestion
        fun entry(day: Int, q: String, yes: Boolean, n: Double? = null) =
            JournalEntry(deviceId = "j", day = "2026-11-%02d".format(day), question = q, answeredYes = yes, numericValue = n)
        val journal = listOf(
            entry(10, sauna, true), entry(11, sauna, false), entry(19, sauna, true, 15.0),
            entry(10, "Did you drink any alcohol?", false), entry(11, "Did you drink any alcohol?", true),
            entry(12, "Did you move after meals?", true, 2.0),
        )
        val out = AiExportBuilder.json(
            input().copy(
                journal = journal,
                automaticQuestions = setOf("Did you move after meals?"),
                mixedQuestions = setOf(sauna),
                appWrittenAnswers = setOf("2026-11-19|$sauna"),
            ),
        ).getJSONArray("journal")
        assertEquals(3, out.length())
        val byQuestion = (0 until out.length()).associate { out.getJSONObject(it).let { o -> o.getString("question") to o } }
        val alcohol = byQuestion.getValue("Did you drink any alcohol?")
        assertEquals("[\"2026-11-11\"]", alcohol.getJSONArray("yes_days").toString())
        assertEquals("[\"2026-11-10\"]", alcohol.getJSONArray("no_days").toString())
        assertEquals(false, alcohol.get("written_by_app"))
        val moved = byQuestion.getValue("Did you move after meals?")
        assertEquals(true, moved.get("written_by_app"))
        assertEquals(2.0, moved.getJSONObject("numbers").getDouble("2026-11-12"), 1e-9)
        val heat = byQuestion.getValue(sauna)
        assertEquals("some", heat.get("written_by_app"))
        assertEquals("[\"2026-11-19\"]", heat.getJSONArray("app_written_days").toString())
        assertEquals(2, heat.getJSONArray("yes_days").length())
    }

    @Test
    fun loadIsWrittenBesideEffortOnlyWhenTheScaleIsKnown() {
        assertFalse(AiExportBuilder.json(input()).getJSONArray("daily").getJSONObject(0).has("load"))
        val day = AiExportBuilder.json(input().copy(loadDenominator = 7201.0)).getJSONArray("daily").getJSONObject(0)
        assertEquals(Math.round(LoadMath.fromEffort(9.44, 7201.0)), day.getLong("load"))
    }

    @Test
    fun recordsOlderThanThePeriodAreLeftOut() {
        val data = AiExportBuilder.json(input(period = 30))
        assertEquals("the September day is outside 30 days", 1, data.getJSONArray("daily").length())
        assertFalse(data.getJSONObject("supplements").getJSONObject("taken_by_day").has("2026-09-01"))
        val wide = AiExportBuilder.json(input(period = 180))
        assertEquals(2, wide.getJSONArray("daily").length())
    }

    @Test
    fun heatSessionsAreMarkedAndSupplementsAreNamedNotIdentified() {
        val data = AiExportBuilder.json(input())
        val workouts = data.getJSONArray("workouts")
        assertFalse(workouts.getJSONObject(0).getBoolean("heat_session"))
        assertEquals(60L, workouts.getJSONObject(0).getLong("minutes"))
        assertTrue(workouts.getJSONObject(1).getBoolean("heat_session"))
        val taken = data.getJSONObject("supplements").getJSONObject("taken_by_day").getJSONArray("2026-11-19")
        assertEquals("only the supplement still in the stack is named", 1, taken.length())
        assertEquals("Zinc", taken.getString(0))
        assertEquals("25 mg", data.getJSONObject("supplements").getJSONArray("stack").getJSONObject(0).getString("dose"))
    }

    @Test
    fun theFileOpensWithAGuideAndEndsWithParseableData() {
        val text = AiExportBuilder.build(input())
        assertTrue(text.startsWith("# NOOP data export\n\nGenerated 2026-11-20 06:10. Covers the last 30 days."))
        assertTrue(text.contains("are NOOP's own calculations"))
        assertTrue(text.contains("- This week, blood pressure: 122/78."))
        assertTrue(text.contains("- `workouts`: 2 entries"))
        val json = text.substringAfter("```json\n").substringBeforeLast("\n```")
        assertEquals(1, org.json.JSONObject(json).getJSONArray("blood_pressure").length())
    }

    @Test
    fun theDailySaveIsDueOncePerDayAndOnlyWithAFileChosen() {
        assertTrue(AiExporter.dailyDue(daily = true, hasTarget = true, lastSavedDay = "2026-11-19", today = "2026-11-20"))
        assertTrue(AiExporter.dailyDue(true, true, null, "2026-11-20"))
        assertFalse("already written today", AiExporter.dailyDue(true, true, "2026-11-20", "2026-11-20"))
        assertFalse("no file chosen", AiExporter.dailyDue(true, false, null, "2026-11-20"))
        assertFalse("switched off", AiExporter.dailyDue(false, true, null, "2026-11-20"))
    }

    @Test
    fun aSaunaAnswerIsOnlyTheAppsWhereALoggedSessionStandsBehindIt() {
        val sauna = RecoveryKind.SAUNA.journalQuestion
        val session = RecoverySession(RecoveryKind.SAUNA, at(18, 17), at(18, 17) + 900L)
        val base = input().copy(
            automaticQuestions = PersonalJournal.automaticQuestions(emptyList()),
            mixedQuestions = RecoveryKind.entries.map { it.journalQuestion }.toSet(),
            appWrittenAnswers = PersonalJournal.heatAnswers(listOf(session), zone),
        )
        assertEquals(setOf("2026-11-19|$sauna"), base.appWrittenAnswers)
        assertTrue(AiExportBuilder.writtenByApp("2026-11-19", sauna, base))
        assertFalse("answered by hand on a day with no logged session", AiExportBuilder.writtenByApp("2026-11-12", sauna, base))
        assertTrue(AiExportBuilder.writtenByApp("2026-11-12", "Did you move after meals?", base))
        assertFalse(AiExportBuilder.writtenByApp("2026-11-12", "Did you drink any alcohol?", base))
    }

    @Test
    fun theLastMealOfEachDayIsMarked() {
        val meals = listOf(MealEvent(at(18, 8), Meal.BREAKFAST), MealEvent(at(18, 13), Meal.LUNCH), MealEvent(at(18, 15), Meal.DINNER), MealEvent(at(19, 13), Meal.LUNCH))
        val out = AiExportBuilder.json(input().copy(meals = meals)).getJSONArray("meals")
        val flags = (0 until out.length()).map { out.getJSONObject(it).optBoolean("last_of_day", false) }
        assertEquals(listOf(false, false, true, false), flags)
    }

    @Test
    fun answersTheAppWroteDoNotCountAsTheJournalBeingFilledIn() {
        val auto = PersonalJournal.automaticQuestions(listOf("Did you take Zinc?"))
        assertTrue(auto.containsAll(listOf("Did you take Zinc?", "Did you move after meals?", "Did you use a sauna?", "Did you use a steam room?", "Did you take a hot bath?")))
        fun entry(q: String) = JournalEntry(deviceId = "j", day = "2026-11-20", question = q, answeredYes = true)
        val onlyAuto = listOf(entry("Did you take Zinc?"), entry("Did you move after meals?"))
        assertTrue("a day holding only automatic answers still needs the prompt", PersonalJournal.byHand(onlyAuto, auto).isEmpty())
        val mixed = onlyAuto + entry("Did you drink alcohol?")
        assertEquals(listOf("Did you drink alcohol?"), PersonalJournal.byHand(mixed, auto).map { it.question })
    }

    @Test fun anAnswerLeftByARenamedSupplementIsNotAHandAnswer() {
        val form = listOf("Did you take magnesium?", "Did you drink any alcohol?", "Did you take a cold shower?")
        // The checklist's question for a supplement that has since been renamed or removed.
        assertTrue(PersonalJournal.leftByChecklist("Did you take Vitamin D3 2000 IU?", form))
        assertTrue(PersonalJournal.leftByChecklist(" did you take creatine? ", form))
        // A question the form itself asks is the wearer's to answer, whatever its wording.
        assertFalse(PersonalJournal.leftByChecklist("Did you take magnesium?", form))
        assertFalse(PersonalJournal.leftByChecklist("did you take a cold shower?", form))
        assertFalse(PersonalJournal.leftByChecklist("Did you drink any alcohol?", form))
    }
}
