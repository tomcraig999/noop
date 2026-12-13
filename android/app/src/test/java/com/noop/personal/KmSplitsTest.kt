package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each kilometre of a GPS workout, timed as it happens. */
class KmSplitsTest {

    /** Feeds a reading every two seconds at a steady pace, as the app does. */
    private class Course(val recorder: SplitRecorder) {
        var t = 0L
        var d = 0.0
        fun go(seconds: Int, secPerKm: Int, bpm: Int?) {
            repeat(seconds / 2) {
                t += 2
                d += 2000.0 / secPerKm
                recorder.tick(t, d, bpm)
            }
        }
    }

    @Test
    fun eachKilometreGetsItsOwnTimeAndHeartRate() {
        val recorder = SplitRecorder()
        val course = Course(recorder)
        recorder.tick(0, 0.0, 100)
        // Three kilometres at three different paces and heart rates, each recovered.
        course.go(384, 384, 140)
        course.go(350, 350, 152)
        course.go(322, 322, 160)
        val splits = recorder.splits
        assertEquals(listOf(1, 2, 3), splits.map { it.km })
        assertEquals(listOf(384L, 350L, 322L).toString(), splits.map { it.seconds }.toString())
        assertTrue(splits.all { it.full })
        assertEquals(140.0, splits[0].avgHr!!.toDouble(), 1.0)
        assertEquals(152.0, splits[1].avgHr!!.toDouble(), 1.0)
        assertEquals(160.0, splits[2].avgHr!!.toDouble(), 1.0)
        assertEquals(3, KmSplits.fastest(splits)!!.km)
        assertEquals("5:22", KmSplits.time(splits[2]))
    }

    @Test
    fun aMarkCrossedBetweenTwoReadingsIsTimedInProportion() {
        val recorder = SplitRecorder()
        recorder.tick(0, 0.0, null)
        recorder.tick(300, 990.0, null)
        recorder.tick(310, 1010.0, null) // the mark fell half-way between these two
        assertEquals(305L, recorder.splits.single().seconds)
        assertNull("no heart rate was read, and none is invented", recorder.splits.single().avgHr)
    }

    @Test
    fun theWorkoutEndsOnAPartKilometre() {
        val recorder = SplitRecorder()
        val course = Course(recorder)
        recorder.tick(0, 0.0, 120)
        course.go(360, 360, 150)
        course.go(198, 360, 155) // 550 m more
        val all = recorder.withPartial()
        assertEquals(2, all.size)
        assertEquals(550.0, all[1].metres, 12.0)
        assertEquals("0.55 km", KmSplits.label(all[1]))
        assertEquals("6:00 /km", KmSplits.time(all[1]))
        assertEquals(1, KmSplits.fastest(all)!!.km)
        // A few steps past a mark is not a row.
        course.go(170, 360, 150)
        assertEquals(2, recorder.splits.size)
        assertEquals(2, recorder.withPartial().size)
    }

    @Test
    fun aGapInTheReadingsIsOneRowForAllTheKilometresItCovered() {
        val recorder = SplitRecorder()
        recorder.tick(0, 0.0, 130)
        recorder.tick(360, 1000.0, 140)
        recorder.tick(1100, 3050.0, 150) // GPS came back two kilometres later
        val splits = recorder.splits
        assertEquals(2, splits.size)
        assertEquals(2000.0, splits[1].metres, 1e-9)
        assertEquals("2 to 3", KmSplits.label(splits[1]))
        assertTrue(KmSplits.time(splits[1]).endsWith("/km"))
        assertEquals("only whole single kilometres can be the fastest", 1, KmSplits.fastest(splits)!!.km)
    }

    @Test
    fun joiningAWorkoutPartWayThroughDoesNotTimeTheKilometreItJoined() {
        val recorder = SplitRecorder()
        recorder.tick(1300, 3400.0, 150)
        recorder.tick(1500, 4000.0, 150)
        assertTrue(recorder.splits.isEmpty())
        recorder.tick(1860, 5000.0, 150)
        assertEquals(listOf(5 to 360L), recorder.splits.map { it.km to it.seconds })
    }

