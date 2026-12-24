package com.noop.personal

import kotlin.math.hypot

/**
 * One step of drawing the human figure. The figure is worked out as a plain list of these, with no
 * drawing library involved, so the list can be checked in a unit test against the reference script
 * the figure was designed in (android/personal-tools/figure/fig.py). Outlines are flat x, y pairs.
 */
sealed class FigurePrim {
    /** The dark body under the muscles: the outline filled and stroked [width] wide. */
    class Under(val pts: DoubleArray, val k: Double, val width: Double) : FigurePrim()

    /** A muscle or body part, shaded across the direction ([ax], [ay]), with fibre lines if [fibres]. */
    class Muscle(val pts: DoubleArray, val k: Double, val state: MuscleState, val ax: Double, val ay: Double, val fibres: Boolean) : FigurePrim()

    /** The head: lit from ([lx], [ly]), darkening out to [r] from ([cx], [cy]); [softs] are x, y, radius, strength of each shadow. */
    class Skin(val pts: DoubleArray, val k: Double, val lx: Double, val ly: Double, val cx: Double, val cy: Double, val r: Double, val softs: DoubleArray) : FigurePrim()

    /** A drawn line: a start point, then six numbers for each curve that follows. */
    class Ink(val path: DoubleArray, val width: Double, val alpha: Double) : FigurePrim()

    /** The white of an eye; same path layout as [Ink]. */
    class Eye(val path: DoubleArray) : FigurePrim()

    class Lips(val pts: DoubleArray, val k: Double) : FigurePrim()

    /** A round part: a knee or a hand when not [iris], the dark of an eye when it is. */
    class Dot(val x: Double, val y: Double, val r: Double, val iris: Boolean) : FigurePrim()
}

object HumanFigure {
    /** The drawing space the standing figure fills: left, top, right, bottom. */
    val STANDING_BOX = doubleArrayOf(26.0, 4.0, 174.0, 408.0)

    private const val K = 6.0

    /** A bone's own space: [at] takes a fraction along the bone and an offset across it. */
    private class Frame(val a: Point, b: Point) {
        private val length = hypot(b.x - a.x, b.y - a.y).let { if (it == 0.0) 1.0 else it }
        private val dx = (b.x - a.x) / length
        private val dy = (b.y - a.y) / length
        val fx = dy
        val fy = -dx
        fun at(u: Double, v: Double) = Point(a.x + dx * u * length + fx * v, a.y + dy * u * length + fy * v)
        fun outline(local: DoubleArray, flip: Double): DoubleArray {
            val out = DoubleArray(local.size)
            for (i in local.indices step 2) {
                val p = at(local[i], local[i + 1] * flip)
                out[i] = p.x; out[i + 1] = p.y
            }
            return out
        }
    }

    private fun state(part: FigurePart, main: List<String>, also: List<String>) = MuscleMap.strongest(part.names, main, also)

    private fun bone(out: MutableList<FigurePrim>, a: Point, b: Point, parts: List<FigurePart>, main: List<String>, also: List<String>, flip: Double = 1.0, dim: Boolean = false) {
        val frame = Frame(a, b)
        val shapes = parts.map { part ->
            val s = state(part, main, also)
            frame.outline(part.pts, flip) to if (dim && s == MuscleState.MAIN) MuscleState.ALSO else s
        }
        for ((pts, _) in shapes) out.add(FigurePrim.Under(pts, K, 7.0))
        for ((pts, s) in shapes) out.add(FigurePrim.Muscle(pts, K, s, frame.fx, frame.fy, true))
    }

    /** Local x, y pairs through [t], flattened: used for outlines and for line paths alike. */
    private inline fun through(t: (Double, Double) -> Point, vararg v: Double): DoubleArray {
        val out = DoubleArray(v.size)
        for (i in v.indices step 2) {
            val p = t(v[i], v[i + 1])
            out[i] = p.x; out[i + 1] = p.y
        }
        return out
    }

