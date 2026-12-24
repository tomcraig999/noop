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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The colours the body drawings use, read once from the design tokens. */
private data class BodyColours(val base: Color, val off: Color, val main: Color, val also: Color, val kit: Color, val hand: Color, val guide: Color) {
    fun of(state: MuscleState): Color = when (state) {
        MuscleState.MAIN -> main
        MuscleState.ALSO -> also
        MuscleState.OFF -> off
    }
}

@Composable
private fun bodyColours() = BodyColours(
    base = Palette.surfaceInset,
    off = Palette.hairlineStrong,
    main = Palette.accent,
    also = Palette.accent.copy(alpha = 0.42f),
    kit = Palette.textTertiary,
    hand = Palette.textSecondary,
    guide = Palette.textTertiary,
)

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
        for ((label, shapes) in listOf("Front" to MuscleMap.FRONT, "Back" to MuscleMap.BACK)) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Canvas(Modifier.fillMaxWidth().height(230.dp)) {
                    inBox(MuscleMap.BOX) {
                        silhouette(colours.base)
                        for ((muscle, list) in shapes) {
                            val colour = colours.of(MuscleMap.state(muscle, exercise.muscles, exercise.alsoWorks))
                            for (shape in list) shape(shape, colour)
                        }
                    }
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
            modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = if (paused) "Play" else "Pause") { paused = !paused }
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
                        Text("${i + 1}", style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold), color = if (on) Palette.surfaceInset else Palette.textSecondary)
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

private fun DrawScope.limb(a: Point, b: Point, width: Float, colour: Color) =
    drawLine(colour, a.at(), b.at(), strokeWidth = width, cap = StrokeCap.Round)

private fun between(a: Point, b: Point, t: Double) = Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

/** The muscle on a limb: a narrower line over the middle of the bone. */
private fun DrawScope.muscle(a: Point, b: Point, width: Float, colour: Color) = limb(between(a, b, 0.2), between(a, b, 0.8), width, colour)

private fun DrawScope.shape(shape: MapShape, colour: Color) {
    when (shape) {
        is MapShape.Oval -> drawOval(colour, Offset((shape.cx - shape.rx).toFloat(), (shape.cy - shape.ry).toFloat()), Size((shape.rx * 2).toFloat(), (shape.ry * 2).toFloat()))
        is MapShape.Block -> drawRoundRect(colour, Offset(shape.x.toFloat(), shape.y.toFloat()), Size(shape.w.toFloat(), shape.h.toFloat()), CornerRadius(shape.r.toFloat()))
        is MapShape.Poly -> {
            val path = Path()
            shape.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat()) }
            path.close()
            drawPath(path, colour)
        }
    }
}

/** The standing body the muscle shapes sit on, front or back alike. */
private fun DrawScope.silhouette(colour: Color) {
    drawCircle(colour, 21f, Offset(100f, 32f))
    drawRoundRect(colour, Offset(91f, 48f), Size(18f, 18f), CornerRadius(5f))
    val torso = Path().apply {
        moveTo(58f, 72f); quadraticBezierTo(100f, 60f, 142f, 72f); lineTo(130f, 176f); quadraticBezierTo(134f, 190f, 134f, 204f)
        lineTo(66f, 204f); quadraticBezierTo(66f, 190f, 70f, 176f); close()
    }
    drawPath(torso, colour)
    drawPath(torso, colour, style = Stroke(width = 6f))
    for (sign in listOf(-1f, 1f)) {
        fun x(v: Float) = 100f + sign * (v - 100f)
        drawLine(colour, Offset(x(144f), 86f), Offset(x(153f), 140f), 21f, StrokeCap.Round)
        drawLine(colour, Offset(x(153f), 140f), Offset(x(161f), 196f), 21f, StrokeCap.Round)
        drawLine(colour, Offset(x(118f), 206f), Offset(x(120f), 292f), 33f, StrokeCap.Round)
        drawLine(colour, Offset(x(120f), 296f), Offset(x(122f), 384f), 23f, StrokeCap.Round)
        drawOval(colour, Offset(x(124f) - 13f, 391f), Size(26f, 14f))
        drawCircle(colour, 9f, Offset(x(163f), 208f))
    }
}

private fun DrawScope.figure(motion: Motion, pose: FigurePose, trail: List<Point>, exercise: Exercise, colours: BodyColours) {
    val main = exercise.muscles
    val also = exercise.alsoWorks
    fun tint(vararg muscles: String) = colours.of(MuscleMap.strongest(muscles.toList(), main, also))
    val front = motion.view == FigureView.FRONT

    drawLine(colours.off, Offset(motion.box[0].toFloat(), Motion.FLOOR_Y.toFloat()), Offset(motion.box[2].toFloat(), Motion.FLOOR_Y.toFloat()), 2f)
    motion.wall?.let { x -> drawLine(colours.off, Offset(x.toFloat(), motion.box[1].toFloat()), Offset(x.toFloat(), Motion.FLOOR_Y.toFloat()), 4f) }
    if (trail.size > 1) {
        val path = Path()
        trail.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat()) }
        drawPath(path, colours.guide, style = Stroke(width = 1.8f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 5f))))
    }
    for (leg in pose.legs) {
        limb(leg.hip, leg.knee, 30f, colours.base)
        limb(leg.knee, leg.ankle, 22f, colours.base)
        limb(leg.ankle, leg.toe, 13f, colours.base)
        muscle(leg.hip, leg.knee, 17f, tint("Quads", "Hamstrings"))
        muscle(leg.knee, leg.ankle, 11f, tint("Calves"))
    }
    val torsoWidth = if (front) 62f else 40f
    limb(pose.hip, pose.neck, torsoWidth, colours.base)
    if (front) {
        limb(Point(pose.neck.x - Motion.SHOULDER_HALF + 8, pose.neck.y + 6), Point(pose.neck.x + Motion.SHOULDER_HALF - 8, pose.neck.y + 6), 26f, colours.base)
    }
    muscle(pose.hip, pose.neck, torsoWidth - 18f, tint("Abs", "Lower back", "Chest", "Lats", "Upper back", "Traps"))
    for (leg in pose.legs) drawCircle(tint("Glutes"), if (front) 12f else 15f, leg.hip.at())
    drawCircle(colours.base, Motion.HEAD_RADIUS.toFloat(), pose.head.at())
    for (arm in pose.arms) {
        limb(arm.shoulder, arm.elbow, 20f, colours.base)
        limb(arm.elbow, arm.wrist, 16f, colours.base)
        muscle(arm.shoulder, arm.elbow, 11f, tint("Biceps", "Triceps"))
        muscle(arm.elbow, arm.wrist, 8f, tint("Forearms"))
        drawCircle(tint("Shoulders"), 13f, arm.shoulder.at())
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
        // The working hand widens as the palm turns to face forward, the only sign of the turn a flat view can give.
        val half = if (front && arm.carries) (3.2 + 3.8 * pose.turn).toFloat() else 6f
        drawOval(colours.hand, Offset(arm.wrist.x.toFloat() - half, arm.wrist.y.toFloat() - 7.5f), Size(half * 2, 15f))
    }
}
