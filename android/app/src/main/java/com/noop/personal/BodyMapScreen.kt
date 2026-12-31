package com.noop.personal

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import com.noop.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette

/** The figures the body picture labels, already worded. A dash stands for one not known yet. */
internal class BodyMapValues(estimate: ScaleBody.Estimate?, weightKg: Double?, otherBodyFatPct: Double?, tape: ScaleBody.Tape?) {
    private val none = "–"
    val byKey: Map<String, Pair<String, String>> = mapOf(
        "neck" to ("Neck" to (tape?.let { "%.0f cm".format(it.neckCm) } ?: none)),
        "fat" to ("Body fat" to ((estimate?.bodyFatPct ?: otherBodyFatPct)?.let { "%.1f%%".format(it) } ?: none)),
        "muscle" to ("Muscle" to (estimate?.skeletalMuscleKg?.let { "%.1f kg".format(it) } ?: none)),
        "bone" to ("Bone" to (estimate?.let { "≈ %.1f kg".format(it.boneKg) } ?: none)),
        "water" to ("Water" to (estimate?.let { "%.0f%%".format(it.waterPct) } ?: none)),
        "waist" to ("Waist" to (tape?.let { "%.0f cm".format(it.waistCm) } ?: none)),
        "fatFree" to ("Fat-free" to (estimate?.let { "%.1f kg".format(it.fatFreeKg) } ?: none)),
        "weight" to ("Weight" to (weightKg?.let { "%.1f kg".format(it) } ?: none)),
    )
}

/**
 * The heart close up: a rendered model of the heart with its great vessels and coronary arteries,
 * beating at the strap's live rate, or at the latest resting rate when no live reading is coming in.
 * The pictures of one beat ship with the app; the rate only sets how fast they are stepped through.
 */
