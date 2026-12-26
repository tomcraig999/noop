package com.noop.personal

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The colours the body drawings use, all worked out from the design tokens. The figure is always
 * light muscle on a dark panel, in either theme: "bone" is the lighter of the text and surface
 * tokens and "ink" the darker, and every shade in the drawing is a mix of those two and the red.
 */
internal data class BodyColours(
    val panel: Color,
    val under: Color,
    val ink: Color,
    val bone: Color,
    val offEdge: Color,
    val main: Color,
    val mainEdge: Color,
    val also: Color,
    val alsoEdge: Color,
    val lips: Color,
    val off: Color,
    val kit: Color,
    val guide: Color,
) {
    fun mid(state: MuscleState): Color = when (state) {
        MuscleState.MAIN -> main
        MuscleState.ALSO -> also
        MuscleState.OFF -> bone
    }

    fun edge(state: MuscleState): Color = when (state) {
        MuscleState.MAIN -> mainEdge
        MuscleState.ALSO -> alsoEdge
        MuscleState.OFF -> offEdge
    }
}

@Composable
internal fun bodyColours(): BodyColours {
    val a = Palette.textPrimary
    val b = Palette.surfaceBase
    val bone = if (a.luminance() >= b.luminance()) a else b
    val ink = if (a.luminance() >= b.luminance()) b else a
    val red = Palette.zone5
    val also = lerp(red, bone, 0.55f)
    return BodyColours(
        panel = ink,
        under = lerp(ink, bone, 0.13f),
        ink = ink,
        bone = bone,
        offEdge = lerp(bone, ink, 0.5f),
        main = lerp(red, bone, 0.08f),
        mainEdge = lerp(red, ink, 0.45f),
        also = also,
        alsoEdge = lerp(also, ink, 0.42f),
        lips = lerp(lerp(bone, red, 0.22f), ink, 0.18f),
        off = Palette.hairlineStrong,
        kit = lerp(bone, ink, 0.35f),
        guide = Palette.textTertiary,
    )
}

/** The start and finish photos, full width, changing every second and a bit. Tap to hold one still. */
@Composable
fun PhotoFlip(exercise: Exercise) {
    val context = LocalContext.current
    val images by produceState(emptyList<ImageBitmap>(), exercise.id) {
        value = withContext(Dispatchers.IO) {
            exercise.photos.mapNotNull { name ->
                runCatching { context.assets.open("strength/photos/$name").use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
            }
        }
    }
    if (images.isEmpty()) return
    var shown by remember(exercise.id) { mutableIntStateOf(0) }
    var held by remember(exercise.id) { mutableStateOf(false) }
    LaunchedEffect(exercise.id, held, images.size) {
        while (!held && images.size > 1) {
            delay(1300L)
            shown = (shown + 1) % images.size
        }
    }
    val index = shown.coerceIn(0, images.lastIndex)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(14.dp))
            .clickable(onClickLabel = if (held) "Resume" else "Hold this photo") { held = !held },
    ) {
        Image(
            bitmap = images[index],
            contentDescription = "${exercise.name}, ${if (index == 0) "start" else "finish"} position",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(1.5f),
        )
        Text(
            (if (index == 0) "Start" else "Finish") + if (held) " · held" else "",
            style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = Palette.textPrimary,
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).clip(RoundedCornerShape(10.dp))
                .background(Palette.surfaceInset.copy(alpha = 0.85f)).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/**
 * Which muscles the exercise works. Where the exercise has a hand-built movement the figure performs
 * it, stage by stage; otherwise the front and back of the body are shown with the muscles filled in.
 */
@Composable
fun MusclesCard(exercise: Exercise, motion: Motion?) {
    val colours = bodyColours()
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (motion != null) "How it moves" else "Muscles worked", style = NoopType.headline, color = Palette.textPrimary)
            if (motion != null) MovingFigure(exercise, motion, colours) else StillMap(exercise, colours)
            Legend(colours.main, "Main", exercise.muscles)
            if (exercise.alsoWorks.isNotEmpty()) Legend(colours.also, "Also", exercise.alsoWorks)
            if (motion != null) {
                Text(
                    "A diagram of the path, built from the exercise's description. It is not a film of a person.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun Legend(colour: Color, title: String, muscles: List<String>) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(colour))
        Text("$title: ${muscles.joinToString(", ")}", style = NoopType.subhead, color = Palette.textSecondary)
    }
}

@Composable
private fun StillMap(exercise: Exercise, colours: BodyColours) {
    val described = "Body map. Main muscles: ${exercise.muscles.joinToString(", ")}." +
        if (exercise.alsoWorks.isEmpty()) "" else " Also: ${exercise.alsoWorks.joinToString(", ")}."
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = described }) {
        for ((label, back) in listOf("Front" to false, "Back" to true)) {
            val prims = remember(exercise.id, back) { HumanFigure.standing(exercise.muscles, exercise.alsoWorks, back) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Canvas(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(12.dp)).background(colours.panel).padding(6.dp)) {
                    inBox(HumanFigure.STANDING_BOX) { prims(prims, colours) }
                }
                Text(label, style = NoopType.caption, color = Palette.textTertiary)
            }
        }
    }
}

