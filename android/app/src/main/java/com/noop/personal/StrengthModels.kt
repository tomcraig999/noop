package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Strength trainer: the exercise library and the rules that turn "20 minutes at home" into a session.
 * Everything here is plain arithmetic over fixed rules, with no Android types, so it is unit-tested.
 * The plan is a starting point built from general strength-training practice; it is not a substitute
 * for a trainer watching the lifts.
 */

/** A piece of equipment an exercise cannot be done without. */
enum class Kit(val label: String) {
    NONE("No equipment"),
    DUMBBELL("Dumbbells"),
    KETTLEBELL("Kettlebell"),
    PULLUP_BAR("Pull-up bar"),
    BENCH("Bench"),
    BARBELL("Barbell"),
    CABLE("Cables"),
    MACHINE("Machines"),
    DIP_BARS("Dip bars"),
    ;

    companion object {
        fun fromKey(key: String): Kit? = entries.firstOrNull { it.name == key }

        /** Everything a commercial gym is assumed to have. */
        val GYM: Set<Kit> = entries.toSet()

        /** What a home session may be set to use. [NONE] is always available. */
        val HOME_CHOICES: List<Kit> = listOf(DUMBBELL, KETTLEBELL, PULLUP_BAR, BENCH)
        val HOME_DEFAULT: Set<Kit> = setOf(NONE, DUMBBELL, KETTLEBELL, PULLUP_BAR)
    }
}

/** The part of the body a movement is counted under in the weekly tally. */
enum class BodyArea(val label: String) {
    CHEST("Chest"), BACK("Back"), SHOULDERS("Shoulders"), ARMS("Arms"), LEGS("Legs"), CORE("Core")
}

/**
 * A kind of movement. A balanced session takes one exercise from each of the main ones before it adds
 * any of the smaller, single-joint ones.
 */
enum class Slot(val label: String, val area: BodyArea, val main: Boolean, val lower: Boolean) {
    SQUAT("Squat", BodyArea.LEGS, true, true),
    LUNGE("Lunge", BodyArea.LEGS, true, true),
    HINGE("Hip hinge", BodyArea.LEGS, true, true),
    PUSH_HORIZONTAL("Push", BodyArea.CHEST, true, false),
    PUSH_VERTICAL("Overhead press", BodyArea.SHOULDERS, true, false),
    PULL_VERTICAL("Pull down", BodyArea.BACK, true, false),
    PULL_HORIZONTAL("Row", BodyArea.BACK, true, false),
    CORE("Core", BodyArea.CORE, false, false),
    CHEST_FLY("Chest fly", BodyArea.CHEST, false, false),
    SHOULDER_RAISE("Shoulder raise", BodyArea.SHOULDERS, false, false),
    BICEPS("Biceps", BodyArea.ARMS, false, false),
    TRICEPS("Triceps", BodyArea.ARMS, false, false),
    QUAD_ISOLATION("Leg extension", BodyArea.LEGS, false, true),
    HAMSTRING_ISOLATION("Leg curl", BodyArea.LEGS, false, true),
    CALVES("Calves", BodyArea.LEGS, false, true),
    ;

    companion object {
        fun fromKey(key: String): Slot? = entries.firstOrNull { it.name == key }
    }
}

data class Exercise(
    val id: String,
    val name: String,
    val slot: Slot,
    val needs: Set<Kit>,
    /** Position within its movement and equipment group; 0 is the staple. */
    val rank: Int,
    val oneSided: Boolean,
    val muscles: List<String>,
    val alsoWorks: List<String>,
    val steps: List<String>,
    val photos: List<String>,
) {
    /** True when the only load is the body, so progress is counted in repetitions, not weight. */
    val bodyweight: Boolean get() = needs.all { it == Kit.NONE || it == Kit.PULLUP_BAR || it == Kit.BENCH || it == Kit.DIP_BARS }

    /** Held for time, not counted in repetitions. */
    val timed: Boolean get() = name == "Plank" || name == "Side Bridge" || name == "Wall Squat"

    fun availableWith(kit: Set<Kit>): Boolean = needs.all { it == Kit.NONE || it in kit }
}

