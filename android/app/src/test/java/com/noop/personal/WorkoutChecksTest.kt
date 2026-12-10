package com.noop.personal

import com.noop.data.WorkoutRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Unfinished-workout detection, the same-route benchmark, and the fixes to the export and supplement answers. */
class WorkoutChecksTest {

    private val start = 1_800_000_000L
    private fun workout(minutes: Long, sport: String = "Running", distance: Double? = null, avgHr: Int? = null, offsetDays: Long = 0) =
        WorkoutRow(deviceId = "d", startTs = start + offsetDays * 86_400L, endTs = start + offsetDays * 86_400L + minutes * 60L,
            sport = sport, source = "live", distanceM = distance, avgHr = avgHr, strain = 50.0, energyKcal = 900.0)

    /** [active] minutes at 140 bpm, then resting at 60 until [total]. */
    private fun trace(active: Int, total: Int): List<HrMinute> =
        (0 until total).map { HrMinute(start + it * 60L, if (it < active) 140.0 else 60.0) }

    @Test
    fun onlyVeryLongSessionsAreQuestioned() {
        assertFalse(WorkoutGuard.isSuspect(workout(239)))
        assertTrue(WorkoutGuard.isSuspect(workout(240)))
        assertTrue(WorkoutGuard.isSuspect(workout(2872)))
        assertEquals(75, WorkoutGuard.quietThreshold(48))
        assertEquals(85, WorkoutGuard.quietThreshold(65))
        assertEquals(75, WorkoutGuard.quietThreshold(null))
    }

    @Test
    fun theSuggestedEndIsWhereHeartRateSettledWhateverTheLoggedLength() {
        for (active in listOf(43, 90, 20)) {
            val end = WorkoutGuard.suggestedEnd(start, start + 2872 * 60L, trace(active, 2872), threshold = 75)
            assertEquals("effort of $active minutes", start + active * 60L, end)
        }
    }

    @Test
    fun aGapInTheStrapsRecordCountsAsQuietAndABriefPauseDoesNot() {
        // 30 active minutes, then nothing recorded at all.
        assertEquals(start + 30 * 60L, WorkoutGuard.suggestedEnd(start, start + 600 * 60L, trace(30, 30), 75))
        // 20 active, a 10-minute stop, 20 more active, then rest: the pause is not the end.
        val paused = (0 until 600).map { HrMinute(start + it * 60L, if (it < 20 || it in 30 until 50) 140.0 else 60.0) }
        assertEquals(start + 50 * 60L, WorkoutGuard.suggestedEnd(start, start + 600 * 60L, paused, 75))
    }

    @Test
    fun noEndIsSuggestedWithoutRealEffortOrWhenEffortRanToTheEnd() {
        assertNull("never active", WorkoutGuard.suggestedEnd(start, start + 600 * 60L, trace(0, 600), 75))
        assertNull("three minutes is not a workout", WorkoutGuard.suggestedEnd(start, start + 600 * 60L, trace(3, 600), 75))
        assertNull("a genuine five-hour effort", WorkoutGuard.suggestedEnd(start, start + 300 * 60L, trace(300, 300), 75))
    }

    @Test
    fun trimmingKeepsTheSessionAndClearsFiguresThatCoveredTheWholeStretch() {
        val long = workout(2872, distance = 29_600.0, avgHr = 90)
        val cut = WorkoutGuard.trimmed(long, start + 43 * 60L)
        assertEquals(long.startTs, cut.startTs)
        assertEquals("Running", cut.sport)
        assertEquals(43 * 60.0, cut.durationS!!, 1e-9)
        assertNull(cut.distanceM)
        assertNull(cut.avgHr)
        assertNull(cut.strain)
        assertNull(cut.energyKcal)
        assertEquals("47h 52m", WorkoutGuard.duration(2872 * 60L))
    }

    private fun run(day: Long, hr: Int, minutes: Long = 43, distance: Double = 6560.0, sport: String = "Running") =
        workout(minutes, sport, distance, hr, offsetDays = day)

    @Test
    fun repeatedRunsOfOneDistanceFormARouteAndOthersDoNot() {
        val rows = listOf(run(1, 143), run(2, 144, distance = 6500.0), run(3, 142, distance = 6700.0), run(4, 145),
            run(5, 150, distance = 10_000.0), run(6, 120, sport = "Cycling"), workout(2872, distance = 6560.0, avgHr = 90, offsetDays = 7),
            workout(30, "Sauna", 6560.0, 110, 8), workout(43, distance = 6560.0, avgHr = null, offsetDays = 9))
        val groups = RouteBenchmark.groups(RouteBenchmark.runs(rows))
        assertEquals(1, groups.size)
        assertEquals(4, groups[0].runs.size)
        assertEquals("newest first", start + 4 * 86_400L + 43 * 60L, groups[0].runs.first().endTs)
        assertEquals(6560.0, groups[0].distanceM, 1e-9)
    }