@Composable
private fun MovingFigure(exercise: Exercise, motion: Motion, colours: BodyColours) {
    var seconds by remember(motion.id) { mutableFloatStateOf(0f) }
    var paused by remember(motion.id) { mutableStateOf(false) }
    LaunchedEffect(motion.id, paused) {
        if (paused) return@LaunchedEffect
        val offset = seconds
        val start = withFrameNanos { it }
        while (true) withFrameNanos { seconds = offset + (it - start) / 1_000_000_000f }
    }
    val p = motion.progress(seconds.toDouble())
    val stage = motion.stageAt(p)
    val trail = remember(motion.id) { motion.trail() }
    val wide = (motion.box[2] - motion.box[0]) > (motion.box[3] - motion.box[1]) * 1.2
    val figure: @Composable (Modifier) -> Unit = { modifier ->
        Canvas(
            modifier.clip(RoundedCornerShape(12.dp)).background(colours.panel).clickable(onClickLabel = if (paused) "Play" else "Pause") { paused = !paused }
                .semantics { contentDescription = "${exercise.name}: animated figure, stage ${stage + 1}, ${motion.stages[stage].title}" },
        ) {
            inBox(motion.box) { figure(motion, motion.pose(p), trail, exercise, colours) }
        }
    }
    val stages: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            motion.stages.forEachIndexed { i, s ->
                val on = i == stage
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(if (on) colours.main else colours.off), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold), color = if (on) colours.ink else Palette.textSecondary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = if (on) Palette.textPrimary else Palette.textTertiary)
                        Text(s.text, style = NoopType.caption, color = if (on) Palette.textSecondary else Palette.textTertiary)
                    }
                }
            }
            Text(if (paused) "Paused. Tap the figure to play." else "Tap the figure to pause.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
    // A movement lying along the floor gets the full width; an upright one sits beside its stages.
    if (wide) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            figure(Modifier.fillMaxWidth().height(170.dp))
            stages(Modifier.fillMaxWidth())
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            figure(Modifier.width(150.dp).height(260.dp))
            stages(Modifier.weight(1f))
        }
    }
}