object ExerciseLibrary {
    /** Reads the bundled library. Entries with an unknown movement or kit are skipped, not guessed. */
    fun decode(raw: String): List<Exercise> = try {
        val array = JSONObject(raw).getJSONArray("exercises")
        (0 until array.length()).mapNotNull { i ->
            val o = array.getJSONObject(i)
            val slot = Slot.fromKey(o.getString("slot")) ?: return@mapNotNull null
            val needs = strings(o.getJSONArray("needs")).map { Kit.fromKey(it) ?: return@mapNotNull null }.toSet()
            Exercise(
                id = o.getString("id"),
                name = o.getString("name"),
                slot = slot,
                needs = needs,
                rank = o.optInt("rank", 0),
                oneSided = o.optBoolean("oneSided", false),
                muscles = strings(o.optJSONArray("muscles")),
                alsoWorks = strings(o.optJSONArray("alsoWorks")),
                steps = strings(o.optJSONArray("steps")),
                photos = strings(o.optJSONArray("photos")),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }
}

enum class Place(val label: String) { GYM("Gym"), HOME("Home") }

enum class Focus(val label: String) { WHOLE("Whole body"), UPPER("Upper body"), LOWER("Lower body") }

/** How hard today's session is pitched, from the morning's Recovery. */
enum class Effort(val label: String) {
    EASY("Easy day"), NORMAL("Normal"), PUSH("Good day to push");

    companion object {
        const val LOW_RECOVERY = 34.0
        const val HIGH_RECOVERY = 67.0

        fun from(recovery: Double?): Effort = when {
            recovery == null -> NORMAL
            recovery < LOW_RECOVERY -> EASY
            recovery >= HIGH_RECOVERY -> PUSH
            else -> NORMAL
        }
    }
}

data class PlanRequest(
    val place: Place,
    val minutes: Int,
    val focus: Focus,
    val kit: Set<Kit>,
    val effort: Effort = Effort.NORMAL,
    /** Lower-body work is kept light so the legs are fresh for a run the next day. */
    val easyOnLegs: Boolean = false,
    val excluded: Set<String> = emptySet(),
    /** True when the user chose the exercises, sets and repetitions themselves. */
    val custom: Boolean = false,
)

data class PlannedExercise(
    val exercise: Exercise,
    val sets: Int,
    val repsLow: Int,
    val repsHigh: Int,
    /** Seconds to hold, for exercises held for time; 0 otherwise. */
    val holdSeconds: Int,
    val restSeconds: Int,
) {
    val target: String
        get() = when {
            holdSeconds > 0 -> "$sets × ${holdSeconds}s hold"
            exercise.oneSided -> "$sets × $reps each side"
            else -> "$sets × $reps"
        }

    /** The repetitions asked for: a range, or one figure when the user set it themselves. */
    val reps: String get() = if (repsLow == repsHigh) "$repsLow" else "$repsLow–$repsHigh"
}

data class SessionPlan(
    val request: PlanRequest,
    val warmUpSeconds: Int,
    val items: List<PlannedExercise>,
) {
    val seconds: Int get() = warmUpSeconds + items.sumOf { StrengthPlanner.seconds(it, request.place) }
    val sets: Int get() = items.sumOf { it.sets }
}

/** One set as it was done. [weightKg] is null for bodyweight work; [reps] is seconds for a hold. */
data class DoneSet(val exerciseId: String, val weightKg: Double?, val reps: Int)

data class DoneSession(
    val startMs: Long,
    val endMs: Long,
    val place: Place,
    val focus: Focus,
    val minutes: Int,
    val sets: List<DoneSet>,
)

object StrengthPlanner {
    const val MIN_MINUTES = 10
    val MINUTE_CHOICES = listOf(10, 20, 30, 45)

    /** Seconds one set takes under the bar, before its rest. */
    const val SET_SECONDS = 40
    const val ONE_SIDED_SET_SECONDS = 70
    /** Seconds allowed for walking to, and setting up, each exercise. */
    const val SETUP_SECONDS_HOME = 30
    const val SETUP_SECONDS_GYM = 50
    const val MAX_SETS = 4
    /** How many of the best-ranked choices are rotated through for a movement. */
    const val ROTATION = 3

    private val WHOLE_ORDER = listOf(
        Slot.SQUAT, Slot.PUSH_HORIZONTAL, Slot.PULL_VERTICAL, Slot.HINGE, Slot.CORE, Slot.PUSH_VERTICAL, Slot.PULL_HORIZONTAL,
        Slot.LUNGE, Slot.BICEPS, Slot.TRICEPS, Slot.SHOULDER_RAISE, Slot.CALVES, Slot.CHEST_FLY,
    )
    private val UPPER_ORDER = listOf(
        Slot.PUSH_HORIZONTAL, Slot.PULL_VERTICAL, Slot.PUSH_VERTICAL, Slot.PULL_HORIZONTAL, Slot.CORE,
        Slot.BICEPS, Slot.TRICEPS, Slot.SHOULDER_RAISE, Slot.CHEST_FLY,
    )
    private val LOWER_ORDER = listOf(
        Slot.SQUAT, Slot.HINGE, Slot.LUNGE, Slot.CORE, Slot.HAMSTRING_ISOLATION, Slot.QUAD_ISOLATION, Slot.CALVES,
    )

    /** Pairs of movements that take turns leading, so neither is always done first and freshest. */
    private val TURNS = listOf(Slot.SQUAT to Slot.LUNGE, Slot.PULL_VERTICAL to Slot.PULL_HORIZONTAL, Slot.PUSH_HORIZONTAL to Slot.PUSH_VERTICAL)

    fun warmUpSeconds(minutes: Int): Int = if (minutes <= 10) 60 else if (minutes <= 20) 120 else 180

    fun seconds(item: PlannedExercise, place: Place): Int {
        val work = when {
            item.holdSeconds > 0 -> item.holdSeconds * (if (item.exercise.oneSided) 2 else 1)
            item.exercise.oneSided -> ONE_SIDED_SET_SECONDS
            else -> SET_SECONDS
        }
        // No rest is taken after the last set of an exercise: the walk to the next one is the rest.
        return item.sets * work + (item.sets - 1) * item.restSeconds + if (place == Place.GYM) SETUP_SECONDS_GYM else SETUP_SECONDS_HOME
    }

    fun rest(slot: Slot, minutes: Int): Int = when {
        minutes <= 10 -> if (slot.main) 45 else 30
        minutes <= 20 -> if (slot.main) 60 else 40
        slot.main -> 75
        else -> 45
    }

    /** How many movements a session of this length starts from, before any is given a third set. */
    fun breadth(minutes: Int): Int = when {
        minutes <= 10 -> 3
        minutes <= 20 -> 5
        minutes <= 30 -> 6
        else -> 8
    }

    /**
     * Builds a session that fits [PlanRequest.minutes]. Movements are taken in a balanced order until the
     * time is used; spare time then goes to an extra set on the main lifts. [history] (oldest first or
     * newest first, either way) steers which exercise is picked for a movement, so sessions rotate.
     */
    fun plan(request: PlanRequest, library: List<Exercise>, history: List<DoneSession> = emptyList()): SessionPlan {
        val byId = library.associateBy { it.id }
        val lastUsed = HashMap<String, Long>()
        val slotLast = HashMap<Slot, Long>()
        for (session in history) for (set in session.sets) {
            lastUsed[set.exerciseId] = max(lastUsed[set.exerciseId] ?: 0L, session.startMs)
            byId[set.exerciseId]?.let { slotLast[it.slot] = max(slotLast[it.slot] ?: 0L, session.startMs) }
        }

        var order = when (request.focus) {
            Focus.WHOLE -> WHOLE_ORDER
            Focus.UPPER -> UPPER_ORDER
            Focus.LOWER -> LOWER_ORDER
        }
        for ((a, b) in TURNS) {
            // Whichever of the pair was trained longer ago goes first this time.
            val ia = order.indexOf(a)
            val ib = order.indexOf(b)
            if (ia < 0 || ib < 0) continue
            val first = if ((slotLast[a] ?: 0L) <= (slotLast[b] ?: 0L)) a else b
            val second = if (first == a) b else a
            order = order.toMutableList().also { it[minOf(ia, ib)] = first; it[maxOf(ia, ib)] = second }
        }

        val budget = request.minutes.coerceAtLeast(MIN_MINUTES) * 60
        val warmUp = warmUpSeconds(request.minutes)
        val items = ArrayList<PlannedExercise>()
        var used = warmUp

        // Breadth first: two sets of each movement, so a short session still covers the whole body.
        fun add(slot: Slot): Boolean {
            val exercise = pick(slot, request, library, lastUsed) ?: return false
            val light = request.easyOnLegs && slot.lower
            val range = reps(exercise, light)
            val item = PlannedExercise(
                exercise = exercise,
                sets = 2,
                repsLow = range.first,
                repsHigh = range.second,
                holdSeconds = if (exercise.timed) (if (request.effort == Effort.EASY) 25 else 35) else 0,
                restSeconds = rest(slot, request.minutes),
            )
            val cost = seconds(item, request.place)
            if (used + cost > budget) return false
            items.add(item)
            used += cost
            return true
        }
        // Then depth: one more set at a time, main lifts before the smaller ones, while it still fits.
        fun grow(limit: Int, mainOnly: Boolean) {
            if (request.effort == Effort.EASY) return
            for (i in items.indices) {
                val item = items[i]
                if (item.sets >= limit || (mainOnly && !item.exercise.slot.main)) continue
                if (request.easyOnLegs && item.exercise.slot.lower) continue
                val bigger = item.copy(sets = item.sets + 1)
                val extra = seconds(bigger, request.place) - seconds(item, request.place)
                if (used + extra <= budget) {
                    items[i] = bigger
                    used += extra
                }
            }
        }

        val core = order.take(breadth(request.minutes))
        for (slot in core) add(slot)
        grow(3, mainOnly = true)
        grow(3, mainOnly = false)
        for (slot in order.drop(core.size)) add(slot)
        grow(3, mainOnly = true)
        grow(MAX_SETS, mainOnly = true)
        return SessionPlan(request, warmUp, items)
    }

    private fun reps(exercise: Exercise, light: Boolean): Pair<Int, Int> = when {
        exercise.timed -> 0 to 0
        // Hanging from a bar, most people run out well before twelve.
        Kit.PULLUP_BAR in exercise.needs && exercise.slot.main -> 5 to 10
        // With no load on the legs, the work comes from more repetitions.
        exercise.bodyweight && exercise.slot.lower -> 15 to 20
        light -> 12 to 15
        exercise.slot == Slot.CORE || exercise.slot == Slot.CALVES -> 12 to 15
        exercise.slot.main -> 8 to 12
        else -> 10 to 15
    }

    /**
     * The exercise for [slot]: among the [ROTATION] best-ranked that the kit allows, the one used longest
     * ago. Ties fall to the better rank, so a first session gets the staples.
     */
    fun pick(slot: Slot, request: PlanRequest, library: List<Exercise>, lastUsed: Map<String, Long>): Exercise? {
        val all = choices(slot, request, library)
        // Where the legs can be loaded, the unloaded versions are left for the swap list.
        val loaded = all.filterNot { it.bodyweight }
        val pool = (if (slot.lower && loaded.size >= 2) loaded else all).take(ROTATION)
        return pool.withIndex().minWithOrNull(compareBy({ lastUsed[it.value.id] ?: 0L }, { it.index }))?.value
    }

    /** Every exercise that could fill [slot] with the kit to hand, best first. */
    fun choices(slot: Slot, request: PlanRequest, library: List<Exercise>): List<Exercise> =
        library.filter { it.slot == slot && it.id !in request.excluded && it.availableWith(request.kit) }
            .sortedWith(compareBy({ it.rank }, { homeOrder(it, request.place) }, { it.name }))

    // At the gym the bigger equipment leads; at home, whatever needs the least.
    private fun homeOrder(exercise: Exercise, place: Place): Int {
        val weight = exercise.needs.maxOf { kit ->
            when (kit) {
                Kit.NONE -> 0
                Kit.PULLUP_BAR, Kit.DIP_BARS -> 1
                Kit.DUMBBELL, Kit.KETTLEBELL, Kit.BENCH -> 2
                Kit.CABLE, Kit.MACHINE -> 3
                Kit.BARBELL -> 4
            }
        }
        // Core work needs no load to be hard, so the floor exercises lead wherever the session is.
        if (exercise.slot == Slot.CORE) return weight
        return if (place == Place.GYM) -weight else if (weight == 2) -1 else weight
    }

    /** The focus to offer first: the half of the body not trained in the last day and a half. */
    fun suggestedFocus(history: List<DoneSession>, nowMs: Long): Focus {
        val last = history.maxByOrNull { it.startMs } ?: return Focus.WHOLE
        if (nowMs - last.startMs > 36L * 3_600_000L) return Focus.WHOLE
        return when (last.focus) {
            Focus.UPPER -> Focus.LOWER
            Focus.LOWER -> Focus.UPPER
            Focus.WHOLE -> Focus.WHOLE
        }
    }

    fun warmUp(focus: Focus): List<String> = when (focus) {
        Focus.UPPER -> listOf("Arm circles, forwards and back", "Shoulder rolls", "Slow push-ups on your knees")
        Focus.LOWER -> listOf("Leg swings, each side", "Slow bodyweight squats", "Hip hinges with hands on hips")
        Focus.WHOLE -> listOf("Arm circles, forwards and back", "Slow bodyweight squats", "Hip hinges with hands on hips")
    }
}

/** What to aim for on an exercise today, from what was done on it before. */
data class Suggestion(val weightKg: Double?, val reps: Int?, val lastLine: String?, val advice: String?)

object Progression {
    /** Sessions in a row at the top of the range before a heavier weight is suggested. */
    const val SESSIONS_TO_PROGRESS = 2

    /** The sets logged for [exerciseId], grouped by session, newest first. */
    fun past(exerciseId: String, history: List<DoneSession>): List<List<DoneSet>> =
        history.sortedByDescending { it.startMs }.map { s -> s.sets.filter { it.exerciseId == exerciseId } }.filter { it.isNotEmpty() }

    fun step(exercise: Exercise): Double = when {
        Kit.BARBELL in exercise.needs -> 2.5
        Kit.MACHINE in exercise.needs || Kit.CABLE in exercise.needs -> 5.0
        else -> 2.0
    }

    fun suggest(item: PlannedExercise, history: List<DoneSession>): Suggestion {
        val past = past(item.exercise.id, history)
        val last = past.firstOrNull() ?: return Suggestion(null, null, null, firstTime(item))
        val lastWeight = last.mapNotNull { it.weightKg }.maxOrNull()
        val unit = if (item.holdSeconds > 0) "s" else ""
        val lastLine = buildString {
            append("Last time: ")
            if (lastWeight != null) append("${kg(lastWeight)} kg × ")
            append(last.joinToString(", ") { "${it.reps}$unit" })
        }
        if (item.holdSeconds > 0) {
            val best = last.maxOf { it.reps }
            return Suggestion(null, best + 5, lastLine, "Aim to hold ${best + 5} seconds.")
        }
        if (item.exercise.bodyweight || lastWeight == null) {
            val best = last.maxOf { it.reps }
            return Suggestion(null, best + 1, lastLine, "Aim for ${best + 1} on your first set.")
        }
        // Topped out: every set of the last sessions reached the top of the range at this weight or more.
        val toppedOut = past.take(SESSIONS_TO_PROGRESS).let { recent ->
            recent.size == SESSIONS_TO_PROGRESS && recent.all { sets ->
                sets.all { it.reps >= item.repsHigh && (it.weightKg ?: 0.0) >= lastWeight }
            }
        }
        return if (toppedOut) {
            val next = lastWeight + step(item.exercise)
            Suggestion(next, item.repsLow, lastLine, "You reached ${item.repsHigh} on every set twice running. Try ${kg(next)} kg, or the next size up.")
        } else {
            Suggestion(lastWeight, null, lastLine, "Stay at ${kg(lastWeight)} kg and add reps until every set reaches ${item.repsHigh}.")
        }
    }

    private fun firstTime(item: PlannedExercise): String = when {
        item.holdSeconds > 0 -> "First time: hold a straight line and stop when your form goes."
        item.exercise.bodyweight -> "First time: stop each set with two repetitions still in hand."
        else -> "First time: pick a weight you could lift ${item.repsHigh + 3} times, and stop at ${item.repsHigh}."
    }

    fun kg(value: Double): String = if (value == value.roundToInt().toDouble()) value.roundToInt().toString() else String.format(java.util.Locale.US, "%.1f", value)
}

/**
 * When the rest between sets is over. With a heart rate from the strap, the rest ends once the pulse has
 * come most of the way back down, but never before half the planned rest nor after one and a half times
 * it. Without one it is the planned rest on the clock. This is a timing cue, not a measurement.
 */
object RestRule {
    /** Share of the rise above resting that must be shed before the next set. */
    const val RECOVERED_SHARE = 0.4
    const val MIN_SHARE = 0.5
    const val MAX_SHARE = 1.5
    /** A rise smaller than this is too slight to time a rest by. */
    const val MIN_RISE_BPM = 15

    fun minimum(planned: Int): Int = (planned * MIN_SHARE).roundToInt()
    fun maximum(planned: Int): Int = (planned * MAX_SHARE).roundToInt()

    /** The heart rate at or below which the rest is over, or null when the clock must be used. */
    fun target(peakBpm: Int?, restingBpm: Int?): Int? {
        if (peakBpm == null || restingBpm == null || peakBpm - restingBpm < MIN_RISE_BPM) return null
        return (peakBpm - RECOVERED_SHARE * (peakBpm - restingBpm)).roundToInt()
    }

    fun ready(elapsed: Int, planned: Int, bpm: Int?, peakBpm: Int?, restingBpm: Int?, byHeartRate: Boolean): Boolean {
        val target = if (byHeartRate && bpm != null) target(peakBpm, restingBpm) else null
        if (target == null || bpm == null) return elapsed >= planned
        if (elapsed >= maximum(planned)) return true
        return elapsed >= minimum(planned) && bpm <= target
    }
}

data class WeekTally(val sessions: Int, val minutes: Int, val setsByArea: Map<BodyArea, Int>, val missing: List<BodyArea>)

object StrengthWeek {
    const val DAY_MS = 86_400_000L

    /** Sets per body area over the seven days up to [nowMs], and the areas not trained at all. */
    fun tally(history: List<DoneSession>, library: List<Exercise>, nowMs: Long): WeekTally {
        val byId = library.associateBy { it.id }
        val recent = history.filter { it.startMs > nowMs - 7 * DAY_MS && it.startMs <= nowMs }
        val sets = LinkedHashMap<BodyArea, Int>()
        for (area in BodyArea.entries) sets[area] = 0
        for (session in recent) for (set in session.sets) {
            val area = byId[set.exerciseId]?.slot?.area ?: continue
            sets[area] = (sets[area] ?: 0) + 1
        }
        val minutes = recent.sumOf { ((it.endMs - it.startMs) / 60_000L).toInt().coerceAtLeast(0) }
        return WeekTally(recent.size, minutes, sets, if (recent.isEmpty()) emptyList() else sets.filterValues { it == 0 }.keys.toList())
    }

    /** Exercises whose best weight in the newest session beat the session before, and by how much. */
    fun gains(history: List<DoneSession>, library: List<Exercise>): List<Pair<Exercise, Double>> =
        library.mapNotNull { exercise ->
            val past = Progression.past(exercise.id, history)
            if (past.size < 2) return@mapNotNull null
            val now = past[0].mapNotNull { it.weightKg }.maxOrNull() ?: return@mapNotNull null
            val before = past[1].mapNotNull { it.weightKg }.maxOrNull() ?: return@mapNotNull null
            if (now > before) exercise to (now - before) else null
        }
}

object StrengthCodec {
    fun encode(sessions: List<DoneSession>): String {
        val array = JSONArray()
        for (s in sessions) array.put(session(s))
        return array.toString()
    }

    fun session(s: DoneSession): JSONObject {
        val sets = JSONArray()
        for (set in s.sets) {
            val o = JSONObject().put("e", set.exerciseId).put("r", set.reps)
            set.weightKg?.let { o.put("w", it) }
            sets.put(o)
        }
        return JSONObject().put("start", s.startMs).put("end", s.endMs).put("place", s.place.name)
            .put("focus", s.focus.name).put("min", s.minutes).put("sets", sets)
    }

    fun decode(raw: String?): List<DoneSession> = try {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).mapNotNull { runCatching { session(array.getJSONObject(it)) }.getOrNull() }
    } catch (_: Exception) {
        emptyList()
    }

    fun session(o: JSONObject): DoneSession {
        val sets = o.getJSONArray("sets")
        return DoneSession(
            startMs = o.getLong("start"),
            endMs = o.getLong("end"),
            place = Place.valueOf(o.getString("place")),
            focus = Focus.valueOf(o.getString("focus")),
            minutes = o.getInt("min"),
            sets = (0 until sets.length()).map {
                val s = sets.getJSONObject(it)
                DoneSet(s.getString("e"), if (s.has("w")) s.getDouble("w") else null, s.getInt("r"))
            },
        )
    }
}

/** A session part-way through, kept so that closing the app does not lose it. */
data class OpenSession(
    val startMs: Long,
    val request: PlanRequest,
    val items: List<OpenItem>,
    val done: List<DoneSet>,
    /** True when this screen started the strap workout, so it is the one to end it. */
    val ownsWorkout: Boolean,
)

data class OpenItem(val exerciseId: String, val sets: Int, val repsLow: Int, val repsHigh: Int, val holdSeconds: Int, val restSeconds: Int)

object OpenSessionCodec {
    fun encode(open: OpenSession): String {
        val items = JSONArray()
        for (i in open.items) {
            items.put(JSONObject().put("e", i.exerciseId).put("s", i.sets).put("lo", i.repsLow).put("hi", i.repsHigh).put("hold", i.holdSeconds).put("rest", i.restSeconds))
        }
        val done = StrengthCodec.session(DoneSession(open.startMs, open.startMs, open.request.place, open.request.focus, open.request.minutes, open.done))
        val kit = JSONArray()
        open.request.kit.forEach { kit.put(it.name) }
        return JSONObject().put("done", done).put("items", items).put("kit", kit).put("effort", open.request.effort.name)
            .put("legs", open.request.easyOnLegs).put("custom", open.request.custom).put("owns", open.ownsWorkout).toString()
    }