    private fun sideHead(out: MutableList<FigurePrim>, neck: Point, head: Point) {
        val length = hypot(head.x - neck.x, head.y - neck.y).let { if (it == 0.0) 1.0 else it }
        val ux = (head.x - neck.x) / length
        val uy = (head.y - neck.y) / length
        val fx = -uy
        val fy = ux
        // Head space and neck space: forward of the point, then up from it.
        val h = { a: Double, b: Double -> Point(head.x + fx * a + ux * b, head.y + fy * a + uy * b) }
        val n = { a: Double, b: Double -> Point(neck.x + fx * a + ux * b, neck.y + fy * a + uy * b) }
        fun mixed(h1: Double, h2: Double, h3: Double, h4: Double, n1: Double, n2: Double, n3: Double, n4: Double): DoubleArray {
            val p = h(h1, h2); val q = h(h3, h4); val r = n(n1, n2); val s = n(n3, n4)
            return doubleArrayOf(p.x, p.y, q.x, q.y, r.x, r.y, s.x, s.y)
        }
        val neckShape = mixed(-13.0, -9.0, 4.0, -15.0, 10.0, 1.0, -12.0, 2.0)
        out.add(FigurePrim.Under(neckShape, K, 4.0))
        out.add(FigurePrim.Muscle(neckShape, K, MuscleState.OFF, fx, fy, true))
        out.add(FigurePrim.Muscle(mixed(-7.0, -7.0, -2.0, -9.0, 9.0, 3.0, 4.0, 1.0), K, MuscleState.OFF, fx, fy, true))
        val profile = through(
            h, -12.0, -14.0, -18.0, -4.0, -17.5, 8.0, -10.0, 18.0, 1.0, 21.5, 10.5, 18.0, 15.5, 11.0, 17.6, 5.5, 16.6, 2.6, 19.5, -1.0, 22.6, -4.0,
            21.0, -5.6, 18.2, -6.0, 19.3, -8.4, 17.6, -9.8, 18.8, -12.0, 16.8, -14.2, 17.4, -17.6, 14.0, -20.5, 8.0, -19.5, 2.0, -15.5, -4.0, -13.0,
        )
        out.add(FigurePrim.Under(profile, 9.0, 4.0))
        val softs = ArrayList<Double>()
        fun soft(a: Double, b: Double, r: Double, strength: Double) { val p = h(a, b); softs.add(p.x); softs.add(p.y); softs.add(r); softs.add(strength) }
        soft(13.0, 3.2, 5.0, 0.55); soft(8.0, -6.0, 8.0, 0.22); soft(6.0, -19.0, 9.0, 0.4); soft(15.0, -13.5, 3.0, 0.3); soft(-16.0, -8.0, 10.0, 0.3)
        val light = h(4.0, 8.0)
        val centre = h(0.0, 2.0)
        out.add(FigurePrim.Skin(profile, 9.0, light.x, light.y, centre.x, centre.y, 27.0, softs.toDoubleArray()))
        out.add(FigurePrim.Ink(through(h, 9.5, 6.2, 12.0, 7.6, 15.0, 7.4, 17.0, 6.0), 1.7, 0.85))
        out.add(FigurePrim.Eye(through(h, 10.8, 3.4, 12.5, 5.2, 14.6, 4.8, 15.6, 3.4, 14.0, 2.4, 12.4, 2.4, 10.8, 3.4)))
        h(14.0, 3.6).let { out.add(FigurePrim.Dot(it.x, it.y, 1.15, true)) }
        out.add(FigurePrim.Ink(through(h, 10.6, 3.5, 12.5, 5.4, 14.8, 5.0, 15.8, 3.5), 1.0, 0.85))
        out.add(FigurePrim.Ink(through(h, 18.4, -3.2, 17.0, -3.4, 16.6, -5.0, 18.0, -5.6), 0.9, 0.7))
        out.add(FigurePrim.Ink(through(h, 17.6, -9.8, 16.0, -9.4, 14.5, -9.7, 13.4, -10.3), 1.0, 0.85))
        out.add(FigurePrim.Ink(through(h, -2.5, -7.5, -1.0, -13.0, 5.0, -17.0, 12.0, -19.5), 0.9, 0.45))
        out.add(FigurePrim.Ink(through(h, 9.0, -1.0, 8.0, -5.0, 9.0, -9.0, 11.0, -12.0), 0.8, 0.3))
        out.add(FigurePrim.Muscle(through(h, -5.5, 3.5, -2.5, 5.0, -0.2, 3.0, -0.6, -2.0, -2.4, -6.5, -4.6, -5.5, -5.4, -1.0), K, MuscleState.OFF, fx, fy, false))
        out.add(FigurePrim.Ink(through(h, -4.0, 2.4, -1.6, 3.2, -1.6, -1.5, -3.4, -3.6), 0.7, 0.6))
    }

