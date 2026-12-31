package com.noop.personal

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.noop.R
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette

/**
 * The pictures of the model that ship with the app, read from its assets as they are needed and kept
 * a few at a time. Nothing is fetched. A picture that cannot be read is null and simply not drawn.
 */
internal class BodyPictures(private val context: Context) {
    private val cache = LruCache<String, ImageBitmap>(14)

    fun turn(layer: ScaleBody.BodyLayer, step: Int): ImageBitmap? = load(turnFile(layer, step))
    fun torso(part: String): ImageBitmap? = load("torso_$part.webp")

    private fun load(file: String): ImageBitmap? = cache.get(file) ?: runCatching {
        context.assets.open("$FOLDER/$file").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
    }.getOrNull()?.also { cache.put(file, it) }

    companion object {
        const val FOLDER = "body3d"
        val TORSO_PARTS = listOf("skin", "bone", "base", "lungs")
        fun turnFile(layer: ScaleBody.BodyLayer, step: Int) = "${layer.file}_%02d.webp".format(step)
    }
}

/** What each layer of the figure is for, said once under it. */
internal fun layerNote(layer: ScaleBody.BodyLayer, values: BodyMapValues): String = when (layer) {
    ScaleBody.BodyLayer.SKIN -> "The outside: where the tape goes, and what the scale weighs."
    ScaleBody.BodyLayer.MUSCLE -> "Muscle: ${values.byKey.getValue("muscle").second} of it by the scale's reading, in ${values.byKey.getValue("fatFree").second} of fat-free mass."
    ScaleBody.BodyLayer.SKELETON -> "Bone: ${values.byKey.getValue("bone").second}, worked out from your fat-free mass."
    ScaleBody.BodyLayer.ORGANS -> "Organs: the body is ${values.byKey.getValue("water").second} water. The card below shows them close up."
}

/**
 * The figure itself: drag it sideways to turn it, and choose how deep to look. The tape lines, the
 * label pins and the heart are placed on the model, so they stay on the body as it turns.
 */
@Composable
internal fun TurnableBody(
    modifier: Modifier,
    layer: ScaleBody.BodyLayer,
    tape: Boolean,
    beat: ScaleBody.Beat?,
    beatNanos: Long,
) {
    val context = LocalContext.current
    val pictures = remember { BodyPictures(context) }
    val heartSheet = ImageBitmap.imageResource(R.drawable.heart_beat)
    var turned by remember { mutableFloatStateOf(0f) }
    val step = ScaleBody.turnStep(turned)
    // The layer before this one fades out as the new one fades in.
    var shown by remember { mutableStateOf(layer) }
    var previous by remember { mutableStateOf(layer) }
    var mix by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(layer) {
        if (layer == shown) return@LaunchedEffect
        previous = shown; shown = layer; mix = 0f
        val start = withFrameNanos { it }
        while (mix < 1f) mix = withFrameNanos { ((it - start) / 350e6f).coerceIn(0f, 1f) }
        previous = shown
    }
    val band = Palette.accent
    val heart = Palette.zone5
    val base = Palette.surfaceBase
    Canvas(
        modifier.clip(RoundedCornerShape(14.dp))
            .semantics { contentDescription = "A model of the body, ${layer.label.lowercase()} layer. Drag sideways to turn it." }
            .pointerInput(Unit) {
                // One whole turn for a drag of about twice the figure's width.
                detectHorizontalDragGestures { _, dx -> turned -= dx / (size.width * 2f / ScaleBody.TURN_STEPS) }
            },
    ) {
        val w = size.width
        val h = size.height
        fun picture(l: ScaleBody.BodyLayer, alpha: Float) {
            if (alpha <= 0f) return
            // Bone and organs sit inside a faint outline of the body, so they read as being in it.
            if (l == ScaleBody.BodyLayer.SKELETON || l == ScaleBody.BodyLayer.ORGANS) {
                pictures.turn(ScaleBody.BodyLayer.SKIN, step)?.let { drawImage(it, dstSize = IntSize(w.toInt(), h.toInt()), alpha = 0.22f * alpha, filterQuality = FilterQuality.High) }
            }
            pictures.turn(l, step)?.let { drawImage(it, dstSize = IntSize(w.toInt(), h.toInt()), alpha = alpha, filterQuality = FilterQuality.High) }
        }
        if (previous != shown) picture(previous, 1f - mix)
        picture(shown, if (previous != shown) mix else 1f)
        fun at(p: ScaleBody.BodyPoint): Offset = ScaleBody.project(p, step).let { (x, y) -> Offset(w * x.toFloat(), h * y.toFloat()) }
        if (tape && shown == ScaleBody.BodyLayer.SKIN) {
            for ((b, stroke) in listOf(ScaleBody.WAIST_BAND to 3.dp.toPx(), ScaleBody.NECK_BAND to 2.4.dp.toPx())) {
                val c = at(b.centre)
                val half = w * ScaleBody.bandHalfWidth(b, step).toFloat()
                drawLine(band, Offset(c.x - half, c.y), Offset(c.x + half, c.y), stroke, StrokeCap.Round)
            }
        }
        if (beat != null && ScaleBody.facing(ScaleBody.HEART_POINT, step)) {
            val centre = at(ScaleBody.HEART_POINT)
            val phase = ScaleBody.beatPhase(beatNanos, beat.bpm)
            val pulse = ScaleBody.beatScale(phase).toFloat()
            val glow = 20.dp.toPx() * pulse
            drawCircle(Brush.radialGradient(listOf(heart.copy(alpha = 0.55f + 0.9f * (pulse - 1f)), heart.copy(alpha = 0f)), center = centre, radius = glow), glow, centre)
            if (shown != ScaleBody.BodyLayer.MUSCLE) drawHeart(heartSheet, ScaleBody.heartFrame(phase), centre, 30.dp.toPx())
        }
        for (c in ScaleBody.CALLOUTS) {
            val point = at(ScaleBody.ANCHORS.getValue(c.key))
            val edge = Offset(if (c.left) 0f else w, (c.row + 0.5f) / ScaleBody.CALLOUT_ROWS * h)
            drawLine(band.copy(alpha = 0.85f), point, edge, 1.4.dp.toPx(), StrokeCap.Round)
            drawCircle(base, 4.dp.toPx(), point)
            drawCircle(band, 2.6.dp.toPx(), point)
        }
    }
}

