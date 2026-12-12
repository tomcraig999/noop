package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.noop.analytics.LabMarkerCategory
import com.noop.ui.AppViewModel
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

private data class ExperimentData(
    val supplements: List<SupplementExperiment>,
    val bp: List<BpNightRow>,
    val light: LightSplit?,
    val lightEvenings: Int,
    val journal: List<JournalExperiment> = emptyList(),
    val overlap: Map<String, List<OverlapNote>> = emptyMap(),
    val late: LateNightSplit? = null,
    val feel: FeelComparison? = null,
    val sickNights: Int = 0,
)

/**
 * Experiments: the wearer's own days set side by side. Each supplement against the nights after it,
 * morning blood pressure against the night before, and evening light against the night that followed.
 */
@Composable
fun ExperimentsScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val recentDays by viewModel.recentDays.collectAsState()
    var data by remember { mutableStateOf<ExperimentData?>(null) }

    LaunchedEffect(recentDays.size) {
        val myDay = MyDayStore.get(context)
        val nights = PersonalData.nights(viewModel.repo, viewModel.activeStrapId, recentDays, zone)
        val readings = withContext(Dispatchers.IO) {
            runCatching {
                BpLogic.readings(viewModel.repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
            }.getOrDefault(emptyList())
        }
        LightLog.flush()
        val levels = LightLog.means()
        val answers = PersonalData.journalAnswers(viewModel.repo)
        // Questions the supplement card already covers are not repeated as journal experiments.
        val covered = myDay.config().supplements.map { it.journalQuestion }.toSet() +
            PersonalJournalAuto.MAGNESIUM_QUESTION + "Did you move after meals?"
        val times = PersonalData.sleepTimes(viewModel.repo, viewModel.activeStrapId, zone)
        val usual = SleepStartCheck.usualBedtimeMinute(times.map { it.second to it.third }, zone)
        val startMinutes = times.associate { it.first to SleepStartCheck.minuteOfDay(it.second, zone) }
        data = ExperimentData(
            journal = MoreExperiments.journal(answers.yes, answers.no, nights.nightByDay, covered),
            overlap = JournalOverlap.notes(answers.yes, answers.no),
            late = usual?.let { MoreExperiments.lateNights(startMinutes, nights.nightByDay, it) },
            feel = MoreExperiments.feel(FeelStore(context).ratings(), recentDays.associate { it.day to it.recovery }),
            sickNights = nights.sickDays.size,
            supplements = Experiments.supplements(myDay.config(), myDay.log(), nights.nightByDay, LocalDate.now()),
            bp = Experiments.bloodPressure(readings, nights.nightByDay, zone),
            light = Experiments.light(levels, nights.sleepStartByDay, nights.nightByDay),
            lightEvenings = levels.keys.map { MealInsights.dayKey(it - 4 * 3600L, zone) }.distinct().size,
        )
    }

    ScreenScaffold(title = "Experiments", subtitle = "Your own days, side by side") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            val d = data
            if (d == null) {
                NoopCard { Text("Reading your history…", style = NoopType.subhead, color = Palette.textSecondary) }
            } else {
                SupplementsCard(d.supplements)
                JournalCard(d.journal, d.overlap)
                LateNightsCard(d.late)
                d.feel?.let { FeelRecoveryCard(it) }
                BloodPressureCard(d.bp)
                LightCard(d.light, d.lightEvenings)
                SickDays.note(d.sickNights)?.let { Text(it, style = NoopType.caption, color = Palette.textTertiary) }
            }
            Text(
                "Each table averages two groups of your own days. They can show that two things moved together, " +
                    "never that one caused the other. A figure appears only once each side has ${MealInsights.MIN_GROUP} nights behind it.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun SupplementsCard(experiments: List<SupplementExperiment>) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Supplements and the night after")
            if (experiments.isEmpty()) {
                Text("No supplements in your stack yet", style = NoopType.headline, color = Palette.textPrimary)
                return@Column
            }
            experiments.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = Palette.hairline)
                Text(e.supplement.name, style = NoopType.headline, color = Palette.textPrimary)
                Text(Experiments.supplementStatus(e), style = NoopType.subhead, color = Palette.textSecondary)
                if (e.ready) NightTable("Taken", "Not taken", e.rows)
            }
        }
    }
}

@Composable
private fun BloodPressureCard(rows: List<BpNightRow>) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Morning blood pressure and the night before")
            if (rows.none { it.highCount + it.lowCount > 0 }) {
                Text("No mornings to read yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "Log a morning reading on days the strap recorded the night. Mornings are split at your own typical night.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            for (row in rows) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(row.label, style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(0.9f))
                    BpCell(row.highName, row.high, row.highCount, row.ready, Modifier.weight(1f))
                    BpCell(row.lowName, row.low, row.lowCount, row.ready, Modifier.weight(1f))
                }
            }
            Text(
                "Average morning reading after nights above and below your own middle value for each figure.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun BpCell(name: String, value: Pair<Int, Int>?, count: Int, ready: Boolean, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.End, modifier = modifier) {
        Text(
            if (ready && value != null) "${value.first}/${value.second}" else "–",
            style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
            color = Palette.textPrimary,
        )
        Text("$name · $count", style = NoopType.caption, color = Palette.textTertiary, textAlign = TextAlign.End)
    }
}

