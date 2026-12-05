package com.noop.personal

import com.noop.ui.JOURNAL_DEVICE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The pure half of My Day: slot statuses, progress, adherence, the codecs and the journal mapping. */
class MyDayLogicTest {

    private val d3 = Supplement("d3", "Vitamin D3", "2,000 IU", DaySlot.MORNING)
    private val omega = Supplement("omega", "Omega-3", "1 g", DaySlot.MORNING)
    private val zinc = Supplement("zinc", "Zinc", "15 mg", DaySlot.MIDDAY)
    private val mag = Supplement("mag", "Magnesium", "400 mg", DaySlot.EVENING)
    private val config = MyDayConfig(listOf(d3, omega, zinc, mag))

    @Test
    fun slotIsDoneOnlyWhenEveryItemInItIsTicked() {
        val partial = MyDayLogic.slots(config, setOf("d3"), nowMinute = 6 * 60)
        assertFalse(partial.first { it.slot == DaySlot.MORNING }.done)
        val full = MyDayLogic.slots(config, setOf("d3", "omega"), nowMinute = 6 * 60)
        assertTrue(full.first { it.slot == DaySlot.MORNING }.done)
    }

    @Test
    fun statusesFollowTheClock() {
        // 14:00 with nothing ticked: morning and midday are overdue, evening is the next one ahead.
        val views = MyDayLogic.slots(config, emptySet(), nowMinute = 14 * 60)
        assertEquals(
            listOf(SlotStatus.DUE, SlotStatus.DUE, SlotStatus.NEXT),
            views.map { it.status },
        )
        // 06:00 with nothing ticked: only the earliest is NEXT, the others are LATER.
        val early = MyDayLogic.slots(config, emptySet(), nowMinute = 6 * 60)
        assertEquals(
            listOf(SlotStatus.NEXT, SlotStatus.LATER, SlotStatus.LATER),
            early.map { it.status },
        )
    }

    @Test
    fun aDoneSlotStaysDoneWhateverTheTime() {
        val views = MyDayLogic.slots(config, setOf("zinc"), nowMinute = 23 * 60)
        assertEquals(SlotStatus.DONE, views.first { it.slot == DaySlot.MIDDAY }.status)
    }

    @Test
    fun emptySlotsAreNotShown() {
        val onlyEvening = MyDayConfig(listOf(mag))
        assertEquals(listOf(DaySlot.EVENING), MyDayLogic.slots(onlyEvening, emptySet(), 0).map { it.slot })
    }

    @Test
    fun progressCountsSlotsNotItems() {
        val views = MyDayLogic.slots(config, setOf("d3", "omega", "zinc"), nowMinute = 15 * 60)
        assertEquals(2 to 3, MyDayLogic.progress(views))
    }

    @Test
    fun customSlotTimeMovesTheDueBoundary() {
        val late = config.copy(slotMinutes = mapOf(DaySlot.MORNING to 10 * 60))
        val views = MyDayLogic.slots(late, emptySet(), nowMinute = 9 * 60)
        assertEquals(SlotStatus.NEXT, views.first().status)
    }

    @Test
    fun adherenceIsDosesTakenOverDosesPossible() {
        val log = mapOf(
            "2026-12-01" to mapOf("d3" to 1L, "omega" to 1L, "zinc" to 1L, "mag" to 1L),
            "2026-12-02" to mapOf("d3" to 1L, "omega" to 1L),
        )
        // 6 of 8 possible doses over the two days.
        assertEquals(75, MyDayLogic.adherencePercent(config, log, listOf("2026-12-01", "2026-12-02")))
        // A day with no entry is a day with nothing taken.
        assertEquals(50, MyDayLogic.adherencePercent(config, log, listOf("2026-12-01", "2026-12-02", "2026-12-03")))
        assertNull(MyDayLogic.adherencePercent(MyDayConfig(), log, listOf("2026-12-01")))
    }

    @Test
    fun adherenceIgnoresIdsNoLongerInTheStack() {
        val log = mapOf("2026-12-01" to mapOf("d3" to 1L, "removed" to 1L))
        assertEquals(25, MyDayLogic.adherencePercent(config, log, listOf("2026-12-01")))
    }

    @Test
    fun timeFormatting() {
        assertEquals("07:30", MyDayLogic.formatMinute(450, use24Hour = true))
        assertEquals("7:30 AM", MyDayLogic.formatMinute(450, use24Hour = false))
        assertEquals("12:00 PM", MyDayLogic.formatMinute(720, use24Hour = false))
        assertEquals("12:15 AM", MyDayLogic.formatMinute(15, use24Hour = false))
        assertEquals("9:00 PM", MyDayLogic.formatMinute(21 * 60, use24Hour = false))
    }