    fun decode(raw: String?): OpenSession? = try {
        if (raw == null) null else {
            val o = JSONObject(raw)
            val done = StrengthCodec.session(o.getJSONObject("done"))
            val kitArray = o.getJSONArray("kit")
            val kit = (0 until kitArray.length()).mapNotNull { Kit.fromKey(kitArray.getString(it)) }.toSet()
            val itemsArray = o.getJSONArray("items")
            val items = (0 until itemsArray.length()).map {
                val i = itemsArray.getJSONObject(it)
                OpenItem(i.getString("e"), i.getInt("s"), i.getInt("lo"), i.getInt("hi"), i.getInt("hold"), i.getInt("rest"))
            }
            OpenSession(
                startMs = done.startMs,
                request = PlanRequest(done.place, done.minutes, done.focus, kit, Effort.valueOf(o.getString("effort")), o.optBoolean("legs", false), custom = o.optBoolean("custom", false)),
                items = items,
                done = done.sets,
                ownsWorkout = o.optBoolean("owns", false),
            )
        }
    } catch (_: Exception) {
        null
    }

    fun items(plan: SessionPlan): List<OpenItem> =
        plan.items.map { OpenItem(it.exercise.id, it.sets, it.repsLow, it.repsHigh, it.holdSeconds, it.restSeconds) }