    @Test
    fun splitsAreSavedByWorkoutAndFoundFromTheSavedRow() {
        val a = listOf(KmSplit(1, 384, 1000.0, 141), KmSplit(2, 200, 550.0, null))
        val saved = KmSplitCodec.decode(KmSplitCodec.encode(mapOf(1_700_000_000_000L to a, 1_700_086_400_000L to listOf(KmSplit(1, 350, 1000.0, 150)))))
        assertEquals(a, saved.getValue(1_700_000_000_000L))
        assertEquals(a, KmSplits.forWorkout(saved, 1_700_000_000L + 40))
        assertEquals(350L, KmSplits.forWorkout(saved, 1_700_086_400L).single().seconds)
        assertTrue("a workout an hour away is a different workout", KmSplits.forWorkout(saved, 1_700_003_600L).isEmpty())
        assertTrue(KmSplitCodec.decode("nonsense").isEmpty())
    }

    @Test
    fun aFasterKilometreGetsALongerBar() {
        val paces = listOf(384.0, 350.0, 322.0)
        assertEquals(1.0, KmSplitMath.barShare(322.0, paces), 1e-9)
        assertEquals(0.35, KmSplitMath.barShare(384.0, paces), 1e-9)
        assertTrue(KmSplitMath.barShare(350.0, paces) in 0.36..0.99)
        assertEquals(1.0, KmSplitMath.barShare(350.0, listOf(350.0, 350.0)), 1e-9)
    }

    // ---- The lines that describe the workout as a whole ----

    private fun km(n: Int, seconds: Long, hr: Int? = 150, metres: Double = 1000.0) = KmSplit(n, seconds, metres, hr)
    private fun row(start: Long, minutes: Int, distance: Double?, effort: Double? = null, sport: String = "Running") =
        com.noop.data.WorkoutRow(deviceId = "d", startTs = start, endTs = start + minutes * 60L, sport = sport, source = "manual", strain = effort, distanceM = distance)

    @Test
    fun theSecondHalfIsSetAgainstTheFirstOverRunningKilometresOnly() {
        // A walked first and last kilometre, six run in between: drift of 8 bpm at a steady pace.
        val splits = listOf(km(1, 600, 110), km(2, 340, 146), km(3, 338, 148), km(4, 341, 150), km(5, 339, 154), km(6, 340, 156), km(7, 342, 158), km(8, 620, 120))
        assertEquals(6, WorkoutDetailMath.runningKm(splits, 420).size)
        val c = WorkoutDetailMath.halves(splits, 420)!!
        assertEquals(HalfComparison(paceDiff = 1, hrDiff = 8, kilometresEach = 3), c)
        assertEquals("Second half of the running against the first (3 km each): the same pace, heart rate 8 bpm higher.", WorkoutDetailMath.halvesText(c))
        // A fade: slower and lower. And a negative split: quicker.
        assertEquals(
            "Second half of the running against the first (2 km each): 20 seconds per km slower, heart rate 4 bpm lower.",
            WorkoutDetailMath.halvesText(WorkoutDetailMath.halves(listOf(km(1, 330, 156), km(2, 330, 156), km(3, 350, 152), km(4, 350, 152)), 420)!!),
        )
        assertTrue(WorkoutDetailMath.halvesText(WorkoutDetailMath.halves(listOf(km(1, 350), km(2, 350), km(3, 345), km(4, 335), km(5, 335)), 420)!!).contains("15 seconds per km quicker, heart rate the same"))
        assertNull("three running kilometres is too few", WorkoutDetailMath.halves(splits.take(4), 420))
        assertNull(WorkoutDetailMath.halves(listOf(km(1, 330, null), km(2, 330), km(3, 330), km(4, 330)), 420)!!.hrDiff)
    }

