package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Running told apart from walking, and what the pace coach says about it. */
class PaceCoachTest {

    /** Walks or runs at a steady pace, feeding a reading every two seconds as the app does. */
    private class Course {
        var t = 0L
        var d = 0.0
        fun go(seconds: Int, secPerKm: Int, each: (Long, Double) -> Unit) {
            repeat(seconds / 2) {
                t += 2
                d += 2000.0 / secPerKm
                each(t, d)
            }
        }
    }

    private val coached = VoiceSettings(enabled = true, paceCoach = true, targetPaceSecPerKm = 330, runPaceSecPerKm = 360, paceEverySeconds = 60)

    @Test
    fun theWalkThereAndBackIsLeftOutOfTheRun() {
        // Three injected running paces, each recovered: the tracker measures, it does not assume.
        for (runPace in listOf(300, 340, 355)) {
            val tracker = RunTracker(startPace = 360)
            val course = Course()
            val events = ArrayList<RunEvent>()
            val feed: (Long, Double) -> Unit = { t, d -> tracker.add(t, d).let { if (it != RunEvent.NONE) events.add(it) } }
            course.go(180, 600, feed) // walk to the track at 10:00 per km
            assertFalse(tracker.running)
            assertEquals(0L, tracker.runSeconds)
            course.go(1200, runPace, feed) // twenty minutes of running
            assertTrue(tracker.running)
            course.go(180, 600, feed) // walk home
            assertFalse(tracker.running)
            assertEquals(listOf(RunEvent.STARTED, RunEvent.STOPPED), events)
            val pace = tracker.runSeconds / (tracker.runMetres / 1000.0)
            assertEquals("running pace recovered for $runPace", runPace.toDouble(), pace, 6.0)
            assertEquals(1200.0, tracker.runSeconds.toDouble(), 45.0)
            // The whole workout's pace is what the coach is there to avoid reporting.
            val overall = course.t / (course.d / 1000.0)
            assertTrue(overall - pace > 20)
        }
    }

    @Test
    fun aDashAcrossTheRoadIsNotARunAndAPauseAtTheKerbDoesNotEndOne() {
        val tracker = RunTracker(startPace = 360)
        val course = Course()
        val events = ArrayList<RunEvent>()
        val feed: (Long, Double) -> Unit = { t, d -> tracker.add(t, d).let { if (it != RunEvent.NONE) events.add(it) } }
        course.go(120, 600, feed)
        course.go(20, 300, feed) // a 20-second dash
        course.go(120, 600, feed)
        assertTrue(events.isEmpty())
        course.go(600, 330, feed)
        assertEquals(listOf(RunEvent.STARTED), events)
        course.go(20, 900, feed) // slowed for 20 seconds at a crossing
        course.go(300, 330, feed)
        assertEquals("still one run", listOf(RunEvent.STARTED), events)
        assertTrue(tracker.running)
        // A pace between the two thresholds neither starts a run nor ends one.
        val between = RunTracker(startPace = 360)
        val jog = Course()
        jog.go(300, 390, { t, d -> between.add(t, d) })
        assertFalse(between.running)
    }

    @Test
    fun theFastestKilometreIsTimedOverRunningOnly() {
        val tracker = RunTracker(startPace = 360)
        val course = Course()
        course.go(180, 600) { t, d -> tracker.add(t, d) }
        course.go(700, 350) { t, d -> tracker.add(t, d) } // two kilometres at 5:50
        course.go(330, 320) { t, d -> tracker.add(t, d) } // about one at 5:20
        val best = tracker.bestKmSeconds
        assertNotNull(best)
        assertTrue("best km $best", best!! in 318L..345L)
    }

