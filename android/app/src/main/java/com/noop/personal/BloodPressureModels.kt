package com.noop.personal

import com.noop.analytics.LabMarkerCategory
import com.noop.data.LabMarkerRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * BloodPressureModels.kt — the pure model behind the fork-only blood pressure log.
 *
 * Readings are stored in the existing `labMarker` table, using the Lab Book's own marker keys
 * (bp_systolic, bp_diastolic, resting_pulse), device id and source. So there is no schema change, the
 * readings are in the app's backup, the Lab Book shows them, and the table's daily projection puts
 * them in Explore / Compare with no extra work. One reading is two or three rows sharing a `takenAt`.
 *
 * Non-clinical, like the Lab Book: nothing here defines a normal range. The only "target" is one the
 * wearer types in themselves. The limits in [validate] are typing-error guards, not medical ones.
 */

/** Matches the Lab Book editor's device id, so both screens read and write the same rows. */
const val BP_DEVICE_ID = "my-whoop"
const val BP_SOURCE = "manual"

/** One reading: the paired rows folded back together. [rowIds] are what a delete removes. */
data class BpReading(
    val takenAt: Long, // epoch seconds
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int?,
    val note: String?,
    val rowIds: List<String>,
)

enum class BpPeriod(val label: String) { MORNING("Morning"), EVENING("Evening") }

/** A user-entered upper limit pair. 0 means not set. */
data class BpTarget(val systolic: Int = 0, val diastolic: Int = 0) {
    val isSet: Boolean get() = systolic > 0 && diastolic > 0
}

object BpLogic {
    const val KEY_SYSTOLIC = "bp_systolic"
    const val KEY_DIASTOLIC = "bp_diastolic"
    const val KEY_PULSE = "resting_pulse"

    /** Hours [MORNING_START, MORNING_END) count as a morning reading; everything else is evening. */
    private const val MORNING_START_HOUR = 3
    private const val MORNING_END_HOUR = 14

    /** null when the entry is usable, else a short message saying what to fix. */
    fun validate(systolic: Int?, diastolic: Int?, pulse: Int?): String? = when {
        systolic == null || diastolic == null -> "Enter both numbers"
        systolic !in 50..300 -> "Systolic should be between 50 and 300"
        diastolic !in 30..200 -> "Diastolic should be between 30 and 200"
        diastolic >= systolic -> "Systolic should be the higher number"
        pulse != null && pulse !in 25..250 -> "Pulse should be between 25 and 250"
        else -> null
    }

    /** Mean of one or two values, rounded half up. */
    fun mean(first: Int, second: Int?): Int = if (second == null) first else Math.round((first + second) / 2.0).toInt()

