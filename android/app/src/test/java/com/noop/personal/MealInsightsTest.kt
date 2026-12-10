package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The meal log and the arithmetic behind the Meals screen. */
class MealInsightsTest {

    private val zone: ZoneId = ZoneId.of("UTC")

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toEpochSecond()

    /** One reading a minute from 30 minutes before [meal] to 120 after: [before] bpm, then [after] bpm. */
    private fun trace(meal: Long, before: Double, after: Double): List<HrMinute> =
        (-30 until 120).map { m -> HrMinute(meal + m * 60L, if (m < 0) before else after) }

    private fun walk(at: Long, minutes: Int = 10) = MoveEntry("w$at", "walk", "Walk", MoveUnit.MINUTES, minutes, at, Meal.DINNER)

    @Test
    fun theRiseIsTheMeanAfterEatingLessTheMedianBefore() {
        val meal = at(3, 19)
        val r = MealInsights.response(MealEvent(meal, Meal.DINNER), trace(meal, 60.0, 72.0), emptyList())!!
        assertEquals(60.0, r.baseline, 1e-9)
        assertEquals(12.0, r.rise, 1e-9)
        assertFalse(r.moved)
    }

    @Test
    fun minutesSpentMovingAndSettlingAreLeftOutOfTheRise() {
        val meal = at(3, 19)
        val logged = meal + 30 * 60L // a 10-minute walk, logged 30 minutes after eating
        val window = MealInsights.moveWindow(walk(logged))
        // Heart rate is 110 across the whole excluded window and 70 everywhere else after the meal.
        val minutes = trace(meal, 60.0, 70.0).map { if (it.ts in window) it.copy(bpm = 110.0) else it }
        val r = MealInsights.response(MealEvent(meal, Meal.DINNER), minutes, listOf(walk(logged)))!!
        assertTrue(r.moved)
        assertEquals("the walk's own heart rate does not count against it", 10.0, r.rise, 1e-9)
        assertEquals("ten minutes of walking, two of lead-in", logged - 12 * 60L, window.first)
        assertEquals("ten minutes to settle", logged + 10 * 60L, window.last)
    }

    @Test
    fun movementOutsideTheTwoHoursDoesNotMarkAMealAsMoved() {
        val meal = at(3, 19)
        val late = walk(meal + 121 * 60L)
        val early = walk(meal - 5 * 60L)
        val r = MealInsights.response(MealEvent(meal, Meal.DINNER), trace(meal, 60.0, 70.0), listOf(late, early))!!
        assertFalse(r.moved)
    }

    @Test
    fun aMealWithTooLittleStrapDataAroundItIsNotScored() {
        val meal = at(3, 19)
        val full = trace(meal, 60.0, 70.0)
        assertNull("no baseline", MealInsights.response(MealEvent(meal, Meal.DINNER), full.filter { it.ts >= meal }, emptyList()))
        val thinAfter = full.filter { it.ts < meal + 40 * 60L }
        assertNull("only 40 minutes after", MealInsights.response(MealEvent(meal, Meal.DINNER), thinAfter, emptyList()))
        assertNull(MealInsights.response(MealEvent(meal, Meal.DINNER), emptyList(), emptyList()))
    }

    private fun resp(rise: Double, moved: Boolean) = MealResponse(MealEvent(1L, Meal.LUNCH), 60.0, rise, moved)

    @Test
    fun theComparisonWaitsForFiveMealsOfEachKind() {
        val few = MealInsights.compare(List(5) { resp(6.0, true) } + List(4) { resp(11.0, false) })
        assertFalse(few.ready)
        assertEquals("Needs 5 meals of each kind. So far: 5 followed by movement, 4 not.", MealInsights.comparisonText(few))
        val enough = MealInsights.compare(List(5) { resp(6.0, true) } + List(5) { resp(11.0, false) })
        assertTrue(enough.ready)
        assertEquals(6.0, enough.movedRise!!, 1e-9)
        assertEquals(11.0, enough.stillRise!!, 1e-9)
        assertEquals(
            "On your logged meals, heart rate ran 5 bpm lower after eating when you moved.",
            MealInsights.comparisonText(enough),
        )
    }

