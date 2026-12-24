package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StrengthMotionTest {
    private fun asset(name: String): String =
        listOf("src/main/assets/strength/$name", "app/src/main/assets/strength/$name").map { File(it) }.first { it.exists() }.readText()

    private val motions: Map<String, Motion> by lazy { MotionLibrary.decode(asset("motions.json")) }
    private val library: List<Exercise> by lazy { ExerciseLibrary.decode(asset("exercises.json")) }
    private val steps = (0..100).map { it / 100.0 }

    @Test fun everyShippedMovementReadsAndBelongsToALibraryExercise() {
        assertEquals(5, motions.size)
        val ids = library.map { it.id }.toSet()
        for (m in motions.values) {
            assertTrue("${m.id} is not in the library", m.id in ids)
            assertEquals("${m.id} cues", 3, m.cues.size)
            assertEquals("${m.id} last stage", 1.0, m.stages.last().to, 0.0)
            assertTrue(m.stages.zipWithNext().all { (a, b) -> a.to < b.to })
        }
        assertTrue(MotionLibrary.decode("not json").isEmpty())
    }

    /** The app's poses are the ones previewed while the movements were written: same numbers, to the third decimal. */
    @Test fun posesMatchThePreviewedFigures() {
        fun check(id: String, p: Double, ex: Double, ey: Double, wx: Double, wy: Double, kx: Double, ky: Double, hx: Double, hy: Double) {
            val pose = motions.getValue(id).pose(p)
            val arm = pose.arms.last()
            val leg = pose.legs.last()
            val got = listOf(arm.elbow.x, arm.elbow.y, arm.wrist.x, arm.wrist.y, leg.knee.x, leg.knee.y, pose.head.x, pose.head.y)
            val want = listOf(ex, ey, wx, wy, kx, ky, hx, hy)
            for (i in got.indices) assertEquals("$id at $p, value $i", want[i], got[i], 0.002)
        }
        check("One-Arm_Kettlebell_Swings", 0.0, 103.770, 219.021, 59.046, 252.723, 127.044, 303.000, 181.271, 164.222)
        check("One-Arm_Kettlebell_Swings", 0.37, 135.077, 191.593, 130.293, 247.388, 125.501, 302.606, 158.268, 102.093)
        check("One-Arm_Kettlebell_Swings", 1.0, 165.849, 102.325, 221.713, 106.231, 104.302, 300.000, 104.000, 65.000)
        check("Kettlebell_Arnold_Press", 0.0, 148.766, 163.058, 128.698, 110.778, 121.313, 299.991, 100.000, 65.000)
        check("Kettlebell_Arnold_Press", 0.37, 190.209, 135.440, 182.725, 79.943, 121.313, 299.991, 100.000, 65.000)
        check("Kettlebell_Arnold_Press", 1.0, 148.766, 40.942, 144.860, -14.922, 121.313, 299.991, 100.000, 65.000)
        check("Pushups", 0.0, 313.000, 340.000, 314.000, 398.000, 123.990, 355.589, 342.832, 269.955)
        check("Pushups", 0.37, 305.970, 341.480, 314.000, 398.000, 129.484, 378.381, 352.387, 305.892)
        check("Pushups", 1.0, 294.000, 344.000, 314.000, 398.000, 129.893, 382.761, 364.433, 368.070)
        check("Barbell_Deadlift", 0.0, 135.863, 290.696, 118.101, 343.806, 145.578, 310.180, 185.414, 217.079)
        check("Barbell_Deadlift", 0.37, 133.189, 231.077, 118.069, 284.999, 141.047, 307.978, 174.151, 148.588)
        check("Barbell_Deadlift", 1.0, 107.338, 162.910, 109.893, 218.853, 120.453, 301.517, 104.000, 68.000)
        check("Bent_Over_Two-Dumbbell_Row", 0.0, 156.011, 248.061, 157.965, 304.027, 122.231, 301.866, 185.414, 171.079)
        check("Bent_Over_Two-Dumbbell_Row", 0.37, 119.990, 236.524, 123.389, 292.420, 122.231, 301.866, 185.414, 171.079)
        check("Bent_Over_Two-Dumbbell_Row", 1.0, 96.412, 168.972, 104.206, 224.427, 122.231, 301.866, 185.414, 171.079)
    }

    @Test fun bonesKeepTheirLengthThroughEveryMovement() {
        for (m in motions.values) for (p in steps) {
            val pose = m.pose(p)
            for (leg in pose.legs) {
                assertEquals("${m.id} thigh at $p", Motion.THIGH, Motion.distance(leg.hip, leg.knee), 0.01)
                assertEquals("${m.id} shin at $p", Motion.SHIN, Motion.distance(leg.knee, leg.ankle), 0.01)
            }
            // A push-up seen from the side really does shorten the arm on screen, as the elbow comes out towards the viewer.
            if (!m.foreshortenedArm) for (arm in pose.arms) {
                assertEquals("${m.id} upper arm at $p", Motion.UPPER_ARM, Motion.distance(arm.shoulder, arm.elbow), 0.01)
                assertEquals("${m.id} forearm at $p", Motion.FOREARM, Motion.distance(arm.elbow, arm.wrist), 0.01)
            }
        }
    }

    @Test fun feetStayPlantedAndNothingGoesThroughTheFloor() {
        for (m in motions.values) {
            val start = m.pose(0.0)
            for (p in steps) {
                val pose = m.pose(p)
                pose.legs.forEachIndexed { i, leg ->
                    assertTrue("${m.id} foot slid at $p", Motion.distance(leg.ankle, start.legs[i].ankle) < 1.5)
                    assertTrue("${m.id} toe under the floor at $p", leg.toe.y <= Motion.FLOOR_Y + 0.5)
                    assertTrue("${m.id} knee under the floor at $p", leg.knee.y <= Motion.FLOOR_Y)
                }
                for (arm in pose.arms) assertTrue("${m.id} hand under the floor at $p", arm.wrist.y <= Motion.FLOOR_Y)
                assertTrue("${m.id} head under the floor at $p", pose.head.y + Motion.HEAD_RADIUS <= Motion.FLOOR_Y)
            }
        }
    }

    @Test fun movementIsSmoothAndReturnsToWhereItBegan() {
        for (m in motions.values) {
            // No joint leaps between one hundredth of the repetition and the next.
            for ((a, b) in steps.zipWithNext()) {
                val pa = m.pose(a)
                val pb = m.pose(b)
                val moved = listOf(Motion.distance(pa.head, pb.head), Motion.distance(pa.hip, pb.hip)) +
                    pa.arms.indices.flatMap { listOf(Motion.distance(pa.arms[it].wrist, pb.arms[it].wrist), Motion.distance(pa.arms[it].elbow, pb.arms[it].elbow)) } +
                    pa.legs.indices.map { Motion.distance(pa.legs[it].knee, pb.legs[it].knee) }
                assertTrue("${m.id} jumps ${moved.max()} at $a", moved.max() < 6.0)
            }
            assertEquals(0.0, m.progress(0.0), 0.0)
            assertEquals(1.0, m.progress(m.holdStart + m.outSeconds + m.holdEnd / 2), 1e-9)
            assertEquals(0.0, m.progress(m.cycleSeconds), 1e-9)
            assertEquals(m.progress(0.7), m.progress(0.7 + 3 * m.cycleSeconds), 1e-6)
            var last = m.progress(0.0)
            var t = 0.0
            while (t < m.cycleSeconds) {
                val now = m.progress(t)
                assertTrue("${m.id} progress jumps at $t", kotlin.math.abs(now - last) < 0.08)
                last = now
                t += 0.02
            }
            assertEquals(0, m.stageAt(0.0))
            assertEquals(m.stages.lastIndex, m.stageAt(1.0))
        }
    }

    @Test fun handTravelsWhereTheExerciseSaysItShould() {
        val swing = motions.getValue("One-Arm_Kettlebell_Swings")
        assertTrue("bell starts behind the hips", swing.pose(0.0).arms[0].wrist.x < swing.pose(0.0).hip.x)
        assertTrue("bell finishes in front at chest height", swing.pose(1.0).arms[0].wrist.let { it.x > 200 && it.y in 90.0..125.0 })
        val press = motions.getValue("Kettlebell_Arnold_Press")
        assertTrue("press finishes above the head", press.pose(1.0).arms[1].wrist.y < press.pose(1.0).head.y - Motion.HEAD_RADIUS)
        assertEquals(0.0, press.pose(0.0).turn, 0.0)
        assertEquals(1.0, press.pose(1.0).turn, 0.0)
        val lift = motions.getValue("Barbell_Deadlift")
        val xs = (0..20).map { lift.pose(it / 20.0).arms[0].wrist.x }
        assertTrue("bar path is close to vertical: ${xs.max() - xs.min()}", xs.max() - xs.min() < 12.0)
        val pushUp = motions.getValue("Pushups")
        assertTrue("hands stay on the floor", (0..20).all { Motion.distance(pushUp.pose(it / 20.0).arms[0].wrist, Point(314.0, 398.0)) < 0.01 })
        assertTrue("chest lowers", pushUp.pose(1.0).neck.y - pushUp.pose(0.0).neck.y > 70)
        assertTrue(swing.trail().size > 30)
        assertTrue(pushUp.trail().isEmpty())
    }

    @Test fun twoBoneLimbBendsToTheAskedSideAndStraightensOutOfReach() {
        val (knee, ankle) = Motion.twoBone(Point(0.0, 0.0), Point(0.0, 150.0), 92.0, 90.0, 1.0, 0.0)
        assertTrue(knee.x > 0)
        assertEquals(150.0, ankle.y, 1e-9)
        val (back, _) = Motion.twoBone(Point(0.0, 0.0), Point(0.0, 150.0), 92.0, 90.0, -1.0, 0.0)
        assertEquals(-knee.x, back.x, 1e-9)
        val (_, short) = Motion.twoBone(Point(0.0, 0.0), Point(0.0, 300.0), 92.0, 90.0, 1.0, 0.0)
        assertEquals(182.0, short.y, 1e-6)
    }

    @Test fun everyMuscleTheLibraryNamesHasAPlaceOnTheMap() {
        val named = library.flatMap { it.muscles + it.alsoWorks }.toSet()
        assertTrue("not on the map: ${named - MuscleMap.KNOWN}", MuscleMap.KNOWN.containsAll(named))
        assertEquals(MuscleState.MAIN, MuscleMap.state("Quads", listOf("Quads"), listOf("Glutes")))
        assertEquals(MuscleState.ALSO, MuscleMap.state("Glutes", listOf("Quads"), listOf("Glutes")))
        assertEquals(MuscleState.OFF, MuscleMap.state("Chest", listOf("Quads"), listOf("Glutes")))
        assertEquals(MuscleState.MAIN, MuscleMap.strongest(listOf("Abs", "Chest", "Lats"), listOf("Chest"), listOf("Abs")))
        assertEquals(MuscleState.OFF, MuscleMap.strongest(listOf("Calves"), listOf("Chest"), listOf("Abs")))
    }

    @Test fun cuesComeFromTheMovementOrFromTheLibrarysOwnWords() {
        val press = library.first { it.id == "Kettlebell_Arnold_Press" }
        assertEquals(motions.getValue(press.id).cues[2], CueWriter.cues(press, motions[press.id])!!.watch)
        val derived = CueWriter.derive(
            listOf(
                "Sit on a bench with a dumbbell in each hand. Tip: Your arms should be next to your torso. Keep still.",
                "Raise the dumbbells as you rotate your palms. Breathe out.",
                "Repeat.",
            ),
        )!!
        assertEquals("Sit on a bench with a dumbbell in each hand.", derived.setUp)
        assertEquals("Raise the dumbbells as you rotate your palms.", derived.move)
        assertEquals("Your arms should be next to your torso.", derived.watch)
        assertNull(CueWriter.derive(listOf("Stand tall.", "Variations: You can use a band."))!!.watch)
        assertNull(CueWriter.derive(emptyList()))
        // Every exercise gets at least its set-up line, and none is given words the library does not hold.
        var withWatch = 0
        for (e in library) {
            val cues = CueWriter.cues(e, motions[e.id])
            assertNotNull(e.name, cues)
            assertTrue(e.name, cues!!.setUp.length > 8)
            if (motions[e.id] == null) {
                assertTrue("${e.name} set-up not from its steps", e.steps[0].contains(cues.setUp.trimEnd('.')))
                cues.watch?.let { w -> assertTrue("${e.name} watch not from its steps", e.steps.any { it.contains(w.trimEnd('.')) }) }
            }
            if (cues.watch != null) withWatch++
        }
        assertTrue("exercises with a watch line: $withWatch", withWatch >= 40)
    }
}
