package com.noop.personal

import com.noop.data.LabMarkerRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The pure half of the blood pressure log: validation, row mapping, pairing, averages, and My Day's slot rule. */
class BloodPressureLogicTest {

    private val zone = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toEpochSecond()

    private fun reading(day: Int, hour: Int, sys: Int, dia: Int, pulse: Int? = null) =
        BpReading(at(day, hour), sys, dia, pulse, null, emptyList())

    @Test
    fun validationCatchesTypingErrorsOnly() {
        assertNull(BpLogic.validate(124, 79, 61))
        assertNull(BpLogic.validate(124, 79, null))
        assertNotNull(BpLogic.validate(null, 79, null))
        assertNotNull(BpLogic.validate(124, null, null))
        assertNotNull("swapped numbers", BpLogic.validate(79, 124, null))
        assertNotNull("a missed digit", BpLogic.validate(12, 8, null))
        assertNotNull(BpLogic.validate(124, 79, 400))
    }

    @Test
    fun meanRoundsHalfUpAndPassesASingleValueThrough() {
        assertEquals(124, BpLogic.mean(124, null))
        assertEquals(126, BpLogic.mean(124, 128))
        assertEquals(125, BpLogic.mean(124, 125))
    }

    @Test
    fun rowsUseTheLabBooksKeysDeviceAndSource() {
        val rows = BpLogic.rows(at(5, 7, 42), 124, 79, 61, "  after coffee ", zone)
        assertEquals(listOf("bp_systolic", "bp_diastolic", "resting_pulse"), rows.map { it.markerKey })
        assertTrue(rows.all { it.deviceId == "my-whoop" && it.source == "manual" && it.category == "bloodPressure" })
        assertTrue(rows.all { it.day == "2026-12-05" && it.takenAt == at(5, 7, 42) })
        assertEquals(listOf(124.0, 79.0, 61.0), rows.map { it.value })
        assertEquals(listOf("mmHg", "mmHg", "bpm"), rows.map { it.unit })
        assertTrue(rows.all { it.note == "after coffee" })
        assertEquals("ids must be unique across the rows of one reading", 3, rows.map { it.id }.toSet().size)
    }

