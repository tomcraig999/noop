package com.noop.personal

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.noop.ui.AppViewModel
import com.noop.ui.ClockPrefs
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow
import com.noop.ui.StepperField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

// MARK: - Movement (fork-only)
//
// Three cards: after-meal movement (the goal this screen exists for), a quick log for short bursts
// with an adjustable amount, and a start/finish session that ends up as an ordinary workout. Settings
// for the nudges, meal times, the session reminder and custom presets sit behind a button.
//
// Plain English literals on purpose, as on My Day: this screen exists only in a personal fork.

private const val AGO_STEP_MINUTES = 5
private const val MEAL_TIME_STEP_MINUTES = 15

@Composable
fun MovementScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { MovementStore.get(context) }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val zone = remember { ZoneId.systemDefault() }

    var config by remember { mutableStateOf(store.config()) }
    var entries by remember { mutableStateOf(store.entries()) }
    var overrides by remember { mutableStateOf(store.overrides()) }
    var session by remember { mutableStateOf(store.session()) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var message by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var notificationsAllowed by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    fun reload() {
        config = store.config()
        entries = store.entries()
        overrides = store.overrides()
        session = store.session()
        nowMs = System.currentTimeMillis()
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    // A notification action can log movement or finish a session while the app is in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var cooldown by remember { mutableStateOf<Cooldown?>(null) }
    // Let the live stream go once the check is over, or when the screen is left part-way through.
    val cooling = cooldown?.let { it.untilMs > nowMs } == true
    LaunchedEffect(cooling) {
        if (!cooling && cooldown != null) {
            cooldown = null
            PersonalLiveHold.releaseLater(viewModel)
        }
    }
    DisposableEffect(Unit) { onDispose { if (cooldown != null) PersonalLiveHold.releaseLater(viewModel) } }
    // Tick once a second while a session or the recovery check runs, otherwise twice a minute.
    val ticking = session != null || cooling
    LaunchedEffect(ticking) {
        while (true) {
            delay(if (ticking) 1_000L else 30_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun saveConfig(updated: MovementConfig) {
        config = updated
        store.saveConfig(updated)
        MovementReminder.rescheduleAll(context)
    }

    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val todayKey = today.toString()
    val nowMinute = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime().toSecondOfDay() / 60
    val todays = MovementLogic.entriesOn(entries, todayKey, zone)
    val covered = MovementLogic.mealsCovered(todays)
    val streak = MovementLogic.streak(MovementLogic.daysWithAfterMeal(entries, zone), today)
    val mealTimes = MovementLogic.mealTimes(config, overrides)

    ScreenScaffold(title = "Movement", subtitle = "Small bursts, especially after meals") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            UnfinishedWorkoutsCard(viewModel)

            NoopCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open Meals") { PersonalNav.open(PersonalNav.ROUTE_MEALS) },
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PersonalCardLabel("Meals")
                        Text("Heart rate after eating, and last meal against the night", style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    Text("›", style = NoopType.title2, color = Palette.textTertiary)
                }
            }

            AfterMealCard(
                covered = covered,
                streak = streak,
                onJustEaten = {
                    val meal = MovementActions.justEaten(store)
                    overrides = store.overrides()
                    MovementReminder.scheduleMeals(context)
                    val at = MyDayLogic.formatMinute(
                        MyDayLogic.stepMinute(nowMinute, config.nudgeDelayMinutes), use24Hour,
                    )
                    message = if (config.nudgesEnabled) {
                        "${meal.label} noted. You'll get a nudge at $at."
                    } else {
                        "${meal.label} noted."
                    }
                },
            )

            QuickLogCard(
                config = config,
                todays = todays,
                suggestedMeal = MovementLogic.guessMeal(nowMinute, mealTimes),
                use24Hour = use24Hour,
                zone = zone,
                onLog = { preset, amount, meal ->
                    scope.launch {
                        withContext(Dispatchers.IO) { MovementActions.log(store, viewModel.repo, preset, amount, meal) }
                        config = store.config()
                        entries = store.entries()
                        if (meal != null) MovementReminder.dismissMeal(context, meal)
                        message = "Logged: " + preset.describe(amount)
                    }
                },
                onDelete = { id ->
                    scope.launch {
                        withContext(Dispatchers.IO) { MovementActions.remove(store, viewModel.repo, id) }
                        entries = store.entries()
                    }
                },
            )

            SessionCard(
                session = session,
                nowMs = nowMs,
                reminderMinutes = config.sessionReminderMinutes,
                use24Hour = use24Hour,
                zone = zone,
                onStart = { sport, minutesAgo ->
                    val started = RunningSession(System.currentTimeMillis() - minutesAgo * 60_000L, sport)
                    store.saveSession(started)
                    session = started
                    MovementReminder.scheduleSession(context)
                    message = null
                },
                onFinish = { minutesAgo ->
                    val running = session
                    if (running != null) {
                        val row = MovementActions.workoutRow(running, System.currentTimeMillis() - minutesAgo * 60_000L)
                        if (row == null) {
                            message = "That's under a minute, which is too short to save as a workout. Keep going, or discard it."
                        } else {
                            viewModel.saveManualWorkout(row)
                            store.saveSession(null)
                            session = null
                            // Finished just now: start the three-minute stand-still check, with the live
                            // stream held on so the fall can be shown as it happens.
                            if (minutesAgo == 0) {
                                PersonalLiveHold.acquire(viewModel)
                                cooldown = Cooldown(System.currentTimeMillis() + COOLDOWN_SECONDS * 1000L, viewModel.bpm.value ?: 0)
                            }
                            MovementReminder.scheduleSession(context)
                            MovementReminder.dismissSession(context)
                            val minutes = Math.round((row.endTs - row.startTs) / 60.0)
                            message = "Saved to Workouts: ${running.sport}, $minutes min. Heart rate and effort fill in once the strap has synced."
                        }
                    }
                },
                onDiscard = {
                    store.saveSession(null)
                    session = null
                    MovementReminder.scheduleSession(context)
                    MovementReminder.dismissSession(context)
                    message = "Session discarded."
                },
            )

            // After a session is finished: three minutes of standing still, with the fall so far.
            cooldown?.let { c ->
                val left = ((c.untilMs - nowMs) / 1000L).coerceAtLeast(0L)
                if (left > 0L) {
                    val liveBpm by viewModel.bpm.collectAsState()
                    NoopCard(tint = Palette.accent) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            PersonalCardLabel("Recovery check · stand still")
                            Text(MovementLogic.formatElapsed(left), style = NoopType.title1.copy(fontWeight = FontWeight.Bold), color = Palette.textPrimary)
                            Text(
                                cooldownText(c.startBpm, liveBpm ?: 0),
                                style = NoopType.subhead,
                                color = Palette.textSecondary,
                            )
                        }
                    }
                }
            }

            message?.let { Text(it, style = NoopType.subhead, color = Palette.statusPositive) }

            NoopCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open heart rate recovery") { PersonalNav.open(PersonalNav.ROUTE_HRR) },
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PersonalCardLabel("Cardio fitness")
                        Text("Your usual route, and how fast your heart settles after a workout", style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    Text("›", style = NoopType.title2, color = Palette.textTertiary)
                }
            }

            NoopButton(
                text = if (showSettings) "Hide settings" else "Movement settings",
                kind = NoopButtonKind.Secondary,
                fullWidth = true,
            ) { showSettings = !showSettings }

            if (showSettings) {
                SettingsCards(
                    config = config,
                    use24Hour = use24Hour,
                    notificationsAllowed = notificationsAllowed,
                    onAllowNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onChange = { saveConfig(it) },
                )
            }
        }
    }
}