    /** The figure seen from the side, in the pose given. Legs are drawn back to front; the last arm is the one shown. */
    fun side(pose: FigurePose, main: List<String>, also: List<String>): List<FigurePrim> {
        val out = ArrayList<FigurePrim>()
        fun leg(l: Leg, dim: Boolean) {
            bone(out, l.hip, l.knee, FigureShapes.THIGH, main, also, 1.0, dim)
            bone(out, l.knee, l.ankle, FigureShapes.SHIN, main, also, 1.0, dim)
            out.add(FigurePrim.Dot(l.knee.x, l.knee.y, 8.5, false))
            val length = hypot(l.toe.x - l.ankle.x, l.toe.y - l.ankle.y).let { if (it == 0.0) 1.0 else it }
            val dx = (l.toe.x - l.ankle.x) / length
            val dy = (l.toe.y - l.ankle.y) / length
            val nx = -dy
            val ny = dx
            val an = l.ankle
            val toe = l.toe
            val foot = doubleArrayOf(
                an.x - dx * 11 + nx * 9, an.y - dy * 11 + ny * 9,
                an.x - dx * 8 - nx * 6, an.y - dy * 8 - ny * 6,
                an.x + dx * 8 - nx * 7, an.y + dy * 8 - ny * 7,
                toe.x + dx * 5 + nx * 2, toe.y + dy * 5 + ny * 2,
                toe.x + dx * 5 + nx * 9, toe.y + dy * 5 + ny * 9,
            )
            out.add(FigurePrim.Under(foot, K, 4.0))
            out.add(FigurePrim.Muscle(foot, K, MuscleState.OFF, 0.0, 1.0, false))
        }
        if (pose.legs.size > 1) leg(pose.legs.first(), true)
        val frame = Frame(pose.neck, pose.hip)
        val torso = FigureShapes.TORSO.map { frame.outline(it.pts, 1.0) to state(it, main, also) }
        for ((pts, _) in torso) out.add(FigurePrim.Under(pts, K, 7.0))
        sideHead(out, pose.neck, pose.head)
        for ((pts, s) in torso) out.add(FigurePrim.Muscle(pts, K, s, frame.fx, frame.fy, true))
        leg(pose.legs.last(), false)
        val arm = pose.arms.last()
        bone(out, arm.shoulder, arm.elbow, FigureShapes.UPPER_ARM, main, also)
        bone(out, arm.elbow, arm.wrist, FigureShapes.FOREARM, main, also)
        out.add(FigurePrim.Dot(arm.wrist.x, arm.wrist.y, 7.0, false))
        return out
    }

    private fun mirror(pts: DoubleArray) = DoubleArray(pts.size) { if (it % 2 == 0) 200.0 - pts[it] else pts[it] }

    private val NECK_BLOCK = doubleArrayOf(93.0, 54.0, 107.0, 54.0, 109.0, 72.0, 91.0, 72.0)

