package com.noop.personal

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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlin.math.min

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
) {
    val colours = bodyColours()
    val values = remember(estimate, weightKg, otherBodyFatPct, tape) { BodyMapValues(estimate, weightKg, otherBodyFatPct, tape) }
    var back by remember { mutableStateOf(false) }
    val prims = remember(back) { HumanFigure.standing(emptyList(), emptyList(), back) }
    val band = Palette.accent
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Your body", style = NoopType.headline, color = Palette.textPrimary)
            Row(Modifier.fillMaxWidth().height(MAP_HEIGHT.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Labels(values, left = true, Modifier.weight(1f).fillMaxHeight())
                Canvas(
                    Modifier.width(MAP_WIDTH.dp).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(colours.panel)
                        .clickable(onClickLabel = "Turn the figure round") { back = !back },
                ) {
                    val box = HumanFigure.STANDING_BOX
                    val bw = (box[2] - box[0]).toFloat()
                    val bh = (box[3] - box[1]).toFloat()
                    val s = min(size.width / bw, size.height / bh)
                    val ox = (size.width - bw * s) / 2f
                    val oy = (size.height - bh * s) / 2f
                    translate(ox, oy) {
                        scale(s, s, pivot = Offset.Zero) {
                            translate(-box[0].toFloat(), -box[1].toFloat()) {
                                prims(prims, colours)
                                // The tape, drawn where it is held: round the waist and round the neck.
                                if (tape != null) {
                                    drawLine(band, Offset(69f, 166f), Offset(131f, 166f), 3.2f, StrokeCap.Round)
                                    drawLine(band, Offset(91f, 64f), Offset(109f, 64f), 2.6f, StrokeCap.Round)
                                }
                            }
                        }
                    }
                    for (c in ScaleBody.CALLOUTS) {
                        val at = Offset(ox + (c.x.toFloat() - box[0].toFloat()) * s, oy + (c.y.toFloat() - box[1].toFloat()) * s)
                        val edge = Offset(if (c.left) 0f else size.width, (c.row + 0.5f) / ScaleBody.CALLOUT_ROWS * size.height)
                        drawLine(band.copy(alpha = 0.85f), at, edge, 1.4.dp.toPx(), StrokeCap.Round)
                        drawCircle(colours.panel, 4.dp.toPx(), at)
                        drawCircle(band, 2.6.dp.toPx(), at)
                    }
                }
                Labels(values, left = false, Modifier.weight(1f).fillMaxHeight())
            }
            if (estimate != null) {
                Text("BMI %.1f. Resting energy about %.0f kcal a day.".format(estimate.bmi, estimate.restingKcal), style = NoopType.subhead, color = Palette.textSecondary)
            }
            if (tape != null) {
                val navy = ScaleBody.navyBodyFatPct(tape, profile)
                val ratio = ScaleBody.waistToHeight(tape, profile)
                val parts = buildList {
                    if (navy != null) add("By tape measure, body fat is %.1f%%.".format(navy))
                    if (ratio != null) add("Your waist is %.2f of your height, %s.".format(ratio, ScaleBody.waistBand(ratio).label))
                }
                if (parts.isNotEmpty()) Text(parts.joinToString(" "), style = NoopType.subhead, color = Palette.textSecondary)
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
                "These are estimates by published formulas, from the scale's resistance and a tape measure. Any one figure can sit a few points off; the change over weeks is the part to trust. Tap the figure to turn it round.",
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
