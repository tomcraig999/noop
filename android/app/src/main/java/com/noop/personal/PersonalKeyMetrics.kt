package com.noop.personal

import android.content.Context
import com.noop.data.AppleDaily
import com.noop.data.MetricSeriesRow
import com.noop.ui.KeyMetric
import com.noop.ui.KeyMetricPrefs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The newest body-fat reading, imported or from the scale directly: its percentage, the day it was measured, and recent readings. */
data class BodyFatTile(val percent: Double, val day: String, val trend: List<Double>)

/** Fork-only helpers for the Today page's key metric tiles. */
object PersonalKeyMetrics {
    private const val KEY_ADDED = "bodyFatTileAdded"
    const val TREND_POINTS = 14

    /**
     * Adds the Body fat tile to the saved layout, after Weight when Weight is shown, the first time it
     * runs. It runs once only, so taking the tile out in the layout editor is respected afterwards.
     */
    fun addBodyFatOnce(context: Context) {
        val prefs = context.getSharedPreferences("personal_ui", Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ADDED, false)) return
        KeyMetricPrefs.setEnabled(context, withBodyFat(KeyMetricPrefs.enabled(context)))
        prefs.edit().putBoolean(KEY_ADDED, true).apply()
    }

    fun withBodyFat(current: List<KeyMetric>): List<KeyMetric> {
        if (KeyMetric.BODY_FAT in current) return current
        val at = current.indexOf(KeyMetric.WEIGHT)
        return if (at < 0) current + KeyMetric.BODY_FAT else current.take(at + 1) + KeyMetric.BODY_FAT + current.drop(at + 1)
    }

    /** A day's last weigh-in taken on the scale through NOOP: the weight, and body fat when the feet made contact. */
    data class ScaleDay(val day: String, val weightKg: Double, val bodyFatPct: Double?)

    /**
     * The scale weigh-ins as one entry per day, the last of each day, with body fat worked out exactly
     * as the Body screen does (same profile, same tape or scan correction), so the tile and that screen agree.
     */
    fun scaleDays(direct: List<ScaleProtocol.WeighIn>, profile: ScaleBody.Profile, offset: Double?, zone: ZoneId): List<ScaleDay> =
        direct.filter { it.weightKg > 0 }.sortedBy { it.atMs }
            .groupBy { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate().toString() }
            .map { (day, list) ->
                // Weight from the day's last weigh-in; body fat from the last one that measured it (shoes or slippers give none).
                ScaleDay(day, list.last().weightKg, list.mapNotNull { ScaleBody.estimate(it, profile, offset)?.bodyFatPct }.lastOrNull())
            }
            .sortedBy { it.day }

    fun scaleDays(context: Context): List<ScaleDay> {
        val store = ScaleStore(context)
        val direct = store.weighIns()
        if (direct.isEmpty()) return emptyList()
        val profile = com.noop.ui.ProfileStore.from(context).let { ScaleBody.Profile(it.heightCm, it.sex) }
        return scaleDays(direct, profile, ScaleBody.correction(store.scan, store.tapes().lastOrNull(), direct, profile).offset, ZoneId.systemDefault())
    }

    /** The day of the newest imported weight, or null when none was imported. */
    fun weightDay(rows: List<AppleDaily>): String? = rows.filter { it.weightKg != null }.maxOfOrNull { it.day }

    /**
     * The weight for the Weight tile: the newest of the imported reading and the scale's own. On the
     * same day the scale's own wins, since it was read directly and the imported one came through another app.
     */
    fun weightKg(importedKg: Double?, importedDay: String?, scale: List<ScaleDay>): Double? {
        val own = scale.lastOrNull() ?: return importedKg
        return if (importedKg == null || importedDay == null || own.day >= importedDay) own.weightKg else importedKg
    }

    /**
     * The newest reading across the imported sources and the scale's own weigh-ins. Days are ISO dates,
     * so text order is date order. On a day that has both, the scale's own figure is used.
     */
    fun bodyFat(rows: List<MetricSeriesRow>, scale: List<ScaleDay> = emptyList()): BodyFatTile? {
        val byDay = rows.filter { it.value.isFinite() && it.value > 0.0 && it.value < 100.0 }
            .groupBy { it.day }.mapValues { it.value.first().value }.toSortedMap()
        for (s in scale) s.bodyFatPct?.let { byDay[s.day] = it }
        val newest = byDay.lastKey0() ?: return null
        return BodyFatTile(byDay.getValue(newest), newest, byDay.values.toList().takeLast(TREND_POINTS))
    }

    private fun <K, V> java.util.SortedMap<K, V>.lastKey0(): K? = if (isEmpty()) null else lastKey()

    /** "Today", "Yesterday" or the date, so an old weigh-in is never read as this morning's. */
    fun measuredOn(day: String, today: LocalDate): String? {
        val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return null
        return when (ChronoUnit.DAYS.between(date, today)) {
            0L -> "Today"
            1L -> "Yesterday"
            else -> date.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
        }
    }
}
