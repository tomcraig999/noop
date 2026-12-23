package com.noop.personal

import android.content.Context
import com.noop.data.MetricSeriesRow
import com.noop.ui.KeyMetric
import com.noop.ui.KeyMetricPrefs
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The newest imported body-fat reading: its percentage, the day it was measured, and recent readings. */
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

    /** The newest reading across the imported sources. Days are ISO dates, so text order is date order. */
    fun bodyFat(rows: List<MetricSeriesRow>): BodyFatTile? {
        val byDay = rows.filter { it.value.isFinite() && it.value > 0.0 && it.value < 100.0 }
            .groupBy { it.day }.mapValues { it.value.first().value }.toSortedMap()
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