@Composable
private fun AfterMealCard(covered: Set<Meal>, streak: Int, onJustEaten: () -> Unit) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                PersonalCardLabel("After meals", modifier = Modifier.weight(1f))
                Text(
                    "${covered.size} of ${MovementLogic.DAILY_TARGET} today",
                    style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (covered.size >= MovementLogic.DAILY_TARGET) Palette.statusPositive else Palette.textSecondary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (meal in Meal.entries) {
                    val done = meal in covered
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text(meal.label, style = NoopType.caption, color = Palette.textTertiary)
                        Text(
                            if (done) "Done" else "Not yet",
                            style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (done) Palette.statusPositive else Palette.textSecondary,
                        )
                    }
                }
            }
            if (streak > 0) {
                Text(
                    if (streak == 1) "1 day in a row" else "$streak days in a row",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            NoopButton(text = "I've just eaten", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onJustEaten)
        }
    }
}

@Composable
private fun QuickLogCard(
    config: MovementConfig,
    todays: List<MoveEntry>,
    suggestedMeal: Meal?,
    use24Hour: Boolean,
    zone: ZoneId,
    onLog: (MovePreset, Int, Meal?) -> Unit,
    onDelete: (String) -> Unit,
) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    var amount by remember { mutableStateOf(0) }
    var meal by remember { mutableStateOf<Meal?>(null) }
    val selected = selectedId?.let { config.preset(it) }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Quick log")
            Text(
                "Short bursts that aren't a full workout. Pick one, adjust the amount, save.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            for (pair in config.presets.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for (preset in pair) {
                        PersonalChip(
                            label = preset.buttonLabel(config.amountFor(preset)),
                            selected = preset.id == selectedId,
                            modifier = Modifier.weight(1f),
                        ) {
                            selectedId = preset.id
                            amount = config.amountFor(preset)
                            meal = suggestedMeal
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            if (selected != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (selected.unit == MoveUnit.MINUTES) "Minutes" else "How many",
                        style = NoopType.body,
                        color = Palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    StepperField(
                        value = amount.toString(),
                        accessibility = "Amount",
                        onMinus = { amount = MovementLogic.stepAmount(amount, selected.step, up = false) },
                        onPlus = { amount = MovementLogic.stepAmount(amount, selected.step, up = true) },
                    )
                }
                Text("When", style = NoopType.caption, color = Palette.textTertiary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for (option in Meal.entries) {
                        PersonalChip(
                            label = "After ${option.label.lowercase()}",
                            selected = meal == option,
                            modifier = Modifier.weight(1f),
                        ) { meal = option }
                    }
                }
                PersonalChip(label = "Another time", selected = meal == null, modifier = Modifier.fillMaxWidth()) { meal = null }
                NoopButton(text = "Save " + selected.describe(amount), fullWidth = true) {
                    onLog(selected, amount, meal)
                    selectedId = null
                }
                NoopButton(text = "Cancel", kind = NoopButtonKind.Tertiary, fullWidth = true) { selectedId = null }
            }

            if (todays.isNotEmpty()) {
                Text("Today", style = NoopType.caption, color = Palette.textTertiary)
                for (entry in todays.sortedByDescending { it.at }) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.label, style = NoopType.body, color = Palette.textPrimary)
                            val at = Instant.ofEpochSecond(entry.at).atZone(zone).toLocalTime().toSecondOfDay() / 60
                            Text(
                                MyDayLogic.formatMinute(at, use24Hour) +
                                    (entry.meal?.let { " · after ${it.label.lowercase()}" } ?: ""),
                                style = NoopType.caption,
                                color = Palette.textTertiary,
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .width(48.dp)
                                .clickable(onClickLabel = "Remove ${entry.label}") { onDelete(entry.id) },
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove ${entry.label}", tint = Palette.textTertiary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionCard(
    session: RunningSession?,
    nowMs: Long,
    reminderMinutes: Int,
    use24Hour: Boolean,
    zone: ZoneId,
    onStart: (sport: String, minutesAgo: Int) -> Unit,
    onFinish: (minutesAgo: Int) -> Unit,
    onDiscard: () -> Unit,
) {
    var sport by remember { mutableStateOf(MovementLogic.SESSION_SPORTS.first()) }
    var agoMinutes by remember(session?.startMs) { mutableStateOf(0) }
    var confirmDiscard by remember(session?.startMs) { mutableStateOf(false) }

    fun clock(ms: Long): String =
        MyDayLogic.formatMinute(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().toSecondOfDay() / 60, use24Hour)

    NoopCard(tint = if (session != null) Palette.accent else null) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            if (session == null) {
                PersonalCardLabel("Start a session")
                Text(
                    "For anything longer than a quick burst. It's saved as a normal workout when you finish.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                for (rowSports in MovementLogic.SESSION_SPORTS.chunked(4)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        for (option in rowSports) {
                            PersonalChip(label = option, selected = option == sport, modifier = Modifier.weight(1f)) { sport = option }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Started", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    StepperField(
                        value = if (agoMinutes == 0) "Now" else "$agoMinutes min ago",
                        accessibility = "How long ago it started",
                        onMinus = { agoMinutes = (agoMinutes + AGO_STEP_MINUTES).coerceAtMost(12 * 60) },
                        onPlus = { agoMinutes = (agoMinutes - AGO_STEP_MINUTES).coerceAtLeast(0) },
                    )
                }
                NoopButton(text = if (agoMinutes == 0) "Start now" else "Start from $agoMinutes min ago", fullWidth = true) {
                    onStart(sport, agoMinutes)
                }
            } else {
                val elapsedSeconds = (nowMs - session.startMs) / 1000L
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(session.sport, style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text(
                        "IN PROGRESS",
                        style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Palette.accent,
                    )
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        MovementLogic.formatElapsed(elapsedSeconds),
                        style = NoopType.title1.copy(fontWeight = FontWeight.Bold),
                        color = Palette.textPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("started ${clock(session.startMs)}", style = NoopType.subhead, color = Palette.textTertiary)
                }
                val checkAt = session.startMs + reminderMinutes * 60_000L
                if (checkAt > nowMs) {
                    Text(
                        "If this is still running at ${clock(checkAt)}, you'll be asked whether you've finished.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                }
                if (session.native) {
                    Text(
                        "This one is being tracked on the Workouts screen. End it there.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                } else {
                    val maxAgo = (elapsedSeconds / 60L).toInt().coerceAtLeast(0)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Finished", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                        StepperField(
                            value = if (agoMinutes == 0) "Now" else "$agoMinutes min ago",
                            accessibility = "How long ago it finished",
                            onMinus = { agoMinutes = (agoMinutes + AGO_STEP_MINUTES).coerceAtMost(maxAgo) },
                            onPlus = { agoMinutes = (agoMinutes - AGO_STEP_MINUTES).coerceAtLeast(0) },
                        )
                    }
                    NoopButton(
                        text = if (agoMinutes == 0) "Finish now" else "Finish at ${clock(nowMs - agoMinutes * 60_000L)}",
                        fullWidth = true,
                    ) { onFinish(agoMinutes) }
                    if (confirmDiscard) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            NoopButton(text = "Discard it", kind = NoopButtonKind.Destructive, onClick = onDiscard)
                            NoopButton(text = "Keep going", kind = NoopButtonKind.Secondary) { confirmDiscard = false }
                        }
                    } else {
                        NoopButton(text = "Discard this session", kind = NoopButtonKind.Tertiary, fullWidth = true) {
                            confirmDiscard = true
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCards(
    config: MovementConfig,
    use24Hour: Boolean,
    notificationsAllowed: Boolean,
    onAllowNotifications: () -> Unit,
    onChange: (MovementConfig) -> Unit,
) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("After-meal nudges")
            SettingsToggleRow(
                title = "Nudge me after meals",
                detail = "A notification shortly after each meal, with buttons to log from it. Skipped if you've already moved.",
                checked = config.nudgesEnabled,
                onCheckedChange = { onChange(config.copy(nudgesEnabled = it)) },
            )
            if (config.nudgesEnabled && !notificationsAllowed) {
                Text(
                    "Notifications are switched off for this app, so nudges can't appear.",
                    style = NoopType.subhead,
                    color = Palette.statusWarning,
                )
                NoopButton(text = "Allow notifications", kind = NoopButtonKind.Secondary, onClick = onAllowNotifications)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Nudge after", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                StepperField(
                    value = "${config.nudgeDelayMinutes} min",
                    accessibility = "Minutes after a meal",
                    onMinus = { onChange(config.copy(nudgeDelayMinutes = (config.nudgeDelayMinutes - 5).coerceAtLeast(0))) },
                    onPlus = { onChange(config.copy(nudgeDelayMinutes = (config.nudgeDelayMinutes + 5).coerceAtMost(120))) },
                )
            }
            Text("Usual meal times", style = NoopType.caption, color = Palette.textTertiary)
            for (meal in Meal.entries) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(meal.label, style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    StepperField(
                        value = MyDayLogic.formatMinute(config.usualMinute(meal), use24Hour),
                        accessibility = "${meal.label} time",
                        onMinus = {
                            val m = MyDayLogic.stepMinute(config.usualMinute(meal), -MEAL_TIME_STEP_MINUTES)
                            onChange(config.copy(mealMinutes = config.mealMinutes + (meal to m)))
                        },
                        onPlus = {
                            val m = MyDayLogic.stepMinute(config.usualMinute(meal), MEAL_TIME_STEP_MINUTES)
                            onChange(config.copy(mealMinutes = config.mealMinutes + (meal to m)))
                        },
                    )
                }
            }
            Text(
                "Tapping \"I've just eaten\" replaces that meal's time for the rest of the day.",
                style = NoopType.footnote,
                color = Palette.textTertiary,
            )
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Session reminder")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Ask if I've finished after", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                StepperField(
                    value = "${config.sessionReminderMinutes} min",
                    accessibility = "Minutes before the reminder",
                    onMinus = { onChange(config.copy(sessionReminderMinutes = (config.sessionReminderMinutes - 15).coerceAtLeast(15))) },
                    onPlus = { onChange(config.copy(sessionReminderMinutes = (config.sessionReminderMinutes + 15).coerceAtMost(600))) },
                )
            }
            Text(
                "If you don't answer, it asks again every ${MovementLogic.STILL_GOING_SNOOZE_MINUTES} minutes. " +
                    "It also covers workouts started from the Workouts screen without GPS.",
                style = NoopType.footnote,
                color = Palette.textTertiary,
            )
        }
    }

    var name by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(MoveUnit.REPS) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Your own quick-log types")
            for (preset in config.customPresets) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(
                        preset.name + if (preset.unit == MoveUnit.MINUTES) " (minutes)" else " (count)",
                        style = NoopType.body,
                        color = Palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .width(48.dp)
                            .clickable(onClickLabel = "Remove ${preset.name}") {
                                onChange(config.copy(customPresets = config.customPresets.filterNot { it.id == preset.id }))
                            },
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Remove ${preset.name}", tint = Palette.textTertiary)
                    }
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(30) },
                label = { Text("Name, e.g. Lunges") },
                singleLine = true,
                colors = personalFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PersonalChip("Counted", unit == MoveUnit.REPS, Modifier.weight(1f)) { unit = MoveUnit.REPS }
                PersonalChip("Timed in minutes", unit == MoveUnit.MINUTES, Modifier.weight(1f)) { unit = MoveUnit.MINUTES }
            }
            NoopButton(text = "Add", fullWidth = true, enabled = name.isNotBlank()) {
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) {
                    val id = MovementLogic.newPresetId(config.presets.map { it.id }.toSet(), trimmed)
                    val preset = if (unit == MoveUnit.MINUTES) {
                        MovePreset(id, trimmed, MoveUnit.MINUTES, defaultAmount = 10, step = 5)
                    } else {
                        MovePreset(id, trimmed, MoveUnit.REPS, defaultAmount = 20, step = 5)
                    }
                    onChange(config.copy(customPresets = config.customPresets + preset))
                    name = ""
                }
            }
        }
    }
}

