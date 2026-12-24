package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Holds the Kotlin figure against the reference script it was designed and previewed in
 * (android/personal-tools/figure/fig.py). The expected values below are that script's output,
 * pasted in: the number of drawing steps, the number of coordinates, and an order-sensitive sum.
 */
class StrengthFigureTest {
    private fun asset(name: String): String =
        listOf("src/main/assets/strength/$name", "app/src/main/assets/strength/$name").map { File(it) }.first { it.exists() }.readText()

    private val byName: Map<String, Motion> by lazy { MotionLibrary.decode(asset("motions.json")).values.associateBy { it.id } }
    private val main = listOf("Quads", "Chest")
    private val also = listOf("Glutes", "Shoulders", "Lats")

    private fun same(what: String, got: Triple<Int, Int, Double>, steps: Int, numbers: Int, sum: Double) {
        assertEquals("$what steps", steps, got.first)
        assertEquals("$what numbers", numbers, got.second)
        assertEquals("$what sum", sum, got.third, 0.05)
    }

    private fun moving(id: String, p: Double, steps: Int, numbers: Int, sum: Double) {
        val m = byName.getValue(id)
        val pose = m.pose(p)
        val prims = if (m.view == FigureView.FRONT) HumanFigure.front(pose, main, also) else HumanFigure.side(pose, main, also)
        same("$id at $p", HumanFigure.checksum(prims), steps, numbers, sum)
    }

    private fun still(back: Boolean, steps: Int, numbers: Int, sum: Double) =
        same(if (back) "back" else "front", HumanFigure.checksum(HumanFigure.standing(main, also, back)), steps, numbers, sum)

    @Test fun everyMovementMatchesTheReferenceScript() {
        moving("One-Arm_Kettlebell_Swings", 0.0, 49, 667, 954088.743)
        moving("One-Arm_Kettlebell_Swings", 0.37, 49, 667, 852415.009)
        moving("One-Arm_Kettlebell_Swings", 1.0, 49, 667, 715062.508)
        moving("Kettlebell_Arnold_Press", 0.0, 119, 1392, 1458352.197)
        moving("Kettlebell_Arnold_Press", 0.37, 119, 1392, 1463006.296)
        moving("Kettlebell_Arnold_Press", 1.0, 119, 1392, 1424836.328)
        moving("Pushups", 0.0, 49, 667, 1544343.816)
        moving("Pushups", 0.37, 49, 667, 1622818.603)
        moving("Pushups", 1.0, 49, 667, 1742532.970)
        moving("Barbell_Deadlift", 0.0, 49, 667, 1094517.182)
        moving("Barbell_Deadlift", 0.37, 49, 667, 958868.398)
        moving("Barbell_Deadlift", 1.0, 49, 667, 726521.967)
        moving("Bent_Over_Two-Dumbbell_Row", 0.0, 49, 667, 992419.643)
        moving("Bent_Over_Two-Dumbbell_Row", 0.37, 49, 667, 978115.258)
        moving("Bent_Over_Two-Dumbbell_Row", 1.0, 49, 667, 949942.642)
        moving("squat-barbell", 0.0, 49, 667, 690793.243)
        moving("squat-barbell", 0.37, 49, 667, 812464.823)
        moving("squat-barbell", 1.0, 49, 667, 968893.098)
        moving("squat-goblet", 0.0, 49, 667, 711997.045)
        moving("squat-goblet", 0.37, 49, 667, 799005.066)
        moving("squat-goblet", 1.0, 49, 667, 905429.473)
        moving("squat-dumbbell", 0.0, 49, 667, 724702.618)
        moving("squat-dumbbell", 0.37, 49, 667, 835408.227)
        moving("squat-dumbbell", 1.0, 49, 667, 974797.943)
        moving("squat-bodyweight", 0.0, 49, 667, 725509.450)
        moving("squat-bodyweight", 0.37, 49, 667, 848463.782)
        moving("squat-bodyweight", 1.0, 49, 667, 988414.176)
        moving("lunge-dumbbell", 0.0, 62, 836, 1000324.630)
        moving("lunge-dumbbell", 0.37, 62, 836, 1098347.296)
        moving("lunge-dumbbell", 1.0, 62, 836, 1349521.067)
        moving("lunge-barbell", 0.0, 62, 836, 966753.868)
        moving("lunge-barbell", 0.37, 62, 836, 1064776.535)
        moving("lunge-barbell", 1.0, 62, 836, 1315950.305)
        moving("lunge-bodyweight", 0.0, 62, 836, 1000324.630)
        moving("lunge-bodyweight", 0.37, 62, 836, 1098347.296)
        moving("lunge-bodyweight", 1.0, 62, 836, 1349521.067)
        moving("lunge-rear", 0.0, 62, 836, 1000324.630)
        moving("lunge-rear", 0.37, 62, 836, 986787.335)
        moving("lunge-rear", 1.0, 62, 836, 1195942.518)
        moving("split-squat", 0.0, 62, 836, 1115722.517)
        moving("split-squat", 0.37, 62, 836, 1198722.677)
        moving("split-squat", 1.0, 62, 836, 1330230.137)
        moving("wall-squat", 0.0, 49, 667, 694988.753)
        moving("wall-squat", 0.37, 49, 667, 750449.294)
        moving("wall-squat", 1.0, 49, 667, 840190.520)
    }

    @Test fun standingFiguresMatchTheReferenceScript() {
        still(false, 123, 1440, 1456058.930)
        still(true, 77, 1040, 1176896.130)
    }

    @Test fun workedMusclesAreLitAndARearLegNeverOutshinesTheFrontOne() {
        val lit = { prims: List<FigurePrim>, s: MuscleState -> prims.count { it is FigurePrim.Muscle && it.state == s } }
        val front = HumanFigure.standing(listOf("Quads"), listOf("Calves"), back = false)
        assertEquals(6, lit(front, MuscleState.MAIN))
        assertEquals(2, lit(front, MuscleState.ALSO))
        val back = HumanFigure.standing(listOf("Hamstrings", "Glutes"), listOf("Lower back"), back = true)
        assertEquals(6, lit(back, MuscleState.MAIN))
        assertEquals(2, lit(back, MuscleState.ALSO))
        assertEquals(0, lit(HumanFigure.standing(listOf("Quads"), emptyList(), back = true), MuscleState.MAIN))
        val lunge = byName.getValue("lunge-dumbbell")
        val side = HumanFigure.side(lunge.pose(1.0), listOf("Quads"), emptyList())
        assertEquals(1, lit(side, MuscleState.MAIN))
        assertEquals(1, lit(side, MuscleState.ALSO))
    }

    @Test fun everyMuscleTheLibraryNamesCanBeShownStanding() {
        val library = ExerciseLibrary.decode(asset("exercises.json")) + ExerciseLibrary.decode(asset("extra_exercises.json"))
        val shown = (FigureShapes.TORSO_FRONT + FigureShapes.LIMBS_FRONT + FigureShapes.BACK).flatMap { it.names }.toSet()
        val named = library.flatMap { it.muscles + it.alsoWorks }.toSet()
        assertTrue("not on either standing figure: ${named - shown}", shown.containsAll(named))
    }
}
