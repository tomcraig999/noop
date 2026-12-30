package com.noop.personal

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.noop.analytics.LabMarkerCategory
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
import java.time.format.DateTimeFormatter
import java.util.Locale

// MARK: - My Day (fork-only)
//
// The day's hand-entered items in time order. This first cut covers supplement slots: define the
// stack once, tick items (or a whole slot) each day, get a reminder per slot. Blood pressure and
// after-meal movement join this screen in later changes.
//
// Text here is plain English literals on purpose: this screen exists only in a personal fork and is
// not part of the translated catalogue. Colours, type and components are the app's own tokens.

private const val SLOT_TIME_STEP_MINUTES = 15
private const val ADHERENCE_DAYS = 7

@Composable
fun MyDayScreen(
    viewModel: AppViewModel,
    onOpenBloodPressure: () -> Unit = {},
    onOpenMovement: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { MyDayStore.get(context) }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }

    var config by remember { mutableStateOf(store.config()) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var taken by remember { mutableStateOf(store.takenOn(today.toString())) }
    var log by remember { mutableStateOf(store.log()) }
    var nowMinute by remember { mutableStateOf(LocalTime.now().toSecondOfDay() / 60) }
    var editing by remember { mutableStateOf(config.activeSlots.isEmpty()) }
    var notificationsAllowed by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    // Blood pressure readings come from the shared database (the Lab Book's table), so they are
    // loaded asynchronously and refreshed by bumping this key.
    var bpReadings by remember { mutableStateOf<List<BpReading>>(emptyList()) }
    var bpReloadKey by remember { mutableStateOf(0) }
    LaunchedEffect(bpReloadKey) {
        bpReadings = runCatching {
            withContext(Dispatchers.IO) {
                BpLogic.readings(
                    viewModel.repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw),
                )
            }
        }.getOrDefault(emptyList())
    }

    // Movement lives in its own store; My Day shows a summary card and the "I've just eaten" button.
    val movementStore = remember { MovementStore.get(context) }
    var moveEntries by remember { mutableStateOf(movementStore.entries()) }
    var moveSession by remember { mutableStateOf(movementStore.session()) }
    var moveMessage by remember { mutableStateOf<String?>(null) }

    fun reload() {
        bpReloadKey++
        moveEntries = movementStore.entries()
        moveSession = movementStore.session()
        today = LocalDate.now()
        log = store.log()
        taken = log[today.toString()]?.keys.orEmpty()
        nowMinute = LocalTime.now().toSecondOfDay() / 60
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    // A tick can arrive from the notification's "Mark taken" action while the app is in the
    // background, and the date can roll over, so re-read on every resume.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Keep slot statuses (due / next) moving while the screen stays open.
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            nowMinute = LocalTime.now().toSecondOfDay() / 60
            if (LocalDate.now() != today) reload()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun setTaken(ids: List<String>, value: Boolean) {
        // Show the change at once; the write and the journal mirror follow off the main thread.
        taken = if (value) taken + ids else taken - ids.toSet()
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    MyDayActions.setTaken(store, viewModel.repo, ids, value, today)
                }
            }
            log = store.log()
            taken = log[today.toString()]?.keys.orEmpty()
        }
    }

    fun saveConfig(updated: MyDayConfig) {
        config = updated
        store.saveConfig(updated)
        MyDayReminder.reschedule(context)
    }

    val todayKey = today.toString()
    val bpLogged = BpLogic.loggedPeriods(bpReadings, todayKey).map { BpLogic.slotFor(it) }.toSet()
    val views = MyDayLogic.slots(config, taken, nowMinute, bpLogged)
    val (doneSlots, totalSlots) = MyDayLogic.progress(views)
    val subtitle = remember(today) { today.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())) }

    ScreenScaffold(title = "My Day", subtitle = subtitle) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            if (views.isEmpty()) {
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Build your day", style = NoopType.headline, color = Palette.textPrimary)
                        Text(
                            "Add each supplement you take, with its dose and the time of day you take it, " +
                                "and switch on blood pressure readings if you take them. " +
                                "They appear here as a checklist, grouped by slot.",
                            style = NoopType.subhead,
                            color = Palette.textSecondary,
                        )
                    }
                }
            } else {
                ProgressLine(done = doneSlots, total = totalSlots)
                for (view in views) {
                    SlotCard(
                        view = view,
                        use24Hour = use24Hour,
                        bpReading = BpLogic.periodFor(view.slot)?.let { BpLogic.latestIn(bpReadings, todayKey, it) },
                        onLogBp = onOpenBloodPressure,
                        onToggle = { id, value -> setTaken(listOf(id), value) },
                        onMarkAll = { setTaken(view.remaining.map { it.id }, true) },
                    )
                }
                val recentDays = remember(today) {
                    (ADHERENCE_DAYS downTo 1).map { today.minusDays(it.toLong()).toString() }
                }
                val adherence = MyDayLogic.adherencePercent(config, log, recentDays)
                if (adherence != null) {
                    Text(
                        "Previous $ADHERENCE_DAYS days: $adherence% of doses taken",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            MovementSummaryCard(
                covered = MovementLogic.mealsCovered(MovementLogic.entriesOn(moveEntries, todayKey)).size,
                streak = MovementLogic.streak(MovementLogic.daysWithAfterMeal(moveEntries), today),
                sessionSport = moveSession?.sport,
                message = moveMessage,
                onOpen = onOpenMovement,
                onJustEaten = {
                    val meal = MovementActions.justEaten(movementStore)
                    MovementReminder.scheduleMeals(context)
                    moveMessage = "${meal.label} noted."
                },
            )

            NoopButton(
                text = if (editing) "Done editing" else "Edit my stack",
                kind = NoopButtonKind.Secondary,
                fullWidth = true,
            ) { editing = !editing }

            if (editing) {
                StackEditor(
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

            Text(
                "Personal build $PERSONAL_BUILD",
                style = NoopType.footnote,
                color = Palette.textTertiary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun MovementSummaryCard(
    covered: Int,
    streak: Int,
    sessionSport: String?,
    message: String?,
    onOpen: () -> Unit,
    onJustEaten: () -> Unit,
) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                PersonalCardLabel("After-meal movement", modifier = Modifier.weight(1f))
                Text(
                    "$covered of ${MovementLogic.DAILY_TARGET} today",
                    style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (covered >= MovementLogic.DAILY_TARGET) Palette.statusPositive else Palette.textSecondary,
                )
            }
            if (streak > 0) {
                Text(
                    if (streak == 1) "1 day in a row" else "$streak days in a row",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            if (sessionSport != null) {
                Text("$sessionSport session in progress", style = NoopType.subhead, color = Palette.accent)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NoopButton(text = "Log movement", onClick = onOpen)
                NoopButton(text = "I've just eaten", kind = NoopButtonKind.Secondary, onClick = onJustEaten)
            }
            if (message != null) {
                Text(message, style = NoopType.subhead, color = Palette.statusPositive)
            }
        }
    }
}

@Composable
private fun ProgressLine(done: Int, total: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            if (done == total) "All $total slots done" else "$done of $total slots done",
            style = NoopType.subhead,
            color = Palette.textSecondary,
        )
        val shape = RoundedCornerShape(3.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(Palette.textTertiary.copy(alpha = 0.22f), shape)
                .semantics { contentDescription = "$done of $total slots done" },
        ) {
            val fraction by animateFloatAsState(
                targetValue = if (total > 0) done.toFloat() / total else 0f,
                animationSpec = personalMotion(),
                label = "my-day-progress",
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(6.dp)
                    .background(Palette.accent, shape),
            )
        }
    }
}

@Composable
private fun SlotCard(
    view: SlotView,
    use24Hour: Boolean,
    bpReading: BpReading?,
    onLogBp: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onMarkAll: () -> Unit,
) {
    val (statusLabel, statusColor) = when (view.status) {
        SlotStatus.DONE -> "DONE" to Palette.statusPositive
        SlotStatus.DUE -> "DUE NOW" to Palette.statusWarning
        SlotStatus.NEXT -> "NEXT" to Palette.accent
        SlotStatus.LATER -> "LATER" to Palette.textTertiary
    }
    val tint: Color? = when (view.status) {
        SlotStatus.DUE -> Palette.statusWarning
        SlotStatus.NEXT -> Palette.accent
        else -> null
    }
    NoopCard(tint = tint) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                PersonalCardLabel(
                    view.slot.label + " · " + MyDayLogic.formatMinute(view.minute, use24Hour),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    statusLabel,
                    style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = statusColor,
                )
            }
            if (view.bpRequired) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClickLabel = "Open blood pressure", onClick = onLogBp),
                ) {
                    Text(
                        "Blood pressure",
                        style = NoopType.body,
                        color = Palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (bpReading != null) {
                        val at = Instant.ofEpochSecond(bpReading.takenAt).atZone(ZoneId.systemDefault()).toLocalTime()
                        Text(
                            "${bpReading.systolic}/${bpReading.diastolic}",
                            style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
                            color = Palette.textPrimary,
                        )
                        Text(
                            "  " + MyDayLogic.formatMinute(at.toSecondOfDay() / 60, use24Hour),
                            style = NoopType.subhead,
                            color = Palette.textTertiary,
                        )
                    } else {
                        NoopButton(text = "Log reading", kind = NoopButtonKind.Secondary, onClick = onLogBp)
                    }
                }
            }
            for (item in view.items) {
                val checked = item.id in view.takenIds
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClickLabel = if (checked) "Mark not taken" else "Mark taken") {
                            onToggle(item.id, !checked)
                        },
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { onToggle(item.id, it) },
                        colors = CheckboxDefaults.colors(
                            checkedColor = Palette.accent,
                            uncheckedColor = Palette.textTertiary,
                            checkmarkColor = Palette.surfaceBase,
                        ),
                    )
                    val nameColor by animateColorAsState(
                        targetValue = if (checked) Palette.textTertiary else Palette.textPrimary,
                        animationSpec = personalMotion(),
                        label = "supplement-name",
                    )
                    Text(item.name, style = NoopType.body, color = nameColor, modifier = Modifier.weight(1f))
                    if (item.dose.isNotBlank()) {
                        Text(item.dose, style = NoopType.subhead, color = Palette.textTertiary)
                    }
                }
            }
            if (view.remaining.size > 1) {
                Spacer(Modifier.height(4.dp))
                NoopButton(
                    text = if (view.remaining.size == view.items.size) "Mark all taken" else "Mark the rest taken",
                    fullWidth = true,
                    onClick = onMarkAll,
                )
            }
        }
    }
}