/**
 * Watches the app's own live workout tracker so a non-GPS workout started from the Workouts screen
 * gets the same "still exercising?" check. It only records that such a session exists and arms the
 * reminder; it never starts, ends or alters the workout. Mounted once at the app root.
 */
@Composable
fun NativeWorkoutWatcher(viewModel: AppViewModel) {
    val context = LocalContext.current
    val active by viewModel.activeWorkout.collectAsState()
    var sawActive by remember { mutableStateOf(false) }
    val startMs = active?.startMs
    val nativeEligible = active?.gpsEnabled == false
    LaunchedEffect(startMs, nativeEligible) {
        val store = MovementStore.get(context)
        val current = store.session()
        val workout = active
        // GPS workouts are included: a run left running for two days is exactly what this check is for.
        if (workout != null) {
            sawActive = true
            // Never displace a session the wearer started on the Movement screen.
            if (current == null || (current.native && current.startMs != workout.startMs)) {
                store.saveSession(RunningSession(workout.startMs, workout.sport.name, native = true))
                MovementReminder.scheduleSession(context)
            }
        } else if (workout == null && sawActive && current?.native == true) {
            // It was running in this process and has now ended. (A null seen before any workout was
            // observed is just start-up, before the tracker has restored itself, and is ignored.)
            sawActive = false
            store.saveSession(null)
            MovementReminder.scheduleSession(context)
            MovementReminder.dismissSession(context)
        }
    }
}

