package com.noop.personal

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.noop.analytics.RouteMath
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlin.math.cos

/** One short piece of the route as drawn: where it runs on the canvas and which kilometre it is in. */
data class RoutePiece(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val km: Int, val endMetres: Double)

/** A kilometre mark on the canvas. */
data class RouteMark(val x: Float, val y: Float, val km: Int)

/** A route laid out for a canvas of one size. */
data class RouteLayout(
    val pieces: List<RoutePiece>,
    val marks: List<RouteMark>,
    val start: Pair<Float, Float>,
    val finish: Pair<Float, Float>,
    val totalMetres: Double,
    val metresPerPixel: Double,
)

/**
 * The geometry of the route drawing. The app has no map tiles and fetches none: the route is drawn on
 * a blank canvas with north up, to a true scale in both directions, so its shape is the shape on the
 * ground. Everything here is plain arithmetic on the recorded points, with no screen involved.
 */
object RouteGeometry {
    /** Bar lengths the scale may use, in metres. */
    private val SCALES = listOf(50, 100, 200, 500, 1000, 2000, 5000, 10_000, 20_000)

    /**
     * Fits [points] into a [width] x [height] canvas with [pad] clear all round, keeping east-west
     * and north-south to the same scale, and cuts the line at every whole kilometre so each
     * kilometre can be drawn in its own tone. null with fewer than two points or no ground covered.
     */
    fun layout(points: List<RouteMath.LatLng>, width: Float, height: Float, pad: Float): RouteLayout? {
        if (points.size < 2 || width <= 2 * pad || height <= 2 * pad) return null
        val midLat = Math.toRadians(points.map { it.lat }.average())
        // Metres east and north of the first point; a degree of longitude shrinks with latitude.
        val metresPerDegree = 111_320.0
        val xs = points.map { (it.lon - points[0].lon) * metresPerDegree * cos(midLat) }
        val ys = points.map { (it.lat - points[0].lat) * metresPerDegree }
        val spanX = xs.max() - xs.min()
        val spanY = ys.max() - ys.min()
        if (spanX <= 0.0 && spanY <= 0.0) return null
        val scale = minOf(
            if (spanX > 0) (width - 2 * pad) / spanX else Double.MAX_VALUE,
            if (spanY > 0) (height - 2 * pad) / spanY else Double.MAX_VALUE,
        )
        val offsetX = (width - spanX * scale) / 2.0 - xs.min() * scale
        // Canvas y runs downward, north is up.
        val offsetY = (height - spanY * scale) / 2.0 + ys.max() * scale
        fun px(i: Int) = (xs[i] * scale + offsetX).toFloat()
        fun py(i: Int) = (-ys[i] * scale + offsetY).toFloat()

        val pieces = ArrayList<RoutePiece>()
        val marks = ArrayList<RouteMark>()
        var covered = 0.0
        for (i in 1 until points.size) {
            val length = RouteMath.haversineMeters(points[i - 1], points[i])
            if (length <= 0.0) continue
            var fromShare = 0.0
            var fromMetres = covered
            // Cut this stretch at each kilometre mark that falls inside it.
            while (true) {
                val nextMark = (Math.floor(fromMetres / 1000.0) + 1) * 1000.0
                val km = (fromMetres / 1000.0).toInt() + 1
                val x1 = px(i - 1) + (px(i) - px(i - 1)) * fromShare.toFloat()
                val y1 = py(i - 1) + (py(i) - py(i - 1)) * fromShare.toFloat()
                if (nextMark < covered + length) {
                    val share = (nextMark - covered) / length
                    val x2 = px(i - 1) + (px(i) - px(i - 1)) * share.toFloat()
                    val y2 = py(i - 1) + (py(i) - py(i - 1)) * share.toFloat()
                    pieces.add(RoutePiece(x1, y1, x2, y2, km, nextMark))
                    marks.add(RouteMark(x2, y2, km))
                    fromShare = share
                    fromMetres = nextMark
                } else {
                    pieces.add(RoutePiece(x1, y1, px(i), py(i), km, covered + length))
                    break
                }
            }
            covered += length
        }
        if (pieces.isEmpty()) return null
        return RouteLayout(pieces, marks, px(0) to py(0), px(points.lastIndex) to py(points.lastIndex), covered, 1.0 / scale)
    }

    /** The longest round length that fits in [maxPixels], as (metres, pixels). null when none fits. */
    fun scaleBar(metresPerPixel: Double, maxPixels: Float): Pair<Int, Float>? {
        if (metresPerPixel <= 0.0) return null
        val metres = SCALES.lastOrNull { it / metresPerPixel <= maxPixels } ?: return null
        return metres to (metres / metresPerPixel).toFloat()
    }

    fun scaleLabel(metres: Int): String = if (metres >= 1000) "${metres / 1000} km" else "$metres m"

    /**
     * How strongly a kilometre is drawn, 0.35 (slowest run) to 1.0 (fastest), or null when it was
     * walked or there is no time for it, which draws it thin and grey. [paceByKm] is kilometre ->
     * seconds per kilometre.
     */
    fun tone(km: Int, paceByKm: Map<Int, Double>, slowestRunPace: Int): Double? {
        val pace = paceByKm[km] ?: return null
        if (pace > slowestRunPace) return null
        return KmSplitMath.barShare(pace, paceByKm.values.filter { it <= slowestRunPace })
    }
}

