package com.noop.personal

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.noop.analytics.RouteMath
import com.noop.data.WorkoutRow
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlinx.coroutines.launch
import kotlin.math.cos

/** One short piece of the route as drawn: where it runs on the canvas and which kilometre it is in. */
data class RoutePiece(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val km: Int, val endMetres: Double)

/** A kilometre mark on the canvas. */
data class RouteMark(val x: Float, val y: Float, val km: Int)

/**
 * A route laid out for a canvas of one size. A point of the world map (Web Mercator, the whole world
 * being the unit square) lands on the canvas at `world * worldScale + origin`, which is what lets map
 * tiles be placed under the line exactly.
 */
data class RouteLayout(
    val pieces: List<RoutePiece>,
    val marks: List<RouteMark>,
    val start: Pair<Float, Float>,
    val finish: Pair<Float, Float>,
    val totalMetres: Double,
    val metresPerPixel: Double,
    val worldScale: Double = 0.0,
    val originX: Double = 0.0,
    val originY: Double = 0.0,
)

/** One map tile and where it sits on the canvas. */
data class TilePlacement(val z: Int, val x: Int, val y: Int, val left: Float, val top: Float, val size: Float)

/**
 * The geometry of the route drawing: north up and true to scale, in the same projection street maps
 * use, so the line sits on the right streets when a map is drawn under it. Everything here is plain
 * arithmetic on the recorded points, with no screen and no network involved.
 */
object RouteGeometry {
    /** Bar lengths the scale may use, in metres. */
    private val SCALES = listOf(50, 100, 200, 500, 1000, 2000, 5000, 10_000, 20_000)
    private const val EQUATOR_METRES = 40_075_016.686
    const val MAX_ZOOM = 18
    /** A map is not drawn from more tiles than this; a coarser zoom is used to stay under it. */
    const val MAX_TILES = 12

    /** Longitude as a share of the way across the world map, 0 at the west edge. */
    fun worldX(lon: Double): Double = (lon + 180.0) / 360.0

    /** Latitude as a share of the way down the world map, 0 at the top (Web Mercator). */
    fun worldY(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        return (1.0 - Math.log(Math.tan(r) + 1.0 / cos(r)) / Math.PI) / 2.0
    }

    /**
     * Fits [points] into a [width] x [height] canvas with [pad] clear all round, and cuts the line at
     * every whole kilometre so each kilometre can be drawn in its own tone. null with fewer than two
     * points or no ground covered.
     */
    fun layout(points: List<RouteMath.LatLng>, width: Float, height: Float, pad: Float): RouteLayout? {
        if (points.size < 2 || width <= 2 * pad || height <= 2 * pad) return null
        val xs = points.map { worldX(it.lon) }
        val ys = points.map { worldY(it.lat) }
        val spanX = xs.max() - xs.min()
        val spanY = ys.max() - ys.min()
        if (spanX <= 0.0 && spanY <= 0.0) return null
        val scale = minOf(
            if (spanX > 0) (width - 2 * pad) / spanX else Double.MAX_VALUE,
            if (spanY > 0) (height - 2 * pad) / spanY else Double.MAX_VALUE,
        )
        val originX = (width - spanX * scale) / 2.0 - xs.min() * scale
        val originY = (height - spanY * scale) / 2.0 - ys.min() * scale
        fun px(i: Int) = (xs[i] * scale + originX).toFloat()
        fun py(i: Int) = (ys[i] * scale + originY).toFloat()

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
        val midLat = Math.toRadians(points.map { it.lat }.average())
        return RouteLayout(
            pieces, marks, px(0) to py(0), px(points.lastIndex) to py(points.lastIndex), covered,
            metresPerPixel = EQUATOR_METRES * cos(midLat) / scale, worldScale = scale, originX = originX, originY = originY,
        )
    }

    /**
     * The map tiles that cover a [width] x [height] canvas under [layout], at the finest zoom that
     * draws each tile at 256 pixels or more and needs no more than [MAX_TILES] of them.
     */
    fun tiles(layout: RouteLayout, width: Float, height: Float): List<TilePlacement> {
        if (layout.worldScale <= 0.0) return emptyList()
        var z = Math.floor(Math.log(layout.worldScale / 256.0) / Math.log(2.0)).toInt().coerceIn(0, MAX_ZOOM)
        while (true) {
            val n = 1 shl z
            val size = layout.worldScale / n
            val x0 = Math.floor((0 - layout.originX) / size).toInt().coerceIn(0, n - 1)
            val x1 = Math.floor((width - layout.originX) / size).toInt().coerceIn(0, n - 1)
            val y0 = Math.floor((0 - layout.originY) / size).toInt().coerceIn(0, n - 1)
            val y1 = Math.floor((height - layout.originY) / size).toInt().coerceIn(0, n - 1)
            val count = (x1 - x0 + 1) * (y1 - y0 + 1)
            if (count <= MAX_TILES || z == 0) {
                val out = ArrayList<TilePlacement>()
                for (y in y0..y1) for (x in x0..x1) {
                    out.add(TilePlacement(z, x, y, (x * size + layout.originX).toFloat(), (y * size + layout.originY).toFloat(), size.toFloat()))
                }
                return out
            }
            z--
        }
    }

