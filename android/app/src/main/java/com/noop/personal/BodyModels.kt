package com.noop.personal

import kotlin.math.abs

/*
 * Body measurements (weight, body fat, lean mass) as Health Connect holds them, and the reasoning that
 * says why none are showing when none are. Plain logic with no Android types, so it is unit-tested.
 */

enum class BodyKind(val label: String, val unit: String) {
    WEIGHT("Weight", "kg"), BODY_FAT("Body fat", "%"), LEAN_MASS("Lean mass", "kg"),
    BONE_MASS("Bone mass", "kg"), BODY_WATER("Body water", "kg"), RESTING_ENERGY("Resting energy", "kcal a day"),
    ;

    companion object {
        /** The three the app's own import handles; the others are read by the Body screen alone. */
        val MAIN = listOf(WEIGHT, BODY_FAT, LEAN_MASS)
        val EXTRA = listOf(BONE_MASS, BODY_WATER, RESTING_ENERGY)
    }
}

/** One measurement as read from Health Connect. [source] is the package of the app that wrote it. */
data class BodyReading(val kind: BodyKind, val atMs: Long, val value: Double, val source: String)

/** What NOOP is allowed to read, established by asking Health Connect, never assumed. */
data class BodyAccess(
    val available: Boolean,
    /** The "Body composition" group is switched on in Data Sources. */
    val categoryOn: Boolean,
    val granted: Set<BodyKind>,
    /** Kinds whose read was allowed but threw. */
    val failed: Set<BodyKind> = emptySet(),
)

enum class BodyProblem {
    NO_HEALTH_CONNECT, NO_PERMISSION, READ_FAILED, NOTHING_STORED, WEIGHT_MISSING, STALE, NONE
}

data class BodyDiagnosis(val problem: BodyProblem, val title: String, val detail: String)

/** What was seen when today's steps were asked for. */
data class StepsCheck(
    /** The Activity group is switched on in Data Sources. */
    val categoryOn: Boolean,
    val granted: Boolean,
    val failed: Boolean,
    /** Steps recorded so far today, per app that wrote them. */
    val todayBySource: Map<String, Long>,
    /** When the newest step record of the last week ended, or null when there is none. */
    val newestMs: Long?,
)

enum class StepsProblem { GROUP_OFF, NO_PERMISSION, READ_FAILED, NOTHING_STORED, NOTHING_TODAY, NONE }

data class StepsDiagnosis(val problem: StepsProblem, val title: String, val detail: String)

data class BodyFigure(val kind: BodyKind, val latest: BodyReading, val change: Double?, val changeDays: Int?)

object BodyLogic {
    const val DAY_MS = 86_400_000L
    /** How far back the screen reads. */
    const val WINDOW_DAYS = 180
    /** A newest weight older than this is called out, since a scale in daily use would be fresher. */
    const val STALE_DAYS = 14
    /** The change shown is against the reading nearest this many days before the newest one. */
    const val CHANGE_DAYS = 30
    const val CHANGE_TOLERANCE_DAYS = 10

    private val SOURCES = mapOf(
        "com.google.android.apps.fitness" to "Google Fit",
        "com.sec.android.app.shealth" to "Samsung Health",
        "com.renpho.health" to "Renpho Health",
        "com.qingniu.renpho" to "Renpho",
        "com.fitbit.FitbitMobile" to "Fitbit",
        "com.garmin.android.apps.connectmobile" to "Garmin Connect",
        "com.withings.wiscale2" to "Withings",
        "com.google.android.apps.healthdata" to "Health Connect",
        "com.google.android.healthconnect.controller" to "Health Connect",
    )

    /** A readable name for the app that wrote a reading; an unknown app is shown by its package name. */
    fun sourceName(packageName: String): String =
        if (packageName == ScaleProtocol.DIRECT_SOURCE) "the scale, over Bluetooth"
        else if (packageName == ScaleBody.ESTIMATE_SOURCE) "worked out from the scale's resistance"
        else SOURCES[packageName] ?: if (packageName.contains("renpho", ignoreCase = true)) "Renpho" else packageName.ifEmpty { "an unnamed app" }

    fun latest(readings: List<BodyReading>, kind: BodyKind): BodyReading? = readings.filter { it.kind == kind }.maxByOrNull { it.atMs }

    fun figure(readings: List<BodyReading>, kind: BodyKind): BodyFigure? {
        val of = readings.filter { it.kind == kind }
        val newest = of.maxByOrNull { it.atMs } ?: return null
        val wanted = newest.atMs - CHANGE_DAYS * DAY_MS
        val earlier = of.filter { it.atMs < newest.atMs }
            .minByOrNull { abs(it.atMs - wanted) }
            ?.takeIf { abs(it.atMs - wanted) <= CHANGE_TOLERANCE_DAYS * DAY_MS }
        return BodyFigure(
            kind, newest,
            earlier?.let { newest.value - it.value },
            earlier?.let { ((newest.atMs - it.atMs) / DAY_MS).toInt() },
        )
    }

    /** Fat mass in kilograms, from a weight and a body-fat reading taken within a day of each other. */
    fun fatMassKg(readings: List<BodyReading>): Double? {
        val fat = latest(readings, BodyKind.BODY_FAT) ?: return null
        val weight = readings.filter { it.kind == BodyKind.WEIGHT }.minByOrNull { abs(it.atMs - fat.atMs) } ?: return null
        if (abs(weight.atMs - fat.atMs) > DAY_MS) return null
        return weight.value * fat.value / 100.0
    }

