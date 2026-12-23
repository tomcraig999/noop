package com.noop.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodyTest {
    private val day = BodyLogic.DAY_MS
    private val now = 400 * day
    private val all = BodyKind.entries.toSet()
    private fun weight(daysAgo: Int, kg: Double, source: String = "com.google.android.apps.fitness") = BodyReading(BodyKind.WEIGHT, now - daysAgo * day, kg, source)
    private fun fat(daysAgo: Int, pct: Double) = BodyReading(BodyKind.BODY_FAT, now - daysAgo * day, pct, "com.renpho.health")

    @Test fun eachBlockerIsNamedInOrder() {
        fun problem(access: BodyAccess, readings: List<BodyReading> = emptyList()) = BodyLogic.diagnose(access, readings, now).problem
        assertEquals(BodyProblem.NO_HEALTH_CONNECT, problem(BodyAccess(false, false, emptySet())))
        assertEquals(BodyProblem.NO_PERMISSION, problem(BodyAccess(true, false, emptySet())))
        assertEquals(BodyProblem.NO_PERMISSION, problem(BodyAccess(true, true, setOf(BodyKind.BODY_FAT))))
        assertEquals(BodyProblem.READ_FAILED, problem(BodyAccess(true, true, all, setOf(BodyKind.WEIGHT))))
        assertEquals(BodyProblem.NOTHING_STORED, problem(BodyAccess(true, true, all)))
        assertEquals(BodyProblem.WEIGHT_MISSING, problem(BodyAccess(true, true, all), listOf(fat(1, 18.0))))
        assertEquals(BodyProblem.STALE, problem(BodyAccess(true, true, all), listOf(weight(20, 80.0))))
        assertEquals(BodyProblem.NONE, problem(BodyAccess(true, true, all), listOf(weight(2, 80.0))))
    }

    @Test fun diagnosisSaysOnlyWhatWasSeen() {
        // Permission missing: the text must not blame the scale's app, which was never consulted.
        val off = BodyLogic.diagnose(BodyAccess(true, false, emptySet()), emptyList(), now)
        assertTrue(off.detail.contains("switched off"))
        val on = BodyLogic.diagnose(BodyAccess(true, true, emptySet()), emptyList(), now)
        assertTrue(on.detail.contains("has not given NOOP permission"))
        // Nothing stored: the gap is placed before Health Connect, and no app is accused by name of failing.
        val empty = BodyLogic.diagnose(BodyAccess(true, true, all), emptyList(), now)
        assertTrue(empty.detail.contains("has not reached Health Connect"))
        val ok = BodyLogic.diagnose(BodyAccess(true, true, all), listOf(weight(1, 80.0, "com.renpho.health")), now)
        assertEquals("Newest weight written by Renpho Health.", ok.detail)
    }

    @Test fun changeIsAgainstTheReadingNearestThirtyDaysBack() {
        val readings = listOf(weight(0, 79.0), weight(3, 79.6), weight(28, 80.5), weight(60, 82.0))
        val figure = BodyLogic.figure(readings, BodyKind.WEIGHT)!!
        assertEquals(79.0, figure.latest.value, 0.0)
        assertEquals(-1.5, figure.change!!, 1e-9)
        assertEquals(28, figure.changeDays)
        // Nothing within ten days of the thirty-day mark: no change is claimed.
        val sparse = BodyLogic.figure(listOf(weight(0, 79.0), weight(3, 79.6), weight(90, 84.0)), BodyKind.WEIGHT)!!
        assertNull(sparse.change)
        assertNull(BodyLogic.figure(readings, BodyKind.LEAN_MASS))
    }

    @Test fun fatMassNeedsWeightAndFatFromTheSameWeighIn() {
        assertEquals(16.0, BodyLogic.fatMassKg(listOf(weight(1, 80.0), fat(1, 20.0)))!!, 1e-9)
        assertNull(BodyLogic.fatMassKg(listOf(weight(9, 80.0), fat(1, 20.0))))
        assertNull(BodyLogic.fatMassKg(listOf(weight(1, 80.0))))
    }

    @Test fun historyGroupsByLocalDayNewestFirst() {
        val hour = 3_600_000L
        // 23:30 UTC on day 10 is already day 11 one hour east.
        val late = BodyReading(BodyKind.WEIGHT, 10 * day + 23 * hour + 1_800_000L, 80.0, "a")
        val early = BodyReading(BodyKind.WEIGHT, 10 * day + 6 * hour, 81.0, "a")
        val fatSame = BodyReading(BodyKind.BODY_FAT, 10 * day + 6 * hour + 5, 19.0, "a")
        val days = BodyLogic.byDay(listOf(late, early, fatSame), hour)
        assertEquals(listOf(11L, 10L), days.map { it.first })
        assertEquals(81.0, days[1].second[BodyKind.WEIGHT]!!.value, 0.0)
        assertEquals(19.0, days[1].second[BodyKind.BODY_FAT]!!.value, 0.0)
        assertEquals(1, BodyLogic.byDay(listOf(late, early), 0L).size)
    }

    @Test fun sourcesAndNumbersReadPlainly() {
        assertEquals("Google Fit", BodyLogic.sourceName("com.google.android.apps.fitness"))
        assertEquals("Renpho", BodyLogic.sourceName("com.some.renpho.fork"))
        assertEquals("org.example.scale", BodyLogic.sourceName("org.example.scale"))
        assertEquals("−1.5", BodyLogic.signed(-1.5))
        assertEquals("+0.4", BodyLogic.signed(0.4))
        assertEquals("±0.0", BodyLogic.signed(0.02))
    }

    @Test fun stepsBlockersAreNamedInTheOrderTheAppAppliesThem() {
        val hour = 3_600_000L
        fun check(on: Boolean = true, granted: Boolean = true, failed: Boolean = false, today: Map<String, Long> = emptyMap(), newest: Long? = null) =
            BodyLogic.diagnoseSteps(StepsCheck(on, granted, failed, today, newest), now)
        assertEquals(StepsProblem.NO_PERMISSION, check(on = false, granted = false).problem)
        assertEquals(StepsProblem.GROUP_OFF, check(on = false).problem)
        assertEquals(StepsProblem.READ_FAILED, check(failed = true).problem)
        assertEquals(StepsProblem.NOTHING_STORED, check().problem)
        val stale = check(newest = now - 30 * hour)
        assertEquals(StepsProblem.NOTHING_TODAY, stale.problem)
        assertTrue(stale.detail.contains("30 hours ago"))
        assertTrue(check(newest = now - 96 * hour).detail.contains("4 days ago"))
        // Two apps counting the same walk: the larger is shown, never the sum.
        val ok = check(today = mapOf("com.google.android.apps.fitness" to 4200L, "com.sec.android.app.shealth" to 3900L), newest = now)
        assertEquals(StepsProblem.NONE, ok.problem)
        assertEquals("4200 steps today", ok.title)
        assertTrue(ok.detail.startsWith("Health Connect holds 4200 from Google Fit, 3900 from Samsung Health."))
    }
}

