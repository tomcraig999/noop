package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the voice says during a workout, and when it may speak at all. */
class VoiceCoachTest {

    private val on = VoiceSettings(enabled = true)
    private fun tick(seconds: Long, metres: Double, bpm: Int? = 150, avg: Int? = 145, gps: Boolean = true) =
        VoiceTick(seconds, metres, bpm, avg, gps)

    @Test
    fun eachKilometreIsAnnouncedOnceWithItsOwnTime() {
        val coach = VoiceCoach(on.copy(heartRateEveryMinutes = 0))
        assertTrue(coach.tick(tick(0, 0.0)).isEmpty())
        assertTrue(coach.tick(tick(200, 600.0)).isEmpty())
        assertEquals(listOf("1 kilometre. Last kilometre, 6 minutes 24. Heart rate 150."), coach.tick(tick(384, 1002.0)))
        assertTrue("not repeated on the next look", coach.tick(tick(386, 1008.0)).isEmpty())
        // A different pace gives a different time: the split is measured, not fixed.
        assertEquals(listOf("2 kilometres. Last kilometre, 5 minutes 51. Heart rate 158."), coach.tick(tick(735, 2001.0, bpm = 158)))
        assertEquals(listOf("3 kilometres. Last kilometre, 7 minutes. Heart rate 150."), coach.tick(tick(1155, 3000.0)))
    }

    @Test
    fun aJumpAcrossSeveralMarksIsOneAnnouncementWithNoInventedTime() {
        val coach = VoiceCoach(on.copy(heartRateEveryMinutes = 0))
        coach.tick(tick(0, 0.0))
        assertEquals(listOf("3 kilometres. Heart rate 150."), coach.tick(tick(900, 3050.0)))
        assertEquals(listOf("4 kilometres. Last kilometre, 6 minutes. Heart rate 150."), coach.tick(tick(1260, 4000.0)))
    }

    @Test
    fun joiningPartWayThroughSaysNothingAboutGroundAlreadyCovered() {
        val coach = VoiceCoach(on.copy(heartRateEveryMinutes = 0))
        assertTrue(coach.tick(tick(1300, 3400.0)).isEmpty())
        // The fourth kilometre was joined in the middle, so it gets no time; the fifth does.
        assertEquals(listOf("4 kilometres. Heart rate 150."), coach.tick(tick(1500, 4000.0)))
        assertEquals(listOf("5 kilometres. Last kilometre, 6 minutes 30. Heart rate 150."), coach.tick(tick(1890, 5000.0)))
        // Joined late but still inside the first kilometre: its start is the workout's start.
        val early = VoiceCoach(on.copy(heartRateEveryMinutes = 0))
        early.tick(tick(120, 300.0))
        assertEquals(listOf("1 kilometre. Last kilometre, 6 minutes 40. Heart rate 150."), early.tick(tick(400, 1000.0)))
    }