    /**
     * The first thing standing between the scale and this screen. Each answer names only what was
     * observed: that Health Connect is absent, that a permission is not held, that a read threw, or that
     * Health Connect answered and held nothing. Where the gap lies upstream of Health Connect it says so,
     * because that part cannot be seen from here.
     */
    fun diagnose(access: BodyAccess, readings: List<BodyReading>, nowMs: Long): BodyDiagnosis {
        if (!access.available) {
            return BodyDiagnosis(BodyProblem.NO_HEALTH_CONNECT, "Health Connect is not available", "This phone does not have Health Connect ready to use, so there is nothing to read from.")
        }
        if (BodyKind.WEIGHT !in access.granted) {
            val detail = if (access.categoryOn) {
                "Body composition is switched on in Data Sources, but Android has not given NOOP permission to read weight. Steps come through a different permission, which is why they work."
            } else {
                "The Body composition group is switched off for NOOP. Steps come through the Activity group, which is why they work."
            }
            return BodyDiagnosis(BodyProblem.NO_PERMISSION, "NOOP is not allowed to read weight", detail)
        }
        if (BodyKind.WEIGHT in access.failed) {
            return BodyDiagnosis(BodyProblem.READ_FAILED, "Health Connect refused the read", "NOOP has permission to read weight, but the read failed. Check again in a moment; if it keeps failing, restart the phone.")
        }
        val weight = latest(readings, BodyKind.WEIGHT)
        if (readings.none { it.kind in BodyKind.MAIN }) {
            return BodyDiagnosis(
                BodyProblem.NOTHING_STORED,
                "Health Connect holds no body measurements",
                "NOOP asked Health Connect for the last $WINDOW_DAYS days and it answered with nothing from any app. The weight has not reached Health Connect. " +
                    "Google Fit keeps its own store: open Google Fit's settings, switch on syncing with Health Connect and allow weight and body fat. Then weigh in again and return here.",
            )
        }
        if (weight == null) {
            return BodyDiagnosis(BodyProblem.WEIGHT_MISSING, "Body fat is arriving but weight is not", "Health Connect has other body measurements but no weight. Allow weight for the app that writes them, in Health Connect's own permissions.")
        }
        val age = ((nowMs - weight.atMs) / DAY_MS).toInt()
        if (age > STALE_DAYS) {
            return BodyDiagnosis(
                BodyProblem.STALE,
                "The newest weight is $age days old",
                "It was written by ${sourceName(weight.source)}. Nothing newer has reached Health Connect, so recent weigh-ins are stopping before it.",
            )
        }
        return BodyDiagnosis(BodyProblem.NONE, "Reading from Health Connect", "Newest weight written by ${sourceName(weight.source)}.")
    }

    /**
     * Why today's steps are or are not showing, in the same order the app itself applies: the group
     * must be on, the permission held, the read must work, and Health Connect must hold a record.
     */
    fun diagnoseSteps(check: StepsCheck, nowMs: Long): StepsDiagnosis {
        if (!check.granted) {
            return StepsDiagnosis(StepsProblem.NO_PERMISSION, "NOOP is not allowed to read steps", "Android is not giving NOOP permission to read steps from Health Connect.")
        }
        if (!check.categoryOn) {
            return StepsDiagnosis(StepsProblem.GROUP_OFF, "The Activity group is switched off", "NOOP holds the steps permission, but the Activity group is off in Data Sources, so it does not read them.")
        }
        if (check.failed) {
            return StepsDiagnosis(StepsProblem.READ_FAILED, "Health Connect refused the steps read", "NOOP is allowed to read steps, but the read failed. Check again in a moment.")
        }
        val today = check.todayBySource.values.maxOrNull() ?: 0L
        if (today > 0L) {
            val by = check.todayBySource.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} from ${sourceName(it.key)}" }
            return StepsDiagnosis(StepsProblem.NONE, "$today steps today", "Health Connect holds $by. Where two apps count the same walking, NOOP takes the larger, not the sum.")
        }
        val newest = check.newestMs
            ?: return StepsDiagnosis(StepsProblem.NOTHING_STORED, "Health Connect holds no steps", "No app has written steps to Health Connect in the last week, so the gap is before Health Connect, in the app that counts them.")
        val hours = ((nowMs - newest) / 3_600_000L).toInt()
        val age = if (hours < 48) "$hours hours" else "${hours / 24} days"
        return StepsDiagnosis(StepsProblem.NOTHING_TODAY, "No steps in Health Connect today", "The newest step record ended $age ago. The app that counts steps has not written today's yet.")
    }

    /** Readings grouped by local day number, newest day first, for the history list. */
    fun byDay(readings: List<BodyReading>, zoneOffsetMs: Long): List<Pair<Long, Map<BodyKind, BodyReading>>> =
        readings.groupBy { Math.floorDiv(it.atMs + zoneOffsetMs, DAY_MS) }
            .map { (day, list) -> day to list.groupBy { it.kind }.mapValues { e -> e.value.maxByOrNull { it.atMs }!! } }
            .sortedByDescending { it.first }

    fun number(value: Double): String = String.format(java.util.Locale.US, "%.1f", value)

    /** A reading as shown: resting energy is a whole number of kilocalories, the rest keep one decimal. */
    fun shown(kind: BodyKind, value: Double): String =
        if (kind == BodyKind.RESTING_ENERGY) Math.round(value).toString() else number(value)

    fun signed(value: Double): String = (if (value > 0.049) "+" else if (value < -0.049) "−" else "±") + number(abs(value))
}
