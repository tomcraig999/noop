package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** One exercise the user chose for a session of their own, with the sets and repetitions they set. */
data class CustomPick(
    val exerciseId: String,
    val sets: Int,
    /** Repetitions per set; ignored for an exercise held for time. */
    val reps: Int,
    /** Seconds per hold, for an exercise held for time; 0 otherwise. */
    val holdSeconds: Int,
)

/**
 * A session the user lays out themselves: which exercises, in what order, and how many sets and
 * repetitions of each. Pure, so the list they build and the session they are walked through are
 * produced by the same tested code.
 */
object CustomSession {
    const val MIN_SETS = 1
    const val MAX_SETS = 8
    const val MIN_REPS = 1
    const val MAX_REPS = 50
    const val MIN_HOLD = 10
    const val MAX_HOLD = 180
    const val HOLD_STEP = 5
    const val MAX_EXERCISES = 20

    /** A sensible starting point for an exercise just added; the user changes it from there. */
    fun defaultPick(exercise: Exercise): CustomPick = when {
        exercise.timed -> CustomPick(exercise.id, 3, 0, 30)
        Kit.PULLUP_BAR in exercise.needs && exercise.slot.main -> CustomPick(exercise.id, 3, 6, 0)
        exercise.bodyweight && exercise.slot.lower -> CustomPick(exercise.id, 3, 15, 0)
        else -> CustomPick(exercise.id, 3, 10, 0)
    }

    fun withSets(pick: CustomPick, sets: Int): CustomPick = pick.copy(sets = sets.coerceIn(MIN_SETS, MAX_SETS))

    fun withReps(pick: CustomPick, reps: Int): CustomPick = pick.copy(reps = reps.coerceIn(MIN_REPS, MAX_REPS))

    fun withHold(pick: CustomPick, seconds: Int): CustomPick = pick.copy(holdSeconds = seconds.coerceIn(MIN_HOLD, MAX_HOLD))

    /** Adds an exercise at the end; an exercise already chosen, or one past the limit, changes nothing. */
    fun add(picks: List<CustomPick>, exercise: Exercise): List<CustomPick> =
        if (picks.size >= MAX_EXERCISES || picks.any { it.exerciseId == exercise.id }) picks else picks + defaultPick(exercise)

    fun remove(picks: List<CustomPick>, exerciseId: String): List<CustomPick> = picks.filter { it.exerciseId != exerciseId }

    /** Moves one exercise up (-1) or down (+1) the running order; a move off either end changes nothing. */
    fun move(picks: List<CustomPick>, exerciseId: String, by: Int): List<CustomPick> {
        val from = picks.indexOfFirst { it.exerciseId == exerciseId }
        val to = from + by
        if (from < 0 || to !in picks.indices) return picks
        val out = picks.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    fun replace(picks: List<CustomPick>, changed: CustomPick): List<CustomPick> =
        picks.map { if (it.exerciseId == changed.exerciseId) changed else it }

    /** Upper, lower or whole body, from what was actually chosen. */
    fun focus(exercises: List<Exercise>): Focus {
        // Core work belongs to neither half, so it does not tip a leg session into "whole body".
        val counted = exercises.filter { it.slot != Slot.CORE }
        return when {
            counted.isEmpty() -> Focus.WHOLE
            counted.all { it.slot.lower } -> Focus.LOWER
            counted.none { it.slot.lower } -> Focus.UPPER
            else -> Focus.WHOLE
        }
    }

    /**
     * The session for the chosen exercises, in the order chosen. Picks whose exercise is no longer in
     * the library are dropped. Repetitions are a single figure, so the low and high ends are the same.
     */
    fun plan(picks: List<CustomPick>, library: List<Exercise>, place: Place, kit: Set<Kit>, effort: Effort = Effort.NORMAL): SessionPlan {
        val byId = library.associateBy { it.id }
        val items = picks.mapNotNull { pick ->
            val exercise = byId[pick.exerciseId] ?: return@mapNotNull null
            val sets = pick.sets.coerceIn(MIN_SETS, MAX_SETS)
            if (exercise.timed) {
                PlannedExercise(exercise, sets, 0, 0, pick.holdSeconds.coerceIn(MIN_HOLD, MAX_HOLD), StrengthPlanner.rest(exercise.slot, REST_AS_MINUTES))
            } else {
                val reps = pick.reps.coerceIn(MIN_REPS, MAX_REPS)
                PlannedExercise(exercise, sets, reps, reps, 0, StrengthPlanner.rest(exercise.slot, REST_AS_MINUTES))
            }
        }
        val work = items.sumOf { StrengthPlanner.seconds(it, place) }
        // The length is not chosen for a session like this; it is worked out from what is in it.
        val first = ((work + StrengthPlanner.warmUpSeconds(20)) / 60.0).roundToInt().coerceAtLeast(1)
        val minutes = ((work + StrengthPlanner.warmUpSeconds(first)) / 60.0).roundToInt().coerceAtLeast(1)
        val request = PlanRequest(place, minutes, focus(items.map { it.exercise }), kit, effort, custom = true)
        return SessionPlan(request, StrengthPlanner.warmUpSeconds(first), items)
    }

    /**
     * Exercises to offer in the picker: those matching every word typed (in the name or a muscle),
     * in the body area chosen, that can be done with the kit given. Best-known first within a movement.
     */
    fun search(library: List<Exercise>, query: String, area: BodyArea?, kit: Set<Kit>?): List<Exercise> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return library.filter { e ->
            (area == null || e.slot.area == area) &&
                (kit == null || e.availableWith(kit)) &&
                words.all { w -> e.name.lowercase().contains(w) || e.muscles.any { it.lowercase().contains(w) } || e.slot.label.lowercase().contains(w) }
        }.sortedWith(compareBy<Exercise> { it.slot.ordinal }.thenBy { it.rank }.thenBy { it.name })
    }

    fun encode(picks: List<CustomPick>): String {
        val array = JSONArray()
        for (p in picks) array.put(JSONObject().put("e", p.exerciseId).put("s", p.sets).put("r", p.reps).put("h", p.holdSeconds))
        return array.toString()
    }

    fun decode(raw: String?): List<CustomPick> = try {
        if (raw == null) emptyList() else {
            val array = JSONArray(raw)
            (0 until array.length()).map {
                val o = array.getJSONObject(it)
                CustomPick(o.getString("e"), o.getInt("s"), o.optInt("r", 0), o.optInt("h", 0))
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** Rests are those of a 30-minute session: long enough to repeat a hard set. */
    private const val REST_AS_MINUTES = 30
}
