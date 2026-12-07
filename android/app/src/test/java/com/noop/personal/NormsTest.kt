package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The published reference figures and how the wearer's averages are worded against them. */
class NormsTest {

    @Test
    fun theAgeFigureIsThePrintedOneAtItsAgeAndAStraightLineBetween() {
        assertEquals(78.0, Norms.whoopHrvForAge(25)!!, 1e-9)
        assertEquals(60.0, Norms.whoopHrvForAge(35)!!, 1e-9)
        assertEquals(48.0, Norms.whoopHrvForAge(45)!!, 1e-9)
        assertEquals(44.0, Norms.whoopHrvForAge(55)!!, 1e-9)
        assertEquals(69.0, Norms.whoopHrvForAge(30)!!, 1e-9)
        assertEquals(46.0, Norms.whoopHrvForAge(50)!!, 1e-9)
        assertNull("nothing is printed below 25", Norms.whoopHrvForAge(24))
        assertNull("or above 55", Norms.whoopHrvForAge(56))
    }

    @Test
    fun anAverageWaitsForAWeekOfNights() {
        assertNull(Norms.average(List(6) { 50.0 }))
        assertEquals(50.0, Norms.average(List(7) { 50.0 })!!, 1e-9)
    }

    @Test
    fun hrvIsSetAgainstTheWearersAgeAndSaysAboutWhenTheFigureIsInterpolated() {
        val exact = Norms.hrv(52.0, 45, "male")
        assertEquals("52 ms", exact.yours)
        assertEquals("WHOOP members aged 45 average 48 ms. You are 4 ms above that.", exact.lines[0])
        assertEquals("Across all ages, men on WHOOP average 65 ms.", exact.lines[1])
        val between = Norms.hrv(40.0, 50, "female")
        assertEquals("WHOOP members aged 50 average about 46 ms. You are 6 ms below that.", between.lines[0])
        assertEquals("Across all ages, women on WHOOP average 62 ms.", between.lines[1])
    }

    @Test
    fun hrvOutsideThePrintedAgesSaysSoAndUsesABandWhereOneIsPrinted() {
        val gap = Norms.hrv(40.0, 58, "male")
        assertEquals("WHOOP prints no HRV figure for age 58.", gap.lines[0])
        val older = Norms.hrv(50.0, 62, "male")
        assertEquals(
            "The middle half of members aged 60 to 65 sit between 25 and 45 ms. You are above that range.",
            older.lines[0],
        )
        val young = Norms.hrv(60.0, 25, "")
        assertTrue(young.lines[0].startsWith("WHOOP members aged 25 average 78 ms. You are 18 ms below"))
        assertTrue(young.lines[1].endsWith("You are inside that range."))
        assertEquals("with no sex set there is no sex line", 2, young.lines.size)
        assertEquals("–", Norms.hrv(null, 40, "male").yours)
    }

    @Test
    fun restingHeartRateIsSetAgainstBothSources() {
        val r = Norms.restingHr(52.3, "male")
        assertEquals("52 bpm", r.yours)
        assertEquals("Men on WHOOP average 55.2 bpm. You are 3 bpm below that.", r.lines[0])
        assertTrue(r.lines[1].endsWith("the average was 65.5 bpm. You are 13 bpm below that."))
        assertEquals("95% of men in that study were between 50 and 80 bpm. You are inside that range.", r.lines[2])
        val w = Norms.restingHr(86.0, "female")
        assertTrue(w.lines[0].startsWith("Women on WHOOP average 58.8 bpm. You are 27 bpm above"))
        assertTrue(w.lines[2].endsWith("between 53 and 82 bpm. You are above that range."))
        assertEquals("no sex set: the study average only", 1, Norms.restingHr(60.0, "").lines.size)
    }

    @Test
    fun sleepAndBreathingAreSetAgainstWhoopsPrintedFigures() {
        assertEquals("WHOOP members average 7h 11m asleep a night. You sleep 31m less than that.", Norms.sleep(400.0).lines.single())
        assertEquals("6h 40m", Norms.sleep(400.0).yours)
        assertTrue(Norms.sleep(461.0).lines.single().contains("30m more than"))
        assertEquals("inside", Norms.breathing(15.2)!!.lines.single().substringAfter("You are ").substringBefore(" that"))
        assertEquals("above", Norms.breathing(19.0)!!.lines.single().substringAfter("You are ").substringBefore(" that"))
        assertEquals("15.2 a minute", Norms.breathing(15.2)!!.yours)
        assertNull(Norms.breathing(null))
    }
}
