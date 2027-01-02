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
    private val library: List<Exercise> by lazy { ExerciseLibrary.decode(asset("exercises.json")) + ExerciseLibrary.decode(asset("extra_exercises.json")) }
    private val byName: Map<String, Motion> by lazy { motions.values.associateBy { it.id } }
    private val steps = (0..100).map { it / 100.0 }

    @Test fun everyShippedMovementReadsAndBelongsToALibraryExercise() {
        assertEquals(15, byName.size)
        val ids = library.map { it.id }.toSet()
        assertTrue("movement for an exercise not in the library: ${motions.keys - ids}", ids.containsAll(motions.keys))
        assertEquals(19, motions.size)
        for (m in byName.values) {
            assertEquals("${m.id} cues", 3, m.cues.size)
            assertEquals("${m.id} last stage", 1.0, m.stages.last().to, 0.0)
            assertTrue(m.stages.zipWithNext().all { (a, b) -> a.to < b.to })
        }
        assertTrue(MotionLibrary.decode("not json").isEmpty())
    }

    /** The app's poses are the ones previewed while the movements were written: same numbers, to the third decimal. */
    @Test fun posesMatchThePreviewedFigures() {
        fun check(id: String, p: Double, ex: Double, ey: Double, wx: Double, wy: Double, kx: Double, ky: Double, hx: Double, hy: Double) {
            val pose = byName.getValue(id).pose(p)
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
        check("squat-barbell", 0.0, 43.720, 115.502, 95.000, 93.000, 120.453, 301.517, 104.000, 68.000)
        check("squat-barbell", 0.37, 54.667, 142.916, 110.022, 134.440, 151.519, 313.568, 125.795, 111.320)
        check("squat-barbell", 1.0, 63.386, 193.225, 118.300, 204.200, 149.770, 312.507, 140.021, 188.861)
        check("squat-goblet", 0.0, 73.355, 154.897, 124.000, 131.000, 120.453, 301.517, 104.000, 68.000)
        check("squat-goblet", 0.37, 63.698, 188.567, 117.414, 172.736, 151.519, 313.568, 106.853, 107.233)
        check("squat-goblet", 1.0, 46.141, 243.118, 101.700, 236.100, 149.770, 312.507, 102.189, 169.999)
        check("squat-dumbbell", 0.0, 101.836, 162.962, 101.836, 218.962, 120.453, 301.517, 104.000, 68.000)
        check("squat-dumbbell", 0.37, 108.589, 203.468, 108.589, 259.468, 151.519, 313.568, 118.106, 109.336)
        check("squat-dumbbell", 1.0, 107.478, 270.838, 107.478, 326.838, 149.770, 312.507, 125.134, 179.738)
        check("squat-bodyweight", 0.0, 104.000, 163.000, 105.954, 218.966, 120.453, 301.517, 104.000, 68.000)
        check("squat-bodyweight", 0.37, 143.036, 195.807, 173.601, 242.730, 151.519, 313.568, 120.263, 109.846)
        check("squat-bodyweight", 1.0, 174.058, 221.503, 229.922, 225.410, 149.770, 312.507, 129.500, 182.158)
        check("lunge-dumbbell", 0.0, 105.675, 163.029, 105.675, 219.029, 120.453, 301.517, 108.991, 68.087)
        check("lunge-dumbbell", 0.37, 129.221, 167.620, 129.221, 223.620, 168.583, 297.931, 132.536, 72.678)
        check("lunge-dumbbell", 1.0, 137.675, 244.029, 137.675, 300.029, 225.447, 313.523, 140.991, 149.087)
        check("lunge-barbell", 0.0, 47.133, 113.666, 99.100, 92.800, 120.453, 301.517, 108.991, 68.087)
        check("lunge-barbell", 0.37, 70.678, 118.257, 122.645, 97.391, 168.583, 297.931, 132.536, 72.678)
        check("lunge-barbell", 1.0, 79.133, 194.666, 131.100, 173.800, 225.447, 313.523, 140.991, 149.087)
        check("lunge-bodyweight", 0.0, 105.675, 163.029, 105.675, 219.029, 120.453, 301.517, 108.991, 68.087)
        check("lunge-bodyweight", 0.37, 129.221, 167.620, 129.221, 223.620, 168.583, 297.931, 132.536, 72.678)
        check("lunge-bodyweight", 1.0, 137.675, 244.029, 137.675, 300.029, 225.447, 313.523, 140.991, 149.087)
        check("lunge-rear", 0.0, 105.675, 163.029, 105.675, 219.029, 120.453, 301.517, 108.991, 68.087)
        check("lunge-rear", 0.37, 98.221, 171.211, 98.221, 227.211, 131.471, 304.295, 101.536, 76.269)
        check("lunge-rear", 1.0, 93.675, 244.029, 93.675, 300.029, 174.088, 333.540, 96.991, 149.087)
        check("split-squat", 0.0, 129.675, 174.029, 129.675, 230.029, 176.597, 300.117, 132.991, 79.087)
        check("split-squat", 0.37, 129.675, 200.669, 129.675, 256.669, 200.897, 304.765, 132.991, 105.727)
        check("split-squat", 1.0, 129.675, 246.029, 129.675, 302.029, 218.081, 312.692, 132.991, 151.087)
        check("wall-squat", 0.0, 55.836, 189.962, 55.836, 245.962, 121.402, 304.664, 58.000, 95.000)
        check("wall-squat", 0.37, 55.836, 212.902, 55.836, 268.902, 141.088, 300.442, 58.000, 117.940)
        check("wall-squat", 1.0, 55.836, 251.962, 55.836, 307.962, 150.000, 300.000, 58.000, 157.000)
    }

    @Test fun bonesKeepTheirLengthThroughEveryMovement() {
        for (m in byName.values) for (p in steps) {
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
        for (m in byName.values) {
            val start = m.pose(0.0)
            for (p in steps) {
                val pose = m.pose(p)
                pose.legs.forEachIndexed { i, leg ->
                    // A lunge steps, so its feet are meant to travel; every other movement keeps them planted.
                    if (!m.steps) assertTrue("${m.id} foot slid at $p", Motion.distance(leg.ankle, start.legs[i].ankle) < 1.5)
                    assertTrue("${m.id} toe under the floor at $p", leg.toe.y <= Motion.FLOOR_Y + 0.5)
                    assertTrue("${m.id} knee under the floor at $p", leg.knee.y <= Motion.FLOOR_Y)
                }
                for (arm in pose.arms) assertTrue("${m.id} hand under the floor at $p", arm.wrist.y <= Motion.FLOOR_Y)
                assertTrue("${m.id} head under the floor at $p", pose.head.y + Motion.HEAD_RADIUS <= Motion.FLOOR_Y)
            }
        }
    }

    @Test fun movementIsSmoothAndReturnsToWhereItBegan() {
        for (m in byName.values) {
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
        val swing = byName.getValue("One-Arm_Kettlebell_Swings")
        assertTrue("bell starts behind the hips", swing.pose(0.0).arms[0].wrist.x < swing.pose(0.0).hip.x)
        assertTrue("bell finishes in front at chest height", swing.pose(1.0).arms[0].wrist.let { it.x > 200 && it.y in 90.0..125.0 })
        val press = byName.getValue("Kettlebell_Arnold_Press")
        assertTrue("press finishes above the head", press.pose(1.0).arms[1].wrist.y < press.pose(1.0).head.y - Motion.HEAD_RADIUS)
        assertEquals(0.0, press.pose(0.0).turn, 0.0)
        assertEquals(1.0, press.pose(1.0).turn, 0.0)
        val lift = byName.getValue("Barbell_Deadlift")
        val xs = (0..20).map { lift.pose(it / 20.0).arms[0].wrist.x }
        assertTrue("bar path is close to vertical: ${xs.max() - xs.min()}", xs.max() - xs.min() < 12.0)
        val pushUp = byName.getValue("Pushups")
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
            if (motions[e.id] == null && e.steps.isNotEmpty()) {
                assertTrue("${e.name} set-up not from its steps", e.steps[0].contains(cues.setUp.trimEnd('.')))
                cues.watch?.let { w -> assertTrue("${e.name} watch not from its steps", e.steps.any { it.contains(w.trimEnd('.')) }) }
            }
            if (cues.watch != null) withWatch++
        }
        assertTrue("exercises with a watch line: $withWatch", withWatch >= 40)
    }

    @Test fun everyFilmHasAStageListItsFileIsThereAndItsTrackLightsEveryStage() {
        assertEquals(
            setOf("One-Arm_Kettlebell_Swings", "Pushups", "Bodyweight_Walking_Lunge", "Goblet_Squat", "Bodyweight_Squat", "Dumbbell_Squat", "Split_Squat_with_Dumbbells", "Pullups"),
            ExerciseVideos.BY_EXERCISE.keys,
        )
        for ((id, clip) in ExerciseVideos.BY_EXERCISE) {
            // A film is shown with the drawn movement's stages, or its own when the exercise has no drawn movement. Never both, never neither.
            assertTrue("$id needs exactly one stage list", motions.containsKey(id) != clip.stages.isNotEmpty())
            val stages = ExerciseVideos.stagesFor(clip, motions[id])
            assertTrue("$id stages end at 1 and rise", stages.last().to == 1.0 && stages.zipWithNext().all { (a, b) -> a.to < b.to })
            val found = listOf("src/main/res/raw/${clip.file}", "app/src/main/res/raw/${clip.file}").map { File(it) }.firstOrNull { it.exists() }
            assertTrue("${clip.file} is missing", found != null && found.length() > 50_000)
            assertTrue(id, clip.aspect in 0.3f..3f)
            assertTrue("$id track", clip.track.length >= 16 && clip.track.all { it in '0'..'9' })
            val lit = (0 until 200).map { stageIndex(stages, clip.progressAt(it / 200.0)) }.toSet()
            assertEquals("$id lights every stage", stages.indices.toSet(), lit)
        }
        assertEquals("only the pull-up film has sound", setOf("Pullups"), ExerciseVideos.BY_EXERCISE.filterValues { it.sound }.keys)
    }

    @Test fun everyMusclesFilmBelongsToARealExerciseAndItsFileIsThere() {
        val ids = library.map { it.id }.toSet()
        assertEquals(setOf("Bodyweight_Squat", "Goblet_Squat", "Dumbbell_Squat", "Bodyweight_Walking_Lunge", "Pushups", "Barbell_Deadlift", "Plank", "Butt_Lift_Bridge", "Single_Leg_Glute_Bridge", "Glute_Kickback", "Dead_Bug", "Flat_Bench_Lying_Leg_Raise", "Crunches", "Reverse_Crunch", "Bench_Dips", "Dips_-_Triceps_Version", "Seated_Leg_Tucks", "Flat_Bench_Leg_Pull-In", "Wind_Sprints", "Pullups", "Chin-Up", "Wide-Grip_Rear_Pull-Up"), ExerciseVideos.MUSCLE_FILMS.keys)
        for ((id, film) in ExerciseVideos.MUSCLE_FILMS) {
            assertTrue("$id is not in the exercise library", id in ids)
            val found = listOf("src/main/res/raw/${film.file}", "app/src/main/res/raw/${film.file}").map { File(it) }.firstOrNull { it.exists() }
            assertTrue("${film.file} is missing", found != null && found.length() > 200_000)
            assertEquals(id, 0.75f, film.aspect, 1e-6f)
        }
        // Twenty films in all: the three squats share one.
        assertEquals(20, ExerciseVideos.MUSCLE_FILMS.values.map { it.file }.toSet().size)
    }

    @Test fun aFilmsProgressFollowsItsTrackAndWrapsAtTheLoop() {
        val clip = ExerciseVideos.Clip(0, "x.mp4", 1f, "0909")
        assertEquals(0.0, clip.progressAt(0.0), 1e-9)
        assertEquals(1.0, clip.progressAt(0.25), 1e-9)
        assertEquals(0.5, clip.progressAt(0.125), 1e-9)
        // The last slice runs back towards the first, and a whole number of loops lands on the same place.
        assertEquals(0.5, clip.progressAt(0.875), 1e-9)
        assertEquals(clip.progressAt(0.3), clip.progressAt(2.3), 1e-9)
        assertEquals(0.0, ExerciseVideos.Clip(0, "x.mp4", 1f, "").progressAt(0.4), 1e-9)
    }
}
