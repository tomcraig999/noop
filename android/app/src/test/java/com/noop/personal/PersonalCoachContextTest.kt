package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** What the Coach is told about the personal log: present only when there is data, and summaries only. */
class PersonalCoachContextTest {

    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toEpochSecond()

    private fun build(
        readings: List<BpReading> = emptyList(),
        target: BpTarget = BpTarget(),
        stack: MyDayConfig = MyDayConfig(),
        takenLog: Map<String, Map<String, Long>> = emptyMap(),
        moves: List<MoveEntry> = emptyList(),
    ) = PersonalCoachContext.text(readings, target, stack, takenLog, moves, today, zone)

    @Test
    fun nothingLoggedMeansNothingSent() {
        assertNull(build())
    }

    @Test
    fun bloodPressureIsSummarisedByPeriodWithTheUsersOwnTarget() {
        val readings = listOf(
            BpReading(at(6, 7), 124, 80, 60, "private note", emptyList()),
            BpReading(at(5, 8), 120, 76, 62, null, emptyList()),
            BpReading(at(5, 21), 130, 84, null, null, emptyList()),
        )
        val text = build(readings = readings, target = BpTarget(130, 85))!!
        assertTrue(text.startsWith("PERSONAL LOG"))
        assertTrue(text.contains("Last 7 days, morning: average 122/78 over 2 readings"))
        assertTrue(text.contains("Last 7 days, evening: average 130/84 over 1 reading\n"))
        assertTrue(text.contains("Last 30 days: average 125/80 over 3 readings"))
        assertTrue(text.contains("average 61 bpm"))
        assertTrue(text.contains("at or under 130/85"))
        assertFalse("notes never leave the device", text.contains("private note"))
    }

    @Test
    fun withoutATargetTheCoachIsToldNotToJudge() {
        val text = build(readings = listOf(BpReading(at(6, 7), 124, 80, null, null, emptyList())))!!
        assertTrue(text.contains("set no target"))
        assertTrue(text.contains("Do not assert whether these values are normal, high or low"))
    }

    @Test
    fun readingsOlderThanThirtyDaysAreLeftOut() {
        val old = BpReading(at(6, 7) - 40 * 86_400L, 150, 95, null, null, emptyList())
        assertNull(build(readings = listOf(old)))
    }

    @Test
    fun supplementsListTheStackAndThePreviousSevenDays() {
        val stack = MyDayConfig(
            listOf(
                Supplement("d3", "Vitamin D3", "2,000 IU", DaySlot.MORNING),
                Supplement("mag", "Magnesium", "", DaySlot.EVENING),
            ),
        )
        val log = mapOf(
            "2026-12-05" to mapOf("d3" to 1L, "mag" to 1L),
            "2026-12-04" to mapOf("d3" to 1L),
            "2026-12-06" to mapOf("d3" to 1L), // today is not part of the previous seven days
        )
        val text = build(stack = stack, takenLog = log)!!
        assertTrue(text.contains("Vitamin D3 2,000 IU, morning: 2 of 7 days"))
        assertTrue(text.contains("Magnesium, evening: 1 of 7 days"))
        assertTrue(text.contains("Overall: 21% of doses taken"))
    }

    @Test
    fun movementCountsMealsFollowedAndTotals() {
        val walk = MovementLogic.BUILT_IN.first { it.id == "walk" }
        val squats = MovementLogic.BUILT_IN.first { it.id == "squats" }
        val moves = listOf(
            MovementLogic.entry(walk, 20, at(6, 8, 20), Meal.BREAKFAST),
            MovementLogic.entry(walk, 10, at(5, 13, 20), Meal.LUNCH),
            MovementLogic.entry(squats, 30, at(5, 19, 50), Meal.DINNER),
            MovementLogic.entry(squats, 30, at(5, 16), null),
        )
        val text = build(moves = moves)!!
        assertTrue(text.contains("3 of 21 meals were followed by movement"))
        assertTrue(text.contains("Current run: 2 days in a row"))
        assertTrue(text.contains("Totals, last 7 days: squats 60, walk 30 min"))
    }

    @Test
    fun sectionsAppearOnlyForWhatWasLogged() {
        val walk = MovementLogic.BUILT_IN.first { it.id == "walk" }
        val text = build(moves = listOf(MovementLogic.entry(walk, 10, at(6, 8, 20), Meal.BREAKFAST)))!!
        assertFalse(text.contains("Blood pressure"))
        assertFalse(text.contains("Supplements"))
        assertEquals(1, Regex("Short movement bursts").findAll(text).count())
    }
}
