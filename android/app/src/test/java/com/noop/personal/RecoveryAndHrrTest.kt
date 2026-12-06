package com.noop.personal

import com.noop.analytics.StrainScorer
import com.noop.data.HrSample
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Heat sessions and their Effort exclusion, manual naps, and heart rate recovery. */
class RecoveryAndHrrTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toEpochSecond()

    @After
    fun clearMask() {
        RecoveryMask.set(emptyList())
        RecoveryMask.setLive(null)
    }

    @Test
    fun heatSessionsAreInTheStartWorkoutListUnderTheirOwnNames() {
        val names = com.noop.analytics.WorkoutSport.all.map { it.name }
        assertTrue(names.containsAll(listOf("Sauna", "Steam room", "Hot bath")))
        assertEquals("the list still ends on the catch-all", "Other", names.last())
        assertTrue(com.noop.analytics.WorkoutSport.all.filter { RecoveryActivities.isRecovery(it.name) }.none { it.isDistanceSport })
        assertEquals(RecoveryKind.STEAM, RecoveryActivities.kindOf(" steam ROOM "))
        assertNull(RecoveryActivities.kindOf("Running"))
        assertFalse(RecoveryActivities.isRecovery(null))
    }

    private fun workout(sport: String, start: Long, end: Long) =
        com.noop.data.WorkoutRow(deviceId = "my-whoop", startTs = start, endTs = end, sport = sport, source = "manual")

    @Test
    fun theWorkoutListIsTheRecordAndTheMaskFollowsIt() {
        val rows = listOf(workout("Sauna", at(3, 18), at(3, 19)), workout("Running", at(3, 7), at(3, 8)))
        val sessions = RecoveryActivities.sessions(rows)
        assertEquals(listOf(RecoverySession(RecoveryKind.SAUNA, at(3, 18), at(3, 19))), sessions)
        assertTrue("first load changes the mask", RecoveryMask.replace(sessions))
        assertFalse("the same list again does not", RecoveryMask.replace(sessions))
        assertTrue(RecoveryMask.overlaps(at(3, 18, 30), at(3, 18, 40)))
        assertFalse("a run is never masked", RecoveryMask.overlaps(at(3, 7), at(3, 8)))
        assertTrue("deleting the sauna in Workouts changes it back", RecoveryMask.replace(RecoveryActivities.sessions(rows.drop(1))))
        assertFalse(RecoveryMask.overlaps(at(3, 18, 30), at(3, 18, 40)))
    }

    @Test
    fun aSessionBeingTrackedIsMaskedFromItsStartUntilItIsSavedOrDiscarded() {
        val hr = day(at(3, 18), 125)
        RecoveryActivities.onStarted("Running", at(3, 18) * 1000L)
        assertSame("starting a run masks nothing", hr, RecoveryMask.apply(hr, 55.0))
        RecoveryActivities.onStarted("Sauna", at(3, 18) * 1000L)
        assertTrue(RecoveryMask.apply(hr, 55.0).filter { it.ts >= at(3, 18) }.all { it.bpm <= 55 })
        RecoveryActivities.onSaving("Sauna", at(3, 18), at(3, 19))
        val saved = RecoveryMask.apply(hr, 55.0)
        assertTrue("once saved, only the session itself is masked", saved.filter { it.ts > at(3, 19) }.all { it.bpm == 58 })
        assertTrue(saved.filter { it.ts >= at(3, 18) && it.ts < at(3, 19) }.all { it.bpm == 55 })
        RecoveryMask.set(emptyList())
        RecoveryActivities.onStarted("Hot bath", at(3, 18) * 1000L)
        RecoveryActivities.onDiscarded()
        assertSame(hr, RecoveryMask.apply(hr, 55.0))
    }

    @Test
    fun aFinishedSessionLoggedAfterwardsBecomesAnOrdinaryWorkoutRow() {
        val s = RecoverySession(RecoveryKind.BATH, at(3, 21), at(3, 21, 20))
        val row = RecoveryActivities.row(s, nowSeconds = at(3, 22))!!
        assertEquals("Hot bath", row.sport)
        assertEquals(s.start, row.startTs)
        assertEquals(s.end, row.endTs)
        assertNull("a session ending in the future is refused", RecoveryActivities.row(s, nowSeconds = at(3, 20)))
    }

    /** A day of resting heart rate with one hour at [raised] bpm starting at [from]. One sample every 10 s. */
    private fun day(from: Long, raised: Int): List<HrSample> {
        val start = at(3, 0)
        return (0 until 8640).map { i ->
            val ts = start + i * 10L
            HrSample("t", ts, if (ts >= from && ts < from + 3600L) raised else 58)
        }
    }

    @Test
    fun withNothingLoggedTheHeartRateListIsPassedThroughUntouched() {
        val hr = day(at(3, 18), 125)
        assertSame(hr, RecoveryMask.apply(hr, 55.0))
        RecoveryMask.set(listOf(RecoverySession(RecoveryKind.SAUNA, at(9, 18), at(9, 19))))
        assertSame("a session on another day changes nothing either", hr, RecoveryMask.apply(hr, 55.0))
    }

    @Test
    fun heartRateInsideALoggedSessionIsReadAsResting() {
        val hr = day(at(3, 18), 125)
        RecoveryMask.set(listOf(RecoverySession(RecoveryKind.SAUNA, at(3, 18), at(3, 19))))
        val masked = RecoveryMask.apply(hr, 55.0)
        assertEquals(hr.size, masked.size)
        assertTrue(masked.filter { it.ts >= at(3, 18) && it.ts < at(3, 19) }.all { it.bpm == 55 })
        assertTrue("outside the session nothing moves", masked.filter { it.ts < at(3, 18) }.all { it.bpm == 58 })
        assertTrue(RecoveryMask.overlaps(at(3, 18, 30), at(3, 20)))
        assertFalse(RecoveryMask.overlaps(at(3, 20), at(3, 21)))
    }

    @Test
    fun aSaunaAddsToEffortUntilItIsLoggedAndThenAddsNothing() {
        val calm = StrainScorer.strain(day(at(3, 18), 58), maxHR = 180.0, restingHR = 55.0)!!
        val hot = day(at(3, 18), 125)
        val unlogged = StrainScorer.strain(hot, maxHR = 180.0, restingHR = 55.0)!!
        assertTrue("an hour at 125 bpm scores as effort", unlogged > calm + 1.0)
        RecoveryMask.set(listOf(RecoverySession(RecoveryKind.SAUNA, at(3, 18), at(3, 19))))
        val logged = StrainScorer.strain(hot, maxHR = 180.0, restingHR = 55.0)!!
        assertTrue("logged, the same hour scores no higher than a calm day", logged <= calm + 1e-9)
    }

    @Test
    fun sessionsAreBuiltFromHowLongAndHowLongAgo() {
        val now = at(3, 19)
        val s = RecoveryLogic.session(RecoveryKind.STEAM, 15, 10, now)!!
        assertEquals(at(3, 18, 50), s.end)
        assertEquals(at(3, 18, 35), s.start)
        assertEquals(15, s.minutes)
        assertNull(RecoveryLogic.session(RecoveryKind.STEAM, 0, 0, now))
        assertEquals("Steam room, 15 min, a–b", RecoveryLogic.describe(s) { if (it == s.start) "a" else "b" })
    }

    @Test
    fun theJournalAnswerIsKeyedToTheNextDayAndTurnsToNoWhenTheLastSessionGoes() {
        val one = RecoverySession(RecoveryKind.SAUNA, at(3, 18), at(3, 18, 15))
        val two = RecoverySession(RecoveryKind.SAUNA, at(3, 20), at(3, 20, 10))
        val bath = RecoverySession(RecoveryKind.BATH, at(3, 21), at(3, 21, 20))
        val yes = RecoveryLogic.journalRow(RecoveryKind.SAUNA, listOf(one, two, bath), "2026-11-03", zone)
        assertEquals("2026-11-04", yes.day)
        assertEquals("Did you use a sauna?", yes.question)
        assertTrue(yes.answeredYes)
        assertEquals(25.0, yes.numericValue!!, 1e-9)
        val no = RecoveryLogic.journalRow(RecoveryKind.SAUNA, listOf(bath), "2026-11-03", zone)
        assertFalse(no.answeredYes)
        assertNull("a number accompanies a yes only", no.numericValue)
    }

    @Test
    fun theSessionLogRoundTripsAndDropsBadRows() {
        val s = listOf(RecoverySession(RecoveryKind.BATH, at(3, 21), at(3, 21, 20)), RecoverySession(RecoveryKind.SAUNA, at(2, 18), at(2, 18, 15)))
        val back = RecoveryCodec.decode(RecoveryCodec.encode(s, LocalDate.of(2026, 11, 10), zone))
        assertEquals(s.sortedBy { it.start }, back)
        assertTrue(RecoveryCodec.decode("[{\"kind\":\"sauna\",\"start\":5,\"end\":5},{\"kind\":\"x\",\"start\":1,\"end\":9}]").isEmpty())
        assertTrue(RecoveryCodec.decode("nope").isEmpty())
    }

    @Test
    fun aNapIsGivenAsHowLongAndHowLongAgo() {
        val now = at(3, 15)
        assertEquals(at(3, 14, 30) to at(3, 14, 50), NapLogic.window(20, 10, now))
        assertEquals(at(3, 14, 40) to now, NapLogic.window(20, 0, now))
        assertNull(NapLogic.window(0, 0, now))
    }

    /**
     * Second-by-second heart rate: steady at [peak] until [stop], then falling by [perMinute] bpm each
     * minute for three minutes, then flat.
     */
    private fun trace(stop: Long, peak: Int, perMinute: Int): List<HrPoint> =
        ((stop - 400L)..(stop + 300L)).map { t ->
            val since = (t - stop).coerceIn(0L, 180L)
            HrPoint(t, peak - (since * perMinute / 60L).toInt())
        }

    @Test
    fun theFallIsMeasuredFromWhereTheEffortStoppedNotFromTheLoggedEnd() {
        val stop = at(3, 10)
        // Recovers 20, then 10 more, then 6 more. Injected values are recovered whatever the logged end says.
        val samples = ((stop - 400L)..(stop + 300L)).map { t ->
            val s = t - stop
            val bpm = when {
                s <= 0 -> 160.0
                s <= 60 -> 160.0 - 20.0 * s / 60.0
                s <= 120 -> 140.0 - 10.0 * (s - 60) / 60.0
                s <= 180 -> 130.0 - 6.0 * (s - 120) / 60.0
                else -> 124.0
            }
            HrPoint(t, Math.round(bpm).toInt())
        }
        for (loggedEnd in listOf(stop, stop + 45L, stop + 120L)) {
            val r = HrrLogic.compute(samples, loggedEnd)!!
            assertEquals(160, r.peak)
            assertTrue("anchor sits at the stop for a logged end of +${loggedEnd - stop}s", Math.abs(r.anchor - stop) <= 12L)
            assertEquals(20.0, r.drop60!!.toDouble(), 3.0)
            assertEquals(30.0, r.drop120!!.toDouble(), 3.0)
            assertEquals(36.0, r.drop180!!.toDouble(), 3.0)
        }
    }

    @Test
    fun differentRatesOfRecoveryGiveDifferentFigures() {
        val stop = at(3, 10)
        val fast = HrrLogic.compute(trace(stop, 165, 30), stop + 20L)!!
        val slow = HrrLogic.compute(trace(stop, 165, 12), stop + 20L)!!
        assertEquals(30.0, fast.drop60!!.toDouble(), 3.0)
        assertEquals(12.0, slow.drop60!!.toDouble(), 3.0)
        assertTrue(fast.drop120!! > slow.drop120!!)
    }

    @Test
    fun aStrayBeatDoesNotMoveTheResultAndMissingDataGivesNone() {
        val stop = at(3, 10)
        val clean = trace(stop, 160, 20)
        val spiked = clean.map { if (it.ts == stop - 30L) it.copy(bpm = 199) else it }
        assertEquals(HrrLogic.compute(clean, stop)!!.peak, HrrLogic.compute(spiked, stop)!!.peak)
        assertNull("nothing a minute after the peak", HrrLogic.compute(clean.filter { it.ts < stop + 30L }, stop))
        assertNull(HrrLogic.compute(emptyList(), stop))
        val sparse = clean.filter { it.ts % 30L == 0L } // one reading every 30 s
        assertNull("too sparse to smooth", HrrLogic.compute(sparse, stop))
        val later = HrrLogic.compute(clean.filter { it.ts < stop + 100L }, stop)
        assertNotNull(later)
        assertNull("two minutes on is beyond the data", later!!.drop120)
    }

    @Test
    fun onlyHardEnoughSessionsCountAsCardioAndTheTrendWaitsForSix() {
        assertTrue(HrrLogic.isCardio(peak = 150, hrMax = 180))
        assertFalse(HrrLogic.isCardio(peak = 110, hrMax = 180))
        assertFalse("an unknown maximum never qualifies", HrrLogic.isCardio(peak = 150, hrMax = 0))
        assertNull(HrrLogic.trendText(listOf(30, 28, 29, 25, 24)))
        assertEquals(
            "Your last 3 sessions recovered 5 bpm faster in the first minute than the 3 before.",
            HrrLogic.trendText(listOf(30, 29, 31, 25, 24, 26)),
        )
        assertEquals(
            "Your last 3 sessions recovered 4 bpm slower in the first minute than the 3 before.",
            HrrLogic.trendText(listOf(21, 22, 20, 25, 24, 26)),
        )
        assertTrue(HrrLogic.trendText(listOf(25, 25, 25, 25, 24, 26))!!.contains("about as fast"))
    }

    @Test
    fun theStandStillCheckSaysOnlyWhatTheLiveStreamReported() {
        assertEquals("Heart rate 150 at finish, 122 now: down 28.", cooldownText(150, 122))
        assertEquals("Heart rate 150 at finish, 154 now: up 4.", cooldownText(150, 154))
        assertTrue(cooldownText(0, 0).startsWith("Waiting for a live reading"))
        assertTrue(cooldownText(150, 0).endsWith("Waiting for a live reading."))
        assertTrue(cooldownText(0, 120).startsWith("Heart rate 120 now."))
    }
}
