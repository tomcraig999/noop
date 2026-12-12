package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ProfileStore
import com.noop.ui.ScreenScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val HRR_LOOKBACK_DAYS = 120L
private const val HRR_MAX_WORKOUTS = 60

private data class HrrRow(val sport: String, val endTs: Long, val result: HrrResult, val cardio: Boolean)
private data class HrrData(val rows: List<HrrRow>, val unread: Int, val hrMax: Int, val routes: List<RouteGroup>)

/**
 * Heart rate recovery: for each recent workout, how far heart rate fell in the one, two and three
 * minutes after the effort stopped. Read from the strap's stored second-by-second heart rate.
 */
@Composable
fun HrrScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    var data by remember { mutableStateOf<HrrData?>(null) }

    LaunchedEffect(Unit) {
        val hrMax = runCatching { ProfileStore.from(context).hrMax }.getOrDefault(0)
        data = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis() / 1000L
            val deviceId = viewModel.activeStrapId
            val all = runCatching { viewModel.repo.workoutsUnion(deviceId, now - HRR_LOOKBACK_DAYS * 86_400L, now) }
                .getOrDefault(emptyList())
            val routes = RouteBenchmark.groups(RouteBenchmark.runs(all))
            val workouts = all
                .filterNot { WorkoutGuard.isSuspect(it) }
                .filter { it.endTs - it.startTs >= HrrLogic.MIN_WORKOUT_SECONDS && it.endTs <= now - 240L }
                .filterNot { RecoveryActivities.isRecovery(it.sport) }
                .sortedByDescending { it.endTs }
                .take(HRR_MAX_WORKOUTS)
            val rows = ArrayList<HrrRow>()
            var unread = 0
            for (w in workouts) {
                val samples = runCatching {
                    viewModel.repo.hrSamplesUnion(deviceId, w.endTs - HrrLogic.SEARCH_BEFORE - 10L, w.endTs + HrrLogic.SEARCH_AFTER + 200L)
                }.getOrDefault(emptyList()).map { HrPoint(it.ts, it.bpm) }
                val result = HrrLogic.compute(samples, w.endTs)
                if (result == null) unread++ else rows.add(HrrRow(w.sport, w.endTs, result, HrrLogic.isCardio(result.peak, hrMax)))
            }
            HrrData(rows, unread, hrMax, routes)
        }
    }

    ScreenScaffold(title = "Cardio fitness", subtitle = "Your usual route, and how fast your heart settles") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            val d = data
            if (d == null) {
                NoopCard { Text("Reading your workouts…", style = NoopType.subhead, color = Palette.textSecondary) }
            } else {
                val cardio = d.rows.filter { it.cardio }
                RunningPaceCard()
                RouteCard(d.routes, zone)
                LatestCard(cardio, zone)
                if (d.rows.isNotEmpty()) HistoryCard(d.rows, zone)
                if (d.unread > 0) {
                    Text(
                        "${d.unread} workout${if (d.unread == 1) "" else "s"} could not be read: the strap has no second-by-second heart rate around the end.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Getting a figure you can trust")
                    Text(
                        "Stop completely and stand still for three minutes. Walking on, sitting down or stopping in stages " +
                            "all change the number, so do it the same way each time.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Text(
                        "A bigger drop is better. It tends to grow as you get fitter and shrink when you are tired, hot, " +
                            "dehydrated or short of sleep. Compare it with your own earlier sessions of the same kind.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Text(
                        "The drop is measured from the last moment you were at your peak near the end of the workout, " +
                            "not from the time the workout was logged as ending. Sessions that peak below " +
                            "${Math.round(HrrLogic.CARDIO_SHARE * 100)}% of your maximum heart rate are listed but left out of the headline.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LatestCard(cardio: List<HrrRow>, zone: ZoneId) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Heart rate recovery · latest cardio session")
            val latest = cardio.firstOrNull()
            if (latest == null) {
                Text("No cardio session to read yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "It appears after a run, ride or similar effort has synced from the strap.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.weight(1f)) {
                    Text("${latest.result.drop60}", style = NoopType.title1, color = Palette.textPrimary)
                    Gap(6.dp)
                    Text("bpm in the first minute", style = NoopType.subhead, color = Palette.textTertiary)
                }
                // Oldest to newest, so the line reads left to right in time.
                Sparkline(cardio.take(12).reversed().mapNotNull { it.result.drop60?.toDouble() }, description = "First-minute recovery over recent cardio sessions")
            }
            Text(
                "${latest.sport}, ${dayLabel(latest.endTs, zone)}. Peak ${latest.result.peak} bpm" +
                    (latest.result.drop120?.let { ", down $it after two minutes" } ?: "") +
                    (latest.result.drop180?.let { " and $it after three" } ?: "") + ".",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            HrrLogic.trendText(cardio.mapNotNull { it.result.drop60 })?.let {
                Text(it, style = NoopType.subhead, color = Palette.textSecondary)
            }
        }
    }
}

