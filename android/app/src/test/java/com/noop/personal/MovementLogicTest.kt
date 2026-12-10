package com.noop.personal

import com.noop.ui.JOURNAL_DEVICE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The pure half of Movement: presets, meal guessing, the run counter, codecs, and both reminders' timing. */
class MovementLogicTest {

    private val zone = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toEpochSecond()

    private val walk = MovementLogic.BUILT_IN.first { it.id == "walk" }
    private val squats = MovementLogic.BUILT_IN.first { it.id == "squats" }

    @Test
    fun presetsDescribeThemselvesInWords() {
        assertEquals("20-minute walk", walk.describe(20))
        assertEquals("30 squats", squats.describe(30))
        assertEquals("Walk · 10 min", walk.buttonLabel(10))
        assertEquals("Squats · 30", squats.buttonLabel(30))
    }

    @Test
    fun theAdjusterOpensOnTheLastAmountLogged() {
        val fresh = MovementConfig()
        assertEquals(10, fresh.amountFor(walk))
        assertEquals(30, fresh.amountFor(squats))
        assertEquals(20, fresh.copy(lastAmounts = mapOf("walk" to 20)).amountFor(walk))
    }

    @Test
    fun steppingAnAmountStaysWithinOneStepAndTheCeiling() {
        assertEquals(15, MovementLogic.stepAmount(10, 5, up = true))
        assertEquals(5, MovementLogic.stepAmount(10, 5, up = false))
        assertEquals("never below one step", 5, MovementLogic.stepAmount(5, 5, up = false))
        assertEquals(MovementLogic.MAX_AMOUNT, MovementLogic.stepAmount(MovementLogic.MAX_AMOUNT, 5, up = true))
    }

    @Test
    fun aBurstIsTaggedToTheLatestMealWithinTheWindow() {
        val times = MovementLogic.mealTimes(MovementConfig(), emptyMap())
        assertEquals(Meal.LUNCH, MovementLogic.guessMeal(13 * 60 + 25, times))
        assertEquals(Meal.BREAKFAST, MovementLogic.guessMeal(8 * 60 + 45, times))
        assertNull("before any meal", MovementLogic.guessMeal(6 * 60, times))
        assertEquals("the usual last meal is mid-afternoon", Meal.DINNER, MovementLogic.guessMeal(17 * 60, times))
        assertNull("too long after the last meal", MovementLogic.guessMeal(20 * 60, times))
    }

    @Test
    fun aSecondMealNeverOverwritesTheFirst() {
        val config = MovementConfig(mealMinutes = mapOf(Meal.BREAKFAST to 8 * 60, Meal.LUNCH to 13 * 60, Meal.DINNER to 19 * 60 + 30))
        // With the old fixed times a 15:07 meal is nearest lunch. Lunch was eaten at 12:35, so this is
        // a new meal and takes the dinner slot instead of replacing lunch.
        assertEquals(Meal.DINNER, MovementLogic.mealJustEaten(15 * 60 + 7, config, mapOf(Meal.LUNCH to 12 * 60 + 35)))
        // A second tap a few minutes later corrects the same meal.
        assertEquals(Meal.LUNCH, MovementLogic.mealJustEaten(12 * 60 + 50, config, mapOf(Meal.LUNCH to 12 * 60 + 35)))
        // Nothing logged yet: the nearest slot, as before.
        assertEquals(Meal.LUNCH, MovementLogic.mealJustEaten(15 * 60 + 7, config))
        // No later slot left: the nearest one is kept and not pushed backwards.
        assertEquals(Meal.DINNER, MovementLogic.mealJustEaten(21 * 60, config, mapOf(Meal.DINNER to 18 * 60)))
    }

    @Test
    fun justEatenMovesThatMealForTodayOnly() {
        val config = MovementConfig()
        assertEquals(Meal.LUNCH, MovementLogic.mealJustEaten(13 * 60 + 45, config))
        assertEquals(Meal.BREAKFAST, MovementLogic.mealJustEaten(9 * 60, config))
        assertEquals("a mid-afternoon meal is dinner, not a late lunch", Meal.DINNER, MovementLogic.mealJustEaten(15 * 60 + 7, config))
        assertEquals(Meal.DINNER, MovementLogic.mealJustEaten(21 * 60, config))
        val times = MovementLogic.mealTimes(config, mapOf(Meal.LUNCH to 14 * 60 + 10))
        assertEquals(14 * 60 + 10, times[Meal.LUNCH])
        assertEquals(8 * 60 + 30, times[Meal.BREAKFAST])
        // A late lunch still gets its burst tagged to lunch.
        assertEquals(Meal.LUNCH, MovementLogic.guessMeal(14 * 60 + 30, times))
    }

