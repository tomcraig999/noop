package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Sick nights, journal experiments, fasts, late nights, the morning rating, the BP reminder and running figures. */
class Build24Test {

    private val zone: ZoneId = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toEpochSecond()
    private fun day(d: Int) = "2026-11-%02d".format(d)
    private fun night(hrv: Double, rhr: Double = 50.0, sleep: Double = 420.0, recovery: Double? = 60.0) = NightMetric(hrv, rhr, sleep, 90.0, recovery)

    // ---- Sick days ----

    @Test
    fun sickDaysComeFromTheIllnessQuestionHoweverItIsWorded() {
        assertTrue(SickDays.isSickQuestion("Did you feel sick or ill?"))
        assertTrue(SickDays.isSickQuestion("Feeling sick?"))
        assertTrue(SickDays.isSickQuestion("Any illness?"))
        assertFalse("'still' and 'chill' are not 'ill'", SickDays.isSickQuestion("Did you sit still and chill?"))
        assertFalse(SickDays.isSickQuestion("Did you drink any alcohol?"))
        val answers = listOf(
            Triple(day(27), "Did you feel sick or ill?", true), Triple(day(28), "Did you feel sick or ill?", true),
            Triple(day(20), "Did you feel sick or ill?", false), Triple(day(27), "Did you drink any alcohol?", true),
        )
        assertEquals(setOf(day(27), day(28)), SickDays.from(answers))
        assertEquals(setOf(day(27)), SickDays.fromBehaviours(mapOf("Did you feel sick or ill?" to setOf(day(27)), "Alcohol?" to setOf(day(3)))))
        assertNull(SickDays.note(0))
        assertEquals("1 night you answered that you felt ill is left out of these comparisons.", SickDays.note(1))
        assertTrue(SickDays.note(4)!!.startsWith("4 nights "))
    }

    // ---- Journal experiments ----

    @Test
    fun aJournalQuestionIsReadAgainstTheNightUnderTheSameDay() {
        val nights = (1..20).associate { day(it) to night(if (it <= 6) 40.0 else 55.0) }
        val sugarYes = (1..6).map { day(it) }.toSet()
        val sugarNo = (7..14).map { day(it) }.toSet()
        val teaYes = setOf(day(1), day(8), day(9))
        val teaNo = (10..20).map { day(it) }.toSet()
        val out = MoreExperiments.journal(
            yes = mapOf("Sugar?" to sugarYes, "Tea?" to teaYes, "Did you take Zinc?" to sugarYes, "Did you feel sick or ill?" to setOf(day(2))),
            no = mapOf("Sugar?" to sugarNo, "Tea?" to teaNo, "Did you take Zinc?" to sugarNo, "Did you feel sick or ill?" to sugarNo),
            nightByDay = nights,
            skip = setOf("Did you take Zinc?"),
        )
        assertEquals("ready questions first; the supplement and the illness question are left out", listOf("Sugar?", "Tea?"), out.map { it.question })
        val sugar = out[0]
        assertTrue(sugar.ready)
        assertEquals(6 to 8, sugar.yesNights to sugar.noNights)
        val hrv = sugar.rows.first { it.label == "HRV" }
        assertEquals(40.0, hrv.early!!, 1e-9)
        assertEquals(55.0, hrv.late!!, 1e-9)
        assertEquals("6 nights after yes, 8 after no.", MoreExperiments.journalStatus(sugar))
        assertFalse(out[1].ready)
        assertEquals("Needs 5 nights on each side. So far: 3 after yes, 11 after no.", MoreExperiments.journalStatus(out[1]))
        // A sick night removed from the nights is simply not counted on either side.
        val withoutSick = MoreExperiments.journal(mapOf("Sugar?" to sugarYes), mapOf("Sugar?" to sugarNo), nights - day(3))
        assertEquals(5, withoutSick[0].yesNights)
    }

    // ---- Fasts ----