    /** The head seen from the front, or from behind when [face] is false, moved by ([dx], [dy]) from its standing place. */
    private fun frontHead(out: MutableList<FigurePrim>, dx: Double, dy: Double, face: Boolean) {
        val p = { x: Double, y: Double -> Point(x + dx, y + dy) }
        val head = through(p, *FigureShapes.HEAD)
        for (sg in doubleArrayOf(-1.0, 1.0)) {
            val ear = through(p, 100 + sg * 16.4, 31.0, 100 + sg * 19, 31.5, 100 + sg * 19.4, 37.0, 100 + sg * 17.6, 43.0, 100 + sg * 16, 41.0)
            out.add(FigurePrim.Under(ear, K, 3.0))
            out.add(FigurePrim.Muscle(ear, K, MuscleState.OFF, 1.0, 0.0, false))
        }
        out.add(FigurePrim.Under(head, K, 5.0))
        val softs = ArrayList<Double>()
        fun soft(x: Double, y: Double, r: Double, strength: Double) { softs.add(x + dx); softs.add(y + dy); softs.add(r); softs.add(strength) }
        if (face) {
            for (sg in doubleArrayOf(-1.0, 1.0)) {
                soft(100 + sg * 7, 33.6, 5.2, 0.5); soft(100 + sg * 12.5, 45.0, 6.5, 0.3); soft(100 + sg * 3.2, 45.4, 2.6, 0.35)
            }
            soft(100.0, 54.6, 4.0, 0.3)
        }
        soft(100.0, 64.0, 9.0, 0.5)
        val light = if (face) p(100.0, 24.0) else p(100.0, 30.0)
        val centre = p(100.0, 32.0)
        out.add(FigurePrim.Skin(head, 7.0, light.x, light.y, centre.x, centre.y, 31.0, softs.toDoubleArray()))
        if (!face) {
            out.add(FigurePrim.Ink(through(p, 100.0, 14.0, 100.0, 26.0, 100.0, 40.0, 100.0, 56.0), 0.8, 0.25))
            return
        }
        for (sg in doubleArrayOf(-1.0, 1.0)) {
            val x = { v: Double, y: Double -> Point(100 + sg * v + dx, y + dy) }
            out.add(FigurePrim.Ink(through(x, 3.2, 30.6, 6.0, 28.9, 10.5, 28.7, 13.0, 31.0), 1.8, 0.85))
            out.add(FigurePrim.Eye(through(x, 3.8, 34.0, 6.0, 31.9, 9.4, 31.9, 11.2, 33.8, 9.2, 35.5, 6.0, 35.6, 3.8, 34.0)))
            x(7.4, 33.8).let { out.add(FigurePrim.Dot(it.x, it.y, 1.45, true)) }
            out.add(FigurePrim.Ink(through(x, 3.6, 34.0, 6.0, 31.7, 9.5, 31.7, 11.4, 33.7), 1.1, 0.85))
            out.add(FigurePrim.Ink(through(x, 2.2, 34.5, 1.6, 38.0, 2.0, 41.0, 3.4, 43.6), 0.8, 0.4))
            out.add(FigurePrim.Ink(through(x, 3.6, 43.4, 4.6, 44.6, 3.6, 46.2, 1.6, 45.6), 0.9, 0.75))
            out.add(FigurePrim.Ink(through(x, 4.6, 46.5, 6.4, 48.5, 7.0, 50.5, 6.6, 52.5), 0.7, 0.28))
            out.add(FigurePrim.Ink(through(x, 14.6, 39.0, 13.6, 45.0, 11.5, 50.0, 8.0, 55.0), 0.8, 0.3))
        }
        out.add(FigurePrim.Ink(through(p, 98.4, 45.8, 99.4, 46.6, 100.6, 46.6, 101.6, 45.8), 0.9, 0.7))
        out.add(FigurePrim.Lips(through(p, 94.6, 50.4, 98.0, 49.3, 100.0, 49.9, 102.0, 49.3, 105.4, 50.4, 103.0, 52.9, 100.0, 53.5, 97.0, 52.9), K))
        out.add(FigurePrim.Ink(through(p, 94.4, 50.6, 97.5, 50.9, 102.5, 50.9, 105.6, 50.6), 1.0, 0.85))
    }

    /** The figure standing still, seen from the front or from behind, with the muscles named lit. */
    fun standing(main: List<String>, also: List<String>, back: Boolean): List<FigurePrim> {
        val out = ArrayList<FigurePrim>()
        val shapes = if (back) FigureShapes.BACK else FigureShapes.TORSO_FRONT + FigureShapes.LIMBS_FRONT
        val extra = listOf(FigureShapes.HAND, FigureShapes.KNEE, FigureShapes.FOOT)
        for (s in shapes) { out.add(FigurePrim.Under(s.pts, K, 9.0)); out.add(FigurePrim.Under(mirror(s.pts), K, 9.0)) }
        for (e in extra) { out.add(FigurePrim.Under(e, K, 9.0)); out.add(FigurePrim.Under(mirror(e), K, 9.0)) }
        out.add(FigurePrim.Muscle(NECK_BLOCK, K, MuscleState.OFF, 1.0, 0.0, true))
        out.add(FigurePrim.Under(FigureShapes.BODY, K, 4.0))
        for (s in shapes) {
            val st = state(s, main, also)
            out.add(FigurePrim.Muscle(s.pts, K, st, s.ax, s.ay, true))
            out.add(FigurePrim.Muscle(mirror(s.pts), K, st, s.ax, s.ay, true))
        }
        frontHead(out, 0.0, 0.0, !back)
        for (e in extra) {
            out.add(FigurePrim.Muscle(e, K, MuscleState.OFF, 1.0, 0.0, false))
            out.add(FigurePrim.Muscle(mirror(e), K, MuscleState.OFF, 1.0, 0.0, false))
        }
        return out
    }

