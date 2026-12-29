package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * A jointed figure that performs an exercise, for the lifts two photos cannot explain. Each movement is
 * a handful of hand-written poses in assets/strength/motions.json; this file turns a moment in the
 * repetition into joint positions. It is a diagram of where the limbs go and in what order, drawn from
 * the exercise's description. It is not a recording of a person and no trainer has checked it.
 *
 * Plain arithmetic with no Android types, so the poses can be tested: bones keep their length, planted
 * feet stay planted, and every movement returns to where it began.
 */

data class Point(val x: Double, val y: Double)

enum class FigureView { SIDE, FRONT }

enum class Implement { NONE, KETTLEBELL, DUMBBELL, BARBELL }

data class MotionStage(val to: Double, val title: String, val text: String)

data class Arm(val shoulder: Point, val elbow: Point, val wrist: Point, val carries: Boolean)

data class Leg(val hip: Point, val knee: Point, val ankle: Point, val toe: Point)

data class FigurePose(
    val hip: Point,
    val neck: Point,
    val head: Point,
    val arms: List<Arm>,
    val legs: List<Leg>,
    /** 0 to 1: how far the working hand has turned from palm-in to palm-forward. */
    val turn: Double,
)

/** Which stage is lit at progress [p]: the first whose end has not been passed, else the last. */
fun stageIndex(stages: List<MotionStage>, p: Double): Int =
    stages.indexOfFirst { p <= it.to + 1e-9 }.let { if (it < 0) stages.lastIndex else it }