@Composable
private fun StackEditor(
    config: MyDayConfig,
    use24Hour: Boolean,
    notificationsAllowed: Boolean,
    onAllowNotifications: () -> Unit,
    onChange: (MyDayConfig) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val food = remember { FoodStore(context) }
    var name by remember { mutableStateOf("") }
    var dose by remember { mutableStateOf("") }
    var slot by remember { mutableStateOf(DaySlot.MORNING) }
    // The stack item being changed, or null while adding a new one. Its id is kept, so its history stays with it.
    var editingId by remember { mutableStateOf<String?>(null) }
    // What a label photo gave for the item in the form, kept on saving if the dose is left as the label's serving.
    var fromLabel by remember { mutableStateOf<SupplementContent?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val ai = remember { FoodEstimator.provider(context) }
    fun clear() { name = ""; dose = ""; editingId = null; fromLabel = null }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel(if (editingId == null) "Add a supplement" else "Change a supplement")
            if (editingId == null) {
                Text("Photograph the label to fill this in, or type it.", style = NoopType.caption, color = Palette.textSecondary)
                PhotoButtons(
                    food,
                    onPhoto = { path ->
                        if (path == null) {
                            note = "That photo could not be read."
                        } else {
                            busy = true
                            note = "Reading the label…"
                            scope.launch {
                                FoodEstimator.supplementLabel(context, listOf(path))
                                    .onSuccess { read ->
                                        name = read.name
                                        dose = read.dose
                                        fromLabel = read
                                        note = "Read from the label. ${read.basis} Check the name and dose, then add it."
                                    }
                                    .onFailure { note = it.message ?: "The label could not be read." }
                                // The photo was only needed for the reading.
                                runCatching { java.io.File(path).delete() }
                                busy = false
                            }
                        }
                    },
                    onMessage = { note = it },
                )
                Text(
                    (ai?.let { "A photo is sent to ${it.displayName}, the service your AI Coach uses, to be read. " } ?: "Reading a photo needs the AI Coach to have a key saved. ") +
                        "Nothing else is sent, and only when you take or choose one.",
                    style = NoopType.caption, color = Palette.textTertiary,
                )
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(FoodNutrients.MAX_NAME) },
                label = { Text("Name") },
                singleLine = true,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = dose,
                onValueChange = { dose = it.take(FoodNutrients.MAX_DOSE) },
                label = { Text("Dose (optional), e.g. 400 mg") },
                singleLine = true,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (option in DaySlot.entries) {
                    SlotChip(
                        label = option.label,
                        selected = option == slot,
                        modifier = Modifier.weight(1f),
                    ) { slot = option }
                }
            }
            note?.let { Text(it, style = NoopType.caption, color = Palette.textSecondary) }
            NoopButton(text = if (editingId == null) "Add to my stack" else "Save changes", fullWidth = true, enabled = name.isNotBlank() && !busy) {
                val trimmed = name.trim()
                if (trimmed.isNotEmpty()) {
                    val id = editingId ?: MyDayLogic.newId(config.supplements.map { it.id }.toSet(), trimmed)
                    val item = Supplement(id, trimmed, dose.trim(), slot)
                    onChange(config.copy(supplements = MyDayLogic.withSupplement(config.supplements, item)))
                    // What the label said one serving contains goes with the item, as long as the dose is still that serving.
                    val known = food.supplementContents()
                    val keep = FoodNutrients.contentToKeep(fromLabel, item.name, item.dose)
                    if (keep != null) food.saveSupplementContents(known + (id to keep))
                    note = when {
                        keep != null -> "Saved, with what one dose contains from its label."
                        editingId != null && known[id]?.let { it.dose != item.dose || it.name != item.name } == true ->
                            "Saved. Its contents will be worked out again for the new dose: open Vitamins or Minerals on the Meals screen."
                        else -> "Saved."
                    }
                    clear()
                }
            }
            if (editingId != null) {
                NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, fullWidth = true) { clear(); note = null }
            }
        }
    }

    if (config.supplements.isNotEmpty()) {
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                PersonalCardLabel("My stack")
                for (s in DaySlot.entries.flatMap { config.inSlot(it) }) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).clickable(onClickLabel = "Change ${s.name}") {
                                name = s.name; dose = s.dose; slot = s.slot; editingId = s.id; fromLabel = null
                                note = "Change the dose, name or time above, then save."
                            },
                        ) {
                            Text(s.name, style = NoopType.body, color = if (s.id == editingId) Palette.accent else Palette.textPrimary)
                            Text(
                                if (s.dose.isBlank()) s.slot.label else "${s.slot.label} · ${s.dose}",
                                style = NoopType.caption,
                                color = Palette.textTertiary,
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .width(48.dp)
                                .clickable(onClickLabel = "Remove ${s.name}") {
                                    onChange(config.copy(supplements = config.supplements.filterNot { it.id == s.id }))
                                },
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove ${s.name}", tint = Palette.textTertiary)
                        }
                    }
                }
                Text(
                    "Tap an item to change its dose, name or time. Removing an item keeps what you already logged for it.",
                    style = NoopType.footnote,
                    color = Palette.textTertiary,
                )
            }
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Blood pressure")
            SettingsToggleRow(
                title = "Morning reading",
                detail = "Adds a blood pressure reading to the Morning slot.",
                checked = DaySlot.MORNING in config.bpSlots,
                onCheckedChange = { on ->
                    onChange(config.copy(bpSlots = if (on) config.bpSlots + DaySlot.MORNING else config.bpSlots - DaySlot.MORNING))
                },
            )
            SettingsToggleRow(
                title = "Evening reading",
                detail = "Adds a blood pressure reading to the Evening slot.",
                checked = DaySlot.EVENING in config.bpSlots,
                onCheckedChange = { on ->
                    onChange(config.copy(bpSlots = if (on) config.bpSlots + DaySlot.EVENING else config.bpSlots - DaySlot.EVENING))
                },
            )
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Reminders")
            SettingsToggleRow(
                title = "Remind me at each slot",
                detail = "One notification per slot, with a Mark taken button. Skipped if the slot is already done.",
                checked = config.remindersEnabled,
                onCheckedChange = { onChange(config.copy(remindersEnabled = it)) },
            )
            if (config.remindersEnabled && !notificationsAllowed) {
                Text(
                    "Notifications are switched off for this app, so reminders can't appear.",
                    style = NoopType.subhead,
                    color = Palette.statusWarning,
                )
                NoopButton(text = "Allow notifications", kind = NoopButtonKind.Secondary, onClick = onAllowNotifications)
            }
            for (option in DaySlot.entries) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(option.label, style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    StepperField(
                        value = MyDayLogic.formatMinute(config.minuteFor(option), use24Hour),
                        accessibility = "${option.label} time",
                        onMinus = {
                            val m = MyDayLogic.stepMinute(config.minuteFor(option), -SLOT_TIME_STEP_MINUTES)
                            onChange(config.copy(slotMinutes = config.slotMinutes + (option to m)))
                        },
                        onPlus = {
                            val m = MyDayLogic.stepMinute(config.minuteFor(option), SLOT_TIME_STEP_MINUTES)
                            onChange(config.copy(slotMinutes = config.slotMinutes + (option to m)))
                        },
                    )
                }
            }
        }
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Appearance")
            SettingsToggleRow(
                title = "Calm colours",
                detail = "Keep colour for scores, warnings, sleep stages, heart-rate zones and the heart. Everything else is drawn in neutral tones.",
                checked = PersonalLook.calmColours,
                onCheckedChange = { PersonalLook.useCalmColours(it) },
            )
        }
    }
}

@Composable
private fun SlotChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (selected) Palette.accentMuted else Palette.surfaceInset, shape)
            .border(1.dp, if (selected) Palette.accent else Palette.hairlineStrong, shape)
            .clickable(onClickLabel = label, onClick = onClick),
    ) {
        Text(
            label,
            style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = Palette.textPrimary,
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Palette.textPrimary,
    unfocusedTextColor = Palette.textPrimary,
    cursorColor = Palette.accent,
    focusedBorderColor = Palette.accent,
    unfocusedBorderColor = Palette.hairlineStrong,
    focusedContainerColor = Palette.surfaceInset,
    unfocusedContainerColor = Palette.surfaceInset,
    focusedLabelColor = Palette.accent,
    unfocusedLabelColor = Palette.textTertiary,
)