    @Test
    fun theComparisonSaysSoWhenMovingMadeThingsWorseOrNoDifference() {
        val worse = MealInsights.compare(List(5) { resp(12.0, true) } + List(5) { resp(9.0, false) })
        assertEquals("On your logged meals, heart rate ran 3 bpm higher after eating when you moved.", MealInsights.comparisonText(worse))
        val same = MealInsights.compare(List(5) { resp(9.2, true) } + List(5) { resp(9.0, false) })
        assertEquals("On your logged meals, moving after eating made no difference to heart rate.", MealInsights.comparisonText(same))
        val empty = MealInsights.compare(emptyList())
        assertNull(empty.movedRise)
        assertNull(empty.stillRise)
    }

    @Test
    fun theLastMealIsTheLatestOneFromMidAfternoonOn() {
        val events = listOf(
            MealEvent(at(3, 8), Meal.BREAKFAST),
            MealEvent(at(3, 13), Meal.LUNCH),
            MealEvent(at(3, 19, 40), Meal.DINNER),
            MealEvent(at(4, 13), Meal.LUNCH),
        )
        assertEquals(at(3, 19, 40), MealInsights.lastMeal(events, "2026-11-03", zone)!!.at)
        assertNull("a lunch alone is not a last meal", MealInsights.lastMeal(events, "2026-11-04", zone))
    }

    @Test
    fun anEarlyLastMealStillCounts() {
        val events = listOf(
            MealEvent(at(5, 8, 20), Meal.BREAKFAST),
            MealEvent(at(5, 12, 35), Meal.LUNCH),
            MealEvent(at(5, 14, 40), Meal.LUNCH), // eaten from 14:00 on, whatever it was called
            MealEvent(at(6, 13, 30), Meal.DINNER), // logged as dinner, however early
            MealEvent(at(7, 13, 59), Meal.LUNCH),
        )
        assertEquals(at(5, 14, 40), MealInsights.lastMeal(events, "2026-11-05", zone)!!.at)
        assertEquals(at(6, 13, 30), MealInsights.lastMeal(events, "2026-11-06", zone)!!.at)
        assertNull(MealInsights.lastMeal(events, "2026-11-07", zone))
    }

    @Test
    fun lateLunchesBecomeDinnerOnlyWhereTheDayHasNone() {
        val events = listOf(
            MealEvent(at(7, 9, 12), Meal.BREAKFAST),
            MealEvent(at(7, 15, 12), Meal.LUNCH),
            MealEvent(at(6, 13, 45), Meal.LUNCH),
            MealEvent(at(6, 16), Meal.DINNER),
            MealEvent(at(8, 14, 30), Meal.LUNCH),
            MealEvent(at(8, 18), Meal.DINNER),
        )
        val fixed = MealCodec.relabelLateLunches(events, zone)
        assertEquals(events.map { it.at }, fixed.map { it.at })
        assertEquals(Meal.DINNER, fixed.first { it.at == at(7, 15, 12) }.meal)
        assertEquals(Meal.LUNCH, fixed.first { it.at == at(6, 13, 45) }.meal)
        assertEquals("a day that already has a dinner keeps its late lunch", Meal.LUNCH, fixed.first { it.at == at(8, 14, 30) }.meal)
        assertEquals(fixed, MealCodec.relabelLateLunches(fixed, zone))
    }

    @Test
    fun aMealIsReadAgainstTheNightStoredUnderTheFollowingDay() {
        val events = listOf(MealEvent(at(3, 19, 30), Meal.DINNER))
        val night = NightMetric(hrv = 58.0, restingHr = 52.0, sleepMinutes = 440.0, efficiency = 91.0)
        val rows = MealInsights.nights(
            events,
            nightByDay = mapOf("2026-11-04" to night, "2026-11-03" to NightMetric(1.0, 1.0, 1.0, 1.0)),
            sleepStartByDay = mapOf("2026-11-04" to at(3, 23, 0)),
            zone = zone,
        )
        assertEquals(1, rows.size)
        assertEquals("2026-11-03", rows[0].day)
        assertEquals(night, rows[0].night)
        assertEquals(210, rows[0].gapMinutes)
    }

    @Test
    fun aMissingNightDropsTheDayAndAMissingSleepStartLeavesTheGapUnknown() {
        val events = listOf(MealEvent(at(3, 19), Meal.DINNER), MealEvent(at(5, 20), Meal.DINNER))
        val rows = MealInsights.nights(events, mapOf("2026-11-06" to NightMetric(50.0, null, null, null)), emptyMap(), zone)
        assertEquals(listOf("2026-11-05"), rows.map { it.day })
        assertNull(rows[0].gapMinutes)
        assertNull("no known gaps, so no split", MealInsights.split(rows))
    }

