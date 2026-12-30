package com.noop.personal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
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
import com.noop.ui.AppViewModel
import com.noop.ui.ClockPrefs
import com.noop.ui.NoopButton
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.StepperField
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MEAL_TIME_STEP_MINUTES = 5
private const val RECENT_ROWS = 8

/**
 * Meals: log when you ate, then see how heart rate behaved afterwards (with and without movement) and
 * how the time of the day's last meal sat against the night that followed.
 */
@Composable
fun MealsScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val store = remember { MovementStore.get(context) }
    val recentDays by viewModel.recentDays.collectAsState()

    var meals by remember { mutableStateOf(store.meals()) }
    var analysis by remember { mutableStateOf<MealAnalysis?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(meals, recentDays.size) {
        val deviceId = viewModel.activeStrapId
        val nights = PersonalData.nights(viewModel.repo, deviceId, recentDays, zone)
        analysis = PersonalData.meals(viewModel.repo, deviceId, meals, store.entries(), nights, zone)
    }

    ScreenScaffold(title = "Meals", subtitle = "When you eat, and what follows") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            // What was eaten, on top of when. Logging a meal's dish saves that meal's time the same way the button below does.
            FoodCards(onMealLogged = { meal, minute ->
                store.setOverride(meal, minute, LocalDate.now().toString())
                runCatching { MovementReminder.scheduleMeals(context) }
                meals = store.meals()
            })
            LogMealCard(
                config = store.config(),
                todayMeals = meals.filter { MealInsights.dayKey(it.at, zone) == LocalDate.now().toString() }.sortedBy { it.at },
                use24Hour = use24Hour,
                zone = zone,
                message = message,
                onSave = { meal, minute ->
                    val today = LocalDate.now()
                    // Through the override so today's after-meal nudge and tagging follow the logged time.
                    store.setOverride(meal, minute, today.toString())
                    runCatching { MovementReminder.scheduleMeals(context) }
                    meals = store.meals()
                    message = "${meal.label} saved at ${MyDayLogic.formatMinute(minute, use24Hour)}."
                },
                onRemove = {
                    store.removeMeal(it)
                    meals = store.meals()
                    message = null
                },
            )
            val a = analysis
            if (a == null) {
                NoopCard { Text("Reading your history…", style = NoopType.subhead, color = Palette.textSecondary) }
            } else {
                AfterEatingCard(a, use24Hour, zone)
                LastMealCard(a.nights, use24Hour, zone)
                FastCard(a.fasts)
                SickDays.note(a.sickNights)?.let { Text(it, style = NoopType.caption, color = Palette.textTertiary) }
            }
            Text(
                "These are averages over the meals you logged. They describe your own days and cannot show cause: " +
                    "a late dinner often comes with a late night or a hard day, and none of that is separated out.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun LogMealCard(
    config: MovementConfig,
    todayMeals: List<MealEvent>,
    use24Hour: Boolean,
    zone: ZoneId,
    message: String?,
    onSave: (Meal, Int) -> Unit,
    onRemove: (MealEvent) -> Unit,
) {
    val nowMinute = LocalTime.now().toSecondOfDay() / 60
    val logged = todayMeals.associate { it.meal to MealInsights.minuteOfDay(it.at, zone) }
    var meal by remember { mutableStateOf(MovementLogic.mealJustEaten(nowMinute, config, logged)) }
    var minuteOverride by remember { mutableStateOf<Int?>(null) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Log a meal")
            NoopButton(text = "I've just eaten", fullWidth = true) {
                val now = LocalTime.now().toSecondOfDay() / 60
                onSave(MovementLogic.mealJustEaten(now, config, logged), now)
            }
            Text(
                "One tap is enough. To add a meal from earlier, pick it and step the time back.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (option in Meal.entries) {
                    PersonalChip(option.label, selected = option == meal, modifier = Modifier.weight(1f)) { meal = option }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Finished eating", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                StepperField(
                    value = minuteOverride?.let { MyDayLogic.formatMinute(it, use24Hour) } ?: "Now",
                    accessibility = "Time you finished eating",
                    onMinus = { minuteOverride = ((minuteOverride ?: nowMinute) - MEAL_TIME_STEP_MINUTES).coerceAtLeast(0) },
                    onPlus = {
                        val next = (minuteOverride ?: nowMinute) + MEAL_TIME_STEP_MINUTES
                        // Stepping forward to the present goes back to "now"; a meal can't be in the future.
                        minuteOverride = if (next >= nowMinute) null else next
                    },
                )
            }
            NoopButton(text = "Save earlier meal", kind = com.noop.ui.NoopButtonKind.Secondary, fullWidth = true) {
                onSave(meal, minuteOverride ?: (LocalTime.now().toSecondOfDay() / 60))
                minuteOverride = null
            }
            if (message != null) Text(message, style = NoopType.subhead, color = Palette.textSecondary)
            for (event in todayMeals) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                    Text(event.meal.label, style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text(clock(event.at, use24Hour, zone), style = NoopType.subhead, color = Palette.textSecondary)
                    Gap(8.dp)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(44.dp).clickable(onClickLabel = "Remove ${event.meal.label}") { onRemove(event) },
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null, tint = Palette.textTertiary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AfterEatingCard(a: MealAnalysis, use24Hour: Boolean, zone: ZoneId) {
    val c = MealInsights.compare(a.responses)
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Heart rate after eating")
            if (a.responses.isEmpty()) {
                Text("No scored meals yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "Log a meal when you finish eating. Each one is scored once the strap has recorded the two hours after it.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    GroupFigure("Moved after", c.movedRise?.let { MealInsights.signedBpm(it) } ?: "–", plural(c.movedCount, "meal"), Modifier.weight(1f))
                    GroupFigure("Stayed still", c.stillRise?.let { MealInsights.signedBpm(it) } ?: "–", plural(c.stillCount, "meal"), Modifier.weight(1f))
                }
                Text(MealInsights.comparisonText(c), style = NoopType.subhead, color = Palette.textSecondary)
                Text(
                    "Average heart rate over the two hours after eating, against the half hour before. " +
                        "The minutes you spent moving, and ten after, are left out.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
                for (r in a.responses.sortedByDescending { it.event.at }.take(RECENT_ROWS)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${dayLabel(r.event.at, zone)} · ${r.event.meal.label} ${clock(r.event.at, use24Hour, zone)}",
                            style = NoopType.subhead,
                            color = Palette.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(if (r.moved) "moved" else "still", style = NoopType.caption, color = Palette.textTertiary)
                        Gap(10.dp)
                        Text(
                            MealInsights.signedBpm(r.rise),
                            style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = Palette.textPrimary,
                        )
                    }
                }
            }
            if (a.unscored > 0) {
                Text(
                    "${plural(a.unscored, "meal")} could not be scored: the strap recorded too little around them.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun LastMealCard(nights: List<MealNight>, use24Hour: Boolean, zone: ZoneId) {
    val split = MealInsights.split(nights)
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Last meal and the night")
            if (nights.isEmpty()) {
                Text("No nights to read yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "Log your last meal of the day (from 15:00 on). It is read against that night's HRV, resting heart rate and sleep.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            if (split == null) {
                Text(
                    "Sleep times for these nights are not stored yet, so the gap between eating and sleeping is unknown.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            } else {
                val gap = MealInsights.gapText(split.thresholdMinutes)
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("", modifier = Modifier.weight(1.1f))
                    ColumnHead("$gap or more before sleep", plural(split.earlyNights, "night"), Modifier.weight(1f))
                    ColumnHead("Less than $gap", plural(split.lateNights, "night"), Modifier.weight(1f))
                }
                for (row in split.rows) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(row.label, style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1.1f))
                        Cell(MealInsights.figure(row.early, row.unit), Modifier.weight(1f))
                        Cell(MealInsights.figure(row.late, row.unit), Modifier.weight(1f))
                    }
                }
                val thin = split.earlyNights < MealInsights.MIN_GROUP || split.lateNights < MealInsights.MIN_GROUP
                val note = (if (split.usesMedian) "Split at your own usual gap, because the three-hour line left one side too thin. " else "") +
                    (if (thin) "Fewer than ${MealInsights.MIN_GROUP} nights on one side so far: treat these as early figures." else "")
                if (note.isNotBlank()) Text(note.trim(), style = NoopType.caption, color = Palette.textTertiary)
            }
            for (n in nights.sortedByDescending { it.lastMealAt }.take(RECENT_ROWS)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${dayLabel(n.lastMealAt, zone)} · ate ${clock(n.lastMealAt, use24Hour, zone)}" +
                            (n.gapMinutes?.let { " · ${MealInsights.gapText(it)} before sleep" } ?: ""),
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        n.night.hrv?.let { "HRV ${Math.round(it)}" } ?: "–",
                        style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = Palette.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupFigure(label: String, figure: String, count: String, modifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier) {
        Text(label, style = NoopType.subhead, color = Palette.textSecondary)
        Text(figure, style = NoopType.title1, color = Palette.textPrimary)
        Text(count, style = NoopType.caption, color = Palette.textTertiary)
    }
}

@Composable
private fun ColumnHead(title: String, count: String, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.End, modifier = modifier) {
        Text(title, style = NoopType.caption, color = Palette.textSecondary, textAlign = TextAlign.End)
        Text(count, style = NoopType.caption, color = Palette.textTertiary, textAlign = TextAlign.End)
    }
}

@Composable
private fun Cell(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
        color = Palette.textPrimary,
        textAlign = TextAlign.End,
        modifier = modifier,
    )
}

private fun plural(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"

private fun clock(at: Long, use24Hour: Boolean, zone: ZoneId): String =
    MyDayLogic.formatMinute(Instant.ofEpochSecond(at).atZone(zone).toLocalTime().toSecondOfDay() / 60, use24Hour)

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

private fun dayLabel(at: Long, zone: ZoneId): String = Instant.ofEpochSecond(at).atZone(zone).format(DAY_FORMAT)


/** The overnight fast, last meal to first meal, set against the night that followed it. */
@Composable
private fun FastCard(fasts: List<Fast>) {
    val split = MoreExperiments.fastSplit(fasts)
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Overnight fast")
            if (fasts.isEmpty()) {
                Text("No fasts to read yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "Log your last meal of the day and your first meal the next morning. The time between them is your fast.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            val average = MealInsights.median(fasts.map { it.minutes.toDouble() })
            Text("Usually ${MealInsights.gapText(Math.round(average).toInt())}", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "${fasts.size} ${if (fasts.size == 1) "fast" else "fasts"} logged. Latest: ${MealInsights.gapText(fasts.last().minutes)}.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            if (split != null && split.ready) {
                NightTable("Longer fast", "Shorter fast", split.rows)
                Text(
                    "Split at your usual ${MealInsights.gapText(split.medianMinutes)}: ${split.longer} longer, ${split.shorter} shorter.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            } else {
                val have = split?.let { minOf(it.longer, it.shorter) } ?: 0
                Text(
                    "The comparison appears once ${MealInsights.MIN_GROUP} fasts on each side have a night after them. So far the thinner side has $have.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            Text(
                "Each fast is read against the night after it ended, not the night during it. A lie-in makes breakfast late, " +
                    "so the night inside a long fast is long for that reason alone.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}