    @Test
    fun mealsCoveredIgnoresUntaggedBursts() {
        val entries = listOf(
            MovementLogic.entry(walk, 10, at(5, 8, 20), Meal.BREAKFAST),
            MovementLogic.entry(squats, 30, at(5, 8, 40), Meal.BREAKFAST),
            MovementLogic.entry(squats, 30, at(5, 16), null),
        )
        assertEquals(setOf(Meal.BREAKFAST), MovementLogic.mealsCovered(entries))
    }

    @Test
    fun theRunCountsBackFromTodayAndForgivesATodayNotYetDone() {
        val today = LocalDate.of(2026, 12, 5)
        assertEquals(0, MovementLogic.streak(emptySet(), today))
        assertEquals(1, MovementLogic.streak(setOf("2026-12-05"), today))
        assertEquals(3, MovementLogic.streak(setOf("2026-12-03", "2026-12-04", "2026-12-05"), today))
        assertEquals("today not done yet, run to yesterday stands", 2, MovementLogic.streak(setOf("2026-12-03", "2026-12-04"), today))
        assertEquals("a missed day breaks it", 1, MovementLogic.streak(setOf("2026-12-02", "2026-12-04"), today))
        assertEquals(0, MovementLogic.streak(setOf("2026-12-02"), today))
    }

    @Test
    fun entriesAreScopedToTheirLocalDay() {
        val entries = listOf(
            MovementLogic.entry(walk, 10, at(4, 20), Meal.DINNER),
            MovementLogic.entry(walk, 20, at(5, 13, 20), Meal.LUNCH),
        )
        assertEquals(listOf("20-minute walk"), MovementLogic.entriesOn(entries, "2026-12-05", zone).map { it.label })
        assertEquals(setOf("2026-12-04", "2026-12-05"), MovementLogic.daysWithAfterMeal(entries, zone))
    }

    @Test
    fun elapsedTimeFormatting() {
        assertEquals("0:00", MovementLogic.formatElapsed(0))
        assertEquals("47:18", MovementLogic.formatElapsed(47 * 60 + 18))
        assertEquals("1:02:05", MovementLogic.formatElapsed(3600 + 2 * 60 + 5))
        assertEquals("0:00", MovementLogic.formatElapsed(-5))
    }

    @Test
    fun journalRowFollowsTheNumericConvention() {
        val some = MovementLogic.journalRow(2, "2026-12-06")
        assertEquals(JOURNAL_DEVICE_ID, some.deviceId)
        assertEquals("2026-12-06", some.day)
        assertTrue(some.answeredYes)
        assertEquals(2.0, some.numericValue!!, 0.0)
        val none = MovementLogic.journalRow(0, "2026-12-06")
        assertFalse(none.answeredYes)
        assertNull("a number accompanies a yes, never a no", none.numericValue)
    }

    @Test
    fun configSurvivesARoundTrip() {
        val config = MovementConfig(
            customPresets = listOf(MovePreset("lunges", "Lunges", MoveUnit.REPS, 20, 5)),
            lastAmounts = mapOf("walk" to 20, "lunges" to 24),
            mealMinutes = mapOf(Meal.DINNER to 20 * 60),
            nudgesEnabled = false,
            nudgeDelayMinutes = 20,
            sessionReminderMinutes = 60,
        )
        assertEquals(config, MovementCodec.decodeConfig(MovementCodec.encodeConfig(config)))
        assertEquals(MovementConfig(), MovementCodec.decodeConfig("{broken"))
        assertEquals(MovementConfig(), MovementCodec.decodeConfig(null))
    }

    @Test
    fun customPresetsJoinTheBuiltInOnes() {
        val config = MovementConfig(customPresets = listOf(MovePreset("lunges", "Lunges", MoveUnit.REPS, 20, 5)))
        assertEquals(listOf("walk", "squats", "push-ups", "stairs", "lunges"), config.presets.map { it.id })
        assertNotNull(config.preset("lunges"))
        assertNull(config.preset("gone"))
        assertEquals("walk-2", MovementLogic.newPresetId(config.presets.map { it.id }.toSet(), "Walk"))
    }

    @Test
    fun entriesSurviveARoundTripAndOldOnesAreDropped() {
        val today = LocalDate.of(2026, 12, 5)
        val recent = MovementLogic.entry(walk, 20, at(5, 13, 20), Meal.LUNCH)
        val untagged = MovementLogic.entry(squats, 30, at(5, 16), null)
        val ancient = MovementLogic.entry(walk, 10, at(5, 9) - (MovementCodec.LOG_RETENTION_DAYS + 5) * 86_400L, Meal.BREAKFAST)
        val decoded = MovementCodec.decodeEntries(MovementCodec.encodeEntries(listOf(untagged, recent, ancient), today, zone))
        assertEquals(listOf(recent, untagged), decoded)
        assertTrue(MovementCodec.decodeEntries("{}").isEmpty())
    }