    /** The longest round length that fits in [maxPixels], as (metres, pixels). null when none fits. */
    fun scaleBar(metresPerPixel: Double, maxPixels: Float): Pair<Int, Float>? {
        if (metresPerPixel <= 0.0) return null
        val metres = SCALES.lastOrNull { it / metresPerPixel <= maxPixels } ?: return null
        return metres to (metres / metresPerPixel).toFloat()
    }

    fun scaleLabel(metres: Int): String = if (metres >= 1000) "${metres / 1000} km" else "$metres m"

    /**
     * How strongly a kilometre is drawn by pace, 0.35 (slowest run) to 1.0 (fastest), or null when it
     * was walked or there is no time for it, which draws it thin and grey. [paceByKm] is kilometre ->
     * seconds per kilometre.
     */
    fun tone(km: Int, paceByKm: Map<Int, Double>, slowestRunPace: Int): Double? {
        val pace = paceByKm[km] ?: return null
        if (pace > slowestRunPace) return null
        return KmSplitMath.barShare(pace, paceByKm.values.filter { it <= slowestRunPace })
    }

    /** The same by heart rate: 0.35 at the lowest kilometre to 1.0 at the highest; null with no reading. */
    fun heartTone(km: Int, hrByKm: Map<Int, Int>): Double? {
        val hr = hrByKm[km] ?: return null
        val low = hrByKm.values.min()
        val high = hrByKm.values.max()
        if (high - low < 1) return 1.0
        return 0.35 + 0.65 * (hr - low).toDouble() / (high - low)
    }

    /**
     * The colour matrix (4 x 5, row-major) that quiets a map tile so the route reads over it: most of
     * the colour taken out, and for a dark theme the lightness turned over so the map is dark too.
     */
    fun tileTint(dark: Boolean, saturation: Float = 0.25f): FloatArray {
        val r = 0.213f
        val g = 0.715f
        val b = 0.072f
        val s = saturation
        val m = floatArrayOf(
            r * (1 - s) + s, g * (1 - s), b * (1 - s), 0f, 0f,
            r * (1 - s), g * (1 - s) + s, b * (1 - s), 0f, 0f,
            r * (1 - s), g * (1 - s), b * (1 - s) + s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        if (!dark) return m
        for (row in 0..2) {
            for (col in 0..3) m[row * 5 + col] = -m[row * 5 + col]
            m[row * 5 + 4] = 255f
        }
        return m
    }
}

/** What the strength of the route line stands for. */
enum class RouteShade(val label: String) { PACE("Pace"), HEART("Heart rate") }

/** Whether a street map is drawn under routes. Kept in the fork's interface preferences. */
object RouteMapPrefs {
    private const val FILE = "personal_ui"
    private const val KEY = "routeStreetMap"

