package com.noop.personal

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One supplement's nights after days it was taken, against nights after days it was not. */
data class SupplementExperiment(
    val supplement: Supplement,
    val takenDays: Int,
    val skippedDays: Int,
    /** First column: nights after taking it. Second: nights after not. */
    val rows: List<NightSplitRow>,
) {
    val ready: Boolean get() = takenDays >= MealInsights.MIN_GROUP && skippedDays >= MealInsights.MIN_GROUP
}

/** Morning blood pressure after nights on either side of the wearer's own median for one figure. */
data class BpNightRow(
    val label: String,
    /** e.g. "Longer" / "Shorter". */
    val highName: String,
    val lowName: String,
    val high: Pair<Int, Int>?,
    val highCount: Int,
    val low: Pair<Int, Int>?,
    val lowCount: Int,
) {
    val ready: Boolean get() = highCount >= MealInsights.MIN_GROUP && lowCount >= MealInsights.MIN_GROUP
}

/** Nights divided by how bright the two hours before sleep were. */
data class LightSplit(
    val brighterNights: Int,
    val dimmerNights: Int,
    /** First column: brighter evenings. Second: dimmer. */
    val rows: List<NightSplitRow>,
    /** The lowest and highest evening level seen, in the sensor's own uncalibrated units. */
    val lowest: Double,
    val highest: Double,
) {
    val ready: Boolean get() = brighterNights >= MealInsights.MIN_GROUP && dimmerNights >= MealInsights.MIN_GROUP
    /** True when every evening read the same, which means the reading carries no information. */
    val flat: Boolean get() = highest - lowest < 1.0
}

/**
 * The comparisons on the Experiments screen. Like the meal figures, each sets two groups of the
 * wearer's own days side by side. None of them can show cause, and the screen says so.
 */
object Experiments {

    /**
     * For each supplement in the stack: the nights that followed days it was ticked, against the
     * nights that followed days it was not. Only days on which the wearer ticked at least one thing
     * count as "not taken"; a day with no ticks at all is a day the list was not used, and says
     * nothing either way. A night's figures are stored under the day it ended, so a supplement taken
     * on a day is read against the following day's row.
     */
    fun supplements(
        stack: MyDayConfig,
        log: Map<String, Map<String, Long>>,
        nightByDay: Map<String, NightMetric>,
        today: LocalDate,
    ): List<SupplementExperiment> {
        val todayKey = today.toString()
        val usedDays = log.filter { (day, ticks) -> day < todayKey && ticks.isNotEmpty() }
        return stack.supplements.map { s ->
            val taken = ArrayList<NightMetric>()
            val skipped = ArrayList<NightMetric>()
            for ((day, ticks) in usedDays) {
                val next = runCatching { LocalDate.parse(day).plusDays(1).toString() }.getOrNull() ?: continue
                val night = nightByDay[next] ?: continue
                if (ticks.containsKey(s.id)) taken.add(night) else skipped.add(night)
            }
            SupplementExperiment(s, taken.size, skipped.size, MealInsights.nightRows(taken, skipped, withRecovery = true))
        }
    }

    /** What to say about one supplement before its figures are worth showing. */
    fun supplementStatus(e: SupplementExperiment): String = when {
        e.ready -> "${e.takenDays} nights after taking it, ${e.skippedDays} after not."
        e.takenDays == 0 && e.skippedDays == 0 -> "No nights to read yet."
        e.skippedDays == 0 -> "Taken on all ${e.takenDays} logged days, so there is nothing to compare it with. Leave it out for at least ${MealInsights.MIN_GROUP} days to test it."
        e.takenDays == 0 -> "Not ticked on any logged day yet."
        else -> "Needs ${MealInsights.MIN_GROUP} nights on each side. So far: ${e.takenDays} after taking it, ${e.skippedDays} after not."
    }

