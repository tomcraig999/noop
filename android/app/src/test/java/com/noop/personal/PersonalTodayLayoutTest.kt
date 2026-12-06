package com.noop.personal

import com.noop.ui.TodaySection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Today's section order in the fork, and the pure helpers behind the redesigned cards. */
class PersonalTodayLayoutTest {

    @Test
    fun theDefaultOrderIsLeftAloneBecauseItsLeadingSectionsAlreadyLead() {
        assertEquals(TodaySection.defaultOrder, PersonalTodayLayout.arrange(TodaySection.defaultOrder, today = true))
    }

    @Test
    fun aCustomOrderHasScoresAndSummaryPulledForwardOnTodayOnly() {
        val custom = listOf(TodaySection.WORKOUTS, TodaySection.SYNTHESIS, TodaySection.JOURNAL, TodaySection.HERO)
        assertEquals(
            listOf(TodaySection.SYNTHESIS, TodaySection.HERO, TodaySection.WORKOUTS, TodaySection.JOURNAL),
            PersonalTodayLayout.arrange(custom, today = true),
        )
        assertEquals("a past day keeps the wearer's order", custom, PersonalTodayLayout.arrange(custom, today = false))
    }

    @Test
    fun onlyScoresSummaryAndStartSessionStayAboveThePersonalCards() {
        assertTrue(PersonalTodayLayout.isPrimary(TodaySection.HERO))
        assertTrue(PersonalTodayLayout.isPrimary(TodaySection.SYNTHESIS))
        assertTrue(PersonalTodayLayout.isPrimary(TodaySection.LIVE_SESSION))
        assertFalse(PersonalTodayLayout.isPrimary(TodaySection.KEY_METRICS))
        assertFalse(PersonalTodayLayout.isPrimary(TodaySection.RECOVERY_VITALS))
    }

    @Test
    fun aTrendLineSpansTheBoxAndPutsTheHighestValueAtTheTop() {
        val pts = SparklineMath.points(listOf(10.0, 30.0, 20.0), width = 100f, height = 40f, inset = 4f)
        assertEquals(3, pts.size)
        assertEquals(4f, pts[0].first, 1e-4f)
        assertEquals(96f, pts[2].first, 1e-4f)
        assertEquals("lowest value sits at the bottom", 36f, pts[0].second, 1e-4f)
        assertEquals("highest value sits at the top", 4f, pts[1].second, 1e-4f)
        assertEquals(20f, pts[2].second, 1e-4f)
    }

    @Test
    fun aFlatOrSingleValueSeriesNeverDividesByZero() {
        assertTrue(SparklineMath.points(listOf(5.0), 100f, 40f, 4f).isEmpty())
        val flat = SparklineMath.points(listOf(5.0, 5.0), 100f, 40f, 4f)
        assertEquals(20f, flat[0].second, 1e-4f)
        assertEquals(20f, flat[1].second, 1e-4f)
    }

    private fun days(vararg values: Double?): List<Pair<String, Double?>> =
        values.mapIndexed { i, v -> "2026-11-%02d".format(i + 1) to v }

    @Test
    fun aVitalComparesTheLatestNightWithTheNightsBeforeIt() {
        // Ten nights at 50, then 60 on the 11th.
        val series = days(50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 60.0)
        val vital = PersonalTodayLogic.vital(series, todayKey = "2026-11-11")
        assertEquals(60.0, vital.current!!, 1e-9)
        assertEquals("the current night is not part of its own baseline", 50.0, vital.baseline!!, 1e-9)
        assertEquals(7, vital.week.size)
        assertEquals(60.0, vital.week.last(), 1e-9)
        assertEquals("20% above average", PersonalTodayLogic.percentContext(vital))
        assertEquals("10 bpm above average", PersonalTodayLogic.absoluteContext(vital, "bpm"))
    }

    @Test
    fun yesterdaysFigureStillCountsButAnOlderOneDoesNot() {
        val series = days(50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 48.0)
        assertEquals(48.0, PersonalTodayLogic.vital(series, "2026-11-09").current!!, 1e-9)
        val stale = PersonalTodayLogic.vital(series, "2026-11-12")
        assertNull("a figure three days old is not shown as current", stale.current)
        assertEquals("No reading yet", PersonalTodayLogic.percentContext(stale))
    }

