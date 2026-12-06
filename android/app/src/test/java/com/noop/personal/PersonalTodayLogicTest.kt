package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The heart's timing and the pure helpers behind the Today cards. */
class PersonalTodayLogicTest {

    @Test
    fun beatPeriodFollowsTheHeartRateAndRejectsNonsense() {
        assertEquals(1000, HeartBeat.periodMs(60))
        assertEquals(500, HeartBeat.periodMs(120))
        assertNull(HeartBeat.periodMs(null))
        assertNull(HeartBeat.periodMs(0))
        assertNull(HeartBeat.periodMs(400))
    }

    @Test
    fun theBeatLoopsCleanlyAndRestsForItsSecondHalf() {
        assertEquals(1f, HeartBeat.scale(0f), 1e-6f)
        assertEquals(1f, HeartBeat.scale(1f), 1e-6f)
        assertEquals("first pulse peaks", 1.14f, HeartBeat.scale(0.12f), 1e-4f)
        assertEquals("back to rest between pulses", 1f, HeartBeat.scale(0.24f), 1e-4f)
        assertEquals("second, weaker pulse", 1.07f, HeartBeat.scale(0.36f), 1e-4f)
        assertEquals(1f, HeartBeat.scale(0.5f), 1e-4f)
        assertEquals(1f, HeartBeat.scale(0.8f), 1e-6f)
        // Never shrinks below rest, never overshoots the first peak.
        for (i in 0..200) {
            val s = HeartBeat.scale(i / 200f)
            assertTrue(s >= 1f - 1e-6f && s <= 1.14f + 1e-6f)
        }
    }

    private val d3 = Supplement("d3", "Vitamin D3", "", DaySlot.MORNING)
    private val zinc = Supplement("zinc", "Zinc", "", DaySlot.MIDDAY)
    private val mag = Supplement("mag", "Magnesium", "", DaySlot.EVENING)
    private val config = MyDayConfig(listOf(d3, zinc, mag))

    @Test
    fun theFeaturedSlotIsTheEarliestDueOtherwiseTheNextAhead() {
        // 14:00, nothing ticked: morning is the earliest overdue.
        assertEquals(DaySlot.MORNING, PersonalTodayLogic.focusSlot(MyDayLogic.slots(config, emptySet(), 14 * 60))?.slot)
        // Morning and midday done: evening is next.
        assertEquals(DaySlot.EVENING, PersonalTodayLogic.focusSlot(MyDayLogic.slots(config, setOf("d3", "zinc"), 14 * 60))?.slot)
        // Everything done, or nothing set up: nothing to feature.
        assertNull(PersonalTodayLogic.focusSlot(MyDayLogic.slots(config, setOf("d3", "zinc", "mag"), 14 * 60)))
        assertNull(PersonalTodayLogic.focusSlot(emptyList()))
    }

    @Test
    fun progressTextCoversEveryState() {
        assertEquals("Set up", PersonalTodayLogic.progressText(emptyList()))
        assertEquals("1 of 3 done", PersonalTodayLogic.progressText(MyDayLogic.slots(config, setOf("d3"), 600)))
        assertEquals("All done", PersonalTodayLogic.progressText(MyDayLogic.slots(config, setOf("d3", "zinc", "mag"), 600)))
    }

    @Test
    fun whenLabelIsRelativeToToday() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 6)
        fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toEpochSecond()
        assertEquals("Today 07:42", PersonalTodayLogic.whenLabel(at(6, 7, 42), today, true, zone))
        assertEquals("Yesterday 21:10", PersonalTodayLogic.whenLabel(at(5, 21, 10), today, true, zone))
        assertEquals("3 days ago", PersonalTodayLogic.whenLabel(at(3, 9, 0), today, true, zone))
    }
}
