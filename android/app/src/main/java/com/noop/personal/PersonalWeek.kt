package com.noop.personal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.noop.analytics.LabMarkerCategory
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** One block of the personal weekly report: a heading, its headline figure, and supporting lines. */
data class WeekSection(val title: String, val headline: String, val lines: List<String>)

/**
 * The fork's side of the week: blood pressure, supplements, after-meal movement and meals, for the
 * Monday-to-Sunday week holding a given day, each against the week before.
 */
object PersonalWeek {

    /** The Monday that starts the week holding [date]. */
    fun monday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Day keys from Monday up to and including [date]. */
    fun daysSoFar(date: LocalDate): List<String> {
        val start = monday(date)
        return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(date) }.map { it.toString() }.toList()
    }

    /** The seven day keys of the week before the one holding [date]. */
    fun previousWeek(date: LocalDate): List<String> {
        val start = monday(date).minusDays(7)
        return (0L..6L).map { start.plusDays(it).toString() }
    }

    fun build(
        readings: List<BpReading>,
        target: BpTarget,
        stack: MyDayConfig,
        takenLog: Map<String, Map<String, Long>>,
        moves: List<MoveEntry>,
        meals: List<MealEvent>,
        today: LocalDate,
        use24Hour: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        /** Minute of the day now; the end of the day by default, which counts every slot as due. */
        nowMinute: Int = 24 * 60,
        /** The running part of each GPS workout, walking left out. */
        runs: List<PaceRun> = emptyList(),
        /** Day a night ended -> the minute of the day it began, with the usual bedtime, for late nights. */
        sleepStartMinuteByDay: Map<String, Int> = emptyMap(),
        usualBedtimeMinute: Int? = null,
    ): List<WeekSection> {
        val thisWeek = daysSoFar(today)
        val lastWeek = previousWeek(today)
        val out = ArrayList<WeekSection>()

        // Blood pressure
        val bpNow = BpLogic.within(readings, thisWeek.toSet(), zone)
        val bpThen = BpLogic.within(readings, lastWeek.toSet(), zone)
        BpLogic.average(bpNow)?.let { avg ->
            val lines = ArrayList<String>()
            for (period in BpPeriod.entries) {
                val inPeriod = bpNow.filter { BpLogic.period(it.takenAt, zone) == period }
                BpLogic.average(inPeriod)?.let { lines.add("${period.label}: ${it.first}/${it.second} over ${count(inPeriod.size, "reading")}") }
            }
            BpLogic.average(bpThen)?.let { lines.add("Week before: ${it.first}/${it.second} (${signed(avg.first - it.first)} systolic)") }
            when (BpLogic.withinTarget(avg, target)) {
                true -> lines.add("Inside your target of ${target.systolic}/${target.diastolic}.")
                false -> lines.add("Above your target of ${target.systolic}/${target.diastolic}.")
                null -> {}
            }
            out.add(WeekSection("Blood pressure", "${avg.first}/${avg.second}", lines))
        }

        // Supplements. Today counts only for the slots whose time has already come, so an evening
        // supplement is not a missed one in the morning.
        val todayKey = today.toString()
        fun due(day: String): List<Supplement> = when {
            day < todayKey -> stack.supplements
            day == todayKey -> stack.supplements.filter { stack.minuteFor(it.slot) <= nowMinute }
            else -> emptyList()
        }
        fun adherence(days: List<String>): Int? {
            val expected = days.sumOf { due(it).size }
            if (expected == 0) return null
            val taken = days.sumOf { day -> due(day).count { takenLog[day]?.containsKey(it.id) == true } }
            return Math.round(taken * 100.0 / expected).toInt()
        }
        adherence(thisWeek)?.let { pct ->
            val lines = ArrayList<String>()
            // A week from before the checklist was first used has nothing to compare against: every
            // item would count as missed, when in truth nothing was being recorded.
            val firstTicked = takenLog.filterValues { it.isNotEmpty() }.keys.minOrNull()
            if (firstTicked != null && firstTicked <= lastWeek.first()) adherence(lastWeek)?.let { lines.add("Week before: $it%") }
            val missed = stack.supplements
                .map { s -> s to thisWeek.count { day -> s in due(day) && takenLog[day]?.containsKey(s.id) != true } }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
            if (missed.isEmpty()) {
                lines.add("Nothing missed.")
            } else {
                lines.add("Most missed: " + missed.take(3).joinToString(", ") { "${it.first.name} (${count(it.second, "day")})" })
            }
            out.add(WeekSection("Supplements", "$pct% taken", lines))
        }

        // Movement after meals
        val movesNow = moves.filter { MovementLogic.dayKey(it.at, zone) in thisWeek }
        val movesThen = moves.filter { MovementLogic.dayKey(it.at, zone) in lastWeek }
        if (movesNow.isNotEmpty() || movesThen.isNotEmpty()) {
            fun covered(list: List<MoveEntry>, days: List<String>) =
                days.sumOf { day -> MovementLogic.mealsCovered(MovementLogic.entriesOn(list, day, zone)).size }
            val now = covered(movesNow, thisWeek)
            val lines = arrayListOf(
                "${count(movesNow.size, "burst")} logged on ${count(movesNow.map { MovementLogic.dayKey(it.at, zone) }.distinct().size, "day")}.",
            )
            // Same rule as supplements: no comparison with a week that began before logging did.
            val firstMove = moves.minOfOrNull { MovementLogic.dayKey(it.at, zone) }
            if (firstMove != null && firstMove <= lastWeek.first()) {
                lines.add("Week before: ${covered(movesThen, lastWeek)} of ${lastWeek.size * MovementLogic.DAILY_TARGET} meals.")
            }
            out.add(WeekSection("Movement after meals", "$now of ${thisWeek.size * MovementLogic.DAILY_TARGET} meals", lines))
        }

        // Meals
        val mealsNow = meals.filter { MealInsights.dayKey(it.at, zone) in thisWeek }
        if (mealsNow.isNotEmpty()) {
            val lasts = thisWeek.mapNotNull { MealInsights.lastMeal(mealsNow, it, zone) }
            val lines = ArrayList<String>()
            if (lasts.isNotEmpty()) {
                val meanMinute = lasts.map { Instant.ofEpochSecond(it.at).atZone(zone).toLocalTime().toSecondOfDay() / 60 }.average()
                lines.add("Last meal of the day, on average: ${MyDayLogic.formatMinute(Math.round(meanMinute).toInt(), use24Hour)} (${count(lasts.size, "evening")}).")
            }
            out.add(WeekSection("Meals", "${count(mealsNow.size, "meal")} logged", lines))
        }

        // Running: the running-only pace of each run, against the week before.
        fun runsIn(week: List<String>) = runs.filter { it.paceSecPerKm != null && MealInsights.dayKey(it.startMs / 1000L, zone) in week }
        fun pace(of: List<PaceRun>): Int? {
            val metres = of.sumOf { it.runMetres }
            return if (metres > 0) Math.round(of.sumOf { it.runSeconds } / (metres / 1000.0)).toInt() else null
        }
        val runsNow = runsIn(thisWeek)
        val paceNow = pace(runsNow)
        if (paceNow != null) {
            val km = String.format(java.util.Locale.US, "%.1f", runsNow.sumOf { it.runMetres } / 1000.0)
            val lines = arrayListOf("${count(runsNow.size, "run")}, $km km of running. Walking is left out.")
            pace(runsIn(lastWeek))?.let { then ->
                val diff = paceNow - then
                lines.add(
                    "Week before: ${paceLabel(then)} per km" + when {
                        diff <= -3 -> ", so ${-diff} seconds quicker this week."
                        diff >= 3 -> ", so $diff seconds slower this week."
                        else -> ", about the same."
                    },
                )
            }
            runsNow.mapNotNull { it.bestKmSeconds }.minOrNull()?.let { lines.add("Fastest kilometre: ${paceLabel(it.toInt())}.") }
            out.add(WeekSection("Running", "${paceLabel(paceNow)} per km", lines))
        }

        // Late nights this week, by the same rule as the Experiments card.
        if (usualBedtimeMinute != null) {
            val recorded = thisWeek.count { it in sleepStartMinuteByDay }
            if (recorded > 0) {
                val late = MoreExperiments.lateCount(sleepStartMinuteByDay, thisWeek, usualBedtimeMinute)
                val from = (usualBedtimeMinute + MoreExperiments.LATE_AFTER_MINUTES) % (24 * 60)
                val lines = arrayListOf("Of ${count(recorded, "night")} recorded. Late means after ${"%02d:%02d".format(from / 60, from % 60)}.")
                if (lastWeek.any { it in sleepStartMinuteByDay }) {
                    lines.add("Week before: ${MoreExperiments.lateCount(sleepStartMinuteByDay, lastWeek, usualBedtimeMinute)}.")
                }
                out.add(WeekSection("Late nights", "$late", lines))
            }
        }
        return out
    }

    /** One line for the notification: each section's title and headline. */
    fun summary(sections: List<WeekSection>): String =
        if (sections.isEmpty()) "Nothing logged this week yet." else sections.joinToString(" · ") { "${it.title} ${it.headline}" }

    /** A stable name for the week holding [date]: its Monday. */
    fun weekKey(date: LocalDate): String = monday(date).toString()

    /** Whether the report notification should go out now: Sunday from 18:00, once per week. */
    fun due(now: LocalDateTime, lastSentWeek: String?, enabled: Boolean): Boolean =
        enabled && now.dayOfWeek == DayOfWeek.SUNDAY && now.hour >= REPORT_HOUR && weekKey(now.toLocalDate()) != lastSentWeek

    const val REPORT_HOUR = 18

    private fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"
    private fun signed(n: Int) = if (n > 0) "+$n" else "$n"
}