    fun streetMap(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setStreetMap(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}

/**
 * The route: north up, true to scale, each kilometre numbered, over a street map when that is switched
 * on. Where the kilometres were timed, a stronger line is a faster kilometre (or a higher heart rate),
 * and a walked one is thin and grey. [selectedKm] is the kilometre tapped in the list below, drawn
 * on its own in full strength with the rest held back.
 */
@Composable
fun RouteMapSection(row: WorkoutRow, splits: List<KmSplit>, slowestRunPace: Int, selectedKm: Int?) {
    val polyline = row.routePolyline
    val points = remember(polyline) { polyline?.let { runCatching { RouteMath.decode(it) }.getOrNull() }.orEmpty() }
    if (points.size < 2) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paceByKm = remember(splits) { splits.filter { it.metres <= 1001.0 }.associate { it.km to it.paceSecPerKm } }
    val hrByKm = remember(splits) { splits.filter { it.metres <= 1001.0 }.mapNotNull { s -> s.avgHr?.let { s.km to it } }.toMap() }
    val timed = paceByKm.isNotEmpty()
    var shade by remember { mutableStateOf(RouteShade.PACE) }
    var streetMap by remember { mutableStateOf(RouteMapPrefs.streetMap(context)) }
    var note by remember { mutableStateOf<String?>(null) }
    val measurer = rememberTextMeasurer()
    val labelStyle: TextStyle = NoopType.caption
    val line = Palette.accent
    val walked = Palette.textTertiary
    val ink = Palette.textPrimary
    val paper = Palette.surfaceRaised
    val faint = Palette.hairlineStrong
    val dark = paper.luminance() < 0.5f
    val tint = remember(dark) { ColorFilter.colorMatrix(ColorMatrix(RouteGeometry.tileTint(dark))) }

    // The line draws itself in from the start, once, unless motion is reduced.
    var shown by remember(polyline) { mutableStateOf(false) }
    LaunchedEffect(polyline) { shown = true }
    val progress by animateFloatAsState(if (shown) 1f else 0f, personalMotion(900), label = "route")

    fun toneOf(km: Int): Double? = when {
        !timed -> 1.0
        shade == RouteShade.HEART && hrByKm.isNotEmpty() -> RouteGeometry.heartTone(km, hrByKm)
        else -> RouteGeometry.tone(km, paceByKm, slowestRunPace)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        PersonalCardLabel("Route")
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(14.dp)).background(paper)) {
            val width = constraints.maxWidth.toFloat()
            val height = constraints.maxHeight.toFloat()
            val pad = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.toPx() }
            val layout = remember(points, width, height) { RouteGeometry.layout(points, width, height, pad) }
            val placements = remember(layout, width, height) { layout?.let { RouteGeometry.tiles(it, width, height) }.orEmpty() }
            // Tiles arrive one by one; each is drawn as soon as it is in hand.
            val tiles by produceState(emptyMap<TilePlacement, ImageBitmap>(), placements, streetMap) {
                value = emptyMap()
                if (streetMap) for (t in placements) {
                    MapTileStore.bitmap(context, t.z, t.x, t.y)?.let { value = value + (t to it.asImageBitmap()) }
                }
            }
            Canvas(modifier = Modifier.fillMaxSize().semantics { contentDescription = "The route of this workout, north up" }) {
                layout ?: return@Canvas
                for ((t, image) in tiles) {
                    drawImage(
                        image, dstOffset = IntOffset(Math.round(t.left), Math.round(t.top)),
                        dstSize = IntSize(Math.ceil(t.size.toDouble()).toInt() + 1, Math.ceil(t.size.toDouble()).toInt() + 1),
                        colorFilter = tint,
                    )
                }
                val onMap = tiles.isNotEmpty()
                val upTo = layout.totalMetres * progress
                val thick = 4.dp.toPx()
                val thin = 2.dp.toPx()
                // Over a map the line gets a casing in the paper colour, so it reads against streets.
                if (onMap) for (p in layout.pieces) {
                    if (p.endMetres > upTo && progress < 1f) break
                    drawLine(paper, Offset(p.x1, p.y1), Offset(p.x2, p.y2), strokeWidth = thick + 4.dp.toPx(), cap = StrokeCap.Round)
                }
                for (p in layout.pieces) {
                    if (p.endMetres > upTo && progress < 1f) break
                    val tone = toneOf(p.km)
                    val held = selectedKm != null && p.km != selectedKm
                    val picked = selectedKm != null && p.km == selectedKm
                    drawLine(
                        color = when {
                            picked -> ink
                            tone == null -> walked.copy(alpha = if (held) 0.4f else 1f)
                            else -> line.copy(alpha = (if (held) 0.3f else tone.toFloat()))
                        },
                        start = Offset(p.x1, p.y1), end = Offset(p.x2, p.y2),
                        strokeWidth = if (picked) thick + 2.dp.toPx() else if (tone == null) thin else thick, cap = StrokeCap.Round,
                    )
                }
                if (progress >= 1f) {
                    for (m in layout.marks) {
                        drawCircle(paper, radius = 5.dp.toPx(), center = Offset(m.x, m.y))
                        drawCircle(ink, radius = 5.dp.toPx(), center = Offset(m.x, m.y), style = Stroke(width = 1.5.dp.toPx()))
                        val text = measurer.measure("${m.km}", labelStyle)
                        val x = (m.x + 8.dp.toPx()).coerceAtMost(size.width - text.size.width - 2.dp.toPx())
                        val y = (m.y - text.size.height / 2f).coerceIn(0f, size.height - text.size.height)
                        if (onMap) drawRect(paper.copy(alpha = 0.8f), Offset(x - 2.dp.toPx(), y), Size(text.size.width + 4.dp.toPx(), text.size.height.toFloat()))
                        drawText(text, color = ink, topLeft = Offset(x, y))
                    }
                    // Start: a ring. Finish: a filled dot, drawn last so a loop shows both.
                    drawCircle(paper, radius = 8.dp.toPx(), center = Offset(layout.start.first, layout.start.second))
                    drawCircle(ink, radius = 8.dp.toPx(), center = Offset(layout.start.first, layout.start.second), style = Stroke(width = 2.5.dp.toPx()))
                    drawCircle(ink, radius = 4.5.dp.toPx(), center = Offset(layout.finish.first, layout.finish.second))

                    // Scale bar, top left; north mark, top right. The bottom edge is kept for the map credit.
                    RouteGeometry.scaleBar(layout.metresPerPixel, size.width * 0.3f)?.let { (metres, pixels) ->
                        val y = 14.dp.toPx()
                        val x = 12.dp.toPx()
                        val text = measurer.measure(RouteGeometry.scaleLabel(metres), labelStyle)
                        if (onMap) drawRect(paper.copy(alpha = 0.8f), Offset(x - 4.dp.toPx(), y - text.size.height / 2f), Size(pixels + text.size.width + 14.dp.toPx(), text.size.height.toFloat()))
                        drawLine(ink, Offset(x, y), Offset(x + pixels, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                        drawText(text, color = ink, topLeft = Offset(x + pixels + 6.dp.toPx(), y - text.size.height / 2f))
                    }
                    val north = measurer.measure("N", labelStyle)
                    val nx = size.width - 14.dp.toPx() - north.size.width
                    if (onMap) drawRect(paper.copy(alpha = 0.8f), Offset(nx - 4.dp.toPx(), 2.dp.toPx()), Size(north.size.width + 8.dp.toPx(), north.size.height + 14.dp.toPx()))
                    drawText(north, color = ink, topLeft = Offset(nx, 14.dp.toPx()))
                    val ax = nx + north.size.width / 2f
                    drawLine(ink, Offset(ax, 13.dp.toPx()), Offset(ax, 4.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(ink, Offset(ax, 4.dp.toPx()), Offset(ax - 3.dp.toPx(), 8.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(ink, Offset(ax, 4.dp.toPx()), Offset(ax + 3.dp.toPx(), 8.dp.toPx()), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                }
                // The map's credit, always on the map itself whenever map tiles are shown.
                if (onMap) {
                    val credit = measurer.measure(MapTileStore.CREDIT, labelStyle)
                    val cx = size.width - credit.size.width - 6.dp.toPx()
                    val cy = size.height - credit.size.height - 4.dp.toPx()
                    drawRect(paper.copy(alpha = 0.85f), Offset(cx - 4.dp.toPx(), cy - 2.dp.toPx()), Size(credit.size.width + 8.dp.toPx(), credit.size.height + 4.dp.toPx()))
                    drawText(credit, color = ink, topLeft = Offset(cx, cy))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalChip("Street map", selected = streetMap, modifier = Modifier.weight(1f)) {
                streetMap = !streetMap
                RouteMapPrefs.setStreetMap(context, streetMap)
            }
            if (timed && hrByKm.isNotEmpty()) {
                for (option in RouteShade.entries) {
                    PersonalChip(option.label, selected = shade == option, modifier = Modifier.weight(1f)) { shade = option }
                }
            }
        }
        Text(
            buildString {
                append("North is up. The ring is the start, the dot the finish.")
                if (timed) append(if (shade == RouteShade.HEART && hrByKm.isNotEmpty()) " A stronger line is a higher heart rate." else " A stronger line is a faster kilometre; thin grey is walking.")
                if (timed) append(" Tap a kilometre below to pick it out.")
                if (streetMap) append(" The street map is fetched from openstreetmap.org the first time an area is shown, then kept on the phone.")
            },
            style = NoopType.caption,
            color = Palette.textTertiary,
        )
        NoopButton(text = "Share as a picture", kind = NoopButtonKind.Secondary, fullWidth = true) {
            note = "Making the picture…"
            scope.launch {
                val intent = runCatching { RoutePicture.shareIntent(context, row, splits, slowestRunPace, streetMap, shade) }.getOrNull()
                note = if (intent == null) "The picture could not be made." else null
                intent?.let { runCatching { context.startActivity(android.content.Intent.createChooser(it, "Share route")) } }
            }
        }
        note?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }
    }
}