@Composable
private fun LightCard(split: LightSplit?, evenings: Int) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Evening light and the night · experimental")
            when {
                split == null -> {
                    Text(
                        if (evenings == 0) "Nothing collected yet" else "Collected on ${evenings} evenings so far",
                        style = NoopType.headline,
                        color = Palette.textPrimary,
                    )
                    Text(
                        "The strap's light reading is collected from each sync onwards, for the two hours before you fall asleep. " +
                            "Earlier history was not kept, so this starts from this build.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                }
                split.flat -> Text(
                    "The light reading has been the same on every evening so far, so it carries nothing to compare. " +
                        "It may not be the light sensor on your strap's firmware.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                !split.ready -> Text(
                    "Needs ${MealInsights.MIN_GROUP} nights on each side. So far: ${split.brighterNights} brighter evenings, ${split.dimmerNights} dimmer.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                else -> NightTable("Brighter", "Dimmer", split.rows)
            }
            Text(
                "Unverified: the reading is a raw sensor value with no known scale, and a sleeve covers it. " +
                    "Evenings are only ranked against each other.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

/** Two columns of night figures with a heading for each side. */
@Composable
internal fun NightTable(firstName: String, secondName: String, rows: List<NightSplitRow>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text("", modifier = Modifier.weight(1.1f))
            Text(firstName, style = NoopType.caption, color = Palette.textSecondary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            Text(secondName, style = NoopType.caption, color = Palette.textSecondary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        for (row in rows) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(row.label, style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1.1f))
                for (value in listOf(row.early, row.late)) {
                    Text(
                        if (row.ready) MealInsights.figure(value, row.unit) else "–",
                        style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
                        color = Palette.textPrimary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}


/** Every journal answer the wearer gives by hand, as nights after a yes against nights after a no. */
@Composable
private fun JournalCard(experiments: List<JournalExperiment>, overlap: Map<String, List<OverlapNote>>) {
    val ready = experiments.filter { it.ready }
    val waiting = experiments.size - ready.size
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Journal answers and the night")
            if (experiments.isEmpty()) {
                Text("No journal answers to read yet", style = NoopType.headline, color = Palette.textPrimary)
                return@Column
            }
            if (ready.isEmpty()) {
                Text("Not enough nights yet", style = NoopType.headline, color = Palette.textPrimary)
            }
            ready.take(MoreExperiments.MAX_JOURNAL).forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider(color = Palette.hairline)
                Text(e.question, style = NoopType.headline, color = Palette.textPrimary)
                Text(MoreExperiments.journalStatus(e), style = NoopType.subhead, color = Palette.textSecondary)
                NightTable("Yes", "No", e.rows)
                overlap[e.question]?.let { Text(JournalOverlap.text(it), style = NoopType.caption, color = Palette.textSecondary) }
            }
            val hidden = (ready.size - MoreExperiments.MAX_JOURNAL).coerceAtLeast(0)
            val notes = listOfNotNull(
                if (hidden > 0) "$hidden more with enough nights are not shown; the largest HRV differences come first." else null,
                if (waiting > 0) "$waiting ${if (waiting == 1) "question needs" else "questions need"} ${MealInsights.MIN_GROUP} nights on each side." else null,
            )
            if (notes.isNotEmpty()) Text(notes.joinToString(" "), style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

@Composable
private fun LateNightsCard(split: LateNightSplit?) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Late nights")
            if (split == null) {
                Text("Not enough nights yet", style = NoopType.headline, color = Palette.textPrimary)
                Text("A usual bedtime is worked out once ${SleepStartCheck.MIN_USUAL_NIGHTS} nights are recorded.", style = NoopType.subhead, color = Palette.textSecondary)
                return@Column
            }
            val from = "%02d:%02d".format(split.lateFromMinute / 60, split.lateFromMinute % 60)
            Text("${split.late} late, ${split.usual} at your usual time", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "A late night is one that began after $from, ${MoreExperiments.LATE_AFTER_MINUTES} minutes past your usual bedtime.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            if (split.ready) NightTable("Late", "Usual", split.rows)
            else Text("The comparison needs ${MealInsights.MIN_GROUP} nights on each side.", style = NoopType.subhead, color = Palette.textSecondary)
        }
    }
}

@Composable
private fun FeelRecoveryCard(c: FeelComparison) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("How you feel against Recovery")
            Text(MoreExperiments.feelHeadline(c), style = NoopType.headline, color = Palette.textPrimary)
            Text(MoreExperiments.feelDetail(c), style = NoopType.subhead, color = Palette.textSecondary)
            Text(
                "From the 1 to 5 rating on Today. It needs ${MoreExperiments.FEEL_MIN_MORNINGS} rated mornings before it says anything.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}