    /**
     * Morning blood pressure set against the night before it. A night's figures and that morning's
     * reading share a day, because a night is stored under the day it ends. For each figure the days
     * are divided at the wearer's own median and the morning readings on each side are averaged.
     */
    fun bloodPressure(
        readings: List<BpReading>,
        nightByDay: Map<String, NightMetric>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<BpNightRow> {
        val mornings = readings
            .filter { BpLogic.period(it.takenAt, zone) == BpPeriod.MORNING }
            .groupBy { BpLogic.dayKey(it.takenAt, zone) }
        fun row(label: String, highName: String, lowName: String, pick: (NightMetric) -> Double?): BpNightRow {
            val days = mornings.keys.mapNotNull { day -> nightByDay[day]?.let(pick)?.let { day to it } }
            if (days.isEmpty()) return BpNightRow(label, highName, lowName, null, 0, null, 0)
            val median = MealInsights.median(days.map { it.second })
            val (high, low) = days.partition { it.second > median }
            fun avg(side: List<Pair<String, Double>>) = BpLogic.average(side.flatMap { mornings[it.first].orEmpty() })
            return BpNightRow(label, highName, lowName, avg(high), high.size, avg(low), low.size)
        }
        return listOf(
            row("Sleep", "Longer", "Shorter") { it.sleepMinutes },
            row("HRV", "Higher", "Lower") { it.hrv },
            row("Resting HR", "Higher", "Lower") { it.restingHr },
        )
    }

    const val LIGHT_WINDOW_MINUTES = 120
    /** Fewest ten-minute readings in the window before an evening is scored. */
    const val LIGHT_MIN_BUCKETS = 6

    /**
     * The mean light level over the [LIGHT_WINDOW_MINUTES] before sleep began, or null when the strap
     * reported too little of it. [levels] maps a ten-minute bucket's start (epoch seconds) to its mean.
     */
    fun eveningLevel(levels: Map<Long, Double>, sleepStart: Long): Double? {
        val from = sleepStart - LIGHT_WINDOW_MINUTES * 60L
        val inWindow = levels.filterKeys { it >= from && it < sleepStart }.values
        return if (inWindow.size >= LIGHT_MIN_BUCKETS) inWindow.average() else null
    }

    /**
     * Nights divided at the wearer's own median evening light level. The sensor is uncalibrated and
     * often under a sleeve, so only "brighter than your usual" against "dimmer" is claimed, never an
     * amount of light. null when no evening could be scored.
     */
    fun light(
        levels: Map<Long, Double>,
        sleepStartByDay: Map<String, Long>,
        nightByDay: Map<String, NightMetric>,
    ): LightSplit? {
        val scored = sleepStartByDay.mapNotNull { (day, start) ->
            val level = eveningLevel(levels, start) ?: return@mapNotNull null
            val night = nightByDay[day] ?: return@mapNotNull null
            level to night
        }
        if (scored.isEmpty()) return null
        val median = MealInsights.median(scored.map { it.first })
        val (brighter, dimmer) = scored.partition { it.first > median }
        return LightSplit(
            brighter.size, dimmer.size,
            MealInsights.nightRows(brighter.map { it.second }, dimmer.map { it.second }),
            scored.minOf { it.first }, scored.maxOf { it.first },
        )
    }
}

/**
 * Collects the strap's ambient-light reading as records are synced: one mean per ten minutes, for
 * the evening and night hours only. This is instrumentation. The value is a raw sensor word whose
 * scale is not established, read from a record offset documented for the WHOOP 4.0's v12/v24 layout
 * and not otherwise validated; nothing else in the app reads it.
 */
object LightBuckets {
    const val BUCKET_SECONDS = 600L
    const val RETENTION_DAYS = 120L
    /** Frame-absolute offset of the ambient-light word in a WHOOP 4.0 v12/v24 stored record. */
    const val AMBIENT_OFFSET = 74
    /** Frame-absolute offset of the skin-contact byte; zero means the strap was off the wrist. */
    const val CONTACT_OFFSET = 55
    val VERSIONS: Set<Int> = setOf(12, 24)

    /** Whether a local hour is kept: late afternoon through the small hours. */
    fun keepsHour(hour: Int): Boolean = hour >= 17 || hour < 4

    /** The light word from a stored record, or null when the strap was off the wrist or the frame is short. */
    fun read(frame: ByteArray): Int? {
        if (frame.size <= AMBIENT_OFFSET + 1) return null
        if (frame[CONTACT_OFFSET].toInt() == 0) return null
        return (frame[AMBIENT_OFFSET].toInt() and 0xFF) or ((frame[AMBIENT_OFFSET + 1].toInt() and 0xFF) shl 8)
    }

    fun bucketOf(ts: Long): Long = ts - Math.floorMod(ts, BUCKET_SECONDS)

    /** "bucket:sum:count;…" — compact, since a season of evenings is several thousand buckets. */
    fun encode(buckets: Map<Long, Pair<Long, Int>>, nowSeconds: Long): String {
        val cutoff = nowSeconds - RETENTION_DAYS * 86_400L
        return buckets.filterKeys { it >= cutoff }.toSortedMap().entries.joinToString(";") { (b, v) -> "$b:${v.first}:${v.second}" }
    }

    fun decode(raw: String?): Map<Long, Pair<Long, Int>> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = HashMap<Long, Pair<Long, Int>>()
        for (part in raw.split(';')) {
            val f = part.split(':')
            if (f.size != 3) continue
            val b = f[0].toLongOrNull() ?: continue
            val sum = f[1].toLongOrNull() ?: continue
            val n = f[2].toIntOrNull() ?: continue
            if (n > 0) out[b] = sum to n
        }
        return out
    }

    fun means(buckets: Map<Long, Pair<Long, Int>>): Map<Long, Double> = buckets.mapValues { it.value.first.toDouble() / it.value.second }

    fun hourOf(ts: Long, zone: ZoneId): Int = Instant.ofEpochSecond(ts).atZone(zone).hour
}