    @Test
    fun theLatestRunIsSetAgainstTheMiddleOfTheEarlierOnes() {
        for (latestHr in listOf(153, 143, 133)) {
            val rows = listOf(run(1, 142), run(2, 143), run(3, 144), run(4, 143), run(5, latestHr))
            val c = RouteBenchmark.compare(RouteBenchmark.groups(RouteBenchmark.runs(rows)).single())!!
            assertEquals(latestHr, c.latest.avgHr)
            assertEquals(143.0, c.usualHr, 1e-9)
            assertEquals(4, c.earlierRuns)
            // Same distance and time, so the change in ground per beat is exactly the inverse of the heart-rate change.
            assertEquals((143.0 / latestHr - 1.0) * 100.0, c.efficiencyChangePct, 1e-6)
        }
    }

    @Test
    fun theVerdictSaysWhichWayAndCallsSmallChangesLevel() {
        fun verdict(hr: Int) = RouteBenchmark.verdict(
            RouteBenchmark.compare(RouteBenchmark.groups(RouteBenchmark.runs(listOf(run(1, 143), run(2, 143), run(3, 143), run(4, hr)))).single())!!,
        )
        assertEquals("Heart rate was 10 bpm higher than your usual. You covered 7% less ground per heartbeat, so the run cost more than it normally does.", verdict(153))
        assertEquals("Heart rate was 10 bpm lower than your usual. You covered 8% more ground per heartbeat, so the run cost less than it normally does.", verdict(133))
        assertEquals("Heart rate was level with your usual. Ground covered per heartbeat was level with your usual.", verdict(143))
        assertNull("three runs is one short", RouteBenchmark.compare(RouteBenchmark.groups(RouteBenchmark.runs(listOf(run(1, 143), run(2, 143), run(3, 143)))).firstOrNull() ?: RouteGroup("Running", 0.0, emptyList())))
    }

    @Test
    fun sleepEfficiencyIsReadAsAFractionAndShownAsAPercentage() {
        assertEquals(91.0, PersonalData.efficiencyPercent(0.91)!!, 1e-9)
        assertEquals(100.0, PersonalData.efficiencyPercent(1.0)!!, 1e-9)
        assertEquals("already a percentage", 91.0, PersonalData.efficiencyPercent(91.0)!!, 1e-9)
        assertNull(PersonalData.efficiencyPercent(null))
    }

    private val morning = Supplement("d3", "Vitamin D", "", DaySlot.MORNING)
    private val evening = Supplement("mg", "Magnesium glycinate", "", DaySlot.EVENING)
    private val stack = MyDayConfig(supplements = listOf(morning, evening))

    @Test
    fun aSupplementNotYetTakenTodayGetsNoAnswerButAnUndoneTickIsCorrected() {
        val rows = MyDayActions.todayRows(stack, taken = setOf("d3"), journalDay = "2026-12-08", alreadyWritten = emptySet())
        assertEquals(listOf("Did you take Vitamin D?"), rows.map { it.question })
        assertTrue(rows.single().answeredYes)
        val corrected = MyDayActions.todayRows(stack, taken = emptySet(), journalDay = "2026-12-08", alreadyWritten = setOf("Did you take Vitamin D?"))
        assertEquals(listOf("Did you take Vitamin D?"), corrected.map { it.question })
        assertFalse(corrected.single().answeredYes)
        // Two supplements, plus the journal's own magnesium question when the stack holds magnesium.
        val finished = MyDayActions.journalRows(stack, setOf("d3"), "2026-12-08").map { it.question }.toSet()
        assertEquals("a finished day still gets every answer", stack.supplements.map { it.journalQuestion }.toSet(), finished - PersonalJournalAuto.MAGNESIUM_QUESTION)
    }

    @Test
    fun theWeeklyFigureDoesNotCountAnEveningSupplementAsMissedAtMidday() {
        val monday = LocalDate.of(2026, 12, 7)
        val log = mapOf("2026-12-07" to mapOf("d3" to 1L))
        fun headline(nowMinute: Int) = PersonalWeek.build(
            emptyList(), BpTarget(130, 85), stack, log, emptyList(), emptyList(), monday, use24Hour = true, nowMinute = nowMinute,
        ).firstOrNull { it.title == "Supplements" }
        assertEquals("100% taken", headline(11 * 60 + 23)!!.headline)
        assertTrue(headline(11 * 60 + 23)!!.lines.contains("Nothing missed."))
        assertEquals("50% taken", headline(22 * 60)!!.headline)
        assertNull("before the first slot nothing is due yet", headline(6 * 60))
    }

    @Test
    fun theExportNamesTheRealEffortScaleAndCarriesSleepTimes() {
        assertTrue(AiExportBuilder.NOTES.any { it.contains("0 to 100") })
        assertFalse(AiExportBuilder.NOTES.any { it.contains("0 to 21") })
    }
}
