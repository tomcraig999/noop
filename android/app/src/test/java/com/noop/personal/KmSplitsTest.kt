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
}
