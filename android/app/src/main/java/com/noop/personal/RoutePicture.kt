package com.noop.personal

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import com.noop.analytics.RouteMath
import com.noop.data.WorkoutRow
import com.noop.ui.Palette
import com.noop.ui.WorkoutEditing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A figure under the map in the shared picture. */
data class PictureStat(val label: String, val value: String)

/**
 * The route as a picture to share: the same drawing as the workout details, with the workout's
 * figures under it. Made on the phone; nothing is sent until the wearer picks where to share it.
 */
object RoutePicture {
    const val WIDTH = 1080
    const val HEIGHT = 1350
    const val MAP_HEIGHT = 930

    /** The figures shown under the map, in order. Running-only pace is used when it was measured. */
    fun stats(row: WorkoutRow, run: PaceRun?): List<PictureStat> {
        val out = ArrayList<PictureStat>()
        row.distanceM?.takeIf { it > 0 }?.let { out.add(PictureStat("Distance", String.format(java.util.Locale.US, "%.2f km", it / 1000.0))) }
        val seconds = (row.durationS?.toLong() ?: (row.endTs - row.startTs)).coerceAtLeast(0)
        out.add(PictureStat("Time", clock(seconds)))
        val runPace = run?.paceSecPerKm
        if (runPace != null) {
            out.add(PictureStat("Running pace", "${paceLabel(Math.round(runPace).toInt())} /km"))
        } else {
            row.distanceM?.takeIf { it >= 200 && seconds > 0 }?.let {
                out.add(PictureStat("Pace", "${paceLabel(Math.round(seconds / (it / 1000.0)).toInt())} /km"))
            }
        }
        row.avgHr?.takeIf { it > 0 }?.let { out.add(PictureStat("Avg heart rate", "$it bpm")) }
        return out
    }

    /** 2532 seconds as "42:12"; an hour or more as "1:02:12". */
    fun clock(seconds: Long): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    suspend fun shareIntent(
        context: Context, row: WorkoutRow, splits: List<KmSplit>, slowestRunPace: Int, streetMap: Boolean, shade: RouteShade,
    ): Intent? = withContext(Dispatchers.IO) {
        val points = row.routePolyline?.let { runCatching { RouteMath.decode(it) }.getOrNull() }.orEmpty()
        val layout = RouteGeometry.layout(points, WIDTH.toFloat(), MAP_HEIGHT.toFloat(), 110f) ?: return@withContext null
        val run = VoiceStore(context).runs().firstOrNull { kotlin.math.abs(it.startMs / 1000L - row.startTs) <= KmSplits.START_MATCH_SECONDS }
        val tiles = if (streetMap) {
            RouteGeometry.tiles(layout, WIDTH.toFloat(), MAP_HEIGHT.toFloat()).mapNotNull { t ->
                MapTileStore.bitmap(context, t.z, t.x, t.y)?.let { t to it }
            }
        } else emptyList()

        val paper = Palette.surfaceRaised
        val ink = Palette.textPrimary.toArgb()
        val soft = Palette.textSecondary.toArgb()
        val walked = Palette.textTertiary.toArgb()
        val accent = Palette.accent.toArgb()
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(paper.toArgb())

        // Map.
        canvas.save()
        canvas.clipRect(0, 0, WIDTH, MAP_HEIGHT)
        val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(RouteGeometry.tileTint(paper.luminance() < 0.5f))
        }
        for ((t, image) in tiles) canvas.drawBitmap(image, null, RectF(t.left, t.top, t.left + t.size + 1f, t.top + t.size + 1f), tilePaint)
        val onMap = tiles.isNotEmpty()

        val paceByKm = splits.filter { it.metres <= 1001.0 }.associate { it.km to it.paceSecPerKm }
        val hrByKm = splits.filter { it.metres <= 1001.0 }.mapNotNull { s -> s.avgHr?.let { s.km to it } }.toMap()
        fun toneOf(km: Int): Double? = when {
            paceByKm.isEmpty() -> 1.0
            shade == RouteShade.HEART && hrByKm.isNotEmpty() -> RouteGeometry.heartTone(km, hrByKm)
            else -> RouteGeometry.tone(km, paceByKm, slowestRunPace)
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        if (onMap) {
            stroke.color = paper.toArgb()
            stroke.strokeWidth = 22f
            for (p in layout.pieces) canvas.drawLine(p.x1, p.y1, p.x2, p.y2, stroke)
        }
        for (p in layout.pieces) {
            val tone = toneOf(p.km)
            stroke.color = if (tone == null) walked else accent
            stroke.alpha = if (tone == null) 255 else (255 * tone).toInt().coerceIn(60, 255)
            stroke.strokeWidth = if (tone == null) 6f else 12f
            canvas.drawLine(p.x1, p.y1, p.x2, p.y2, stroke)
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 30f; typeface = Typeface.DEFAULT_BOLD }
        for (m in layout.marks) {
            fill.color = paper.toArgb()
            canvas.drawCircle(m.x, m.y, 15f, fill)
            stroke.color = ink; stroke.alpha = 255; stroke.strokeWidth = 4f
            canvas.drawCircle(m.x, m.y, 15f, stroke)
            val label = "${m.km}"
            val w = text.measureText(label)
            val x = (m.x + 24f).coerceAtMost(WIDTH - w - 8f)
            if (onMap) { fill.color = paper.toArgb(); fill.alpha = 205; canvas.drawRect(x - 6f, m.y - 20f, x + w + 6f, m.y + 16f, fill); fill.alpha = 255 }
            canvas.drawText(label, x, m.y + 11f, text)
        }
        fill.color = paper.toArgb()
        canvas.drawCircle(layout.start.first, layout.start.second, 22f, fill)
        stroke.color = ink; stroke.strokeWidth = 7f
        canvas.drawCircle(layout.start.first, layout.start.second, 22f, stroke)
        fill.color = ink
        canvas.drawCircle(layout.finish.first, layout.finish.second, 13f, fill)
        if (onMap) {
            val credit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 24f }
            val w = credit.measureText(MapTileStore.CREDIT)
            fill.color = paper.toArgb(); fill.alpha = 215
            canvas.drawRect(WIDTH - w - 28f, MAP_HEIGHT - 44f, WIDTH.toFloat(), MAP_HEIGHT.toFloat(), fill)
            fill.alpha = 255
            canvas.drawText(MapTileStore.CREDIT, WIDTH - w - 14f, MAP_HEIGHT - 14f, credit)
        }
        canvas.restore()

        // Title and figures.
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochSecond(row.startTs).atZone(zone).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm"))
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 54f; typeface = Typeface.DEFAULT_BOLD }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 32f }
        canvas.drawText(WorkoutEditing.displaySport(row.sport), 60f, MAP_HEIGHT + 86f, title)
        canvas.drawText(date, 60f, MAP_HEIGHT + 134f, sub)
        val stats = stats(row, run)
        if (stats.isNotEmpty()) {
            val column = (WIDTH - 120f) / stats.size
            val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 52f; typeface = Typeface.DEFAULT_BOLD }
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 28f }
            stats.forEachIndexed { i, s ->
                val x = 60f + i * column
                // A long value is shrunk to its column, never clipped.
                value.textSize = 52f
                while (value.measureText(s.value) > column - 16f && value.textSize > 26f) value.textSize -= 2f
                canvas.drawText(s.value, x, MAP_HEIGHT + 262f, value)
                canvas.drawText(s.label, x, MAP_HEIGHT + 306f, label)
            }
        }

        val dir = File(context.cacheDir, "recaps").apply { mkdirs() }
        val file = File(dir, "route-${row.startTs}.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