    @Test
    fun aFastRunsFromTheLastMealToTheNextFirstMealAndIsReadAgainstTheFollowingNight() {
        val events = listOf(
            MealEvent(at(3, 15, 10), Meal.DINNER), MealEvent(at(4, 8, 40), Meal.BREAKFAST), MealEvent(at(4, 12, 30), Meal.LUNCH),
            MealEvent(at(4, 15, 0), Meal.DINNER), MealEvent(at(5, 10, 0), Meal.BREAKFAST),
            MealEvent(at(6, 9, 0), Meal.BREAKFAST), // no last meal on the 5th: no fast ending on the 6th
            MealEvent(at(7, 15, 0), Meal.DINNER), MealEvent(at(8, 18, 30), Meal.DINNER), // first meal 27 hours later: a missed log, not a fast
        )
        val nights = mapOf(day(5) to night(52.0), day(6) to night(47.0))
        val fasts = MoreExperiments.fasts(events, nights, zone)
        assertEquals(listOf(day(4) to 17 * 60 + 30, day(5) to 19 * 60), fasts.map { it.day to it.minutes })
        assertEquals("the night after the fast ended, not the night inside it", 52.0, fasts[0].nextNight!!.hrv!!, 1e-9)
        assertEquals(47.0, fasts[1].nextNight!!.hrv!!, 1e-9)
    }

    @Test
    fun fastsAreSplitAtTheWearersOwnMedian() {
        // Injected relationship: longer fasts are followed by higher HRV, and the split recovers it.
        val fasts = (0 until 12).map { i -> Fast(day(i + 1), 900 + i * 15, night(40.0 + i)) } + Fast(day(20), 990, null)
        val split = MoreExperiments.fastSplit(fasts)!!
        assertTrue(split.ready)
        assertEquals(6 to 6, split.longer to split.shorter)
        assertEquals(48.5, split.rows[0].early!!, 1e-9)
        assertEquals(42.5, split.rows[0].late!!, 1e-9)
        // The reverse relationship comes out reversed, so the table is not built to favour long fasts.
        val reversed = MoreExperiments.fastSplit((0 until 12).map { i -> Fast(day(i + 1), 900 + i * 15, night(60.0 - i)) })!!
        assertTrue(reversed.rows[0].early!! < reversed.rows[0].late!!)
        assertNull(MoreExperiments.fastSplit(listOf(Fast(day(1), 900, null))))
        assertFalse(MoreExperiments.fastSplit(fasts.take(4))!!.ready)
    }

    // ---- Late nights ----

    @Test
    fun aLateNightIsOneWellPastTheUsualBedtimeEvenAcrossMidnight() {
        val usual = 21 * 60 + 30
        assertFalse(MoreExperiments.isLate(22 * 60 + 30, usual))
        assertTrue(MoreExperiments.isLate(23 * 60, usual))
        assertTrue("after midnight is later still", MoreExperiments.isLate(30, usual))
        assertFalse(MoreExperiments.isLate(21 * 60, usual))
        val starts = (1..12).associate { day(it) to if (it <= 5) 23 * 60 + 20 else 21 * 60 + 25 } + (day(13) to 17 * 60 + 18)
        val nights = (1..13).associate { day(it) to night(if (it <= 5) 41.0 else 54.0) }
        val split = MoreExperiments.lateNights(starts, nights, usual)
        assertEquals(23 * 60, split.lateFromMinute)
        assertEquals("the early-evening start is not counted on either side", 5 to 7, split.late to split.usual)
        assertTrue(split.ready)
        val hrv = split.rows.first { it.label == "HRV" }
        assertEquals(41.0, hrv.early!!, 1e-9)
        assertEquals(54.0, hrv.late!!, 1e-9)
        assertEquals(2, MoreExperiments.lateCount(starts, listOf(day(4), day(5), day(6), day(13), day(30)), usual))
    }

    // ---- Morning rating ----

