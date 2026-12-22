package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StrengthTest {
    /** The library as shipped, read from the app's assets. */
    private val library: List<Exercise> by lazy {
        val file = listOf("src/main/assets/strength/exercises.json", "app/src/main/assets/strength/exercises.json").map { File(it) }.first { it.exists() }
        ExerciseLibrary.decode(file.readText())
    }
    private val photos: File by lazy {
        listOf("src/main/assets/strength/photos", "app/src/main/assets/strength/photos").map { File(it) }.first { it.exists() }
    }

    private fun request(place: Place, minutes: Int, focus: Focus = Focus.WHOLE, kit: Set<Kit>? = null, effort: Effort = Effort.NORMAL, legs: Boolean = false) =
        PlanRequest(place, minutes, focus, kit ?: if (place == Place.GYM) Kit.GYM else Kit.HOME_DEFAULT, effort, legs)

    @Test fun libraryIsCompleteAndEveryPhotoIsBundled() {
        assertTrue("library too small: ${library.size}", library.size >= 120)
        assertEquals(library.size, library.map { it.id }.toSet().size)
        for (e in library) {
            assertEquals("${e.name} photos", 2, e.photos.size)
            assertTrue("${e.name} steps", e.steps.isNotEmpty())
            assertTrue("${e.name} muscles", e.muscles.isNotEmpty())
            for (p in e.photos) assertTrue("missing photo $p", File(photos, p).length() > 1000)
        }
    }

    @Test fun everyMainMovementCanBeDoneAtHomeAndAtTheGym() {
        for (slot in Slot.entries.filter { it.main }) {
            assertTrue("home $slot", StrengthPlanner.choices(slot, request(Place.HOME, 20), library).isNotEmpty())
            assertTrue("gym $slot", StrengthPlanner.choices(slot, request(Place.GYM, 20), library).size >= 3)
        }
    }

    @Test fun homeSessionUsesOnlyTheKitAtHome() {
        for (minutes in StrengthPlanner.MINUTE_CHOICES) {
            val plan = StrengthPlanner.plan(request(Place.HOME, minutes), library)
            for (item in plan.items) assertTrue("${item.exercise.name} needs ${item.exercise.needs}", item.exercise.needs.all { it in Kit.HOME_DEFAULT })
        }
        val bare = StrengthPlanner.plan(request(Place.HOME, 30, kit = setOf(Kit.NONE)), library)
        assertTrue(bare.items.isNotEmpty())
        for (item in bare.items) assertEquals(setOf(Kit.NONE), item.exercise.needs)
    }

    @Test fun sessionFitsTheTimeAndUsesMostOfIt() {
        for (place in Place.entries) for (minutes in StrengthPlanner.MINUTE_CHOICES) for (focus in Focus.entries) {
            val plan = StrengthPlanner.plan(request(place, minutes, focus), library)
            assertTrue("$place $minutes $focus over: ${plan.seconds}", plan.seconds <= minutes * 60)
            // A lower-body session at home has few movements to draw on, so only the others must fill the time.
            if (!(place == Place.HOME && focus == Focus.LOWER)) {
                assertTrue("$place $minutes $focus under: ${plan.seconds}", plan.seconds >= minutes * 60 * 0.75)
            }
            assertEquals(plan.items.size, plan.items.map { it.exercise.id }.toSet().size)
        }
    }

    @Test fun twentyMinuteWholeBodySessionIsBalanced() {
        for (place in Place.entries) {
            val slots = StrengthPlanner.plan(request(place, 20), library).items.map { it.exercise.slot }
            assertTrue("$place legs $slots", slots.any { it.lower })
            assertTrue("$place push $slots", slots.any { it == Slot.PUSH_HORIZONTAL || it == Slot.PUSH_VERTICAL })
            assertTrue("$place pull $slots", slots.any { it == Slot.PULL_VERTICAL || it == Slot.PULL_HORIZONTAL })
            // Breadth before depth: twenty minutes still reaches the hips and the trunk.
            assertTrue("$place hinge $slots", Slot.HINGE in slots)
            assertTrue("$place core $slots", Slot.CORE in slots)
            assertTrue("$place breadth $slots", slots.size >= 5)
        }
    }

    @Test fun focusKeepsToItsHalfOfTheBody() {
        val upper = StrengthPlanner.plan(request(Place.GYM, 30, Focus.UPPER), library)
        assertTrue(upper.items.none { it.exercise.slot.lower })
        val lower = StrengthPlanner.plan(request(Place.GYM, 30, Focus.LOWER), library)
        assertTrue(lower.items.all { it.exercise.slot.lower || it.exercise.slot == Slot.CORE })
    }

    @Test fun lowRecoveryAndRunTomorrowCutTheWork() {
        val normal = StrengthPlanner.plan(request(Place.GYM, 30), library)
        val easy = StrengthPlanner.plan(request(Place.GYM, 30, effort = Effort.EASY), library)
        assertTrue(easy.items.all { it.sets == 2 })
        assertTrue(normal.items.any { it.sets >= 3 })
        val legs = StrengthPlanner.plan(request(Place.GYM, 30, legs = true), library)
        for (item in legs.items.filter { it.exercise.slot.lower }) {
            assertEquals(2, item.sets)
            assertEquals(12, item.repsLow)
        }
        assertEquals(Effort.EASY, Effort.from(20.0))
        assertEquals(Effort.NORMAL, Effort.from(50.0))
        assertEquals(Effort.PUSH, Effort.from(80.0))
        assertEquals(Effort.NORMAL, Effort.from(null))
    }

    @Test fun nextSessionRotatesExercisesAndSwapsWhichMovementLeads() {
        val first = StrengthPlanner.plan(request(Place.GYM, 20), library)
        val done = DoneSession(1_000L, 2_000L, Place.GYM, Focus.WHOLE, 20, first.items.map { DoneSet(it.exercise.id, 20.0, 10) })
        val second = StrengthPlanner.plan(request(Place.GYM, 20), library, listOf(done))
        val repeated = second.items.count { s -> first.items.any { it.exercise.id == s.exercise.id } }
        assertEquals("exercises repeated straight away", 0, repeated)
        assertNotEquals(first.items.first().exercise.slot, second.items.first().exercise.slot)
    }

    @Test fun excludedExerciseIsNeverGiven() {
        val first = StrengthPlanner.plan(request(Place.HOME, 20), library)
        val banned = first.items.first().exercise.id
        val again = StrengthPlanner.plan(request(Place.HOME, 20).copy(excluded = setOf(banned)), library)
        assertTrue(again.items.none { it.exercise.id == banned })
    }

    @Test fun suggestedFocusAlternatesWithinADayAndAHalf() {
        val hour = 3_600_000L
        fun session(focus: Focus) = DoneSession(0L, hour, Place.GYM, focus, 20, emptyList())
        assertEquals(Focus.WHOLE, StrengthPlanner.suggestedFocus(emptyList(), 0L))
        assertEquals(Focus.LOWER, StrengthPlanner.suggestedFocus(listOf(session(Focus.UPPER)), 20 * hour))
        assertEquals(Focus.UPPER, StrengthPlanner.suggestedFocus(listOf(session(Focus.LOWER)), 20 * hour))
        assertEquals(Focus.WHOLE, StrengthPlanner.suggestedFocus(listOf(session(Focus.UPPER)), 40 * hour))
    }

    private fun item(name: String): PlannedExercise {
        val e = library.first { it.name == name }
        return PlannedExercise(e, 3, 8, 12, if (e.timed) 35 else 0, 75)
    }

    private fun session(at: Long, id: String, weight: Double?, vararg reps: Int) =
        DoneSession(at, at + 1, Place.GYM, Focus.WHOLE, 20, reps.map { DoneSet(id, weight, it) })

    @Test fun weightGoesUpOnlyAfterTwoSessionsAtTheTopOfTheRange() {
        val squat = item("Barbell Squat")
        val id = squat.exercise.id
        assertNull(Progression.suggest(squat, emptyList()).weightKg)
        val once = listOf(session(1, id, 60.0, 12, 12, 12))
        assertEquals(60.0, Progression.suggest(squat, once).weightKg!!, 0.0)
        val twice = once + session(2, id, 60.0, 12, 12, 12)
        assertEquals(62.5, Progression.suggest(squat, twice).weightKg!!, 0.0)
        val shortSet = once + session(2, id, 60.0, 12, 12, 11)
        assertEquals(60.0, Progression.suggest(squat, shortSet).weightKg!!, 0.0)
        // A session at a lighter weight does not count towards moving up from the heavier one.
        val mixed = listOf(session(1, id, 55.0, 12, 12, 12), session(2, id, 60.0, 12, 12, 12))
        assertEquals(60.0, Progression.suggest(squat, mixed).weightKg!!, 0.0)
        assertEquals("Last time: 60 kg × 12, 12, 11", Progression.suggest(squat, shortSet).lastLine)
    }

    @Test fun bodyweightAndHoldsProgressByRepsAndSeconds() {
        val pushups = item("Pushups")
        assertTrue(pushups.exercise.bodyweight)
        val s = Progression.suggest(pushups, listOf(session(1, pushups.exercise.id, null, 14, 12, 11)))
        assertNull(s.weightKg)
        assertEquals(15, s.reps)
        val plank = item("Plank")
        assertEquals(45, Progression.suggest(plank, listOf(session(1, plank.exercise.id, null, 40, 35))).reps)
        assertFalse(item("Goblet Squat").exercise.bodyweight)
    }

    @Test fun restEndsByHeartRateWithinItsBounds() {
        // Peak 130 over a resting 50: the next set is called at 98 or below.
        assertEquals(98, RestRule.target(130, 50))
        assertNull(RestRule.target(60, 50))
        assertNull(RestRule.target(null, 50))
        assertFalse("never before half the rest", RestRule.ready(30, 75, 90, 130, 50, true))
        assertTrue(RestRule.ready(40, 75, 98, 130, 50, true))
        assertFalse(RestRule.ready(80, 75, 110, 130, 50, true))
        assertTrue("never beyond one and a half times", RestRule.ready(113, 75, 120, 130, 50, true))
        // Switched off, or with no strap reading, it is the clock alone.
        assertFalse(RestRule.ready(60, 75, 80, 130, 50, false))
        assertTrue(RestRule.ready(75, 75, 120, 130, 50, false))
        assertTrue(RestRule.ready(75, 75, null, null, 50, true))
        assertFalse(RestRule.ready(74, 75, null, 130, 50, true))
    }

    @Test fun weekTallyCountsSetsPerAreaAndNamesWhatWasMissed() {
        val day = StrengthWeek.DAY_MS
        val push = library.first { it.name == "Pushups" }.id
        val squat = library.first { it.name == "Barbell Squat" }.id
        val history = listOf(
            DoneSession(10 * day, 10 * day + 1_200_000L, Place.HOME, Focus.WHOLE, 20, listOf(DoneSet(push, null, 10), DoneSet(push, null, 9), DoneSet(squat, 60.0, 8))),
            DoneSession(1 * day, 1 * day + 1, Place.HOME, Focus.WHOLE, 20, listOf(DoneSet(push, null, 10))),
        )
        val tally = StrengthWeek.tally(history, library, 12 * day)
        assertEquals(1, tally.sessions)
        assertEquals(20, tally.minutes)
        assertEquals(2, tally.setsByArea[BodyArea.CHEST])
        assertEquals(1, tally.setsByArea[BodyArea.LEGS])
        assertEquals(listOf(BodyArea.BACK, BodyArea.SHOULDERS, BodyArea.ARMS, BodyArea.CORE), tally.missing)
        assertTrue(StrengthWeek.tally(emptyList(), library, 0L).missing.isEmpty())
        val gains = StrengthWeek.gains(listOf(session(1, squat, 60.0, 8), session(2, squat, 62.5, 8)), library)
        assertEquals(2.5, gains.single().second, 0.0)
    }

    @Test fun historyAndOpenSessionSurviveStorage() {
        val sessions = listOf(DoneSession(5L, 9L, Place.HOME, Focus.UPPER, 30, listOf(DoneSet("a", 12.5, 10), DoneSet("b", null, 40))))
        assertEquals(sessions, StrengthCodec.decode(StrengthCodec.encode(sessions)))
        assertTrue(StrengthCodec.decode("not json").isEmpty())
        val plan = StrengthPlanner.plan(request(Place.HOME, 20, legs = true), library)
        val open = OpenSession(77L, plan.request, OpenSessionCodec.items(plan), listOf(DoneSet(plan.items[0].exercise.id, 8.0, 11)), true)
        val back = OpenSessionCodec.decode(OpenSessionCodec.encode(open))
        assertNotNull(back)
        assertEquals(open, back)
        assertEquals(plan.items, OpenSessionCodec.plan(back!!, library).items)
        assertNull(OpenSessionCodec.decode("{"))
    }

    @Test fun spokenLinesReadNaturally() {
        val row = library.first { it.name == "One-Arm Dumbbell Row" }
        assertEquals(
            "Exercise 2 of 5. One-Arm Dumbbell Row. 3 sets of 8 to 12, each side.",
            StrengthSpeech.exercise(PlannedExercise(row, 3, 8, 12, 0, 75), 2, 5),
        )
        assertEquals("Go. Last set.", StrengthSpeech.go(3, 3))
        assertEquals("Go. Set 2 of 3.", StrengthSpeech.go(2, 3))
    }
}
