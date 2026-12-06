package com.noop.personal

import com.noop.personal.PersonalBatteryLogic.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The connection-independent battery check: projection from a stale reading, and the lost-contact alert. */
class PersonalBatteryLogicTest {

    private val t0 = 1_800_000_000L
    private val hour = 3600L

    private fun decide(
        soc: Double? = 40.0,
        charging: Boolean? = false,
        remaining: Double? = 40.0, // 40% over 40 h = 1% an hour
        hoursSince: Double,
        lowTs: Long = 0L,
        lostTs: Long = 0L,
    ) = PersonalBatteryLogic.decide(soc, t0, charging, remaining, t0 + (hoursSince * hour).toLong(), lowTs, lostTs)

    @Test
    fun projectionDrainsAtTheEstimatedRateAndStopsAtZero() {
        assertEquals(30.0, PersonalBatteryLogic.projectedSoc(40.0, 40.0, 10 * hour)!!, 1e-9)
        assertEquals(0.0, PersonalBatteryLogic.projectedSoc(40.0, 40.0, 100 * hour)!!, 1e-9)
        assertNull(PersonalBatteryLogic.projectedSoc(40.0, null, hour))
        assertNull(PersonalBatteryLogic.projectedSoc(40.0, 0.0, hour))
    }

    @Test
    fun aStrapStillInContactIsLeftToTheLiveAlerts() {
        assertEquals(Kind.NONE, decide(soc = 16.0, remaining = 16.0, hoursSince = 0.5).kind)
    }

    @Test
    fun silenceLongEnoughToReachFifteenPercentWarns() {
        // 40% draining 1% an hour reaches 15% after 25 hours; before that the lost-contact alert speaks.
        val early = decide(hoursSince = 3.0)
        assertEquals(Kind.NONE, early.kind)
        val low = decide(hoursSince = 26.0, lostTs = t0)
        assertEquals(Kind.PROJECTED_LOW, low.kind)
        assertEquals(14, low.projectedPct)
        assertEquals(26, low.silentHours)
    }

    @Test
    fun aFasterDrainWarnsSooner() {
        // 20% with 8 hours left: 2.5% an hour, so 15% is two hours away.
        assertEquals(Kind.NONE, decide(soc = 20.0, remaining = 8.0, hoursSince = 1.5).kind)
        assertEquals(Kind.PROJECTED_LOW, decide(soc = 20.0, remaining = 8.0, hoursSince = 2.5).kind)
    }

    @Test
    fun sixHoursOfSilenceRaisesLostContactOnce() {
        assertEquals(Kind.NONE, decide(hoursSince = 5.5).kind)
        val lost = decide(hoursSince = 6.5)
        assertEquals(Kind.LOST_CONTACT, lost.kind)
        assertEquals(6, lost.silentHours)
        assertEquals("already said for this reading", Kind.NONE, decide(hoursSince = 9.0, lostTs = t0).kind)
    }

    @Test
    fun eachAlertFiresOncePerSilenceAndANewReadingReArms() {
        assertEquals(Kind.NONE, decide(hoursSince = 30.0, lowTs = t0, lostTs = t0).kind)
        // Gates recorded against an OLDER reading do not hold this one back.
        assertEquals(Kind.PROJECTED_LOW, decide(hoursSince = 30.0, lowTs = t0 - 99, lostTs = t0 - 99).kind)
    }

    @Test
    fun projectedLowTakesPriorityAndIsNotFollowedByLostContact() {
        assertEquals(Kind.PROJECTED_LOW, decide(hoursSince = 30.0).kind)
        assertEquals(Kind.NONE, decide(hoursSince = 31.0, lowTs = t0).kind)
    }

    @Test
    fun chargingOrMissingReadingsSayNothing() {
        assertEquals(Kind.NONE, decide(charging = true, hoursSince = 30.0).kind)
        assertEquals(Kind.NONE, decide(soc = null, hoursSince = 30.0).kind)
        assertEquals(Kind.NONE, PersonalBatteryLogic.decide(40.0, null, false, 40.0, t0, 0L, 0L).kind)
    }

    @Test
    fun unknownChargingStateStillWarns() {
        assertEquals(Kind.PROJECTED_LOW, decide(charging = null, hoursSince = 30.0).kind)
    }

    @Test
    fun aReadingAlreadyLowIsLeftToTheExistingStaleAlertButLostContactStillApplies() {
        assertEquals(Kind.LOST_CONTACT, decide(soc = 12.0, remaining = 10.0, hoursSince = 7.0).kind)
    }

    @Test
    fun withNoEstimateOnlyLostContactCanFire() {
        assertEquals(Kind.LOST_CONTACT, decide(remaining = null, hoursSince = 30.0).kind)
    }

    @Test
    fun aClockThatWentBackwardsSaysNothing() {
        assertEquals(Kind.NONE, decide(hoursSince = -5.0).kind)
    }

    @Test
    fun wordingSaysProbablyAndNamesTheLastReading() {
        val d = PersonalBatteryLogic.Decision(Kind.PROJECTED_LOW, projectedPct = 14, silentHours = 26)
        val body = PersonalBatteryLogic.body(Kind.PROJECTED_LOW, 40, "Sat 21:10", d)
        assertTrue(body.contains("40%") && body.contains("Sat 21:10") && body.contains("about 14% now"))
        assertTrue(PersonalBatteryLogic.title(Kind.PROJECTED_LOW).contains("probably"))
        val lost = PersonalBatteryLogic.body(Kind.LOST_CONTACT, 40, "Sat 21:10", PersonalBatteryLogic.Decision(Kind.LOST_CONTACT, silentHours = 7))
        assertTrue(lost.contains("7 hours ago") && lost.contains("can't work until it reconnects"))
    }
}