    @Test
    fun noComparisonIsClaimedBeforeThereIsAWeekOfHistory() {
        val vital = PersonalTodayLogic.vital(days(50.0, 52.0, null, 55.0), "2026-11-04")
        assertEquals(55.0, vital.current!!, 1e-9)
        assertNull(vital.baseline)
        assertEquals("Building your average", PersonalTodayLogic.percentContext(vital))
        assertEquals("Building your average", PersonalTodayLogic.absoluteContext(vital, "bpm"))
    }

    @Test
    fun smallDifferencesReadAsOnAverageAndDropsReadAsBelow() {
        assertEquals("On your average", PersonalTodayLogic.percentContext(Vital(51.0, 50.0, emptyList())))
        assertEquals("10% below average", PersonalTodayLogic.percentContext(Vital(45.0, 50.0, emptyList())))
        assertEquals("On your average", PersonalTodayLogic.absoluteContext(Vital(52.3, 52.0, emptyList()), "bpm"))
        assertEquals("3 bpm below average", PersonalTodayLogic.absoluteContext(Vital(49.0, 52.0, emptyList()), "bpm"))
    }

    @Test
    fun futureDatedRowsAreIgnored() {
        val series = days(50.0, 50.0) + ("2026-12-25" to 99.0)
        assertEquals(50.0, PersonalTodayLogic.vital(series, "2026-11-02").current!!, 1e-9)
    }

    @Test
    fun cardWordingCoversSingularsMissingPartsAndTargets() {
        assertEquals("Midday supplements", PersonalTodayLogic.nextUpTitle("Midday", hasSupplements = true))
        assertEquals("Morning blood pressure", PersonalTodayLogic.nextUpTitle("Morning", hasSupplements = false))
        assertEquals("8 supplements · 2 readings · 3 movement breaks", PersonalTodayLogic.doneSummary(8, 2, 3))
        assertEquals("1 supplement · 1 reading", PersonalTodayLogic.doneSummary(1, 1, 0))
        assertEquals("Nothing left to do", PersonalTodayLogic.doneSummary(0, 0, 0))
        assertNull(PersonalTodayLogic.bpContext(null, true))
        assertEquals("7-day average 123/78, in your target range.", PersonalTodayLogic.bpContext(123 to 78, true))
        assertEquals("7-day average 141/88, above your target.", PersonalTodayLogic.bpContext(141 to 88, false))
        assertEquals("7-day average 123/78.", PersonalTodayLogic.bpContext(123 to 78, null))
    }

    @Test
    fun theLatestMovementIsDescribedInPlainWords() {
        val walk = MoveEntry("a", "walk", "Walk", MoveUnit.MINUTES, 10, 0L, Meal.BREAKFAST)
        val squats = MoveEntry("b", "squats", "Squats", MoveUnit.REPS, 30, 0L, null)
        assertEquals("10-minute walk after breakfast.", PersonalTodayLogic.lastMoveText(walk))
        assertEquals("30 squats.", PersonalTodayLogic.lastMoveText(squats))
        assertEquals("Nothing yet. A short walk after a meal counts.", PersonalTodayLogic.lastMoveText(null))
    }

    @Test
    fun theCompletionTickGrowsThenDrawsItsShortStrokeBeforeItsLongOne() {
        assertEquals(0.7f, DoneTickMath.circleScale(0f), 1e-6f)
        assertEquals(1f, DoneTickMath.circleScale(0.5f), 1e-6f)
        assertEquals(1f, DoneTickMath.circleScale(1f), 1e-6f)
        assertEquals(0f to 0f, DoneTickMath.strokes(0.3f))
        val mid = DoneTickMath.strokes(0.6f)
        assertEquals("short stroke complete", 1f, mid.first, 1e-6f)
        assertEquals("long stroke not started", 0f, mid.second, 1e-6f)
        assertEquals(1f, DoneTickMath.strokes(1f).first, 1e-6f)
        assertEquals(1f, DoneTickMath.strokes(1f).second, 1e-6f)
    }

    @Test
    fun calmColoursAreOffUntilTheAppTurnsThemOnAndTheirTonesStayDistinct() {
        assertFalse("tests and previews see upstream's palette", PersonalLook.calmColours)
        assertTrue(PersonalLook.TONE_BRIGHT < PersonalLook.TONE_MID && PersonalLook.TONE_MID < PersonalLook.TONE_DIM)
        val white = androidx.compose.ui.graphics.Color.White
        val black = androidx.compose.ui.graphics.Color.Black
        val bright = PersonalLook.neutral(white, black, PersonalLook.TONE_BRIGHT)
        val dim = PersonalLook.neutral(white, black, PersonalLook.TONE_DIM)
        assertTrue("the brighter tone is nearer the primary colour", bright.red > dim.red)
    }
}