class Motion(
    val id: String,
    /** The library exercises this movement is shown for. */
    val exerciseIds: List<String>,
    /** A wall the figure leans on, as an x position, or null. */
    val wall: Double?,
    /** True when a foot is meant to travel, as in a lunge. */
    val steps: Boolean,
    val view: FigureView,
    val implement: Implement,
    /** The part of the drawing space the movement occupies: left, top, right, bottom. */
    val box: DoubleArray,
    val outSeconds: Double,
    val backSeconds: Double,
    val holdStart: Double,
    val holdEnd: Double,
    val plateRadius: Double,
    private val keys: List<Pair<Double, Map<String, DoubleArray>>>,
    val stages: List<MotionStage>,
    /** Set up, move, watch out for. */
    val cues: List<String>,
) {
    val cycleSeconds: Double get() = holdStart + outSeconds + holdEnd + backSeconds

    /** True where the arm is given as drawn points, so its length on screen is allowed to change. */
    val foreshortenedArm: Boolean get() = keys.any { (_, k) -> k.keys.any { it.startsWith("elbowAt") } }

    /**
     * Where in the repetition the figure is after [seconds]: 0 at the start position, 1 at the far end.
     * It pauses at both ends and eases in and out of each half, as a controlled repetition does.
     */
    fun progress(seconds: Double): Double {
        val t = ((seconds % cycleSeconds) + cycleSeconds) % cycleSeconds
        return when {
            t < holdStart -> 0.0
            t < holdStart + outSeconds -> ease((t - holdStart) / outSeconds)
            t < holdStart + outSeconds + holdEnd -> 1.0
            else -> 1.0 - ease((t - holdStart - outSeconds - holdEnd) / backSeconds)
        }
    }

    fun stageAt(p: Double): Int = stageIndex(stages, p)

    private fun values(p: Double): Map<String, DoubleArray> {
        val clamped = p.coerceIn(0.0, 1.0)
        for (i in 0 until keys.size - 1) {
            val (ta, a) = keys[i]
            val (tb, b) = keys[i + 1]
            if (clamped <= tb || i == keys.size - 2) {
                val t = if (tb == ta) 0.0 else ((clamped - ta) / (tb - ta)).coerceIn(0.0, 1.0)
                return a.mapValues { (name, from) ->
                    val to = b[name] ?: from
                    DoubleArray(from.size) { from[it] + (to[it] - from[it]) * t }
                }
            }
        }
        return keys.first().second
    }

    fun pose(p: Double): FigurePose {
        val q = values(p)
        val hip = Point(q.getValue("hip")[0], q.getValue("hip")[1])
        val spine = q.getValue("spine")[0]
        val neck = polar(hip, spine, TORSO)
        val head = polar(hip, spine, TORSO + NECK + HEAD_RADIUS)
        val front = view == FigureView.FRONT
        val sides = if (front) listOf("L" to -1.0, "R" to 1.0) else listOf("" to 0.0)
        val arms = ArrayList<Arm>()
        val legs = ArrayList<Leg>()
        for ((s, sign) in sides) {
            val shoulder = if (front) Point(neck.x + sign * SHOULDER_HALF, neck.y + 4.0) else neck
            val hipJoint = if (front) Point(hip.x + sign * HIP_HALF, hip.y) else hip
            val elbowAt = q["elbowAt$s"]
            val hand = q["hand$s"]
            val (elbow, wrist) = when {
                elbowAt != null && hand != null -> Point(elbowAt[0], elbowAt[1]) to Point(hand[0], hand[1])
                hand != null -> {
                    val hint = q["elbow$s"] ?: doubleArrayOf(if (sign == 0.0) -1.0 else sign, 0.0)
                    twoBone(shoulder, Point(hand[0], hand[1]), UPPER_ARM, FOREARM, hint[0], hint[1])
                }
                else -> {
                    val a = q.getValue("arm$s")
                    val e = polar(shoulder, a[0], UPPER_ARM)
                    e to polar(e, a[1], FOREARM)
                }
            }
            // A second leg, for a side view where the feet are apart. Drawn first, so it sits behind.
            val rear = q["ankle2"]
            if (!front && rear != null) {
                val hint = q["knee2"] ?: doubleArrayOf(1.0, 0.0)
                val (knee2, ankle2) = twoBone(hipJoint, Point(rear[0], rear[1]), THIGH, SHIN, hint[0], hint[1])
                legs.add(Leg(hipJoint, knee2, ankle2, polar(ankle2, q["foot2"]?.get(0) ?: 0.0, FOOT)))
            }
            val ankleTarget = q.getValue("ankle$s")
            val (knee, ankle) = twoBone(hipJoint, Point(ankleTarget[0], ankleTarget[1]), THIGH, SHIN, if (front) sign else 1.0, 0.0)
            val toe = polar(ankle, q["foot"]?.get(0) ?: if (front) 90.0 else 0.0, if (front) 8.0 else FOOT)
            arms.add(Arm(shoulder, elbow, wrist, carries = !front || s == "R"))
            legs.add(Leg(hipJoint, knee, ankle, toe))
        }
        return FigurePose(hip, neck, head, arms, legs, q["turn"]?.get(0) ?: 0.0)
    }

    /** The path the working hand travels, or empty when it barely moves. */
    fun trail(steps: Int = 40): List<Point> {
        val points = (0..steps).map { pose(it.toDouble() / steps).arms.last().wrist }
        return if (distance(points.first(), points.last()) > 20.0) points else emptyList()
    }

    companion object {
        const val TORSO = 110.0
        const val NECK = 14.0
        const val HEAD_RADIUS = 19.0
        const val UPPER_ARM = 62.0
        const val FOREARM = 56.0
        const val THIGH = 92.0
        const val SHIN = 90.0
        const val FOOT = 26.0
        const val SHOULDER_HALF = 38.0
        const val HIP_HALF = 20.0
        const val FLOOR_Y = 402.0

        fun ease(t: Double): Double = 0.5 - 0.5 * cos(PI * t.coerceIn(0.0, 1.0))

        fun distance(a: Point, b: Point): Double = hypot(a.x - b.x, a.y - b.y)

        /** [degrees] run clockwise on screen from pointing right: 90 is straight down, -90 straight up. */
        fun polar(origin: Point, degrees: Double, length: Double): Point {
            val r = degrees * PI / 180.0
            return Point(origin.x + length * cos(r), origin.y + length * sin(r))
        }

        fun angle(from: Point, to: Point): Double = atan2(to.y - from.y, to.x - from.x)

        /**
         * The middle joint of a two-bone limb whose ends are [root] and [target], bent to the side
         * ([hintX], [hintY]) points to. A target out of reach leaves the limb straight and short of it.
         */
        fun twoBone(root: Point, target: Point, first: Double, second: Double, hintX: Double, hintY: Double): Pair<Point, Point> {
            val dx = target.x - root.x
            val dy = target.y - root.y
            val d = hypot(dx, dy).coerceAtLeast(1e-6)
            val reach = min(d, first + second - 1e-3)
            val ux = dx / d
            val uy = dy / d
            val along = (first * first - second * second + reach * reach) / (2 * reach)
            val off = sqrt((first * first - along * along).coerceAtLeast(0.0))
            val a = Point(root.x + ux * along - uy * off, root.y + uy * along + ux * off)
            val b = Point(root.x + ux * along + uy * off, root.y + uy * along - ux * off)
            val joint = if ((a.x - root.x) * hintX + (a.y - root.y) * hintY >= (b.x - root.x) * hintX + (b.y - root.y) * hintY) a else b
            val end = if (d <= first + second) target else Point(root.x + ux * (first + second), root.y + uy * (first + second))
            return joint to end
        }
    }
}