    /** The figure seen from the front, in the pose given: legs and arms are left then right. */
    fun front(pose: FigurePose, main: List<String>, also: List<String>): List<FigurePrim> {
        val out = ArrayList<FigurePrim>()
        val signs = doubleArrayOf(-1.0, 1.0)
        pose.legs.take(2).forEachIndexed { i, l ->
            val sg = signs[i]
            bone(out, l.hip, l.knee, FigureShapes.THIGH_FRONT, main, also, sg)
            bone(out, l.knee, l.ankle, FigureShapes.SHIN_FRONT, main, also, sg)
            out.add(FigurePrim.Dot(l.knee.x, l.knee.y, 8.0, false))
            val an = l.ankle
            val foot = doubleArrayOf(an.x - 7, an.y - 2, an.x + 7, an.y - 2, an.x + 9 + sg * 2, an.y + 11, an.x - 9 + sg * 2, an.y + 11)
            out.add(FigurePrim.Under(foot, K, 4.0))
            out.add(FigurePrim.Muscle(foot, K, MuscleState.OFF, 1.0, 0.0, false))
        }
        // The standing torso, moved to the pose's neck and stretched to its hip.
        val sy = (pose.hip.y - pose.neck.y) / 118.0
        val p = { x: Double, y: Double -> Point(pose.neck.x + (x - 100.0), pose.neck.y + (y - 74.0) * sy) }
        for (s in FigureShapes.TORSO_FRONT) {
            out.add(FigurePrim.Under(through(p, *s.pts), K, 9.0))
            out.add(FigurePrim.Under(through(p, *mirror(s.pts)), K, 9.0))
        }
        out.add(FigurePrim.Muscle(through(p, *NECK_BLOCK), K, MuscleState.OFF, 1.0, 0.0, true))
        out.add(FigurePrim.Under(through(p, *FigureShapes.BODY), K, 4.0))
        for (s in FigureShapes.TORSO_FRONT) {
            val st = state(s, main, also)
            out.add(FigurePrim.Muscle(through(p, *s.pts), K, st, s.ax, s.ay, true))
            out.add(FigurePrim.Muscle(through(p, *mirror(s.pts)), K, st, s.ax, s.ay, true))
        }
        frontHead(out, pose.neck.x - 100.0, pose.neck.y - 74.0, true)
        pose.arms.take(2).forEachIndexed { i, arm ->
            val sg = signs[i]
            bone(out, arm.shoulder, arm.elbow, FigureShapes.UPPER_ARM, main, also, -sg)
            bone(out, arm.elbow, arm.wrist, FigureShapes.FOREARM, main, also, -sg)
            // The working hand widens as the palm turns to face forward.
            out.add(FigurePrim.Dot(arm.wrist.x, arm.wrist.y, if (sg < 0) 6.0 else 5.0 + 2.0 * pose.turn, false))
        }
        return out
    }

    /**
     * An order-sensitive sum over every number in the list, with the count of steps and of numbers.
     * It exists so a test can hold this figure against the reference script's, pose by pose.
     */
    fun checksum(prims: List<FigurePrim>): Triple<Int, Int, Double> {
        var total = 0.0
        var n = 0
        fun add(v: Double) { n += 1; total += ((n % 17) + 1) * v }
        fun all(values: DoubleArray) { for (v in values) add(v) }
        for (p in prims) when (p) {
            is FigurePrim.Under -> all(p.pts)
            is FigurePrim.Lips -> all(p.pts)
            is FigurePrim.Muscle -> {
                all(p.pts)
                add(when (p.state) { MuscleState.OFF -> 0.0; MuscleState.ALSO -> 1.0; MuscleState.MAIN -> 2.0 })
                add(p.ax); add(p.ay)
            }
            is FigurePrim.Skin -> { all(p.pts); add(p.lx); add(p.ly); add(p.cx); add(p.cy); add(p.r); all(p.softs) }
            is FigurePrim.Ink -> all(p.path)
            is FigurePrim.Eye -> all(p.path)
            is FigurePrim.Dot -> { add(p.x); add(p.y); add(p.r) }
        }
        return Triple(prims.size, n, total)
    }
}