    @Test
    fun steppingATimeWrapsRoundMidnight() {
        assertEquals(23 * 60 + 45, MyDayLogic.stepMinute(0, -15))
        assertEquals(0, MyDayLogic.stepMinute(23 * 60 + 45, 15))
    }

    @Test
    fun newIdsAreSlugsAndNeverCollide() {
        assertEquals("vitamin-d3", MyDayLogic.newId(emptySet(), " Vitamin D3 "))
        assertEquals("vitamin-d3-2", MyDayLogic.newId(setOf("vitamin-d3"), "Vitamin D3"))
        assertEquals("vitamin-d3-3", MyDayLogic.newId(setOf("vitamin-d3", "vitamin-d3-2"), "Vitamin D3"))
        assertEquals("item", MyDayLogic.newId(emptySet(), "!!!"))
    }

    @Test
    fun configSurvivesARoundTrip() {
        val original = config.copy(slotMinutes = mapOf(DaySlot.EVENING to 22 * 60), remindersEnabled = false)
        assertEquals(original, MyDayCodec.decodeConfig(MyDayCodec.encodeConfig(original)))
    }

    @Test
    fun corruptOrMissingBlobsDecodeAsEmpty() {
        assertEquals(MyDayConfig(), MyDayCodec.decodeConfig(null))
        assertEquals(MyDayConfig(), MyDayCodec.decodeConfig("{not json"))
        assertEquals(emptyMap<String, Map<String, Long>>(), MyDayCodec.decodeLog("[]"))
    }

    @Test
    fun logSurvivesARoundTripAndDropsDaysPastRetention() {
        val log = mapOf("2026-12-01" to mapOf("d3" to 1_700_000_000_000L, "mag" to 1_700_000_100_000L))
        assertEquals(log, MyDayCodec.decodeLog(MyDayCodec.encodeLog(log)))

        val many = (0 until MyDayCodec.LOG_RETENTION_DAYS + 10).associate { i ->
            "day-%05d".format(i) to mapOf("d3" to i.toLong() + 1)
        }
        val kept = MyDayCodec.decodeLog(MyDayCodec.encodeLog(many))
        assertEquals(MyDayCodec.LOG_RETENTION_DAYS, kept.size)
        assertFalse("the oldest days are the ones dropped", kept.containsKey("day-00000"))
        assertTrue(kept.containsKey("day-%05d".format(MyDayCodec.LOG_RETENTION_DAYS + 9)))
    }

    @Test
    fun journalRowsCoverEverySupplementTickedOrNot() {
        val rows = MyDayActions.journalRows(config, setOf("d3"), "2026-12-06")
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.deviceId == JOURNAL_DEVICE_ID && it.day == "2026-12-06" })
        assertTrue(rows.first { it.question == "Did you take Vitamin D3?" }.answeredYes)
        assertFalse(rows.first { it.question == "Did you take Zinc?" }.answeredYes)
    }

    @Test
    fun twoDosesOfOneSupplementFoldIntoOneJournalRow() {
        val twice = MyDayConfig(
            listOf(
                Supplement("mag-am", "Magnesium", "200 mg", DaySlot.MORNING),
                Supplement("mag-pm", "Magnesium", "200 mg", DaySlot.EVENING),
            ),
        )
        val none = MyDayActions.journalRows(twice, emptySet(), "2026-12-06")
        assertEquals(1, none.size)
        assertFalse(none.single().answeredYes)
        assertTrue(MyDayActions.journalRows(twice, setOf("mag-pm"), "2026-12-06").single().answeredYes)
    }

    @Test
    fun nextOccurrenceIsLaterTodayOrTomorrow() {
        val zone = ZoneId.of("UTC")
        val now = LocalDateTime.of(2026, 12, 5, 13, 0)
        val later = MyDayReminder.nextOccurrenceMillis(21 * 60, now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 5, 21, 0).atZone(zone).toInstant().toEpochMilli(), later)
        val passed = MyDayReminder.nextOccurrenceMillis(7 * 60 + 30, now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 6, 7, 30).atZone(zone).toInstant().toEpochMilli(), passed)
        // Exactly now counts as passed, so a reminder that just fired is not re-armed for the same minute.
        val same = MyDayReminder.nextOccurrenceMillis(13 * 60, now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 6, 13, 0).atZone(zone).toInstant().toEpochMilli(), same)
    }
}
