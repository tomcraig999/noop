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
    /** Overnight fasts, each joined to the night that followed it. */
    val fasts: List<Fast> = emptyList(),
    /** Nights left out because the wearer answered that they felt ill. */
    val sickNights: Int = 0,
)

/** The night figures and sleep starts the fork's comparisons are built on, keyed by the day a night ended. */
data class NightData(
    /** Night figures with the nights of [sickDays] taken out. */
    val nightByDay: Map<String, NightMetric>,
    val sleepStartByDay: Map<String, Long>,
    /** Days the wearer answered that they felt ill, within the nights read. */
    val sickDays: Set<String> = emptySet(),
)

/** Every journal answer as question -> the days it was answered yes, and no. */
data class JournalAnswers(val yes: Map<String, Set<String>>, val no: Map<String, Set<String>>) {
    val sickDays: Set<String> get() = yes.filterKeys { SickDays.isSickQuestion(it) }.values.flatten().toSet()
}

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
            val all = nightMetrics(days)
            val sick = journalAnswers(repo).sickDays.filter { it in all }.toSet()
            NightData(all - sick, starts, sick)
        }

    /**
     * The journal as the comparisons read it: the app's own journal and the imported WHOOP one, by the
     * exact question asked. An answer is filed under the day after the day it describes, which is the
     * day that night's figures are stored under, so the two share a key.
     */
    suspend fun journalAnswers(repo: WhoopRepository): JournalAnswers = withContext(Dispatchers.IO) {
        val rows = runCatching { repo.journal(com.noop.ui.JOURNAL_DEVICE_ID, "0000-01-01", "9999-12-31") }.getOrDefault(emptyList()) +
            runCatching { repo.journal("my-whoop", "0000-01-01", "9999-12-31") }.getOrDefault(emptyList())
        val yes = HashMap<String, MutableSet<String>>()
        val no = HashMap<String, MutableSet<String>>()
        for (r in rows) (if (r.answeredYes) yes else no).getOrPut(r.question) { HashSet() }.add(r.day)
        // A day answered both ways (once imported, once by hand) is taken as yes.
        JournalAnswers(yes, no.mapValues { (q, days) -> days - yes[q].orEmpty() })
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
        MealAnalysis(
            responses, unscored, MealInsights.nights(recent, nights.nightByDay, nights.sleepStartByDay, zone),
            fasts = MoreExperiments.fasts(recent, nights.nightByDay, zone),
            sickNights = nights.sickDays.size,
        )
    }
}