    @Test
    fun mealOverridesBelongToOneDay() {
        val raw = MovementCodec.encodeOverrides("2026-12-05", mapOf(Meal.LUNCH to 850, Meal.DINNER to 1200))
        assertEquals(mapOf(Meal.LUNCH to 850, Meal.DINNER to 1200), MovementCodec.decodeOverrides(raw, "2026-12-05"))
        assertTrue("yesterday's override is ignored", MovementCodec.decodeOverrides(raw, "2026-12-06").isEmpty())
        assertTrue(MovementCodec.decodeOverrides("garbage", "2026-12-05").isEmpty())
        assertTrue(MovementCodec.decodeOverrides(MovementCodec.encodeOverrides("2026-12-05", emptyMap()), "2026-12-05").isEmpty())
    }

    @Test
    fun sessionSurvivesARoundTrip() {
        val session = RunningSession(1_800_000_000_000L, "Strength", native = true)
        assertEquals(session, MovementCodec.decodeSession(MovementCodec.encodeSession(session)))
        assertNull(MovementCodec.decodeSession(null))
        assertNull(MovementCodec.decodeSession("""{"startMs":0,"sport":"Strength"}"""))
    }

    @Test
    fun everySessionSportIsOneTheAppKnows() {
        val known = com.noop.analytics.WorkoutSport.all.map { it.name }.toSet()
        assertTrue(MovementLogic.SESSION_SPORTS.all { it in known })
    }

    @Test
    fun aFinishedSessionBecomesAManualWorkoutRow() {
        val start = 1_800_000_000_000L
        val session = RunningSession(start, "Strength")
        val row = MovementActions.workoutRow(session, endMs = start + 47 * 60_000L, nowMs = start + 60 * 60_000L)!!
        assertEquals("my-whoop", row.deviceId)
        assertEquals("manual", row.source)
        assertEquals("Strength", row.sport)
        assertEquals(start / 1000L, row.startTs)
        assertEquals(47 * 60.0, row.durationS!!, 0.0)
        assertNull("under a minute is not a workout", MovementActions.workoutRow(session, start + 30_000L, start + 60_000L))
        assertNull("cannot end in the future", MovementActions.workoutRow(session, start + 120 * 60_000L, start + 60 * 60_000L))
    }

    @Test
    fun theSessionCheckIsDueAtStartPlusTheReminderThenAtTheSnooze() {
        val start = 1_800_000_000_000L
        val min = 60_000L
        // Fresh session: start + 90.
        assertEquals(start + 90 * min, MovementReminder.sessionCheckAtMs(start, 90, 0L, start + 10 * min))
        // Asked at 90 and snoozed to 120: re-arming at 95 must not ask again until 120.
        assertEquals(start + 120 * min, MovementReminder.sessionCheckAtMs(start, 90, start + 120 * min, start + 95 * min))
        // Long overdue with nothing stored (app was killed): a few seconds from now, never the past.
        assertEquals(start + 200 * min + 5_000L, MovementReminder.sessionCheckAtMs(start, 90, 0L, start + 200 * min))
    }

    @Test
    fun theNudgeFollowsTodaysMealTimeThenTomorrowsUsualOne() {
        val noon = LocalDateTime.of(2026, 12, 5, 12, 0)
        fun ms(d: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, d, h, m).atZone(zone).toInstant().toEpochMilli()
        // Lunch at 13:00, nudge 15 minutes later, still ahead today.
        assertEquals(ms(5, 13, 15), MovementReminder.nextNudgeMillis(13 * 60, 13 * 60, 15, noon, zone))
        // Breakfast already passed: tomorrow at the usual time.
        assertEquals(ms(6, 8, 15), MovementReminder.nextNudgeMillis(8 * 60, 8 * 60, 15, noon, zone))
        // "I've just eaten" at 14:10 moves today's lunch nudge to 14:25.
        val after = LocalDateTime.of(2026, 12, 5, 14, 10)
        assertEquals(ms(5, 14, 25), MovementReminder.nextNudgeMillis(14 * 60 + 10, 13 * 60, 15, after, zone))
        // Once that has fired, the next lunch nudge is tomorrow at the USUAL time, not the override.
        val later = LocalDateTime.of(2026, 12, 5, 14, 30)
        assertEquals(ms(6, 13, 15), MovementReminder.nextNudgeMillis(14 * 60 + 10, 13 * 60, 15, later, zone))
    }

    @Test
    fun nudgeWordingMentionsTheRun() {
        assertEquals("Time to move after lunch", MovementLogic.nudgeTitle(Meal.LUNCH))
        assertTrue(MovementLogic.nudgeBody(5).contains("5-day run"))
        assertTrue(MovementLogic.nudgeBody(1).contains("two days"))
        assertFalse(MovementLogic.nudgeBody(0).contains("run"))
    }
}