    fun dayKey(takenAt: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochSecond(takenAt).atZone(zone).toLocalDate().toString()

    fun period(takenAt: Long, zone: ZoneId = ZoneId.systemDefault()): BpPeriod {
        val hour = Instant.ofEpochSecond(takenAt).atZone(zone).hour
        return if (hour in MORNING_START_HOUR until MORNING_END_HOUR) BpPeriod.MORNING else BpPeriod.EVENING
    }

    /**
     * The rows for one reading. Ids are derived from the key and the instant, so saving again at the
     * same second replaces the reading instead of adding a second one.
     */
    fun rows(
        takenAt: Long,
        systolic: Int,
        diastolic: Int,
        pulse: Int?,
        note: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<LabMarkerRow> {
        val day = dayKey(takenAt, zone)
        val cleanNote = note?.trim()?.ifEmpty { null }
        fun row(key: String, value: Int, unit: String) = LabMarkerRow(
            id = "$key-$takenAt-bp",
            deviceId = BP_DEVICE_ID,
            markerKey = key,
            category = LabMarkerCategory.BLOOD_PRESSURE.raw,
            day = day,
            takenAt = takenAt,
            value = value.toDouble(),
            valueText = null,
            unit = unit,
            source = BP_SOURCE,
            note = cleanNote,
            referenceText = null,
        )
        return buildList {
            add(row(KEY_SYSTOLIC, systolic, "mmHg"))
            add(row(KEY_DIASTOLIC, diastolic, "mmHg"))
            if (pulse != null) add(row(KEY_PULSE, pulse, "bpm"))
        }
    }

    /**
     * Fold marker rows back into readings, newest first. Rows pair by instant; an instant without
     * both a systolic and a diastolic value is not a blood pressure reading and is skipped (a lone
     * resting pulse logged from the Lab Book, for example).
     */
    fun readings(rows: List<LabMarkerRow>): List<BpReading> =
        rows.groupBy { it.takenAt }
            .mapNotNull { (takenAt, group) ->
                val sys = group.firstOrNull { it.markerKey == KEY_SYSTOLIC }?.value ?: return@mapNotNull null
                val dia = group.firstOrNull { it.markerKey == KEY_DIASTOLIC }?.value ?: return@mapNotNull null
                val pulse = group.firstOrNull { it.markerKey == KEY_PULSE }?.value
                BpReading(
                    takenAt = takenAt,
                    systolic = Math.round(sys).toInt(),
                    diastolic = Math.round(dia).toInt(),
                    pulse = pulse?.let { Math.round(it).toInt() },
                    note = group.firstNotNullOfOrNull { it.note },
                    rowIds = group.map { it.id },
                )
            }
            .sortedByDescending { it.takenAt }

    /** Mean systolic / diastolic of [readings], or null when there are none. */
    fun average(readings: List<BpReading>): Pair<Int, Int>? {
        if (readings.isEmpty()) return null
        return Math.round(readings.map { it.systolic }.average()).toInt() to
            Math.round(readings.map { it.diastolic }.average()).toInt()
    }

    /** Readings whose local day is in [days]. */
    fun within(readings: List<BpReading>, days: Set<String>, zone: ZoneId = ZoneId.systemDefault()): List<BpReading> =
        readings.filter { dayKey(it.takenAt, zone) in days }

    /** Morning and evening averages over [days]. A period with no readings is absent from the map. */
    fun periodAverages(
        readings: List<BpReading>,
        days: Set<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Map<BpPeriod, Pair<Int, Int>> {
        val recent = within(readings, days, zone)
        return BpPeriod.entries.mapNotNull { p ->
            average(recent.filter { period(it.takenAt, zone) == p })?.let { p to it }
        }.toMap()
    }

    /** Which periods have a reading on [day]. Drives the My Day checklist. */
    fun loggedPeriods(readings: List<BpReading>, day: String, zone: ZoneId = ZoneId.systemDefault()): Set<BpPeriod> =
        readings.filter { dayKey(it.takenAt, zone) == day }.map { period(it.takenAt, zone) }.toSet()

    /** The latest reading in [period] on [day], if any. */
    fun latestIn(readings: List<BpReading>, day: String, period: BpPeriod, zone: ZoneId = ZoneId.systemDefault()): BpReading? =
        readings.filter { dayKey(it.takenAt, zone) == day && period(it.takenAt, zone) == period }.maxByOrNull { it.takenAt }

    /**
     * One mean per day for the trend chart, oldest first, days with no reading left out. Returns
     * (systolic series, diastolic series), equal in length.
     */
    fun dailySeries(
        readings: List<BpReading>,
        days: List<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Pair<List<Double>, List<Double>> {
        val byDay = readings.groupBy { dayKey(it.takenAt, zone) }
        val sys = ArrayList<Double>()
        val dia = ArrayList<Double>()
        for (day in days) {
            val group = byDay[day] ?: continue
            sys.add(group.map { it.systolic }.average())
            dia.add(group.map { it.diastolic }.average())
        }
        return sys to dia
    }

    /** true when the average is at or under both of the wearer's own limits; null when no target is set. */
    fun withinTarget(average: Pair<Int, Int>?, target: BpTarget): Boolean? {
        if (average == null || !target.isSet) return null
        return average.first <= target.systolic && average.second <= target.diastolic
    }

    /** The [count] day keys ending at [today], oldest first. */
    fun lastDays(today: LocalDate, count: Int): List<String> =
        (count - 1 downTo 0).map { today.minusDays(it.toLong()).toString() }

    /** Which My Day slot a period belongs to. */
    fun slotFor(period: BpPeriod): DaySlot = if (period == BpPeriod.MORNING) DaySlot.MORNING else DaySlot.EVENING

    fun periodFor(slot: DaySlot): BpPeriod? = when (slot) {
        DaySlot.MORNING -> BpPeriod.MORNING
        DaySlot.EVENING -> BpPeriod.EVENING
        DaySlot.MIDDAY -> null
    }
}
