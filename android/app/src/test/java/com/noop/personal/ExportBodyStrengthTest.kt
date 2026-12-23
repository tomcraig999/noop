package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ExportBodyStrengthTest {
    private val zone = ZoneId.of("UTC")
    private fun ms(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone).toInstant().toEpochMilli()
    private val squat = Exercise("sq", "Barbell Squat", Slot.SQUAT, setOf(Kit.BARBELL), 0, false, listOf("Quads"), emptyList(), listOf("x"), emptyList())
    private val plank = Exercise("pl", "Plank", Slot.CORE, setOf(Kit.NONE), 0, false, listOf("Abs"), emptyList(), listOf("x"), emptyList())
    private val pushup = Exercise("pu", "Pushups", Slot.PUSH_HORIZONTAL, setOf(Kit.NONE), 0, false, listOf("Chest"), emptyList(), listOf("x"), emptyList())

    private fun input() = ExportInput(
        generatedAt = LocalDateTime.of(2026, 12, 23, 7, 0), periodDays = 30, age = 48, sex = "male",
        days = emptyList(), workouts = emptyList(), readings = emptyList(), stack = MyDayConfig(), takenLog = emptyMap(),
        moves = emptyList(), meals = emptyList(), journal = emptyList(), summaryLines = emptyList(), zone = zone,
        body = listOf(BodyDay("2026-12-23", 79.44, 18.36), BodyDay("2026-12-20", null, 18.9), BodyDay("2026-10-01", 82.0, 20.0), BodyDay("2026-12-21", null, null)),
        strength = listOf(
            DoneSession(ms(22, 13), ms(22, 13) + 1_200_000L, Place.HOME, Focus.WHOLE, 20,
                listOf(DoneSet("sq", 60.0, 10), DoneSet("pu", null, 14), DoneSet("sq", 62.5, 8), DoneSet("pl", null, 40), DoneSet("gone", 5.0, 5))),
            DoneSession(ms(1, 9) - 40L * 86_400_000L, ms(1, 10) - 40L * 86_400_000L, Place.GYM, Focus.UPPER, 30, listOf(DoneSet("pu", null, 10))),
        ),
        exercises = listOf(squat, plank, pushup),
    )

    @Test fun bodySectionCarriesOnlyDaysInThePeriodWithAFigure() {
        val body = AiExportBuilder.json(input()).getJSONArray("body")
        assertEquals(2, body.length())
        val first = body.getJSONObject(0)
        assertEquals("2026-12-20", first.getString("day"))
        assertFalse(first.has("weight_kg"))
        assertEquals(18.9, first.getDouble("body_fat_pct"), 0.0)
        val last = body.getJSONObject(1)
        assertEquals(79.4, last.getDouble("weight_kg"), 0.0)
        assertEquals(18.4, last.getDouble("body_fat_pct"), 0.0)
    }

    @Test fun strengthSectionGroupsSetsByExerciseAndMarksHoldsAndBodyweight() {
        val strength = AiExportBuilder.json(input()).getJSONArray("strength")
        assertEquals("the session outside the period is left out", 1, strength.length())
        val s = strength.getJSONObject(0)
        assertEquals("2026-12-22T13:00", s.getString("start").take(16))
        assertEquals("Home", s.getString("place"))
        assertEquals(20, s.getInt("planned_minutes"))
        val exercises = s.getJSONArray("exercises")
        assertEquals(4, exercises.length())
        val sq = exercises.getJSONObject(0)
        assertEquals("Barbell Squat", sq.getString("exercise"))
        assertEquals("Legs", sq.getString("area"))
        assertEquals(2, sq.getJSONArray("sets").length())
        assertEquals(62.5, sq.getJSONArray("sets").getJSONObject(1).getDouble("weight_kg"), 0.0)
        assertEquals(8, sq.getJSONArray("sets").getJSONObject(1).getInt("reps"))
        val pu = exercises.getJSONObject(1).getJSONArray("sets").getJSONObject(0)
        assertFalse(pu.has("weight_kg"))
        assertEquals(14, pu.getInt("reps"))
        val hold = exercises.getJSONObject(2).getJSONArray("sets").getJSONObject(0)
        assertEquals(40, hold.getInt("seconds"))
        assertFalse(hold.has("reps"))
        // An exercise no longer in the library is still exported, under its id, with nothing invented about it.
        val gone = exercises.getJSONObject(3)
        assertEquals("gone", gone.getString("exercise"))
        assertFalse(gone.has("area"))
    }

    @Test fun guideCountsAndExplainsTheNewSections() {
        val text = AiExportBuilder.build(input())
        assertTrue(text.contains("- `body`: 2 entries"))
        assertTrue(text.contains("- `strength`: 1 entries"))
        assertTrue(text.contains("body holds weigh-ins imported from a bathroom scale's app"))
        assertTrue(text.contains("strength holds sessions from the app's strength trainer"))
    }

    @Test fun bodyLineGivesTheNewestWeightAndAMonthChangeOnlyWhenThereIsOne() {
        val days = listOf(BodyDay("2026-11-25", 80.6, null), BodyDay("2026-12-23", 79.4, 18.4), BodyDay("2026-12-20", null, 18.9))
        assertEquals("Body: weight 79.4 kg on 2026-12-23 (−1.2 kg in 28 days). Body fat 18.4% on 2026-12-23.", AiExportBuilder.bodyLine(days))
        assertEquals("Body: weight 79.4 kg on 2026-12-23.", AiExportBuilder.bodyLine(listOf(BodyDay("2026-12-23", 79.4, null), BodyDay("2026-12-21", 79.9, null))))
        assertNull(AiExportBuilder.bodyLine(listOf(BodyDay("2026-12-20", null, 18.9))))
    }
}