@Composable
private fun HistoryCard(rows: List<HrrRow>, zone: ZoneId) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Recent workouts")
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("", modifier = Modifier.weight(2.2f))
                for (head in listOf("Peak", "1 min", "2 min", "3 min")) {
                    Text(head, style = NoopType.caption, color = Palette.textTertiary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
            rows.take(20).forEachIndexed { i, row ->
                if (i > 0) HorizontalDivider(color = Palette.hairline)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(2.2f)) {
                        Text(row.sport, style = NoopType.subhead, color = if (row.cardio) Palette.textPrimary else Palette.textSecondary)
                        Text(
                            dayLabel(row.endTs, zone) + if (row.cardio) "" else " · easy",
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                    }
                    Cell("${row.result.peak}", strong = false)
                    Cell(row.result.drop60?.let { "−$it" } ?: "–", strong = true)
                    Cell(row.result.drop120?.let { "−$it" } ?: "–", strong = false)
                    Cell(row.result.drop180?.let { "−$it" } ?: "–", strong = false)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, strong: Boolean) {
    Text(
        text,
        style = if (strong) NoopType.body.copy(fontWeight = FontWeight.SemiBold) else NoopType.subhead,
        color = if (strong) Palette.textPrimary else Palette.textSecondary,
        textAlign = TextAlign.End,
        modifier = Modifier.weight(1f),
    )
}

private val HRR_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

private fun dayLabel(at: Long, zone: ZoneId): String = Instant.ofEpochSecond(at).atZone(zone).format(HRR_DAY)

/** The wearer's most-run route: the latest run against their usual for it. */
@Composable
private fun RouteCard(routes: List<RouteGroup>, zone: ZoneId) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Same-route benchmark")
            val group = routes.firstOrNull()
            val c = group?.let { RouteBenchmark.compare(it) }
            if (group == null || c == null) {
                Text("No repeated route yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "It appears once the same activity has been logged ${RouteBenchmark.MIN_RUNS} times over about the same distance, with GPS distance and heart rate.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.weight(1f)) {
                    Text("${c.latest.avgHr}", style = NoopType.title1, color = Palette.textPrimary)
                    Gap(6.dp)
                    Text("bpm, usual ${Math.round(c.usualHr)}", style = NoopType.subhead, color = Palette.textTertiary)
                }
                Sparkline(group.runs.take(12).reversed().map { it.metresPerBeat }, description = "Ground covered per heartbeat over recent runs of this route")
            }
            Text(
                String.format(
                    java.util.Locale.US, "%s, %.1f km, %s. %d min, usual %d.",
                    group.sport, group.distanceM / 1000.0, dayLabel(c.latest.endTs, zone), Math.round(c.latest.minutes), Math.round(c.usualMinutes),
                ),
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Text(RouteBenchmark.verdict(c), style = NoopType.subhead, color = Palette.textSecondary)
            Text("These figures cover the whole workout, including any walking. The Running pace card leaves the walking out.", style = NoopType.caption, color = Palette.textTertiary)
            RouteBenchmark.trend(group)?.let { Text(it, style = NoopType.subhead, color = Palette.textPrimary) }
            val runningContext = androidx.compose.ui.platform.LocalContext.current
            val paceByStart = remember {
                VoiceStore(runningContext).runs().mapNotNull { r -> r.paceSecPerKm?.let { r.startMs / 1000L to it } }.toMap()
            }
            RouteBenchmark.runningLine(group, paceByStart)?.let { Text(it, style = NoopType.subhead, color = Palette.textPrimary) }
            Text(
                "Usual is the middle of your ${c.earlierRuns} runs before this one. Heat, hills, sleep and illness all move it; " +
                    "a rise that lasts several runs is the thing to notice. The trend line is ground covered per heartbeat.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}


/** The running part of recent GPS workouts: pace with the walk there and back left out. */
@Composable
fun RunningPaceCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val runs = remember { VoiceStore(context).runs().filter { it.paceSecPerKm != null } }
    val day = remember { java.time.format.DateTimeFormatter.ofPattern("d MMM") }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Running pace")
            val latest = runs.firstOrNull()
            if (latest == null) {
                Text("No runs measured yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "From your next workout started with GPS, the app separates the running from the walking and shows the running pace here.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            } else {
                Text("${paceLabel(Math.round(latest.paceSecPerKm!!).toInt())} per km", style = NoopType.headline, color = Palette.textPrimary)
                Text("Latest run, walking left out. Goal then: ${paceLabel(latest.targetSecPerKm)}.", style = NoopType.subhead, color = Palette.textSecondary)
                for (r in runs.take(8)) {
                    val date = java.time.Instant.ofEpochMilli(r.startMs).atZone(java.time.ZoneId.systemDefault()).format(day)
                    val km = String.format(java.util.Locale.US, "%.1f km", r.runMetres / 1000.0)
                    val best = r.bestKmSeconds?.let { ", best km ${paceLabel(it.toInt())}" } ?: ""
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(date, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                        Text("${paceLabel(Math.round(r.paceSecPerKm!!).toInt())} · $km in ${VoicePhrases.duration(r.runSeconds)}$best", style = NoopType.subhead, color = Palette.textPrimary)
                    }
                }
            }
        }
    }
}