/**
 * The route on a blank canvas: north up, true to scale, each kilometre numbered. When the kilometres
 * were timed, a faster kilometre is drawn stronger and a walked one thin and grey.
 */
@Composable
fun RouteMapSection(polyline: String?, splits: List<KmSplit>, slowestRunPace: Int) {
    val points = remember(polyline) { polyline?.let { runCatching { RouteMath.decode(it) }.getOrNull() }.orEmpty() }
    if (points.size < 2) return
    val paceByKm = remember(splits) { splits.filter { it.metres <= 1001.0 }.associate { it.km to it.paceSecPerKm } }
    val timed = paceByKm.isNotEmpty()
    val measurer = rememberTextMeasurer()
    val labelStyle: TextStyle = NoopType.caption
    val line = Palette.accent
    val walked = Palette.textTertiary
    val ink = Palette.textPrimary
    val paper = Palette.surfaceRaised
    val faint = Palette.hairlineStrong

    // The line draws itself in from the start, once, unless motion is reduced.
    var shown by remember(polyline) { mutableStateOf(false) }
    LaunchedEffect(polyline) { shown = true }
    val progress by animateFloatAsState(if (shown) 1f else 0f, personalMotion(900), label = "route")

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        PersonalCardLabel("Route")
        Canvas(
            modifier = Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(14.dp)).background(paper)
                .semantics { contentDescription = "The route of this workout, north up" },
        ) {
            val layout = RouteGeometry.layout(points, size.width, size.height, 28.dp.toPx()) ?: return@Canvas
            val upTo = layout.totalMetres * progress
            val thick = 4.dp.toPx()
            val thin = 2.dp.toPx()
            for (p in layout.pieces) {
                if (p.endMetres > upTo && progress < 1f) break
                val tone = if (timed) RouteGeometry.tone(p.km, paceByKm, slowestRunPace) else 1.0
                drawLine(
                    color = if (tone == null) walked else line.copy(alpha = tone.toFloat()),
                    start = Offset(p.x1, p.y1), end = Offset(p.x2, p.y2),
                    strokeWidth = if (tone == null) thin else thick, cap = StrokeCap.Round,
                )
            }
            if (progress >= 1f) {
                // Kilometre marks: a small disc with the number beside it.
                for (m in layout.marks) {
                    drawCircle(paper, radius = 5.dp.toPx(), center = Offset(m.x, m.y))
                    drawCircle(ink, radius = 5.dp.toPx(), center = Offset(m.x, m.y), style = Stroke(width = 1.5.dp.toPx()))
                    val text = measurer.measure("${m.km}", labelStyle)
                    val x = (m.x + 8.dp.toPx()).coerceAtMost(size.width - text.size.width - 2.dp.toPx())
                    val y = (m.y - text.size.height / 2f).coerceIn(0f, size.height - text.size.height)
                    drawText(text, color = ink, topLeft = Offset(x, y))
                }
                // Start: a ring. Finish: a filled dot, drawn last so a loop shows both.
                drawCircle(paper, radius = 8.dp.toPx(), center = Offset(layout.start.first, layout.start.second))
                drawCircle(ink, radius = 8.dp.toPx(), center = Offset(layout.start.first, layout.start.second), style = Stroke(width = 2.5.dp.toPx()))
                drawCircle(ink, radius = 4.5.dp.toPx(), center = Offset(layout.finish.first, layout.finish.second))

                // Scale bar, bottom left; north mark, top right.
                RouteGeometry.scaleBar(layout.metresPerPixel, size.width * 0.3f)?.let { (metres, pixels) ->
                    val y = size.height - 12.dp.toPx()
                    val x = 12.dp.toPx()
                    drawLine(faint, Offset(x, y), Offset(x + pixels, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    val text = measurer.measure(RouteGeometry.scaleLabel(metres), labelStyle)
                    drawText(text, color = walked, topLeft = Offset(x + pixels + 6.dp.toPx(), y - text.size.height / 2f))
                }
                val north = measurer.measure("N", labelStyle)
                val nx = size.width - 12.dp.toPx() - north.size.width
                drawText(north, color = walked, topLeft = Offset(nx, 14.dp.toPx()))
                val ax = nx + north.size.width / 2f
                drawLine(walked, Offset(ax, 12.dp.toPx()), Offset(ax, 4.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(walked, Offset(ax, 4.dp.toPx()), Offset(ax - 3.dp.toPx(), 8.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(walked, Offset(ax, 4.dp.toPx()), Offset(ax + 3.dp.toPx(), 8.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            }
            @Suppress("UNUSED_VARIABLE") val unused: Size = size
        }
        Text(
            if (timed) "North is up. The ring is the start, the dot the finish. A stronger line is a faster kilometre; thin grey is walking."
            else "North is up. The ring is the start, the dot the finish. Numbers mark each kilometre.",
            style = NoopType.caption,
            color = Palette.textTertiary,
        )
    }
}