object MotionLibrary {
    /** Movements by exercise id. A movement that cannot be read is left out, not guessed. */
    fun decode(raw: String): Map<String, Motion> = try {
        val array = JSONObject(raw).getJSONArray("motions")
        (0 until array.length()).mapNotNull { runCatching { motion(array.getJSONObject(it)) }.getOrNull() }
            .flatMap { m -> m.exerciseIds.map { it to m } }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    private fun motion(o: JSONObject): Motion {
        val keysJson = o.getJSONArray("keys")
        val keys = (0 until keysJson.length()).map { i ->
            val k = keysJson.getJSONObject(i)
            val values = HashMap<String, DoubleArray>()
            for (name in k.keys()) {
                if (name == "t") continue
                val v = k.get(name)
                values[name] = if (v is JSONArray) DoubleArray(v.length()) { v.getDouble(it) } else doubleArrayOf(k.getDouble(name))
            }
            k.getDouble("t") to (values as Map<String, DoubleArray>)
        }
        require(keys.size >= 2 && keys.first().first == 0.0 && keys.last().first == 1.0)
        val stagesJson = o.getJSONArray("stages")
        val cuesJson = o.getJSONArray("cues")
        val box = o.getJSONArray("box")
        val ids = o.optJSONArray("ids")
        return Motion(
            id = o.getString("id"),
            exerciseIds = if (ids == null) listOf(o.getString("id")) else (0 until ids.length()).map { ids.getString(it) },
            wall = if (o.has("wall")) o.getDouble("wall") else null,
            steps = o.optBoolean("steps", false),
            view = if (o.getString("view") == "front") FigureView.FRONT else FigureView.SIDE,
            implement = when (o.optString("implement")) {
                "kettlebell" -> Implement.KETTLEBELL
                "dumbbell" -> Implement.DUMBBELL
                "barbell" -> Implement.BARBELL
                else -> Implement.NONE
            },
            box = DoubleArray(4) { box.getDouble(it) },
            outSeconds = o.getDouble("outSeconds"),
            backSeconds = o.getDouble("backSeconds"),
            holdStart = o.getDouble("holdStart"),
            holdEnd = o.getDouble("holdEnd"),
            plateRadius = o.optDouble("plate", 36.0),
            keys = keys,
            stages = (0 until stagesJson.length()).map { stagesJson.getJSONObject(it).let { s -> MotionStage(s.getDouble("to"), s.getString("title"), s.getString("text")) } },
            cues = (0 until cuesJson.length()).map { cuesJson.getString(it) },
        )
    }
}

/** How strongly a muscle is worked by the exercise on screen. */
enum class MuscleState { MAIN, ALSO, OFF }

/** One filled shape of the body map, in a 200 by 410 drawing space. */
sealed class MapShape {
    data class Oval(val cx: Double, val cy: Double, val rx: Double, val ry: Double) : MapShape()
    data class Block(val x: Double, val y: Double, val w: Double, val h: Double, val r: Double) : MapShape()
    data class Poly(val points: List<Point>) : MapShape()
}

object MuscleMap {
    const val WIDTH = 200.0
    /** The part of the drawing space the figure occupies: left, top, right, bottom. */
    val BOX = doubleArrayOf(20.0, 6.0, 180.0, 410.0)

    private fun both(cx: Double, cy: Double, rx: Double, ry: Double) = listOf(MapShape.Oval(cx, cy, rx, ry), MapShape.Oval(WIDTH - cx, cy, rx, ry))
    private fun mirror(points: List<Point>) = points.map { Point(WIDTH - it.x, it.y) }
    private fun poly(vararg xy: Double) = (xy.indices step 2).map { Point(xy[it], xy[it + 1]) }

    private val trapFront = poly(89.0, 60.0, 72.0, 71.0, 90.0, 71.0)
    private val lat = poly(68.0, 98.0, 78.0, 114.0, 88.0, 158.0, 76.0, 150.0)