    @Test
    fun eachKilometreIsSetAgainstLastTimeOnTheSameRouteAndAgainstTheGoal() {
        val now = 1_700_600_000L
        val rows = listOf(
            row(now, 42, 6550.0), row(now - 86_400, 43, 6600.0), row(now - 2 * 86_400, 30, 4000.0),
            row(now - 3 * 86_400, 80, 6500.0, sport = "Walking"), row(now - 4 * 86_400, 44, 6540.0),
        )
        val byStart = mapOf(
            (now - 86_400) * 1000 to listOf(km(1, 400), km(2, 348)),
            (now - 2 * 86_400) * 1000 to listOf(km(1, 300)),
            (now - 3 * 86_400) * 1000 to listOf(km(1, 700)),
            (now - 4 * 86_400) * 1000 to listOf(km(1, 390)),
        )
        val previous = WorkoutDetailMath.previousOnRoute(rows[0], rows, byStart)
        assertEquals("the latest earlier run of the same distance, not the shorter run or the walk", listOf(400L, 348L), previous.map { it.seconds })
        assertEquals("8 seconds quicker than last time · 10 seconds behind goal", WorkoutDetailMath.rowNote(km(2, 340), previous, 330, 420))
        assertEquals("12 seconds slower than last time · 30 seconds behind goal", WorkoutDetailMath.rowNote(km(2, 360), previous, 330, 420))
        assertEquals("same as last time · 18 seconds ahead of goal", WorkoutDetailMath.rowNote(km(2, 348), previous.map { it.copy(seconds = 348) }, 366, 420))
        assertEquals("a walked kilometre is not judged against the goal", "200 seconds slower than last time", WorkoutDetailMath.rowNote(km(1, 600), previous, 330, 420))
        assertEquals("on goal", WorkoutDetailMath.rowNote(km(3, 330), previous, 330, 420))
        assertNull(WorkoutDetailMath.rowNote(km(3, 330), previous, null, 420))
        assertNull("a part-kilometre has no note", WorkoutDetailMath.rowNote(km(2, 200, metres = 550.0), previous, 330, 420))
        assertTrue(WorkoutDetailMath.previousOnRoute(rows[0].copy(distanceM = null), rows, byStart).isEmpty())
        assertTrue("nothing earlier", WorkoutDetailMath.previousOnRoute(rows[4], rows, byStart).isEmpty())
    }

    @Test
    fun aWorkoutsLoadIsSetAgainstTheWearersUsualForThatActivity() {
        val d = 7201.0
        val now = 1_700_600_000L
        fun run(daysAgo: Int, load: Double) = row(now - daysAgo * 86_400L, 40, 6500.0, LoadMath.toEffort(load, d))
        val rows = listOf(run(0, 180.0), run(1, 100.0), run(2, 120.0), run(3, 140.0), row(now - 4 * 86_400L, 30, null, LoadMath.toEffort(900.0, d), sport = "Cycling"))
        assertEquals("Load 180, 1.5× your usual for this activity (120).", WorkoutDetailMath.loadLine(rows[0], rows, d))
        assertEquals("Load 126, about your usual for this activity (120).", WorkoutDetailMath.loadLine(run(0, 126.0), rows, d))
        assertEquals("too few earlier ones to call anything usual", "Load 120.", WorkoutDetailMath.loadLine(rows[2], rows, d))
        assertNull(WorkoutDetailMath.loadLine(row(now, 40, 6500.0, null), rows, d))
    }

    @Test
    fun runningIsSetApartFromTheWalkingInTheSameWorkout() {
        val workout = row(1_700_600_000L, 42, 6550.0)
        val run = PaceRun(1_700_600_000_000L, 1812, 5400.0, 321, 330)
        assertEquals(
            "Running: 30 minutes 12, 5.4 km at 5:36 per km. Walking: 11 minutes 48, 1.2 km at 10:16 per km.",
            WorkoutDetailMath.runWalkLine(run, workout),
        )
        assertEquals(
            "Running: 30 minutes 12, 5.4 km at 5:36 per km. All of it was running.",
            WorkoutDetailMath.runWalkLine(run, row(1_700_600_000L, 30, 5400.0).copy(durationS = 1840.0)),
        )
        assertTrue(WorkoutDetailMath.runWalkLine(run, workout.copy(distanceM = null))!!.endsWith("Not running: 11 minutes 48."))
        assertNull(WorkoutDetailMath.runWalkLine(null, workout))
        assertNull("too little running to quote a pace", WorkoutDetailMath.runWalkLine(PaceRun(0, 20, 60.0, null, 330), workout))
    }
}