    @Test
    fun theCoachSpeaksOnlyWhileRunningAndOnlyWhenOffTheGoal() {
        val coach = PaceCoach(coached)
        val course = Course()
        val said = ArrayList<String>()
        val feed: (Long, Double) -> Unit = { t, d -> said.addAll(coach.tick(t, d, gps = true)) }
        course.go(180, 600, feed)
        assertTrue("silent on the walk", said.isEmpty())
        course.go(300, 370, feed) // jogging slower than the running threshold: still silent
        assertTrue(said.isEmpty())
        course.go(200, 350, feed) // running, 20 seconds off a 5:30 goal
        assertEquals("Running. Goal 5 30 per kilometre.", said.first())
        assertTrue(said.toString(), said.any { it.startsWith("Pace 5 5") && it.contains("slower than goal. Quicker.") })
        said.clear()
        course.go(400, 328, feed) // on pace: quiet, with a confirmation every third reading
        // Six or seven readings fall due in 400 seconds; most are swallowed, one in three is spoken.
        assertTrue(said.toString(), said.count { it.startsWith("On pace.") } in 1..2)
        assertTrue(said.toString(), said.size <= 3)
        assertTrue(said.toString(), said.count { it.contains("slower than goal") } <= 1)
        said.clear()
        course.go(200, 300, feed) // well ahead
        assertTrue(said.toString(), said.none { it.contains("slower") })
        said.clear()
        course.go(200, 600, feed) // walking home: one summary, then silence
        // A reading that falls due in the first seconds of slowing is still spoken: at that moment a
        // runner easing off and a runner finishing look the same. After that, only the summary.
        val summaries = said.filter { it.startsWith("Run finished. ") }
        assertEquals(said.toString(), 1, summaries.size)
        assertTrue(said.toString(), said.size <= 2)
        assertTrue(summaries[0], summaries[0].contains("Average pace 5 ") && summaries[0].contains("Fastest kilometre"))
        said.clear()
        course.go(120, 600, feed)
        assertTrue(said.isEmpty())
        assertNull("already summed up", coach.finish())
    }

    @Test
    fun endingTheWorkoutMidRunStillGivesTheSummary() {
        val coach = PaceCoach(coached, startMs = 42L)
        val course = Course()
        course.go(900, 335) { t, d -> coach.tick(t, d, gps = true) }
        val summary = coach.finish()
        assertTrue(summary, summary!!.startsWith("Run finished. 2.") && summary.contains("Average pace 5 3"))
        val run = coach.record()!!
        assertEquals(42L, run.startMs)
        assertEquals(335.0, run.paceSecPerKm!!, 5.0)
        assertEquals(330, run.targetSecPerKm)
    }

    @Test
    fun withTheCoachOffTheRunIsStillMeasuredButNothingIsSaid() {
        val coach = PaceCoach(coached.copy(paceCoach = false))
        val course = Course()
        val said = ArrayList<String>()
        course.go(120, 600) { t, d -> said.addAll(coach.tick(t, d, gps = true)) }
        course.go(900, 340) { t, d -> said.addAll(coach.tick(t, d, gps = true)) }
        assertNull(coach.finish())
        assertTrue(said.isEmpty())
        assertEquals(340.0, coach.record()!!.paceSecPerKm!!, 5.0)
        // No GPS: nothing to measure, and no record is invented.
        val indoors = PaceCoach(coached)
        assertTrue(indoors.tick(600, 0.0, gps = false).isEmpty())
        assertNull(indoors.record())
    }

    @Test
    fun theWordsMatchTheSizeOfTheGap() {
        assertEquals("5 40", PacePhrases.pace(340.0))
        assertEquals("5 05", PacePhrases.pace(305.2))
        assertEquals("Pace 5 42. 12 seconds slower than goal. A little quicker.", PacePhrases.behind(342.0, 12))
        assertEquals("Pace 6 00. 30 seconds slower than goal. Quicker.", PacePhrases.behind(360.0, 30))
        assertEquals("Pace 6 30. 60 seconds slower than goal. Much quicker.", PacePhrases.behind(390.0, 60))
        assertEquals("On pace. 5 28.", PacePhrases.onPace(328.0, -2))
        assertEquals("Pace 5 10. 20 seconds ahead of goal.", PacePhrases.onPace(310.0, -20))
        val run = PaceRun(0L, 1812L, 5400.0, 321L, 330)
        assertEquals(
            "Run finished. 5.4 kilometres in 30 minutes 12. Average pace 5 36. 6 seconds slower than goal. Fastest kilometre 5 21.",
            PacePhrases.summary(run, run.paceSecPerKm!!),
        )
        assertTrue(PacePhrases.summary(run.copy(targetSecPerKm = 336), 335.6).contains("On goal."))
    }

    @Test
    fun runsAreSavedOncePerWorkoutNewestFirst() {
        val a = PaceRun(1_000L, 600L, 1800.0, null, 330)
        val b = PaceRun(2_000L, 1200L, 3600.0, 325L, 320)
        val saved = PaceRunCodec.decode(PaceRunCodec.encode(listOf(a, b)))
        assertEquals(listOf(b, a), saved)
        val updated = PaceRunCodec.upsert(saved, a.copy(runSeconds = 900L, runMetres = 2700.0))
        assertEquals(2, updated.size)
        assertEquals(900L, updated.first { it.startMs == 1_000L }.runSeconds)
        assertTrue(PaceRunCodec.decode("not json").isEmpty())
        assertNull("too little running to quote a pace", PaceRun(0L, 30L, 90.0, null, 330).paceSecPerKm)
    }
}