    @Test
    fun theRatingIsSetAgainstRecoveryOnlyOnceThereAreEnoughMornings() {
        // Recovery rising with the rating: the comparison says they match.
        val ratings = (1..20).associate { day(it) to (it % 5) + 1 }
        val matching = MoreExperiments.feel(ratings, ratings.mapValues { (_, r) -> 20.0 * r })
        assertEquals(20, matching.mornings)
        assertEquals(1.0, matching.correlation!!, 1e-9)
        assertEquals("Recovery matches how you feel", MoreExperiments.feelHeadline(matching))
        assertEquals(90.0, matching.goodRecovery!!, 1e-9)
        assertEquals(30.0, matching.lowRecovery!!, 1e-9)
        assertTrue(MoreExperiments.feelDetail(matching).contains("90% on mornings you rated 4 or 5 (8), and 30% on mornings you rated 1 or 2 (8)"))
        // Recovery unrelated to the rating: it says so.
        val unrelated = MoreExperiments.feel(ratings, ratings.keys.associateWith { d -> if (d.takeLast(2).toInt() % 2 == 0) 70.0 else 50.0 })
        assertEquals("Recovery has not matched how you feel", MoreExperiments.feelHeadline(unrelated))
        // Recovery falling as the rating rises: it says that too.
        val against = MoreExperiments.feel(ratings, ratings.mapValues { (_, r) -> 100.0 - 15.0 * r })
        assertEquals("Recovery has run against how you feel", MoreExperiments.feelHeadline(against))
        // Too few mornings, and mornings with no Recovery, give no verdict.
        val few = MoreExperiments.feel(ratings.filterKeys { it <= day(5) }, ratings.mapValues { 60.0 })
        assertNull(few.correlation)
        assertEquals("9 more mornings to go", MoreExperiments.feelHeadline(few))
        assertEquals(0, MoreExperiments.feel(ratings, emptyMap()).mornings)
        assertEquals("No mornings rated yet", MoreExperiments.feelHeadline(MoreExperiments.feel(emptyMap(), emptyMap())))
        val flat = MoreExperiments.feel((1..15).associate { day(it) to 4 }, (1..15).associate { day(it) to 40.0 + it })
        assertEquals("Your ratings have all been the same so far", MoreExperiments.feelHeadline(flat))
    }

    // ---- Evening blood pressure reminder ----

    @Test
    fun theEveningReminderGoesAtMostTwiceAWeekAndStopsOnceEveningsAreLogged() {
        val evening = LocalDateTime.of(2026, 11, 20, 19, 0)
        assertTrue(BpReminderLogic.due(evening, emptyList(), null, enabled = true))
        assertFalse(BpReminderLogic.due(evening, emptyList(), null, enabled = false))
        assertFalse("not in the morning", BpReminderLogic.due(evening.withHour(9), emptyList(), null, true))
        assertFalse("too late to be useful", BpReminderLogic.due(evening.withHour(21), emptyList(), null, true))
        assertFalse("already read this evening", BpReminderLogic.due(evening, listOf(evening.withHour(18)), null, true))
        assertTrue("a morning reading today does not count", BpReminderLogic.due(evening, listOf(evening.withHour(8)), null, true))
        val two = listOf(evening.minusDays(2), evening.minusDays(5))
        assertFalse("two evening readings this week is enough", BpReminderLogic.due(evening, two, null, true))
        assertTrue(BpReminderLogic.due(evening, listOf(evening.minusDays(2), evening.minusDays(9)), null, true))
        assertFalse("reminded yesterday", BpReminderLogic.due(evening, emptyList(), "2026-11-19", true))
        assertTrue(BpReminderLogic.due(evening, emptyList(), "2026-11-17", true))
    }

    // ---- Running figures downstream ----