    /** Muscle name, as the exercise library spells it, to its shapes on the front of the body. */
    val FRONT: Map<String, List<MapShape>> = linkedMapOf(
        "Traps" to listOf(MapShape.Poly(trapFront), MapShape.Poly(mirror(trapFront))),
        "Shoulders" to both(58.0, 86.0, 14.0, 13.0),
        "Chest" to both(82.0, 97.0, 16.0, 15.0),
        "Biceps" to both(49.0, 122.0, 8.5, 19.0),
        "Forearms" to both(42.0, 168.0, 7.5, 21.0),
        "Abs" to (
            listOf(0.0, 14.0).flatMap { dx -> listOf(0.0, 18.0, 36.0).map { dy -> MapShape.Block(87.0 + dx, 118.0 + dy, 12.0, 15.0, 4.0) } } +
                MapShape.Block(87.0, 172.0, 26.0, 12.0, 5.0) + both(76.0, 146.0, 6.5, 24.0)
            ),
        "Quads" to both(79.0, 246.0, 12.5, 40.0),
        "Calves" to both(77.0, 340.0, 8.5, 30.0),
    )

    val BACK: Map<String, List<MapShape>> = linkedMapOf(
        "Traps" to listOf(MapShape.Poly(poly(100.0, 56.0, 70.0, 72.0, 130.0, 72.0))),
        "Shoulders" to both(58.0, 86.0, 14.0, 13.0),
        "Upper back" to listOf(MapShape.Block(80.0, 78.0, 40.0, 34.0, 10.0)),
        "Lats" to listOf(MapShape.Poly(lat), MapShape.Poly(mirror(lat))),
        "Lower back" to listOf(MapShape.Block(88.0, 150.0, 24.0, 34.0, 8.0)),
        "Triceps" to both(49.0, 122.0, 8.5, 19.0),
        "Forearms" to both(42.0, 168.0, 7.5, 21.0),
        "Glutes" to both(84.0, 204.0, 14.5, 15.0),
        "Hamstrings" to both(80.0, 258.0, 12.5, 34.0),
        "Calves" to both(78.0, 338.0, 9.5, 30.0),
    )

    val KNOWN: Set<String> = FRONT.keys + BACK.keys

    fun state(muscle: String, main: List<String>, also: List<String>): MuscleState =
        if (muscle in main) MuscleState.MAIN else if (muscle in also) MuscleState.ALSO else MuscleState.OFF

    /** The strongest state among several muscles that share one part of the moving figure. */
    fun strongest(muscles: List<String>, main: List<String>, also: List<String>): MuscleState =
        muscles.map { state(it, main, also) }.minByOrNull { it.ordinal } ?: MuscleState.OFF
}

/** The instructions cut down to what to set up, how to move, and what to watch for. */
data class ExerciseCues(val setUp: String, val move: String?, val watch: String?)

object CueWriter {
    private val TIP = Regex("(?i)\\b(tip|caution|note|variation)s?\\s*:")

    /** Cues written by hand with the movement where there is one, otherwise drawn from the instructions. */
    fun cues(exercise: Exercise, motion: Motion?): ExerciseCues? {
        if (motion != null && motion.cues.size >= 3) return ExerciseCues(motion.cues[0], motion.cues[1], motion.cues[2])
        return derive(exercise.steps)
    }

    /**
     * From the library's own steps: the first sentence of the first step, the first of the second, and
     * the first tip or caution the steps carry. Nothing is invented; a missing part is left out.
     */
    fun derive(steps: List<String>): ExerciseCues? {
        val setUp = steps.getOrNull(0)?.let(::lead) ?: return null
        val move = steps.getOrNull(1)?.let(::lead)
        val watch = steps.firstNotNullOfOrNull { step ->
            TIP.find(step)?.takeIf { it.value.lowercase().startsWith("variation").not() }?.let { m ->
                firstSentence(step.substring(m.range.last + 1)).takeIf { it.length > 8 }
            }
        }
        return ExerciseCues(setUp, move, watch)
    }

    /** The instruction part of a step: its first sentence, with any tip left for the watch line. */
    private fun lead(step: String): String? {
        val body = TIP.find(step)?.let { step.substring(0, it.range.first) } ?: step
        return firstSentence(body).takeIf { it.length > 8 }
    }

    private fun firstSentence(text: String): String {
        val trimmed = text.trim()
        val end = Regex("[.!?](\\s|$)").find(trimmed)?.range?.first ?: return trimmed
        return trimmed.substring(0, end + 1)
    }
}