    /** Rebuilds the plan from a stored session; an exercise no longer in the library is dropped. */
    fun plan(open: OpenSession, library: List<Exercise>): SessionPlan {
        val byId = library.associateBy { it.id }
        val items = open.items.mapNotNull { i ->
            byId[i.exerciseId]?.let { PlannedExercise(it, i.sets, i.repsLow, i.repsHigh, i.holdSeconds, i.restSeconds) }
        }
        return SessionPlan(open.request, StrengthPlanner.warmUpSeconds(open.request.minutes), items)
    }
}

object StrengthSpeech {
    fun exercise(item: PlannedExercise, number: Int, of: Int): String {
        val target = when {
            item.holdSeconds > 0 -> "${item.sets} holds of ${item.holdSeconds} seconds"
            item.exercise.oneSided -> "${item.sets} sets of ${spokenReps(item)}, each side"
            else -> "${item.sets} sets of ${spokenReps(item)}"
        }
        return "Exercise $number of $of. ${item.exercise.name}. $target."
    }

    private fun spokenReps(item: PlannedExercise): String =
        if (item.repsLow == item.repsHigh) "${item.repsLow}" else "${item.repsLow} to ${item.repsHigh}"

    fun rest(seconds: Int): String = "Rest. $seconds seconds."

    fun go(set: Int, of: Int): String = if (set == of) "Go. Last set." else "Go. Set $set of $of."

    fun finished(sets: Int, minutes: Int): String = "Session finished. $sets sets in $minutes minutes."
}