/** One picture of the beating heart, [width] wide, with its ventricles centred on [centre]. */
private fun DrawScope.drawHeart(sheet: ImageBitmap, frame: Int, centre: Offset, width: Float) {
    val height = width * ScaleBody.HEART_FRAME_HEIGHT / ScaleBody.HEART_FRAME_WIDTH
    drawImage(
        sheet,
        srcOffset = IntOffset(frame % ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_WIDTH, frame / ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_HEIGHT),
        srcSize = IntSize(ScaleBody.HEART_FRAME_WIDTH, ScaleBody.HEART_FRAME_HEIGHT),
        dstOffset = IntOffset((centre.x - width / 2).toInt(), (centre.y - height * 0.55f).toInt()),
        dstSize = IntSize(width.toInt(), height.toInt()),
        filterQuality = FilterQuality.High,
    )
}

/** The row of layers to choose from. */
@Composable
internal fun LayerChoice(layer: ScaleBody.BodyLayer, onChoose: (ScaleBody.BodyLayer) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (l in ScaleBody.BodyLayer.entries) {
            val on = l == layer
            Text(
                l.label,
                style = NoopType.caption.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                color = if (on) Palette.textPrimary else Palette.textSecondary,
                maxLines = 1,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (on) Palette.accent.copy(alpha = 0.22f) else Palette.surfaceInset)
                    .clickable(onClickLabel = "Show the ${l.label.lowercase()} layer") { onChoose(l) }
                    .padding(vertical = 10.dp)
                    .semantics { contentDescription = if (on) "${l.label}, showing" else l.label },
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/**
 * The inside of the torso, close up, with the readings that belong to each part beside it: the lungs
 * move at last night's breathing rate, the heart beats at the live rate, and the middle is shaded by
 * the tape's waist-to-height figure. The organs are a model's, not a scan of the wearer's.
 */
@Composable
internal fun InsideCard(beat: ScaleBody.Beat?, breathsPerMinute: Double?, hrvMs: Double?, oxygenPct: Double?, waistRatio: Double?) {
    val context = LocalContext.current
    val pictures = remember { BodyPictures(context) }
    val heartSheet = ImageBitmap.imageResource(R.drawable.heart_beat)
    var nanos by remember { mutableStateOf(0L) }
    val moving = beat != null || breathsPerMinute != null
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos { nanos = it - start }
    }
    val bandOf = waistRatio?.let { ScaleBody.waistBand(it) }
    val middle: Color? = when (bandOf) {
        ScaleBody.WaistBand.RAISED -> Palette.statusWarning
        ScaleBody.WaistBand.HIGH -> Palette.statusCritical
        ScaleBody.WaistBand.HEALTHY, ScaleBody.WaistBand.LOW -> Palette.statusPositive
        null -> null
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Inside", style = NoopType.headline, color = Palette.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Canvas(
                    Modifier.width(170.dp).aspectRatio(ScaleBody.TORSO_ASPECT)
                        .semantics { contentDescription = "A model of the chest and abdomen with the lungs, heart, liver, stomach and bowel" },
                ) {
                    val w = size.width
                    val h = size.height
                    val whole = IntSize(w.toInt(), h.toInt())
                    pictures.torso("skin")?.let { drawImage(it, dstSize = whole, alpha = 0.24f, filterQuality = FilterQuality.High) }
                    pictures.torso("bone")?.let { drawImage(it, dstSize = whole, alpha = 0.16f, filterQuality = FilterQuality.High) }
                    if (middle != null) {
                        val g = ScaleBody.TORSO_GUT
                        val c = Offset(w * g.centreX.toFloat(), h * g.centreY.toFloat())
                        val r = h * (g.bottom - g.top).toFloat() * 0.62f
                        drawCircle(Brush.radialGradient(listOf(middle.copy(alpha = 0.30f), middle.copy(alpha = 0f)), center = c, radius = r), r, c)
                    }
                    pictures.torso("base")?.let { drawImage(it, dstSize = whole, filterQuality = FilterQuality.High) }
                    val lungs = ScaleBody.TORSO_LUNGS
                    val full = breathsPerMinute?.let { ScaleBody.breath(nanos, it).toFloat() } ?: 0.5f
                    scale(1f + 0.05f * (full - 0.5f), pivot = Offset(w * lungs.centreX.toFloat(), h * lungs.centreY.toFloat())) {
                        pictures.torso("lungs")?.let { drawImage(it, dstSize = whole, filterQuality = FilterQuality.High) }
                    }
                    val box = ScaleBody.TORSO_HEART
                    val centre = Offset(w * box.centreX.toFloat(), h * box.centreY.toFloat())
                    val frame = beat?.let { ScaleBody.heartFrame(ScaleBody.beatPhase(nanos, it.bpm)) } ?: 0
                    val heartWidth = w * (box.right - box.left).toFloat() * 1.45f
                    drawImage(
                        heartSheet,
                        srcOffset = IntOffset(frame % ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_WIDTH, frame / ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_HEIGHT),
                        srcSize = IntSize(ScaleBody.HEART_FRAME_WIDTH, ScaleBody.HEART_FRAME_HEIGHT),
                        dstOffset = IntOffset((centre.x - heartWidth / 2).toInt(), (centre.y - heartWidth * ScaleBody.HEART_FRAME_HEIGHT / ScaleBody.HEART_FRAME_WIDTH * 0.6f).toInt()),
                        dstSize = IntSize(heartWidth.toInt(), (heartWidth * ScaleBody.HEART_FRAME_HEIGHT / ScaleBody.HEART_FRAME_WIDTH).toInt()),
                        filterQuality = FilterQuality.High,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Reading(
                        "Lungs",
                        breathsPerMinute?.let { "%.1f breaths a minute".format(it) } ?: "No breathing rate yet",
                        listOfNotNull(
                            if (breathsPerMinute != null) "Last night's rate, asleep. The lungs move at it." else "It comes from a night's sleep with the strap on.",
                            oxygenPct?.let { "Blood oxygen %.0f%% asleep.".format(it) },
                        ).joinToString(" "),
                    )
                    Reading(
                        "Heart",
                        beat?.let { "${it.bpm} beats a minute" } ?: "No heart rate yet",
                        listOfNotNull(
                            beat?.let { if (it.live) "Live from the strap." else "Your resting rate; the strap is not sending a live reading." },
                            hrvMs?.let { "HRV %.0f ms last night.".format(it) },
                        ).joinToString(" "),
                    )
                    Reading(
                        "Middle",
                        waistRatio?.let { "Waist %.2f of your height".format(it) } ?: "No tape measurement yet",
                        bandOf?.let { "That is ${it.label}. The shading shows it. The scale cannot measure the fat round the organs itself." }
                            ?: "A waist measurement below is the best home guide to fat round the organs.",
                    )
                }
            }
            Text("The organs are a model's, placed where they sit in the body, not a scan of yours. Model: Z-Anatomy, CC BY-SA 4.0.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

@Composable
private fun Reading(part: String, value: String, note: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(part, style = NoopType.caption, color = Palette.textSecondary)
        Text(value, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
        if (note.isNotEmpty()) Text(note, style = NoopType.caption, color = Palette.textTertiary)
    }
}