    @Test
    fun noKilometresWithoutGpsOrWhenSwitchedOff() {
        assertTrue(VoiceCoach(on.copy(heartRateEveryMinutes = 0)).let { it.tick(tick(0, 0.0, gps = false)); it.tick(tick(400, 1200.0, gps = false)) }.isEmpty())
        assertTrue(VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 0)).let { it.tick(tick(0, 0.0)); it.tick(tick(400, 1200.0)) }.isEmpty())
    }

    @Test
    fun heartRateIsReadOutOnTheTimer() {
        val coach = VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 10))
        assertTrue(coach.tick(tick(0, 0.0)).isEmpty())
        assertTrue(coach.tick(tick(598, 0.0)).isEmpty())
        assertEquals(listOf("10 minutes. Heart rate 150. Average 145."), coach.tick(tick(600, 0.0)))
        assertTrue(coach.tick(tick(602, 0.0)).isEmpty())
        assertEquals(listOf("20 minutes. Heart rate 162. Average 149."), coach.tick(tick(1201, 0.0, bpm = 162, avg = 149)))
        // No reading from the strap at that moment: nothing is said, and no number is made up.
        assertTrue(coach.tick(tick(1800, 0.0, bpm = null)).isEmpty())
        assertEquals(listOf("40 minutes. Heart rate 150."), coach.tick(tick(2400, 0.0, avg = null)))
        // A five-minute timer speaks twice as often.
        val five = VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 5))
        five.tick(tick(0, 0.0))
        assertEquals(listOf("5 minutes. Heart rate 150. Average 145."), five.tick(tick(300, 0.0)))
        // Joined at 13 minutes: the next reading is at 20, not a burst for 10.
        val late = VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 10))
        assertTrue(late.tick(tick(780, 0.0)).isEmpty())
        assertEquals(listOf("20 minutes. Heart rate 150. Average 145."), late.tick(tick(1200, 0.0)))
    }

    @Test
    fun theLimitWarningIsGivenOnceUntilHeartRateComesBackDown() {
        val coach = VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 0, ceilingBpm = 170))
        assertTrue(coach.tick(tick(10, 0.0, bpm = 169)).isEmpty())
        assertEquals(listOf("Heart rate 172. Above your limit of 170."), coach.tick(tick(20, 0.0, bpm = 172)))
        assertTrue("still above: not repeated", coach.tick(tick(200, 0.0, bpm = 175)).isEmpty())
        assertTrue("dipped just under, not far enough to re-arm", coach.tick(tick(210, 0.0, bpm = 168)).isEmpty())
        assertTrue(coach.tick(tick(220, 0.0, bpm = 171)).isEmpty())
        assertTrue(coach.tick(tick(230, 0.0, bpm = 165)).isEmpty())
        assertEquals(listOf("Heart rate 170. Above your limit of 170."), coach.tick(tick(240, 0.0, bpm = 170)))
        // Re-armed and back over within a minute of the last warning: held back, then given.
        val quick = VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 0, ceilingBpm = 170))
        quick.tick(tick(20, 0.0, bpm = 172))
        quick.tick(tick(30, 0.0, bpm = 160))
        assertTrue(quick.tick(tick(50, 0.0, bpm = 171)).isEmpty())
        assertEquals(1, quick.tick(tick(81, 0.0, bpm = 171)).size)
        assertTrue("off by default", VoiceCoach(on.copy(eachKilometre = false, heartRateEveryMinutes = 0)).tick(tick(20, 0.0, bpm = 200)).isEmpty())
    }

    @Test
    fun durationsAreWrittenAsTheyAreSpoken() {
        assertEquals("58 seconds", VoicePhrases.duration(58))
        assertEquals("1 minute", VoicePhrases.duration(60))
        assertEquals("6 minutes 24", VoicePhrases.duration(384))
        assertEquals("1 hour", VoicePhrases.duration(3600))
        assertEquals("1 hour 2 minutes", VoicePhrases.duration(3725))
        assertEquals("Top heart rate zone. Ease off.", VoicePhrases.zone(5))
        assertEquals("Heart rate back in zone 1.", VoicePhrases.zone(1))
        assertNull(VoicePhrases.zone(3))
    }

    @Test
    fun theVoiceStaysSilentWithoutHeadphonesWhenAskedTo() {
        assertEquals(VoiceState.OFF, VoiceRules.state(VoiceSettings(), headphonesConnected = true))
        assertEquals(VoiceState.NO_HEADPHONES, VoiceRules.state(on, headphonesConnected = false))
        assertEquals(VoiceState.READY, VoiceRules.state(on, headphonesConnected = true))
        assertEquals(VoiceState.READY, VoiceRules.state(on.copy(headphonesOnly = false), headphonesConnected = false))
        assertTrue("headphones-only is the default", VoiceSettings().headphonesOnly)
    }

    @Test
    fun aZoneAlertIsNeverLost() {
        // (speak, vibrate)
        assertEquals(false to true, VoiceRules.zoneCue(ZoneCueMode.VIBRATE, VoiceState.READY))
        assertEquals(true to false, VoiceRules.zoneCue(ZoneCueMode.VOICE, VoiceState.READY))
        assertEquals("no headphones: falls back to the strap", false to true, VoiceRules.zoneCue(ZoneCueMode.VOICE, VoiceState.NO_HEADPHONES))
        assertEquals(false to true, VoiceRules.zoneCue(ZoneCueMode.VOICE, VoiceState.OFF))
        assertEquals(true to true, VoiceRules.zoneCue(ZoneCueMode.BOTH, VoiceState.READY))
        assertEquals(false to true, VoiceRules.zoneCue(ZoneCueMode.BOTH, VoiceState.NO_HEADPHONES))
        assertEquals(ZoneCueMode.VIBRATE, ZoneCueMode.fromKey(null))
        assertEquals(ZoneCueMode.BOTH, ZoneCueMode.fromKey("both"))
    }
}