/** Posts the weekly report notification. Checked from the fork's half-hourly background wake-up. */
object PersonalWeekNotifier {
    private const val PREFS = "personal_week"
    private const val KEY_ENABLED = "notify"
    private const val KEY_SENT = "sentWeek"
    private const val CHANNEL_ID = "personal_week"
    private const val NOTIF_ID = 5600
    private const val REQ_OPEN = 7700

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** Reads everything the report needs. Shared by the notification and the screen. */
    suspend fun sections(context: Context, repo: com.noop.data.WhoopRepository, today: LocalDate = LocalDate.now()): List<WeekSection> {
        val app = context.applicationContext
        val readings = runCatching {
            BpLogic.readings(repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
        }.getOrDefault(emptyList())
        val myDay = MyDayStore.get(app)
        val movement = MovementStore.get(app)
        val zone = java.time.ZoneId.systemDefault()
        val times = runCatching {
            (app as? com.noop.NoopApplication)?.activeDeviceId?.let { PersonalData.sleepTimes(repo, it, zone) }
        }.getOrNull().orEmpty()
        return PersonalWeek.build(
            readings, BpPrefs(app).target(), myDay.config(), myDay.log(), movement.entries(), movement.meals(),
            today, com.noop.ui.ClockPrefs.uses24Hour(app),
            nowMinute = if (today == LocalDate.now()) java.time.LocalTime.now().toSecondOfDay() / 60 else 24 * 60,
            runs = VoiceStore(app).runs(),
            sleepStartMinuteByDay = times.associate { it.first to SleepStartCheck.minuteOfDay(it.second, zone) },
            usualBedtimeMinute = SleepStartCheck.usualBedtimeMinute(times.map { it.second to it.third }, zone),
        )
    }

    suspend fun maybeNotify(context: Context, now: LocalDateTime = LocalDateTime.now()) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!PersonalWeek.due(now, prefs.getString(KEY_SENT, null), enabled(app))) return
        val repo = (app as? com.noop.NoopApplication)?.repository ?: return
        val sections = sections(app, repo, now.toLocalDate())
        // Mark the week as sent even when nothing was logged, so an empty week stays quiet instead of
        // being re-checked every half hour until midnight.
        prefs.edit().putString(KEY_SENT, PersonalWeek.weekKey(now.toLocalDate())).apply()
        if (sections.isEmpty()) return
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Weekly report", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            app, REQ_OPEN, PersonalNav.launchIntent(app, PersonalNav.ROUTE_WEEK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = PersonalWeek.summary(sections)
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(com.noop.R.drawable.ic_stat_heart)
            .setContentTitle("Your week is ready")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(NOTIF_ID, notification) }
    }
}