private const val COOLDOWN_SECONDS = 180L

/** The stand-still check that follows a finished session: when it ends, and heart rate when it began. */
private data class Cooldown(val untilMs: Long, val startBpm: Int)

/** "Heart rate 142 at finish, 118 now: down 24." Says only what the live stream has actually reported. */
internal fun cooldownText(startBpm: Int, nowBpm: Int): String = when {
    startBpm <= 0 && nowBpm <= 0 -> "Waiting for a live reading from the strap. The full figures appear under Heart rate recovery after the next sync."
    startBpm <= 0 -> "Heart rate $nowBpm now. The full figures appear under Heart rate recovery after the next sync."
    nowBpm <= 0 -> "Heart rate $startBpm at finish. Waiting for a live reading."
    else -> "Heart rate $startBpm at finish, $nowBpm now: " + (if (startBpm - nowBpm >= 0) "down ${startBpm - nowBpm}" else "up ${nowBpm - startBpm}") + "."
}

/**
 * Lists workouts logged as lasting four hours or more, each with where the strap's heart rate says the
 * effort stopped, and offers to cut it there. Shows nothing when there are none.
 */
@Composable
fun UnfinishedWorkoutsCard(viewModel: AppViewModel) {
    val context = LocalContext.current
    val store = remember { MovementStore.get(context) }
    val workouts by viewModel.workouts.collectAsState()
    val today by viewModel.today.collectAsState()
    var left by remember { mutableStateOf(store.leftAlone()) }
    val candidates = workouts.filter { WorkoutGuard.isSuspect(it) && WorkoutGuard.key(it) !in left }
    var suspects by remember { mutableStateOf<List<SuspectWorkout>>(emptyList()) }
    val threshold = WorkoutGuard.quietThreshold(today?.restingHr)

    LaunchedEffect(candidates.map { WorkoutGuard.key(it) }) {
        suspects = withContext(Dispatchers.IO) {
            candidates.map { row ->
                val minutes = runCatching {
                    viewModel.repo.hrBucketsUnion(viewModel.activeStrapId, row.startTs, row.endTs, bucketSeconds = 60L)
                        .map { HrMinute(it.bucket, it.avgBpm) }
                }.getOrDefault(emptyList())
                SuspectWorkout(row, WorkoutGuard.suggestedEnd(row.startTs, row.endTs, minutes, threshold))
            }
        }
    }
    if (suspects.isEmpty()) return

    NoopCard(tint = Palette.statusWarning) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Workouts that look unfinished", color = Palette.statusWarning)
            Text(
                "These were logged as lasting four hours or more, which usually means one was never ended. They distort your totals until fixed.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            for (s in suspects) {
                val row = s.row
                val logged = WorkoutGuard.duration(row.endTs - row.startTs)
                Text(
                    "${row.sport}, ${clockText(context, row.startTs)} on ${MealInsights.dayKey(row.startTs)}, logged as $logged." +
                        (s.suggestedEnd?.let { " Heart rate settled after ${WorkoutGuard.duration(it - row.startTs)}." }
                            ?: " The strap's heart rate does not show where the effort stopped. Edit it on the Workouts screen."),
                    style = NoopType.body,
                    color = Palette.textPrimary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    s.suggestedEnd?.let { end ->
                        NoopButton(text = "Trim to ${WorkoutGuard.duration(end - row.startTs)}", modifier = Modifier.weight(1f)) {
                            viewModel.saveManualWorkout(WorkoutGuard.trimmed(row, end), replacing = row)
                            suspects = suspects - s
                        }
                    }
                    NoopButton(text = "It's right", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                        store.leaveAlone(WorkoutGuard.key(row))
                        left = store.leftAlone()
                        suspects = suspects - s
                    }
                }
            }
            Text(
                "Trimming keeps the start and the activity. Distance and calories are cleared, since they covered the whole stretch; heart rate and Effort are worked out again.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}