    @Test
    fun theRouteCardGivesTheRunningOnlyPaceOnceTheLatestRunHasOne() {
        val now = at(25, 8)
        fun run(daysAgo: Int) = RouteRun(now - daysAgo * 86_400L, "Running", 6550.0, 42.0, 150)
        val group = RouteGroup("Running", 6550.0, (0..5).map { run(it * 2) })
        fun start(r: RouteRun) = r.endTs - 42 * 60L
        assertNull("no record for the latest run", RouteBenchmark.runningLine(group, mapOf(start(group.runs[1]) to 340.0)))
        assertEquals("Running only, walking left out: 5:38 per km.", RouteBenchmark.runningLine(group, mapOf(start(group.runs[0]) + 40 to 338.0)))
        val paces = mapOf(start(group.runs[0]) to 332.0, start(group.runs[1]) to 340.0, start(group.runs[2]) to 344.0, start(group.runs[3]) to 342.0)
        assertEquals("Running only, walking left out: 5:32 per km, 10 seconds quicker than your usual 5:42.", RouteBenchmark.runningLine(group, paces))
        assertTrue(RouteBenchmark.runningLine(group, paces + (start(group.runs[0]) to 350.0))!!.contains("8 seconds slower than"))
    }

    @Test
    fun theWeeklyReportCarriesRunningPaceAndLateNights() {
        val sunday = LocalDate.of(2026, 11, 15)
        fun runOn(d: Int, seconds: Long, metres: Double, best: Long? = null) = PaceRun(at(d, 7) * 1000L, seconds, metres, best, 330)
        val runs = listOf(runOn(10, 1700, 5000.0, 331), runOn(12, 1650, 5000.0, 322), runOn(4, 1750, 5000.0), PaceRun(at(13, 7) * 1000L, 20, 50.0, null, 330))
        val starts = (2..15).associate { day(it) to if (it == 11 || it == 14 || it == 5) 23 * 60 + 30 else 21 * 60 + 30 }
        val s = PersonalWeek.build(
            emptyList(), BpTarget(130, 85), MyDayConfig(), emptyMap(), emptyList(), emptyList(), sunday, use24Hour = true, zone = zone,
            runs = runs, sleepStartMinuteByDay = starts, usualBedtimeMinute = 21 * 60 + 30,
        )
        assertEquals(listOf("Running", "Late nights"), s.map { it.title })
        assertEquals("5:35 per km", s[0].headline)
        assertEquals(
            listOf("2 runs, 10.0 km of running. Walking is left out.", "Week before: 5:50 per km, so 15 seconds quicker this week.", "Fastest kilometre: 5:22."),
            s[0].lines,
        )
        assertEquals("2", s[1].headline)
        assertEquals(listOf("Of 7 nights recorded. Late means after 23:00.", "Week before: 1."), s[1].lines)
        // Nothing run and no bedtime known: neither section appears.
        assertTrue(PersonalWeek.build(emptyList(), BpTarget(130, 85), MyDayConfig(), emptyMap(), emptyList(), emptyList(), sunday, use24Hour = true, zone = zone).isEmpty())
    }

    @Test
    fun theExportCarriesRunsAndTheMorningRating() {
        val base = ExportInput(
            generatedAt = LocalDateTime.of(2026, 11, 20, 12, 0), periodDays = 30, age = 50, sex = "male", days = emptyList(),
            workouts = emptyList(), readings = emptyList(), stack = MyDayConfig(), takenLog = emptyMap(), moves = emptyList(), meals = emptyList(),
            journal = emptyList(), summaryLines = emptyList(), zone = zone,
            runs = listOf(PaceRun(at(18, 7) * 1000L, 1812, 5400.0, 321, 330), PaceRun(at(19, 7) * 1000L, 30, 80.0, null, 330)),
            feel = mapOf(day(18) to 4, "2026-09-01" to 2),
        )
        val data = AiExportBuilder.json(base)
        val runs = data.getJSONArray("runs")
        assertEquals("a record too short to give a pace is left out", 1, runs.length())
        assertEquals(336L, runs.getJSONObject(0).getLong("running_pace_sec_per_km"))
        assertEquals(5.4, runs.getJSONObject(0).getDouble("running_km"), 1e-9)
        assertEquals(321L, runs.getJSONObject(0).getLong("fastest_km_sec"))
        val feel = data.getJSONArray("morning_feel")
        assertEquals("only ratings inside the exported period", 1, feel.length())
        assertEquals(4, feel.getJSONObject(0).getInt("rating"))
    }
}