/** Short cues first, with the library's full steps a tap away. */
@Composable
fun CuesCard(exercise: Exercise, motion: Motion?) {
    val cues = remember(exercise.id, motion?.id) { CueWriter.cues(exercise, motion) }
    var full by remember(exercise.id) { mutableStateOf(cues == null) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("In short", style = NoopType.headline, color = Palette.textPrimary)
            if (cues != null) {
                Cue("Set up", cues.setUp)
                cues.move?.let { Cue("Move", it) }
                cues.watch?.let { Cue("Watch", it) }
            }
            if (full) {
                exercise.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = NoopType.caption, color = Palette.textSecondary) }
            }
            if (cues != null) {
                Text(
                    if (full) "Hide the full instructions" else "Show the full instructions",
                    style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Palette.accent,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { full = !full }.padding(vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Cue(title: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.statusPositive, modifier = Modifier.width(60.dp))
        Text(text, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
    }
}

// ── Drawing ─────────────────────────────────────────────────────────────────────────────────────

/** Draws in the drawing space of [box] (left, top, right, bottom), fitted and centred in the canvas. */
private fun DrawScope.inBox(box: DoubleArray, block: DrawScope.() -> Unit) {
    val w = (box[2] - box[0]).toFloat()
    val h = (box[3] - box[1]).toFloat()
    val s = min(size.width / w, size.height / h)
    translate((size.width - w * s) / 2f, (size.height - h * s) / 2f) {
        scale(s, s, pivot = Offset.Zero) {
            translate(-box[0].toFloat(), -box[1].toFloat(), block)
        }
    }
}

private fun Point.at() = Offset(x.toFloat(), y.toFloat())

/** A closed curve through every point of a flat x, y outline; a larger [k] hugs the points more tightly. */
private fun smoothPath(pts: DoubleArray, k: Double): Path {
    val n = pts.size / 2
    val path = Path()
    if (n < 3) return path
    fun x(i: Int) = pts[2 * ((i % n + n) % n)]
    fun y(i: Int) = pts[2 * ((i % n + n) % n) + 1]
    path.moveTo(x(0).toFloat(), y(0).toFloat())
    for (i in 0 until n) {
        path.cubicTo(
            (x(i) + (x(i + 1) - x(i - 1)) / k).toFloat(), (y(i) + (y(i + 1) - y(i - 1)) / k).toFloat(),
            (x(i + 1) - (x(i + 2) - x(i)) / k).toFloat(), (y(i + 1) - (y(i + 2) - y(i)) / k).toFloat(),
            x(i + 1).toFloat(), y(i + 1).toFloat(),
        )
    }
    path.close()
    return path
}

/** A start point, then six numbers a curve. */
private fun curvePath(v: DoubleArray): Path {
    val path = Path()
    path.moveTo(v[0].toFloat(), v[1].toFloat())
    var i = 2
    while (i + 5 < v.size) {
        path.cubicTo(v[i].toFloat(), v[i + 1].toFloat(), v[i + 2].toFloat(), v[i + 3].toFloat(), v[i + 4].toFloat(), v[i + 5].toFloat())
        i += 6
    }
    return path
}

/** Draws the figure's steps in order. */
internal fun DrawScope.prims(prims: List<FigurePrim>, colours: BodyColours) {
    val outline = Stroke(width = 1.1f, join = StrokeJoin.Round)
    for (p in prims) when (p) {
        is FigurePrim.Under -> {
            val path = smoothPath(p.pts, p.k)
            drawPath(path, colours.under)
            drawPath(path, colours.under, style = Stroke(width = p.width.toFloat(), join = StrokeJoin.Round))
        }
        is FigurePrim.Muscle -> {
            val n = p.pts.size / 2
            var cx = 0.0
            var cy = 0.0
            for (i in 0 until n) { cx += p.pts[2 * i]; cy += p.pts[2 * i + 1] }
            cx /= n; cy /= n
            var half = 0.0
            var ext = 0.0
            for (i in 0 until n) {
                val dx = p.pts[2 * i] - cx
                val dy = p.pts[2 * i + 1] - cy
                half = maxOf(half, abs(dx * p.ax + dy * p.ay))
                ext = maxOf(ext, abs(-dx * p.ay + dy * p.ax))
            }
            half += 0.5; ext += 2.0
            val path = smoothPath(p.pts, p.k)
            val edge = colours.edge(p.state)
            val mid = colours.mid(p.state)
            drawPath(
                path,
                Brush.linearGradient(
                    0f to edge, 0.42f to mid, 0.62f to mid, 1f to edge,
                    start = Offset((cx - p.ax * half).toFloat(), (cy - p.ay * half).toFloat()),
                    end = Offset((cx + p.ax * half).toFloat(), (cy + p.ay * half).toFloat()),
                ),
            )
            if (p.fibres) {
                // Fine lines along the muscle, bowed outwards, so it reads as fibre and not as a flat panel.
                val lx = -p.ay
                val ly = p.ax
                val fibre = colours.ink.copy(alpha = 0.16f)
                clipPath(path) {
                    for (i in -3..3) {
                        val o = half * i / 4.0
                        val bow = half * 0.10 * (if (i >= 0) 1 else -1)
                        val line = Path()
                        line.moveTo((cx + p.ax * o * 0.55 - lx * ext).toFloat(), (cy + p.ay * o * 0.55 - ly * ext).toFloat())
                        line.cubicTo(
                            (cx + p.ax * (o + bow) - lx * ext / 2).toFloat(), (cy + p.ay * (o + bow) - ly * ext / 2).toFloat(),
                            (cx + p.ax * (o + bow) + lx * ext / 2).toFloat(), (cy + p.ay * (o + bow) + ly * ext / 2).toFloat(),
                            (cx + p.ax * o * 0.55 + lx * ext).toFloat(), (cy + p.ay * o * 0.55 + ly * ext).toFloat(),
                        )
                        drawPath(line, fibre, style = Stroke(width = 0.6f))
                    }
                }
            }
            drawPath(path, colours.ink, style = outline)
        }
        is FigurePrim.Skin -> {
            val path = smoothPath(p.pts, p.k)
            val reach = (p.r + hypot(p.cx - p.lx, p.cy - p.ly)).toFloat()
            drawPath(
                path,
                Brush.radialGradient(
                    0f to colours.bone, 0.55f to lerp(colours.bone, colours.offEdge, 0.22f), 1f to colours.offEdge,
                    center = Offset(p.lx.toFloat(), p.ly.toFloat()),
                    radius = reach,
                ),
            )
            clipPath(path) {
                var i = 0
                while (i + 3 < p.softs.size) {
                    val centre = Offset(p.softs[i].toFloat(), p.softs[i + 1].toFloat())
                    val radius = p.softs[i + 2].toFloat()
                    drawCircle(
                        Brush.radialGradient(listOf(colours.ink.copy(alpha = p.softs[i + 3].toFloat()), colours.ink.copy(alpha = 0f)), center = centre, radius = radius),
                        radius,
                        centre,
                    )
                    i += 4
                }
            }
            drawPath(path, colours.ink, style = outline)
        }
        is FigurePrim.Ink -> drawPath(curvePath(p.path), colours.ink.copy(alpha = p.alpha.toFloat()), style = Stroke(width = p.width.toFloat(), cap = StrokeCap.Round))
        is FigurePrim.Eye -> {
            val path = curvePath(p.path)
            drawPath(path, colours.bone)
            drawPath(path, colours.ink.copy(alpha = 0.85f), style = Stroke(width = 0.6f))
        }
        is FigurePrim.Lips -> drawPath(smoothPath(p.pts, p.k), colours.lips)
        is FigurePrim.Dot -> {
            val centre = Offset(p.x.toFloat(), p.y.toFloat())
            val r = p.r.toFloat()
            if (p.iris) drawCircle(colours.ink, r, centre) else {
                drawCircle(Brush.radialGradient(listOf(colours.bone, colours.offEdge), center = Offset(centre.x + r * 0.25f, centre.y - r * 0.25f), radius = r * 1.25f), r, centre)
                drawCircle(colours.ink, r, centre, style = outline)
            }
        }
    }
}

private fun DrawScope.figure(motion: Motion, pose: FigurePose, trail: List<Point>, exercise: Exercise, colours: BodyColours) {
    val main = exercise.muscles
    val also = exercise.alsoWorks
    val front = motion.view == FigureView.FRONT

    drawLine(colours.under, Offset(motion.box[0].toFloat(), Motion.FLOOR_Y.toFloat()), Offset(motion.box[2].toFloat(), Motion.FLOOR_Y.toFloat()), 2f)
    motion.wall?.let { x -> drawLine(colours.under, Offset(x.toFloat(), motion.box[1].toFloat()), Offset(x.toFloat(), Motion.FLOOR_Y.toFloat()), 4f) }
    if (trail.size > 1) {
        val path = Path()
        trail.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat()) }
        drawPath(path, colours.guide, style = Stroke(width = 1.8f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 5f))))
    }
    val prims = if (front) HumanFigure.front(pose, main, also) else HumanFigure.side(pose, main, also)
    prims(prims, colours)
    for (arm in pose.arms) {
        if (arm.carries) {
            when (motion.implement) {
                Implement.KETTLEBELL -> {
                    val along = Motion.angle(arm.elbow, arm.wrist)
                    val centre = if (front) Offset((arm.wrist.x + 11).toFloat(), (arm.wrist.y + 10 + 5 * pose.turn).toFloat())
                    else Offset((arm.wrist.x + cos(along) * 17).toFloat(), (arm.wrist.y + sin(along) * 17).toFloat())
                    drawCircle(colours.kit, 12f, centre)
                }
                Implement.BARBELL -> {
                    drawCircle(colours.kit, motion.plateRadius.toFloat(), arm.wrist.at(), style = Stroke(width = 5f))
                    drawCircle(colours.kit, 5f, arm.wrist.at())
                }
                Implement.DUMBBELL -> drawRoundRect(colours.kit, Offset((arm.wrist.x - 13).toFloat(), (arm.wrist.y - 6).toFloat()), Size(26f, 12f), CornerRadius(4f))
                Implement.NONE -> Unit
            }
        }
    }
}