    private fun night(day: Int, gap: Int, hrv: Double) =
        MealNight("2026-11-%02d".format(day), at(day, 19), gap, NightMetric(hrv, 50.0, 420.0, 90.0))

    @Test
    fun nightsAreSplitAtThreeHoursBeforeSleep() {
        val nights = (1..5).map { night(it, 200, 60.0) } + (6..10).map { night(it, 90, 50.0) }
        val split = MealInsights.split(nights)!!
        assertEquals(180, split.thresholdMinutes)
        assertFalse(split.usesMedian)
        assertEquals(5, split.earlyNights)
        assertEquals(5, split.lateNights)
        val hrv = split.rows.first { it.label == "HRV" }
        assertTrue(hrv.ready)
        assertEquals(60.0, hrv.early!!, 1e-9)
        assertEquals(50.0, hrv.late!!, 1e-9)
    }

    @Test
    fun whenEveryNightIsOnOneSideTheWearersOwnMedianGapDividesThem() {
        // Always eats late: every gap is under three hours.
        val nights = listOf(60, 70, 80, 90, 100, 110, 120, 130, 140, 150).mapIndexed { i, g -> night(i + 1, g, 50.0 + i) }
        val split = MealInsights.split(nights)!!
        assertTrue(split.usesMedian)
        assertEquals(105, split.thresholdMinutes)
        assertEquals(5, split.earlyNights)
        assertEquals(5, split.lateNights)
    }

    @Test
    fun figuresAndGapsReadPlainly() {
        assertEquals("+9 bpm", MealInsights.signedBpm(9.4))
        assertEquals("-2 bpm", MealInsights.signedBpm(-2.2))
        assertEquals("+0 bpm", MealInsights.signedBpm(0.3))
        assertEquals("3h 10m", MealInsights.gapText(190))
        assertEquals("45m", MealInsights.gapText(45))
        assertEquals("7h 24m", MealInsights.figure(444.0, "min"))
        assertEquals("91%", MealInsights.figure(90.6, "%"))
        assertEquals("58 ms", MealInsights.figure(58.2, "ms"))
        assertEquals("–", MealInsights.figure(null, "ms"))
        assertEquals(2.5, MealInsights.median(listOf(4.0, 1.0, 2.0, 3.0)), 1e-9)
    }

    @Test
    fun theMealLogKeepsOneEntryPerMealPerDayAndSurvivesARoundTrip() {
        val first = MealEvent(at(3, 19), Meal.DINNER)
        val corrected = MealEvent(at(3, 19, 40), Meal.DINNER)
        val lunch = MealEvent(at(3, 13), Meal.LUNCH)
        val nextDay = MealEvent(at(4, 19), Meal.DINNER)
        var log = MealCodec.upsert(emptyList(), first, zone)
        log = MealCodec.upsert(log, lunch, zone)
        log = MealCodec.upsert(log, corrected, zone)
        log = MealCodec.upsert(log, nextDay, zone)
        assertEquals(setOf(lunch, corrected, nextDay), log.toSet())
        val back = MealCodec.decode(MealCodec.encode(log, LocalDate.of(2026, 11, 10), zone))
        assertEquals(listOf(lunch, corrected, nextDay), back)
    }

    @Test
    fun oldMealsAreDroppedAndBadDataDecodesToNothing() {
        val old = MealEvent(LocalDateTime.of(2025, 1, 1, 19, 0).atZone(zone).toEpochSecond(), Meal.DINNER)
        val recent = MealEvent(at(3, 19), Meal.DINNER)
        val back = MealCodec.decode(MealCodec.encode(listOf(old, recent), LocalDate.of(2026, 11, 10), zone))
        assertEquals(listOf(recent), back)
        assertTrue(MealCodec.decode(null).isEmpty())
        assertTrue(MealCodec.decode("not json").isEmpty())
        assertNotNull(MealCodec.decode("[{\"at\":5}]"))
        assertTrue("a row with no meal is skipped", MealCodec.decode("[{\"at\":5}]").isEmpty())
    }
}