@Composable
internal fun HeartCard(beat: ScaleBody.Beat?) {
    if (beat == null) return
    val sheet = ImageBitmap.imageResource(R.drawable.heart_beat)
    var nanos by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { nanos = it - start }
    }
    val glow = Palette.zone5
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Your heart", style = NoopType.headline, color = Palette.textPrimary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.width(HEART_WIDTH.dp).height((HEART_WIDTH * ScaleBody.HEART_FRAME_HEIGHT / ScaleBody.HEART_FRAME_WIDTH).dp)) {
                    val phase = ScaleBody.beatPhase(nanos, beat.bpm)
                    val pulse = ScaleBody.beatScale(phase).toFloat()
                    val centre = Offset(size.width * 0.5f, size.height * 0.52f)
                    val radius = size.width * 0.55f * pulse
                    drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.16f + 0.5f * (pulse - 1f)), glow.copy(alpha = 0f)), center = centre, radius = radius), radius, centre)
                    val frame = ScaleBody.heartFrame(phase)
                    drawImage(
                        sheet,
                        srcOffset = IntOffset(frame % ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_WIDTH, frame / ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_HEIGHT),
                        srcSize = IntSize(ScaleBody.HEART_FRAME_WIDTH, ScaleBody.HEART_FRAME_HEIGHT),
                        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = FilterQuality.High,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${beat.bpm}", style = NoopType.number(44f), color = Palette.textPrimary)
                        Text("beats a minute", style = NoopType.caption, color = Palette.textSecondary, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    Text(
                        if (beat.live) "Live from the strap." else "Your resting rate. The strap is not sending a live reading.",
                        style = NoopType.subhead, color = if (beat.live) Palette.statusPositive else Palette.textSecondary,
                    )
                    Text("One beat every ${ScaleBody.beatMillis(beat.bpm)} ms.", style = NoopType.caption, color = Palette.textSecondary)
                    Text("Red carries blood rich in oxygen: the aorta and the coronary arteries on the heart's surface. Blue carries blood returning for oxygen: the great veins and the artery to the lungs.", style = NoopType.caption, color = Palette.textTertiary)
                }
            }
            Text("The picture is a model heart moving at your rate, not a scan of yours. Model: Z-Anatomy, CC BY-SA 4.0.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

private const val HEART_WIDTH = 150

/**
 * The body picture: the standing figure with each measurement labelled where it belongs, a line
 * running from the label to that part of the body. Tapping the figure turns it round.
 */
@Composable
internal fun BodyMapCard(
    estimate: ScaleBody.Estimate?,
    weightKg: Double?,
    otherBodyFatPct: Double?,
    tape: ScaleBody.Tape?,
    profile: ScaleBody.Profile,
    trend: ScaleBody.Trend?,
    beat: ScaleBody.Beat?,
    anchor: ScaleBody.Anchor,
) {
    val values = remember(estimate, weightKg, otherBodyFatPct, tape) { BodyMapValues(estimate, weightKg, otherBodyFatPct, tape) }
    var back by remember { mutableStateOf(false) }
    // The figure is a rendered picture made once and shipped with the app; nothing is fetched to show it.
    val front = ImageBitmap.imageResource(R.drawable.body_front)
    val behind = ImageBitmap.imageResource(R.drawable.body_back)
    val heartSheet = ImageBitmap.imageResource(R.drawable.heart_beat)
    val band = Palette.accent
    val heart = Palette.zone5
    var beatNanos by remember { mutableStateOf(0L) }
    val bpm = beat?.bpm
    LaunchedEffect(bpm != null) {
        if (bpm == null) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos { beatNanos = it - start }
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Your body", style = NoopType.headline, color = Palette.textPrimary)
            Row(Modifier.fillMaxWidth().height(MAP_HEIGHT.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Labels(values, left = true, Modifier.weight(1f).fillMaxHeight())
                Canvas(
                    Modifier.width(MAP_WIDTH.dp).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                        .clickable(onClickLabel = "Turn the figure round") { back = !back },
                ) {
                    val w = size.width
                    val h = size.height
                    drawImage(if (back) behind else front, dstSize = IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.High)
                    // The tape, drawn where it is held: round the waist and round the neck.
                    if (tape != null) {
                        drawLine(band, Offset(w * ScaleBody.WAIST_LEFT.toFloat(), h * ScaleBody.WAIST_Y.toFloat()), Offset(w * ScaleBody.WAIST_RIGHT.toFloat(), h * ScaleBody.WAIST_Y.toFloat()), 3.dp.toPx(), StrokeCap.Round)
                        drawLine(band, Offset(w * ScaleBody.NECK_LEFT.toFloat(), h * ScaleBody.NECK_Y.toFloat()), Offset(w * ScaleBody.NECK_RIGHT.toFloat(), h * ScaleBody.NECK_Y.toFloat()), 2.4.dp.toPx(), StrokeCap.Round)
                    }
                    if (beat != null && !back) {
                        val centre = Offset(w * ScaleBody.HEART_X.toFloat(), h * ScaleBody.HEART_Y.toFloat())
                        val pulse = ScaleBody.beatScale(ScaleBody.beatPhase(beatNanos, beat.bpm)).toFloat()
                        val glow = 20.dp.toPx() * pulse
                        drawCircle(Brush.radialGradient(listOf(heart.copy(alpha = 0.55f + 0.9f * (pulse - 1f)), heart.copy(alpha = 0f)), center = centre, radius = glow), glow, centre)
                        // The rendered heart, at the same point of its beat as the glow.
                        val frame = ScaleBody.heartFrame(ScaleBody.beatPhase(beatNanos, beat.bpm))
                        val hw = 30.dp.toPx()
                        val hh = hw * ScaleBody.HEART_FRAME_HEIGHT / ScaleBody.HEART_FRAME_WIDTH
                        drawImage(
                            heartSheet,
                            srcOffset = IntOffset(frame % ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_WIDTH, frame / ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_HEIGHT),
                            srcSize = IntSize(ScaleBody.HEART_FRAME_WIDTH, ScaleBody.HEART_FRAME_HEIGHT),
                            dstOffset = IntOffset((centre.x - hw / 2).toInt(), (centre.y - hh * 0.55f).toInt()),
                            dstSize = IntSize(hw.toInt(), hh.toInt()),
                            filterQuality = FilterQuality.High,
                        )
                    }
                    for (c in ScaleBody.CALLOUTS) {
                        val at = Offset(w * c.x.toFloat(), h * c.y.toFloat())
                        val edge = Offset(if (c.left) 0f else w, (c.row + 0.5f) / ScaleBody.CALLOUT_ROWS * h)
                        drawLine(band.copy(alpha = 0.85f), at, edge, 1.4.dp.toPx(), StrokeCap.Round)
                        drawCircle(Palette.surfaceBase, 4.dp.toPx(), at)
                        drawCircle(band, 2.6.dp.toPx(), at)
                    }
                }
                Labels(values, left = false, Modifier.weight(1f).fillMaxHeight())
            }
            if (estimate != null) {
                Text("BMI %.1f. Resting energy about %.0f kcal a day.".format(estimate.bmi, estimate.restingKcal), style = NoopType.subhead, color = Palette.textSecondary)
            }
            if (tape != null) {
                ScaleBody.waistToHeight(tape, profile)?.let { ratio ->
                    Text("Your waist is %.2f of your height, %s.".format(ratio, ScaleBody.waistBand(ratio).label), style = NoopType.subhead, color = Palette.textSecondary)
                }
            }
            if (estimate != null) {
                Text(
                    when (anchor) {
                        ScaleBody.Anchor.SCAN -> "Body fat is kept in line with your DEXA scan and moves from there with the scale's reading."
                        ScaleBody.Anchor.TAPE -> "Body fat is kept in line with your tape measurement and moves from there with the scale's reading. The scale's formula alone gave %.1f%%.".format(estimate.formulaBodyFatPct)
                        ScaleBody.Anchor.NONE -> "Body fat is from the scale's formula alone, which can read a few points high or low. A tape measurement below brings it into line."
                    },
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            if (trend != null) {
                fun signed(v: Double, unit: String) = "%+.1f%s".format(v, unit)
                val moved = listOfNotNull(trend.weightChangeKg?.let { signed(it, " kg") }, trend.bodyFatChange?.let { signed(it, " points of fat") })
                Text(
                    "Your usual weigh-in is ${trend.condition.label}. The middle of the last ${trend.count} like that: %.1f kg".format(trend.weightKg) +
                        (trend.bodyFatPct?.let { ", %.1f%% fat".format(it) } ?: "") +
                        if (moved.isEmpty()) "." else " (${moved.joinToString(", ")} on a month before).",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            Text(
                "These are estimates by published formulas, from the scale's resistance and a tape measure. The change over weeks is the part to trust. Tap the figure to turn it round.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun Labels(values: BodyMapValues, left: Boolean, modifier: Modifier) {
    Column(modifier) {
        for (c in ScaleBody.CALLOUTS.filter { it.left == left }.sortedBy { it.row }) {
            val (label, value) = values.byKey.getValue(c.key)
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = if (left) Alignment.End else Alignment.Start,
            ) {
                Text(value, style = NoopType.headline.copy(fontWeight = FontWeight.SemiBold, textAlign = if (left) TextAlign.End else TextAlign.Start), color = Palette.textPrimary, maxLines = 1)
                Text(label, style = NoopType.caption, color = Palette.textSecondary, maxLines = 1)
            }
        }
    }
}

/** Entering the tape measurements, and a DEXA figure if there is one. */
@Composable
internal fun TapeCard(store: ScaleStore, profile: ScaleBody.Profile, onSaved: () -> Unit) {
    var waist by remember { mutableStateOf("") }
    var neck by remember { mutableStateOf("") }
    var hip by remember { mutableStateOf("") }
    var scanText by remember { mutableStateOf("") }
    var scan by remember { mutableStateOf(store.scan) }
    var last by remember { mutableStateOf(store.tapes().lastOrNull()) }
    val female = profile.sex == "female"
    fun number(text: String, range: ClosedFloatingPointRange<Double>) = text.replace(',', '.').toDoubleOrNull()?.takeIf { it in range }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tape measure", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "Every few weeks, measure in centimetres: the waist level with the navel, relaxed and not pulled in, and the neck just below the Adam's apple." +
                    (if (female) " Hips at the widest point." else "") +
                    " This gives a second body-fat figure that does not depend on the scale, and shows how much fat sits round the middle." +
                    (last?.let { " Last measured ${java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(it.atMs))}: waist %.0f, neck %.0f.".format(it.waistCm, it.neckCm) } ?: ""),
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(waist, { waist = it }, label = { Text("Waist cm") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                OutlinedTextField(neck, { neck = it }, label = { Text("Neck cm") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                if (female) OutlinedTextField(hip, { hip = it }, label = { Text("Hips cm") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            }
            val w = number(waist, 40.0..200.0)
            val n = number(neck, 20.0..70.0)
            val h = number(hip, 50.0..200.0)
            NoopButton("Save the measurements", fullWidth = true, enabled = w != null && n != null && (!female || h != null)) {
                store.addTape(ScaleBody.Tape(System.currentTimeMillis(), w!!, n!!, if (female) h else null))
                last = store.tapes().lastOrNull(); waist = ""; neck = ""; hip = ""
                onSaved()
            }
            Text(
                scan?.let { "A DEXA scan of %.1f%% body fat is set; the scale's body fat is kept in line with it.".format(it.bodyFatPct) }
                    ?: "If you ever have a DEXA scan, enter its body fat here on the day and the scale's figure is brought into line with it.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(scanText, { scanText = it }, label = { Text("DEXA body fat %") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                val pct = number(scanText, 3.0..60.0)
                NoopButton(if (scan == null) "Set" else "Replace", kind = NoopButtonKind.Secondary, enabled = pct != null) {
                    store.scan = ScaleBody.Scan(System.currentTimeMillis(), pct!!); scan = store.scan; scanText = ""; onSaved()
                }
                if (scan != null) NoopButton("Remove", kind = NoopButtonKind.Tertiary) { store.scan = null; scan = null; onSaved() }
            }
        }
    }
}

private const val MAP_HEIGHT = 380
private const val MAP_WIDTH = 150
