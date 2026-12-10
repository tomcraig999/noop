package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Supplement, blood pressure and light comparisons; the light log; the backup entry; the weekly report. */
class ExperimentsTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private fun day(d: Int) = "2026-11-%02d".format(d)
    private fun at(d: Int, hour: Int, minute: Int = 0): Long = LocalDateTime.of(2026, 11, d, hour, minute).atZone(zone).toEpochSecond()
    private fun night(hrv: Double, sleep: Double = 420.0) = NightMetric(hrv, 52.0, sleep, 90.0, 70.0)

    private val magnesium = Supplement("mg", "Magnesium", "", DaySlot.EVENING)
    private val zinc = Supplement("zn", "Zinc", "", DaySlot.MIDDAY)
    private val stack = MyDayConfig(supplements = listOf(magnesium, zinc))

    @Test
    fun aSupplementIsReadAgainstTheNightStoredUnderTheNextDay() {
        // Days 1-5: both taken. Days 6-10: zinc only. Nights after magnesium days read 60, the rest 50.
        val log = (1..10).associate { d -> day(d) to (if (d <= 5) mapOf("mg" to 1L, "zn" to 1L) else mapOf("zn" to 1L)) }
        val nights = (2..11).associate { d -> day(d) to night(if (d <= 6) 60.0 else 50.0) }
        val result = Experiments.supplements(stack, log, nights, LocalDate.of(2026, 11, 20))
        val mg = result.first { it.supplement.id == "mg" }
        assertTrue(mg.ready)
        assertEquals(5, mg.takenDays)
        assertEquals(5, mg.skippedDays)
        val hrv = mg.rows.first { it.label == "HRV" }
        assertEquals(60.0, hrv.early!!, 1e-9)
        assertEquals(50.0, hrv.late!!, 1e-9)
        assertEquals("Recovery leads the table", "Recovery", mg.rows.first().label)
        assertEquals("5 nights after taking it, 5 after not.", Experiments.supplementStatus(mg))
    }

    @Test
    fun aSupplementTakenEveryLoggedDayHasNothingToCompareWith() {
        val log = (1..10).associate { d -> day(d) to mapOf("mg" to 1L, "zn" to 1L) }
        val nights = (2..11).associate { d -> day(d) to night(55.0) }
        val zn = Experiments.supplements(stack, log, nights, LocalDate.of(2026, 11, 20)).first { it.supplement.id == "zn" }
        assertFalse(zn.ready)
        assertEquals(0, zn.skippedDays)
        assertTrue(Experiments.supplementStatus(zn).startsWith("Taken on all 10 logged days"))
    }

    @Test
    fun aDayWithNoTicksAtAllIsNotCountedAsSkippedAndTodayIsLeftOut() {
        val log = mapOf(day(1) to mapOf("zn" to 1L), day(2) to emptyMap(), day(20) to mapOf("zn" to 1L))
        val nights = (2..21).associate { d -> day(d) to night(55.0) }
        val mg = Experiments.supplements(stack, log, nights, LocalDate.of(2026, 11, 20)).first { it.supplement.id == "mg" }
        assertEquals("only day 1 counts: day 2 was unused and day 20 is today", 1, mg.skippedDays)
        assertEquals(0, mg.takenDays)
    }

    private fun reading(d: Int, hour: Int, sys: Int, dia: Int) = BpReading(at(d, hour), sys, dia, null, null, emptyList())

    @Test
    fun morningBloodPressureIsSplitAtTheWearersOwnMedianNight() {
        // Ten mornings. Long-sleep nights (days 1-5) are followed by 120/78, short ones by 130/84.
        val readings = (1..10).map { d -> if (d <= 5) reading(d, 8, 120, 78) else reading(d, 8, 130, 84) } +
            reading(3, 20, 150, 95) // an evening reading must not be counted
        val nights = (1..10).associate { d -> day(d) to night(55.0, sleep = if (d <= 5) 480.0 else 360.0) }
        val sleep = Experiments.bloodPressure(readings, nights, zone).first { it.label == "Sleep" }
        assertTrue(sleep.ready)
        assertEquals(120 to 78, sleep.high)
        assertEquals(130 to 84, sleep.low)
        assertEquals("Longer", sleep.highName)
    }

    @Test
    fun bloodPressureRowsStayEmptyWithoutAMatchingNight() {
        val rows = Experiments.bloodPressure(listOf(reading(1, 8, 120, 78)), emptyMap(), zone)
        assertTrue(rows.all { it.highCount == 0 && it.lowCount == 0 && !it.ready })
    }

    @Test
    fun anEveningIsScoredFromTheTwoHoursBeforeSleepAndNeedsSixReadings() {
        val sleep = at(3, 23)
        val full = (1..12).associate { i -> (sleep - i * 600L) to 100.0 } + (sleep to 9999.0) + ((sleep - 13 * 600L) to 9999.0)
        assertEquals("readings outside the window are ignored", 100.0, Experiments.eveningLevel(full, sleep)!!, 1e-9)
        val thin = (1..5).associate { i -> (sleep - i * 600L) to 100.0 }
        assertNull(Experiments.eveningLevel(thin, sleep))
    }

    @Test
    fun nightsAreRankedBrighterOrDimmerAndAFlatSensorIsCalledOut() {
        val starts = (1..10).associate { d -> day(d) to at(d, 3) } // day d's night began at 03:00 that day
        val levels = HashMap<Long, Double>()
        for (d in 1..10) for (i in 1..12) levels[at(d, 3) - i * 600L] = if (d <= 5) 400.0 else 40.0
        val nights = (1..10).associate { d -> day(d) to night(if (d <= 5) 48.0 else 58.0) }
        val split = Experiments.light(levels, starts, nights)!!
        assertTrue(split.ready)
        assertFalse(split.flat)
        assertEquals(5, split.brighterNights)
        assertEquals(48.0, split.rows.first { it.label == "HRV" }.early!!, 1e-9)
        assertEquals(58.0, split.rows.first { it.label == "HRV" }.late!!, 1e-9)

        val same = levels.mapValues { 7.0 }
        assertTrue(Experiments.light(same, starts, nights)!!.flat)
        assertNull(Experiments.light(emptyMap(), starts, nights))
    }

    @Test
    fun theLightWordIsReadLittleEndianAndSkippedOffTheWrist() {
        val frame = ByteArray(96)
        frame[LightBuckets.CONTACT_OFFSET] = 1
        frame[LightBuckets.AMBIENT_OFFSET] = 0x34
        frame[LightBuckets.AMBIENT_OFFSET + 1] = 0x12
        assertEquals(0x1234, LightBuckets.read(frame))
        frame[LightBuckets.AMBIENT_OFFSET + 1] = 0xFF.toByte()
        assertEquals("unsigned", 0xFF34, LightBuckets.read(frame))
        frame[LightBuckets.CONTACT_OFFSET] = 0
        assertNull("off the wrist", LightBuckets.read(frame))
        assertNull("too short", LightBuckets.read(ByteArray(40)))
    }

    @Test
    fun lightBucketsKeepEveningHoursRoundTripAndAgeOut() {
        assertTrue(LightBuckets.keepsHour(17) && LightBuckets.keepsHour(23) && LightBuckets.keepsHour(3))
        assertFalse(LightBuckets.keepsHour(4) || LightBuckets.keepsHour(12) || LightBuckets.keepsHour(16))
        assertEquals(1200L, LightBuckets.bucketOf(1799L))
        val now = at(20, 12)
        val buckets = mapOf(at(19, 22) to (900L to 3), (now - 200 * 86_400L) to (5L to 1))
        val back = LightBuckets.decode(LightBuckets.encode(buckets, now))
        assertEquals("the old bucket is dropped", mapOf(at(19, 22) to (900L to 3)), back)
        assertEquals(300.0, LightBuckets.means(back).getValue(at(19, 22)), 1e-9)
        assertTrue(LightBuckets.decode("rubbish;1:2;x:y:z").isEmpty())
    }

    @Test
    fun theBackupEntryCarriesEveryValueTypeAndIgnoresFilesItDoesNotOwn() {
        val files = mapOf(
            "personal_my_day" to mapOf("config" to "{\"a\":1}", "count" to 3, "at" to 1_800_000_000_000L, "on" to true, "ratio" to 0.5f),
            "someone_elses" to mapOf("secret" to "x"),
        )
        val back = PersonalBackup.decode(PersonalBackup.encode(files))
        assertEquals(setOf("personal_my_day"), back.keys)
        val v = back.getValue("personal_my_day")
        assertEquals("{\"a\":1}", v["config"])
        assertEquals(3, v["count"])
        assertEquals(1_800_000_000_000L, v["at"])
        assertEquals(true, v["on"])
        assertEquals(0.5f, v["ratio"])
        assertTrue(PersonalBackup.decode("not json").isEmpty())
        assertTrue("every file the fork writes is listed", PersonalBackup.FILES.containsAll(listOf("personal_my_day", "personal_movement", "personal_bp", "personal_ui", "personal_light", "personal_week")))
    }

    @Test
    fun theWeekRunsFromMondayAndTheReportIsDueOnceOnSundayEvening() {
        val sunday = LocalDate.of(2026, 11, 8)
        assertEquals(DayOfWeek.SUNDAY, sunday.dayOfWeek)
        assertEquals((2..8).map { day(it) }, PersonalWeek.daysSoFar(sunday))
        assertEquals(listOf(day(2), day(3), day(4)), PersonalWeek.daysSoFar(LocalDate.of(2026, 11, 4)))
        assertEquals("2026-10-26", PersonalWeek.previousWeek(sunday).first())
        assertEquals(day(1), PersonalWeek.previousWeek(sunday).last())
        assertTrue(PersonalWeek.due(sunday.atTime(18, 5), null, true))
        assertFalse("too early", PersonalWeek.due(sunday.atTime(17, 59), null, true))
        assertFalse("already sent", PersonalWeek.due(sunday.atTime(19, 0), "2026-11-02", true))
        assertFalse("switched off", PersonalWeek.due(sunday.atTime(19, 0), null, false))
        assertFalse("not a Sunday", PersonalWeek.due(sunday.minusDays(1).atTime(19, 0), null, true))
    }

    @Test
    fun theWeeklyReportSetsThisWeekAgainstTheLast() {
        val sunday = LocalDate.of(2026, 11, 8)
        val readings = listOf(reading(3, 8, 122, 78), reading(5, 8, 126, 82), reading(5, 20, 118, 76), LocalDateTime.of(2026, 10, 28, 8, 0).atZone(zone).toEpochSecond().let { BpReading(it, 130, 84, null, null, emptyList()) })
        val log = (2..8).associate { d -> day(d) to (if (d == 4) mapOf("zn" to 1L) else mapOf("mg" to 1L, "zn" to 1L)) }
        val moves = listOf(MoveEntry("a", "walk", "Walk", MoveUnit.MINUTES, 10, at(3, 20), Meal.DINNER))
        val meals = listOf(MealEvent(at(3, 19, 0), Meal.DINNER), MealEvent(at(4, 20, 0), Meal.DINNER), MealEvent(at(4, 13), Meal.LUNCH))
        val s = PersonalWeek.build(readings, BpTarget(130, 85), stack, log, moves, meals, sunday, use24Hour = true, zone = zone)
        assertEquals(listOf("Blood pressure", "Supplements", "Movement after meals", "Meals"), s.map { it.title })
        assertEquals("122/79", s[0].headline)
        assertTrue(s[0].lines.contains("Week before: 130/84 (-8 systolic)"))
        assertTrue(s[0].lines.contains("Inside your target of 130/85."))
        assertEquals("93% taken", s[1].headline)
        assertTrue(s[1].lines.contains("Most missed: Magnesium (1 day)"))
        assertEquals("1 of 21 meals", s[2].headline)
        assertEquals("3 meals logged", s[3].headline)
        assertTrue(s[3].lines.single().startsWith("Last meal of the day, on average: 19:30 (2 evenings)"))
        assertEquals("Blood pressure 122/79 · Supplements 93% taken · Movement after meals 1 of 21 meals · Meals 3 meals logged", PersonalWeek.summary(s))
        assertEquals("Nothing logged this week yet.", PersonalWeek.summary(emptyList()))
    }

    @Test
    fun aWeekFromBeforeLoggingBeganIsNotComparedAgainst() {
        // First tick and first burst both fall on the Friday of the week before: that week was not
        // logged from its start, so it is not held up as "14% taken" or "1 of 21 meals".
        val sunday = LocalDate.of(2026, 11, 15)
        val log = (listOf(6) + (9..15)).associate { d -> day(d) to mapOf("mg" to 1L, "zn" to 1L) }
        val moves = listOf(
            MoveEntry("a", "walk", "Walk", MoveUnit.MINUTES, 10, at(6, 20), Meal.DINNER),
            MoveEntry("b", "walk", "Walk", MoveUnit.MINUTES, 10, at(10, 20), Meal.DINNER),
        )
        val s = PersonalWeek.build(emptyList(), BpTarget(130, 85), stack, log, moves, emptyList(), sunday, use24Hour = true, zone = zone)
        assertEquals(listOf("Supplements", "Movement after meals"), s.map { it.title })
        assertTrue(s.none { section -> section.lines.any { it.startsWith("Week before") } })
        // Logging that began on or before that week's Monday is compared as before.
        val early = log + (day(2) to mapOf("zn" to 1L))
        val movesEarly = moves + MoveEntry("c", "walk", "Walk", MoveUnit.MINUTES, 10, at(2, 20), Meal.DINNER)
        val t = PersonalWeek.build(emptyList(), BpTarget(130, 85), stack, early, movesEarly, emptyList(), sunday, use24Hour = true, zone = zone)
        assertTrue(t[0].lines.any { it.startsWith("Week before: ") })
        assertTrue(t[1].lines.contains("Week before: 2 of 21 meals."))
    }

    @Test
    fun theCoachIsOnlyGivenMealFiguresTheScreenWouldShow() {
        val thin = MealComparison(2, 6.0, 9, 11.0)
        assertTrue(PersonalCoachContext.mealLines(thin, null).isEmpty())
        val ready = MealComparison(5, 6.0, 6, 11.0)
        val lines = PersonalCoachContext.mealLines(ready, null)
        assertEquals(1, lines.size)
        assertTrue(lines[0].contains("+6 bpm when followed by movement (5 meals)"))
        assertTrue(lines[0].contains("+11 bpm when not (6 meals)"))
    }

    @Test
    fun everyNotificationRouteIsAKnownScreen() {
        assertTrue(PersonalNav.ROUTE_MY_DAY in PersonalNav.ROUTES)
        assertTrue(PersonalNav.ROUTE_WEEK in PersonalNav.ROUTES)
        assertFalse("settings" in PersonalNav.ROUTES)
    }
}