    @Test
    fun pulseIsOptionalAndABlankNoteIsStoredAsNull() {
        val rows = BpLogic.rows(at(5, 7), 124, 79, null, "   ", zone)
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.note == null })
    }

    @Test
    fun savingAgainAtTheSameSecondReusesTheSameIds() {
        val first = BpLogic.rows(at(5, 7), 124, 79, 61, null, zone).map { it.id }
        val again = BpLogic.rows(at(5, 7), 130, 85, 70, null, zone).map { it.id }
        assertEquals(first, again)
    }

    @Test
    fun rowsFoldBackIntoReadingsNewestFirst() {
        val rows = BpLogic.rows(at(4, 21), 127, 81, null, null, zone) +
            BpLogic.rows(at(5, 7, 42), 124, 79, 61, "note", zone)
        val readings = BpLogic.readings(rows)
        assertEquals(2, readings.size)
        assertEquals(124 to 79, readings[0].systolic to readings[0].diastolic)
        assertEquals(61, readings[0].pulse)
        assertEquals("note", readings[0].note)
        assertEquals(3, readings[0].rowIds.size)
        assertEquals(127 to 81, readings[1].systolic to readings[1].diastolic)
        assertNull(readings[1].pulse)
    }

    @Test
    fun anInstantWithoutBothPressuresIsNotAReading() {
        val lonePulse = LabMarkerRow(
            id = "p", deviceId = BP_DEVICE_ID, markerKey = BpLogic.KEY_PULSE, category = "bloodPressure",
            day = "2026-12-05", takenAt = at(5, 9), value = 58.0, unit = "bpm", source = "manual",
        )
        assertTrue(BpLogic.readings(listOf(lonePulse)).isEmpty())
    }

    @Test
    fun morningRunsFromThreeUntilTwoInTheAfternoon() {
        assertEquals(BpPeriod.EVENING, BpLogic.period(at(5, 2, 59), zone))
        assertEquals(BpPeriod.MORNING, BpLogic.period(at(5, 3), zone))
        assertEquals(BpPeriod.MORNING, BpLogic.period(at(5, 13, 59), zone))
        assertEquals(BpPeriod.EVENING, BpLogic.period(at(5, 14), zone))
        assertEquals(BpPeriod.EVENING, BpLogic.period(at(5, 22), zone))
    }

    @Test
    fun periodAveragesSplitMorningFromEveningWithinTheWindow() {
        val readings = listOf(
            reading(5, 7, 124, 80), reading(4, 8, 120, 76), // mornings
            reading(5, 21, 130, 84),                        // evening
            reading(1, 7, 160, 100),                        // outside the window
        )
        val avgs = BpLogic.periodAverages(readings, setOf("2026-12-04", "2026-12-05"), zone)
        assertEquals(122 to 78, avgs[BpPeriod.MORNING])
        assertEquals(130 to 84, avgs[BpPeriod.EVENING])
    }

    @Test
    fun aPeriodWithNoReadingsIsAbsent() {
        val avgs = BpLogic.periodAverages(listOf(reading(5, 7, 124, 80)), setOf("2026-12-05"), zone)
        assertFalse(avgs.containsKey(BpPeriod.EVENING))
        assertNull(BpLogic.average(emptyList()))
    }

    @Test
    fun loggedPeriodsAndLatestAreScopedToTheDay() {
        val readings = listOf(reading(5, 7, 124, 80), reading(5, 9, 122, 78), reading(4, 21, 130, 84))
        assertEquals(setOf(BpPeriod.MORNING), BpLogic.loggedPeriods(readings, "2026-12-05", zone))
        assertEquals(setOf(BpPeriod.EVENING), BpLogic.loggedPeriods(readings, "2026-12-04", zone))
        assertEquals(122, BpLogic.latestIn(readings, "2026-12-05", BpPeriod.MORNING, zone)?.systolic)
        assertNull(BpLogic.latestIn(readings, "2026-12-05", BpPeriod.EVENING, zone))
    }

    @Test
    fun dailySeriesAveragesEachDayAndSkipsEmptyDays() {
        val readings = listOf(reading(3, 7, 120, 80), reading(5, 7, 124, 80), reading(5, 21, 130, 84))
        val days = BpLogic.lastDays(LocalDate.of(2026, 12, 5), 3)
        assertEquals(listOf("2026-12-03", "2026-12-04", "2026-12-05"), days)
        val (sys, dia) = BpLogic.dailySeries(readings, days, zone)
        assertEquals(listOf(120.0, 127.0), sys)
        assertEquals(listOf(80.0, 82.0), dia)
    }

    @Test
    fun targetVerdictNeedsATargetAndAnAverage() {
        val target = BpTarget(130, 85)
        assertEquals(true, BpLogic.withinTarget(124 to 79, target))
        assertEquals(true, BpLogic.withinTarget(130 to 85, target))
        assertEquals(false, BpLogic.withinTarget(131 to 79, target))
        assertEquals(false, BpLogic.withinTarget(124 to 86, target))
        assertNull(BpLogic.withinTarget(124 to 79, BpTarget()))
        assertNull(BpLogic.withinTarget(124 to 79, BpTarget(130, 0)))
        assertNull(BpLogic.withinTarget(null, target))
    }

    // MARK: My Day integration

    private val d3 = Supplement("d3", "Vitamin D3", "", DaySlot.MORNING)

    @Test
    fun aSlotExpectingBloodPressureIsNotDoneUntilTheReadingIsLogged() {
        val config = MyDayConfig(listOf(d3), bpSlots = setOf(DaySlot.MORNING))
        val ticked = MyDayLogic.slots(config, setOf("d3"), nowMinute = 600).single()
        assertTrue(ticked.bpRequired)
        assertFalse(ticked.done)
        val both = MyDayLogic.slots(config, setOf("d3"), nowMinute = 600, bpLogged = setOf(DaySlot.MORNING)).single()
        assertTrue(both.done)
    }

    @Test
    fun bloodPressureAloneMakesASlotActive() {
        val config = MyDayConfig(bpSlots = setOf(DaySlot.EVENING))
        val views = MyDayLogic.slots(config, emptySet(), nowMinute = 600)
        assertEquals(listOf(DaySlot.EVENING), views.map { it.slot })
        assertTrue(views.single().items.isEmpty())
        assertFalse(views.single().done)
    }

    @Test
    fun middayNeverExpectsBloodPressure() {
        val config = MyDayConfig(bpSlots = setOf(DaySlot.MIDDAY))
        assertTrue(config.activeSlots.isEmpty())
    }

    @Test
    fun bpSlotsSurviveTheConfigRoundTripAndOldBlobsDefaultToNone() {
        val config = MyDayConfig(listOf(d3), bpSlots = setOf(DaySlot.MORNING, DaySlot.EVENING))
        assertEquals(config, MyDayCodec.decodeConfig(MyDayCodec.encodeConfig(config)))
        val old = """{"supplements":[{"id":"d3","name":"Vitamin D3","dose":"","slot":"morning"}],"slotMinutes":{},"remindersEnabled":true}"""
        assertEquals(emptySet<DaySlot>(), MyDayCodec.decodeConfig(old).bpSlots)
    }

    @Test
    fun reminderWordingFollowsWhatIsOutstanding() {
        assertNull(MyDayReminder.content("Morning", emptyList(), bpPending = false))
        val supplements = MyDayReminder.content("Morning", listOf("Vitamin D3", "Omega-3"), bpPending = false)!!
        assertEquals("Morning supplements", supplements.title)
        assertEquals("Vitamin D3, Omega-3", supplements.body)
        assertTrue(supplements.offerMarkTaken)
        val both = MyDayReminder.content("Morning", listOf("Vitamin D3"), bpPending = true)!!
        assertEquals("Morning checklist", both.title)
        assertEquals("Vitamin D3, Blood pressure reading", both.body)
        assertTrue(both.offerMarkTaken)
        val bpOnly = MyDayReminder.content("Evening", emptyList(), bpPending = true)!!
        assertEquals("Evening blood pressure", bpOnly.title)
        assertFalse("a reading cannot be marked from the notification", bpOnly.offerMarkTaken)
    }
}
