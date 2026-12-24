package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StrengthCustomTest {
    private fun asset(name: String): String =
        listOf("src/main/assets/strength/$name", "app/src/main/assets/strength/$name").map { File(it) }.first { it.exists() }.readText()

    private val library: List<Exercise> by lazy { ExerciseLibrary.decode(asset("exercises.json")) + ExerciseLibrary.decode(asset("extra_exercises.json")) }
    private fun ex(id: String) = library.first { it.id == id }

    @Test
    fun wallSquatIsInTheLibraryAsATimedBodyweightHold() {
        val wall = ex("Wall_Squat")
        assertTrue(wall.timed)
        assertTrue(wall.bodyweight)
        assertEquals(Slot.SQUAT, wall.slot)
        assertEquals(listOf("Quads"), wall.muscles)
        assertEquals(library.size, library.map { it.id }.toSet().size)
        val pick = CustomSession.defaultPick(wall)
        assertEquals(30, pick.holdSeconds)
        assertEquals("3 × 30s hold", CustomSession.plan(listOf(pick), library, Place.HOME, Kit.HOME_DEFAULT).items.single().target)
    }

    @Test
    fun planKeepsTheOrderSetsAndRepsChosen() {
        val picks = listOf(
            CustomPick("Goblet_Squat", 4, 12, 0),
            CustomPick("Pushups", 2, 20, 0),
            CustomPick("Dumbbell_Lunges", 3, 8, 0),
            CustomPick("Wall_Squat", 2, 0, 45),
        )
        val plan = CustomSession.plan(picks, library, Place.HOME, Kit.HOME_DEFAULT)
        assertEquals(picks.map { it.exerciseId }, plan.items.map { it.exercise.id })
        assertEquals(listOf(4, 2, 3, 2), plan.items.map { it.sets })
        assertEquals(listOf(12, 20, 8, 0), plan.items.map { it.repsLow })
        assertEquals(plan.items.map { it.repsLow }, plan.items.map { it.repsHigh })
        assertEquals("4 × 12", plan.items[0].target)
        assertEquals("2 × 45s hold", plan.items[3].target)
        assertTrue(plan.request.custom)
        assertEquals(Focus.WHOLE, plan.request.focus)
        assertEquals((plan.seconds / 60.0).let { Math.round(it).toInt() }, plan.request.minutes)
    }

    @Test
    fun oneSidedExercisesSayEachSideAndRangesStillShowAsRanges() {
        val oneSided = library.first { it.oneSided && !it.timed }
        val plan = CustomSession.plan(listOf(CustomPick(oneSided.id, 3, 9, 0)), library, Place.GYM, Kit.GYM)
        assertEquals("3 × 9 each side", plan.items.single().target)
        assertEquals("3 × 8–12", PlannedExercise(ex("Goblet_Squat"), 3, 8, 12, 0, 60).target)
    }

    @Test
    fun valuesAreClampedAndUnknownExercisesDropped() {
        val pick = CustomSession.defaultPick(ex("Goblet_Squat"))
        assertEquals(1, CustomSession.withSets(pick, 0).sets)
        assertEquals(8, CustomSession.withSets(pick, 99).sets)
        assertEquals(1, CustomSession.withReps(pick, -4).reps)
        assertEquals(50, CustomSession.withReps(pick, 500).reps)
        assertEquals(10, CustomSession.withHold(pick, 0).holdSeconds)
        assertEquals(180, CustomSession.withHold(pick, 999).holdSeconds)
        val plan = CustomSession.plan(listOf(CustomPick("No_Such_Exercise", 3, 10, 0), CustomPick("Pushups", 40, 400, 0)), library, Place.HOME, Kit.HOME_DEFAULT)
        assertEquals(listOf("Pushups"), plan.items.map { it.exercise.id })
        assertEquals(8, plan.items.single().sets)
        assertEquals(50, plan.items.single().repsHigh)
    }

    @Test
    fun addRemoveAndMove() {
        var picks = emptyList<CustomPick>()
        for (id in listOf("Goblet_Squat", "Pushups", "Wall_Squat")) picks = CustomSession.add(picks, ex(id))
        assertEquals(picks, CustomSession.add(picks, ex("Pushups")))
        assertEquals(listOf("Pushups", "Goblet_Squat", "Wall_Squat"), CustomSession.move(picks, "Pushups", -1).map { it.exerciseId })
        assertEquals(listOf("Goblet_Squat", "Wall_Squat", "Pushups"), CustomSession.move(picks, "Pushups", 1).map { it.exerciseId })
        assertEquals(picks, CustomSession.move(picks, "Goblet_Squat", -1))
        assertEquals(picks, CustomSession.move(picks, "Wall_Squat", 1))
        assertEquals(listOf("Goblet_Squat", "Wall_Squat"), CustomSession.remove(picks, "Pushups").map { it.exerciseId })
        var many = emptyList<CustomPick>()
        for (e in library) many = CustomSession.add(many, e)
        assertEquals(CustomSession.MAX_EXERCISES, many.size)
    }

    @Test
    fun focusFollowsWhatWasChosen() {
        assertEquals(Focus.LOWER, CustomSession.focus(listOf(ex("Goblet_Squat"), ex("Wall_Squat"), library.first { it.slot == Slot.CORE })))
        assertEquals(Focus.UPPER, CustomSession.focus(listOf(ex("Pushups"))))
        assertEquals(Focus.WHOLE, CustomSession.focus(listOf(ex("Pushups"), ex("Goblet_Squat"))))
    }

    @Test
    fun searchMatchesNameMuscleAreaAndKit() {
        assertTrue(CustomSession.search(library, "wall", null, null).any { it.id == "Wall_Squat" })
        val squats = CustomSession.search(library, "squat", null, null)
        assertTrue(squats.size >= 10)
        assertTrue(squats.all { it.name.contains("squat", ignoreCase = true) || it.slot == Slot.SQUAT })
        assertTrue(CustomSession.search(library, "", BodyArea.CORE, null).all { it.slot.area == BodyArea.CORE })
        val home = CustomSession.search(library, "", null, Kit.HOME_DEFAULT)
        assertTrue(home.isNotEmpty())
        assertTrue(home.all { it.availableWith(Kit.HOME_DEFAULT) })
        assertFalse(home.any { Kit.BARBELL in it.needs })
        assertTrue(CustomSession.search(library, "zzzz", null, null).isEmpty())
    }

    @Test
    fun listAndOpenSessionSurviveSaving() {
        val picks = listOf(CustomPick("Goblet_Squat", 4, 12, 0), CustomPick("Wall_Squat", 2, 0, 45))
        assertEquals(picks, CustomSession.decode(CustomSession.encode(picks)))
        assertEquals(emptyList<CustomPick>(), CustomSession.decode("not json"))
        val plan = CustomSession.plan(picks, library, Place.HOME, Kit.HOME_DEFAULT)
        val open = OpenSession(1_000L, plan.request, OpenSessionCodec.items(plan), emptyList(), true)
        val back = OpenSessionCodec.decode(OpenSessionCodec.encode(open))!!
        assertTrue(back.request.custom)
        assertEquals(plan.items, OpenSessionCodec.plan(back, library).items)
    }

    @Test
    fun spokenTargetUsesOneFigure() {
        val plan = CustomSession.plan(listOf(CustomPick("Goblet_Squat", 4, 12, 0)), library, Place.HOME, Kit.HOME_DEFAULT)
        val said = StrengthSpeech.exercise(plan.items.single(), 1, 1)
        assertTrue(said, said.contains("4 sets of 12") && !said.contains("12 to 12"))
    }
}
