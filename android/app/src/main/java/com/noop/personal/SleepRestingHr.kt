package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.noop.data.DailyMetric
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlin.math.roundToInt

/**
 * The night's resting heart rate for the Sleep page. It reads the same stored daily figure the Today
 * page's Rest HR tile reads, so the two cannot name different numbers for one night.
 */
object SleepRestingHr {
    const val USUAL_NIGHTS = 30
    const val TREND_NIGHTS = 14
    /** Fewer earlier nights than this and "usual" is not stated. */
    const val MIN_USUAL_NIGHTS = 5

    data class Summary(
        val bpm: Int,
        /** The mean of the earlier nights, or null when there are too few to call it usual. */
        val usual: Int?,
        val usualNights: Int,
        /** Recent nights up to and including this one, oldest first. */
        val trend: List<Double>,
    ) {
        /** This night against usual: negative is lower. Null when usual is not known. */
        val difference: Int? get() = usual?.let { bpm - it }
    }

    /** Days are ISO dates, so text order is date order. Null when the night has no resting heart rate. */
    fun summary(days: List<DailyMetric>, dayKey: String?): Summary? {
        dayKey ?: return null
        val measured = days.filter { it.restingHr != null && it.day <= dayKey }.sortedBy { it.day }
        val night = measured.lastOrNull()?.takeIf { it.day == dayKey } ?: return null
        val bpm = night.restingHr ?: return null
        val earlier = measured.dropLast(1).takeLast(USUAL_NIGHTS).mapNotNull { it.restingHr }
        val usual = if (earlier.size >= MIN_USUAL_NIGHTS) earlier.average().roundToInt() else null
        return Summary(bpm, usual, earlier.size, measured.takeLast(TREND_NIGHTS).mapNotNull { it.restingHr?.toDouble() })
    }

    fun against(s: Summary): String? {
        val d = s.difference ?: return null
        val usual = "Your usual over the last ${s.usualNights} nights is ${s.usual} bpm."
        return when {
            d == 0 -> "$usual This night matched it."
            d < 0 -> "$usual This night was ${-d} lower."
            else -> "$usual This night was $d higher."
        }
    }
}

/** Shown under the night's hero on the Sleep page. Nothing is drawn for a night with no resting heart rate. */
@Composable
fun SleepRestingHrCard(days: List<DailyMetric>, dayKey: String?) {
    val s = remember(days, dayKey) { SleepRestingHr.summary(days, dayKey) } ?: return
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Text("Resting heart rate", style = NoopType.headline, color = Palette.textPrimary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${s.bpm}", style = NoopType.number(34f), color = Palette.metricRose)
                    Text("bpm", style = NoopType.subhead, color = Palette.textSecondary)
                }
                if (s.trend.size >= 3) Sparkline(s.trend, description = "Resting heart rate over the last ${s.trend.size} nights")
            }
            SleepRestingHr.against(s)?.let { Text(it, style = NoopType.caption, color = Palette.textSecondary) }
        }
    }
}
