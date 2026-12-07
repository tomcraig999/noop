package com.noop.personal

import com.noop.data.DailyMetric
import com.noop.data.WhoopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** What the meal views show once the strap's history has been read for the logged meals. */
data class MealAnalysis(
    val responses: List<MealResponse>,
    val unscored: Int,
    val nights: List<MealNight>,
)

/** The night figures and sleep starts the fork's comparisons are built on, keyed by the day a night ended. */
data class NightData(val nightByDay: Map<String, NightMetric>, val sleepStartByDay: Map<String, Long>)

/** Reads from the shared database for the fork's analysis screens, the weekly report and the Coach. */
object PersonalData {
    /** How far back the analyses read. */
    const val ANALYSIS_DAYS = 120L

    fun nightMetrics(days: List<DailyMetric>): Map<String, NightMetric> = days.associate {
        it.day to NightMetric(it.avgHrv, it.restingHr?.toDouble(), it.totalSleepMin, efficiencyPercent(it.efficiency), it.recovery)
    }

    /**
     * Sleep efficiency as a percentage. The database holds it as a fraction of time in bed (0.91);
     * a value above 1 is taken to be a percentage already, as the Sleep screen also allows for.
     */
    fun efficiencyPercent(stored: Double?): Double? = stored?.let { if (it <= 1.0) it * 100.0 else it }

    /** Each night's main sleep as (day it ended, start, end), epoch seconds. */
    suspend fun sleepTimes(repo: WhoopRepository, deviceId: String, zone: ZoneId): List<Triple<String, Long, Long>> =
        withContext(Dispatchers.IO) {
            val cutoff = LocalDate.now().minusDays(400L).atStartOfDay(zone).toEpochSecond()
            runCatching { repo.sleepSessionsMerged(deviceId, cutoff, System.currentTimeMillis() / 1000L + 86_400L) }
                .getOrDefault(emptyList())
                .groupBy { MealInsights.dayKey(it.endTs, zone) }
                .map { (day, sessions) ->
                    val main = sessions.maxByOrNull { it.endTs - it.startTs }!!
                    Triple(day, main.startTsAdjusted ?: main.startTs, main.endTs)
                }
        }

    /** Each night's main sleep start, filed under the day the night ended, as the daily rows are. */
    suspend fun nights(repo: WhoopRepository, deviceId: String, days: List<DailyMetric>, zone: ZoneId): NightData =
        withContext(Dispatchers.IO) {
            val cutoff = LocalDate.now().minusDays(ANALYSIS_DAYS).atStartOfDay(zone).toEpochSecond()
            val starts = runCatching {
                repo.sleepSessionsMerged(deviceId, cutoff, System.currentTimeMillis() / 1000L + 86_400L)
            }.getOrDefault(emptyList())
                .groupBy { MealInsights.dayKey(it.endTs, zone) }
                .mapValues { (_, sessions) ->
                    val main = sessions.maxByOrNull { it.endTs - it.startTs }!!
                    main.startTsAdjusted ?: main.startTs
                }
            NightData(nightMetrics(days), starts)
        }

    /** Scores every meal logged in the analysis window and joins each day's last meal to its night. */
    suspend fun meals(
        repo: WhoopRepository,
        deviceId: String,
        meals: List<MealEvent>,
        entries: List<MoveEntry>,
        nights: NightData,
        zone: ZoneId,
    ): MealAnalysis = withContext(Dispatchers.IO) {
        val cutoff = LocalDate.now().minusDays(ANALYSIS_DAYS).atStartOfDay(zone).toEpochSecond()
        val recent = meals.filter { it.at >= cutoff }.sortedBy { it.at }
        val responses = ArrayList<MealResponse>()
        var unscored = 0
        for (event in recent) {
            val minutes = runCatching {
                repo.hrBucketsUnion(
                    deviceId,
                    event.at - MealInsights.BASELINE_MINUTES * 60L,
                    event.at + MealInsights.AFTER_MINUTES * 60L,
                    bucketSeconds = 60L,
                ).map { HrMinute(it.bucket, it.avgBpm) }
            }.getOrDefault(emptyList())
            val scored = MealInsights.response(event, minutes, entries)
            if (scored != null) responses.add(scored) else unscored++
        }
        MealAnalysis(responses, unscored, MealInsights.nights(recent, nights.nightByDay, nights.sleepStartByDay, zone))
    }
}