class PersonalKeyMetricsTest {
    private fun row(day: String, value: Double, device: String = "health-connect") = com.noop.data.MetricSeriesRow(device, day, "body_fat", value)

    @Test fun bodyFatTileJoinsAfterWeightAndOnlyOnce() {
        val start = com.noop.ui.KeyMetric.defaultOrder
        val added = PersonalKeyMetrics.withBodyFat(start)
        assertEquals(start.indexOf(com.noop.ui.KeyMetric.WEIGHT) + 1, added.indexOf(com.noop.ui.KeyMetric.BODY_FAT))
        assertEquals(start.size + 1, added.size)
        assertEquals(added, PersonalKeyMetrics.withBodyFat(added))
        val noWeight = listOf(com.noop.ui.KeyMetric.CHARGE, com.noop.ui.KeyMetric.HRV)
        assertEquals(noWeight + com.noop.ui.KeyMetric.BODY_FAT, PersonalKeyMetrics.withBodyFat(noWeight))
        // The saved layout reads back with the tile in it.
        assertEquals(added, com.noop.ui.KeyMetricPrefs.decodeEnabled(com.noop.ui.KeyMetricPrefs.encode(added)))
    }

    @Test fun newestReadingWinsAndTheTrendIsInDateOrder() {
        val tile = PersonalKeyMetrics.bodyFat(listOf(row("2026-12-21", 18.9), row("2026-12-23", 18.4), row("2026-12-19", 19.2), row("2026-12-20", 0.0), row("2026-12-22", 140.0)))!!
        assertEquals(18.4, tile.percent, 0.0)
        assertEquals("2026-12-23", tile.day)
        assertEquals(listOf(19.2, 18.9, 18.4), tile.trend)
        assertNull(PersonalKeyMetrics.bodyFat(emptyList()))
    }

    @Test fun captionSaysWhenItWasMeasured() {
        val today = java.time.LocalDate.of(2026, 12, 23)
        assertEquals("Today", PersonalKeyMetrics.measuredOn("2026-12-23", today))
        assertEquals("Yesterday", PersonalKeyMetrics.measuredOn("2026-12-22", today))
        assertEquals("14 Dec", PersonalKeyMetrics.measuredOn("2026-12-14", today))
        assertNull(PersonalKeyMetrics.measuredOn("not a day", today))
    }

    @Test fun extraMeasurementsDoNotMaskAMissingWeight() {
        val all = BodyKind.entries.toSet()
        val boneOnly = listOf(BodyReading(BodyKind.BONE_MASS, 1L, 3.1, "a"))
        assertEquals(BodyProblem.NOTHING_STORED, BodyLogic.diagnose(BodyAccess(true, true, all), boneOnly, 2L).problem)
        assertEquals("1684", BodyLogic.shown(BodyKind.RESTING_ENERGY, 1684.4))
        assertEquals("3.1", BodyLogic.shown(BodyKind.BONE_MASS, 3.1))
    }
}
