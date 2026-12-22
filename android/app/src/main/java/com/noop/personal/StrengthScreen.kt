package com.noop.personal

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.noop.analytics.WorkoutSport
import com.noop.ui.AppViewModel
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private const val STRENGTH_SPORT = "Strength Training"

/**
 * Strength trainer. The user says where they are and how long they have; the app lays out a balanced
 * session from the bundled exercise library, walks them through it one set at a time, and keeps what
 * they lifted so the next session can ask for a little more.
 */
@Composable
fun StrengthScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val store = remember { StrengthStore(context) }
    var library by remember { mutableStateOf<List<Exercise>?>(null) }
    var history by remember { mutableStateOf(emptyList<DoneSession>()) }
    var open by remember { mutableStateOf<OpenSession?>(null) }
    var draft by remember { mutableStateOf<SessionPlan?>(null) }
    var finished by remember { mutableStateOf<DoneSession?>(null) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { Triple(store.library(), store.sessions(), store.open) }
        history = loaded.second
        open = loaded.third
        library = loaded.first
    }

    val lib = library
    val current = open
    ScreenScaffold(title = "Strength trainer", subtitle = "A session built for the time and kit you have") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            when {
                lib == null -> NoopCard { Text("Loading exercises…", style = NoopType.subhead, color = Palette.textSecondary) }
                lib.isEmpty() -> NoopCard { Text("The exercise library could not be read.", style = NoopType.subhead, color = Palette.statusWarning) }
                current != null -> ActiveSession(
                    viewModel = viewModel,
                    store = store,
                    library = lib,
                    history = history,
                    open = current,
                    onChange = { store.open = it; open = it },
                    onFinish = { done ->
                        store.open = null
                        open = null
                        if (done != null) {
                            store.add(done)
                            history = history + done
                        }
                        finished = done
                    },
                )
                draft != null -> PlanPreview(
                    plan = draft!!,
                    library = lib,
                    history = history,
                    store = store,
                    onChange = { draft = it },
                    onBack = { draft = null },
                    onStart = {
                        val plan = draft!!
                        // A workout already running on the strap is left alone, and left running at the end.
                        val owns = viewModel.activeWorkout.value == null
                        if (owns) {
                            val sport = WorkoutSport.all.firstOrNull { it.name == STRENGTH_SPORT } ?: WorkoutSport.default
                            viewModel.startWorkout(sport)
                        }
                        val started = OpenSession(System.currentTimeMillis(), plan.request, OpenSessionCodec.items(plan), emptyList(), owns)
                        store.open = started
                        open = started
                        draft = null
                        finished = null
                    },
                )
                else -> {
                    finished?.let { SummaryCard(it, lib, history) }
                    SetupCard(viewModel, store, history) { request -> draft = StrengthPlanner.plan(request, lib, history) }
                    WeekCard(history, lib)
                    HistoryCard(history)
                    CreditsCard()
                }
            }
        }
    }
}

// ── Setup ───────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun SetupCard(viewModel: AppViewModel, store: StrengthStore, history: List<DoneSession>, onBuild: (PlanRequest) -> Unit) {
    val today by viewModel.today.collectAsState()
    var place by remember { mutableStateOf(store.place) }
    var minutes by remember { mutableIntStateOf(store.minutes) }
    var focus by remember { mutableStateOf(StrengthPlanner.suggestedFocus(history, System.currentTimeMillis())) }
    var homeKit by remember { mutableStateOf(store.homeKit) }
    var easyOnLegs by remember { mutableStateOf(false) }
    val effort = Effort.from(today?.recovery)

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("New session", style = NoopType.headline, color = Palette.textPrimary)

            Label("Where")
            ChipRow(Place.entries.map { it.label }, Place.entries.indexOf(place)) { place = Place.entries[it]; store.place = place }

            if (place == Place.HOME) {
                Label("What you have at home")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for (kit in Kit.HOME_CHOICES) {
                        PersonalChip(kit.label, kit in homeKit, Modifier.weight(1f)) {
                            homeKit = (if (kit in homeKit) homeKit - kit else homeKit + kit) + Kit.NONE
                            store.homeKit = homeKit
                        }
                    }
                }
            }

            Label("How long")
            ChipRow(StrengthPlanner.MINUTE_CHOICES.map { "$it min" }, StrengthPlanner.MINUTE_CHOICES.indexOf(minutes)) {
                minutes = StrengthPlanner.MINUTE_CHOICES[it]; store.minutes = minutes
            }

            Label("Focus")
            ChipRow(Focus.entries.map { it.label }, Focus.entries.indexOf(focus)) { focus = Focus.entries[it] }

            if (focus != Focus.UPPER) {
                SwitchRow("Running tomorrow", "Keeps leg work to two lighter sets.", easyOnLegs) { easyOnLegs = it }
            }

            val recovery = today?.recovery
            Text(
                when {
                    recovery == null -> "No Recovery score yet today, so the session is pitched as normal."
                    effort == Effort.EASY -> "Recovery ${recovery.roundToInt()}%: an easy day. Two sets of each, and stop well short of your limit."
                    effort == Effort.PUSH -> "Recovery ${recovery.roundToInt()}%: a good day to push for an extra repetition."
                    else -> "Recovery ${recovery.roundToInt()}%: a normal session."
                },
                style = NoopType.caption,
                color = Palette.textSecondary,
            )

            NoopButton("Build my session", fullWidth = true) {
                onBuild(
                    PlanRequest(
                        place = place,
                        minutes = minutes,
                        focus = focus,
                        kit = if (place == Place.GYM) Kit.GYM else homeKit + Kit.NONE,
                        effort = effort,
                        easyOnLegs = easyOnLegs && focus != Focus.UPPER,
                        excluded = store.excluded,
                    ),
                )
            }
        }
    }
}

// ── Plan preview ────────────────────────────────────────────────────────────────────────────────

@Composable
private fun PlanPreview(
    plan: SessionPlan,
    library: List<Exercise>,
    history: List<DoneSession>,
    store: StrengthStore,
    onChange: (SessionPlan) -> Unit,
    onBack: () -> Unit,
    onStart: () -> Unit,
) {
    var swapping by remember { mutableStateOf<PlannedExercise?>(null) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${plan.request.minutes} minutes · ${plan.request.place.label} · ${plan.request.focus.label}", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "${plan.items.size} exercises, ${plan.sets} sets, about ${(plan.seconds / 60.0).roundToInt()} minutes with the warm-up and rests.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            if (plan.items.isEmpty()) {
                Text("Nothing fits with the equipment chosen. Go back and add some kit or time.", style = NoopType.subhead, color = Palette.statusWarning)
            }
            HorizontalDivider(color = Palette.hairlineStrong)
            Text("Warm-up · ${plan.warmUpSeconds / 60} min", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
            Text(StrengthPlanner.warmUp(plan.request.focus).joinToString(" · "), style = NoopType.caption, color = Palette.textSecondary)
            plan.items.forEachIndexed { index, item ->
                HorizontalDivider(color = Palette.hairlineStrong)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${index + 1}. ${item.exercise.name}", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                        Text("${item.target} · rest ${item.restSeconds}s · ${item.exercise.muscles.joinToString(", ")}", style = NoopType.caption, color = Palette.textSecondary)
                        Progression.suggest(item, history).lastLine?.let { Text(it, style = NoopType.caption, color = Palette.textTertiary) }
                    }
                    NoopButton("Swap", kind = NoopButtonKind.Tertiary) { swapping = item }
                }
            }
            NoopButton("Start session", fullWidth = true, enabled = plan.items.isNotEmpty(), onClick = onStart)
            NoopButton("Back", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onBack)
            Text(
                "Starting also starts a Strength Training workout on the strap, so heart rate and Load are recorded.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
    swapping?.let { item ->
        SwapDialog(
            item = item,
            choices = StrengthPlanner.choices(item.exercise.slot, plan.request, library).filter { c -> plan.items.none { it.exercise.id == c.id } },
            onPick = { replacement ->
                onChange(plan.copy(items = plan.items.map { if (it === item) it.copy(exercise = replacement, holdSeconds = if (replacement.timed) 35 else 0) else it }))
                swapping = null
            },
            onNever = { replacement ->
                store.excluded = store.excluded + item.exercise.id
                val request = plan.request.copy(excluded = store.excluded)
                onChange(
                    plan.copy(
                        request = request,
                        items = plan.items.mapNotNull { if (it === item) replacement?.let { r -> it.copy(exercise = r, holdSeconds = if (r.timed) 35 else 0) } else it },
                    ),
                )
                swapping = null
            },
            onDismiss = { swapping = null },
        )
    }
}

@Composable
private fun SwapDialog(
    item: PlannedExercise,
    choices: List<Exercise>,
    onPick: (Exercise) -> Unit,
    onNever: (Exercise?) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Swap ${item.exercise.name}", style = NoopType.headline, color = Palette.textPrimary)
                Text("Other ways to train the same movement with the kit you have.", style = NoopType.caption, color = Palette.textSecondary)
                if (choices.isEmpty()) Text("There is no other exercise for this movement with your kit.", style = NoopType.subhead, color = Palette.textSecondary)
                for (choice in choices.take(8)) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Use ${choice.name}") { onPick(choice) }.padding(vertical = 8.dp),
                    ) {
                        Text(choice.name, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                        Text(choice.needs.filter { it != Kit.NONE }.joinToString(", ") { it.label }.ifEmpty { "No equipment" }, style = NoopType.caption, color = Palette.textTertiary)
                    }
                }
                NoopButton("Never give me ${item.exercise.name}", kind = NoopButtonKind.Secondary, fullWidth = true) { onNever(choices.firstOrNull()) }
                NoopButton("Cancel", kind = NoopButtonKind.Tertiary, fullWidth = true, onClick = onDismiss)
            }
        }
    }
}

// ── The session itself ──────────────────────────────────────────────────────────────────────────

@Composable
private fun ActiveSession(
    viewModel: AppViewModel,
    store: StrengthStore,
    library: List<Exercise>,
    history: List<DoneSession>,
    open: OpenSession,
    onChange: (OpenSession) -> Unit,
    onFinish: (DoneSession?) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val plan = remember(open.items) { OpenSessionCodec.plan(open, library) }
    val bpm by viewModel.bpm.collectAsState()
    val live by viewModel.live.collectAsState()
    val today by viewModel.today.collectAsState()
    val strapBpm = bpm?.takeIf { live.bonded && live.worn && it >= 30 }
    val resting = today?.restingHr
    var byHeartRate by remember { mutableStateOf(store.restByHeartRate) }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var restStart by remember { mutableLongStateOf(0L) }
    var restPlanned by remember { mutableIntStateOf(0) }
    var restPeak by remember { mutableStateOf<Int?>(null) }
    var restCalled by remember { mutableStateOf(false) }
    var swapping by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }

    // The screen stays on while a session is open: the phone is on the floor, not in a hand.
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500L)
            now = System.currentTimeMillis()
        }
    }

    val doneFor = { id: String -> open.done.count { it.exerciseId == id } }
    val index = plan.items.indexOfFirst { doneFor(it.exercise.id) < it.sets }
    val item = plan.items.getOrNull(index)

    fun finish() {
        val done = if (open.done.isEmpty()) null else DoneSession(open.startMs, System.currentTimeMillis(), open.request.place, open.request.focus, open.request.minutes, open.done)
        if (open.ownsWorkout) {
            if (done == null) viewModel.discardWorkout() else viewModel.endWorkout()
        }
        if (done != null) {
            VoiceOutput.say(context, StrengthSpeech.finished(done.sets.size, ((done.endMs - done.startMs) / 60_000L).toInt()))
        }
        onFinish(done)
    }

    if (item == null) {
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("All sets done", style = NoopType.title2, color = Palette.textPrimary)
                Text("${open.done.size} sets logged.", style = NoopType.subhead, color = Palette.textSecondary)
                NoopButton("Finish and save", fullWidth = true) { finish() }
            }
        }
        return
    }

    val setNumber = doneFor(item.exercise.id) + 1
    val suggestion = remember(item.exercise.id, history) { Progression.suggest(item, history) }
    val earlier = open.done.lastOrNull { it.exerciseId == item.exercise.id }
    var weight by remember(item.exercise.id) {
        mutableStateOf(earlier?.weightKg ?: suggestion.weightKg ?: defaultWeight(item.exercise))
    }
    var reps by remember(item.exercise.id, setNumber) {
        mutableIntStateOf(earlier?.reps ?: if (item.holdSeconds > 0) item.holdSeconds else suggestion.reps?.coerceIn(1, 60) ?: (item.repsLow + 2))
    }

    // Spoken once as each exercise comes up.
    LaunchedEffect(item.exercise.id) {
        if (setNumber == 1) VoiceOutput.say(context, StrengthSpeech.exercise(item, index + 1, plan.items.size))
    }

    val resting0 = restStart > 0L
    val elapsed = if (resting0) ((now - restStart) / 1000L).toInt() else 0
    // The pulse often keeps climbing for a few seconds after the last repetition, so the peak is taken
    // over the first ten seconds of the rest, not at the tap.
    LaunchedEffect(now) {
        if (resting0 && strapBpm != null && elapsed <= 10) restPeak = maxOf(restPeak ?: 0, strapBpm)
    }
    val ready = resting0 && RestRule.ready(elapsed, restPlanned, strapBpm, restPeak, resting, byHeartRate)
    LaunchedEffect(ready) {
        if (ready && !restCalled) {
            restCalled = true
            VoiceOutput.say(context, StrengthSpeech.go(setNumber, item.sets))
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Exercise ${index + 1} of ${plan.items.size}", style = NoopType.caption, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                Text(clock(((now - open.startMs) / 1000L).toInt()), style = NoopType.caption, color = Palette.textTertiary)
            }
            Text(item.exercise.name, style = NoopType.title2, color = Palette.textPrimary)
            Text("${item.target} · ${item.exercise.muscles.joinToString(", ")}", style = NoopType.subhead, color = Palette.textSecondary)
            ExercisePhotos(item.exercise)
            suggestion.lastLine?.let { Text(it, style = NoopType.caption, color = Palette.textSecondary) }
            suggestion.advice?.let { Text(it, style = NoopType.caption, color = Palette.accent) }
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (resting0) {
                val target = if (byHeartRate) RestRule.target(restPeak, resting) else null
                Text(if (ready) "Ready for set $setNumber of ${item.sets}" else "Rest", style = NoopType.headline, color = if (ready) Palette.statusPositive else Palette.textPrimary)
                Text(clock(elapsed), style = NoopType.title1, color = Palette.textPrimary)
                Text(
                    when {
                        strapBpm != null && target != null -> "Heart rate $strapBpm. Next set at $target or below, or after ${clock(RestRule.maximum(restPlanned))}."
                        strapBpm != null -> "Heart rate $strapBpm. Planned rest ${clock(restPlanned)}."
                        else -> "Planned rest ${clock(restPlanned)}."
                    },
                    style = NoopType.caption,
                    color = Palette.textSecondary,
                )
                NoopButton(if (ready) "Start set $setNumber" else "Skip the rest", fullWidth = true, kind = if (ready) NoopButtonKind.Primary else NoopButtonKind.Secondary) {
                    restStart = 0L
                }
            } else {
                Text("Set $setNumber of ${item.sets}", style = NoopType.headline, color = Palette.textPrimary)
                if (!item.exercise.bodyweight) {
                    Stepper("Weight", "${Progression.kg(weight)} kg", { weight = (weight - weightStep(item.exercise)).coerceAtLeast(0.0) }, { weight += weightStep(item.exercise) })
                }
                Stepper(
                    if (item.holdSeconds > 0) "Seconds held" else if (item.exercise.oneSided) "Reps each side" else "Reps",
                    reps.toString(),
                    { reps = (reps - if (item.holdSeconds > 0) 5 else 1).coerceAtLeast(1) },
                    { reps += if (item.holdSeconds > 0) 5 else 1 },
                )
                NoopButton("Set done", fullWidth = true) {
                    val set = DoneSet(item.exercise.id, if (item.exercise.bodyweight) null else weight, reps)
                    val updated = open.copy(done = open.done + set)
                    onChange(updated)
                    val lastOfExercise = setNumber >= item.sets
                    val lastOfAll = lastOfExercise && index == plan.items.lastIndex
                    if (!lastOfAll && !lastOfExercise) {
                        restPlanned = item.restSeconds
                        restStart = System.currentTimeMillis()
                        restPeak = strapBpm
                        restCalled = false
                        VoiceOutput.say(context, StrengthSpeech.rest(item.restSeconds))
                    }
                }
            }
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("How to do it", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
            item.exercise.steps.forEachIndexed { i, step ->
                Text("${i + 1}. $step", style = NoopType.caption, color = Palette.textSecondary)
            }
            if (item.exercise.alsoWorks.isNotEmpty()) {
                Text("Also works: ${item.exercise.alsoWorks.joinToString(", ")}", style = NoopType.caption, color = Palette.textTertiary)
            }
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SwitchRow("Rest by heart rate", "Ends the rest when your pulse has come back down. Off uses the clock only.", byHeartRate) {
                byHeartRate = it; store.restByHeartRate = it
            }
            if (setNumber == 1) NoopButton("Swap this exercise", kind = NoopButtonKind.Secondary, fullWidth = true) { swapping = true }
            NoopButton("Skip to the next exercise", kind = NoopButtonKind.Secondary, fullWidth = true) {
                // What was done stays logged; the rest of this exercise is dropped from the plan.
                val done = doneFor(item.exercise.id)
                onChange(open.copy(items = open.items.mapNotNull { if (it.exerciseId != item.exercise.id) it else if (done == 0) null else it.copy(sets = done) }))
                restStart = 0L
            }
            if (confirmEnd) {
                Text(
                    if (open.done.isEmpty()) "No sets logged yet, so nothing will be saved." else "${open.done.size} sets will be saved.",
                    style = NoopType.caption,
                    color = Palette.textSecondary,
                )
                NoopButton("Yes, end the session", kind = NoopButtonKind.Destructive, fullWidth = true) { finish() }
                NoopButton("Keep going", kind = NoopButtonKind.Tertiary, fullWidth = true) { confirmEnd = false }
            } else {
                NoopButton("End session early", kind = NoopButtonKind.Tertiary, fullWidth = true) { confirmEnd = true }
            }
        }
    }

    if (swapping) {
        SwapDialog(
            item = item,
            choices = StrengthPlanner.choices(item.exercise.slot, open.request, library).filter { c -> open.items.none { it.exerciseId == c.id } },
            onPick = { replacement ->
                onChange(open.copy(items = open.items.map { if (it.exerciseId == item.exercise.id) it.copy(exerciseId = replacement.id, holdSeconds = if (replacement.timed) 35 else 0) else it }))
                swapping = false
            },
            onNever = { replacement ->
                store.excluded = store.excluded + item.exercise.id
                onChange(
                    open.copy(
                        items = open.items.mapNotNull {
                            if (it.exerciseId != item.exercise.id) it else replacement?.let { r -> it.copy(exerciseId = r.id, holdSeconds = if (r.timed) 35 else 0) }
                        },
                    ),
                )
                swapping = false
            },
            onDismiss = { swapping = false },
        )
    }
}

private fun defaultWeight(exercise: Exercise): Double = when {
    Kit.BARBELL in exercise.needs -> 20.0
    Kit.MACHINE in exercise.needs || Kit.CABLE in exercise.needs -> 20.0
    else -> 8.0
}

private fun weightStep(exercise: Exercise): Double = when {
    Kit.BARBELL in exercise.needs || Kit.MACHINE in exercise.needs || Kit.CABLE in exercise.needs -> 2.5
    else -> 1.0
}

private fun clock(seconds: Int): String = String.format(Locale.US, "%d:%02d", seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)

@Composable
private fun ExercisePhotos(exercise: Exercise) {
    val context = LocalContext.current
    val images by produceState(emptyList<ImageBitmap>(), exercise.id) {
        value = withContext(Dispatchers.IO) {
            exercise.photos.mapNotNull { name ->
                runCatching { context.assets.open("strength/photos/$name").use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
            }
        }
    }
    if (images.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        images.forEachIndexed { i, image ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Image(
                    bitmap = image,
                    contentDescription = "${exercise.name}, ${if (i == 0) "start" else "finish"} position",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1.2f).clip(RoundedCornerShape(12.dp)),
                )
                Text(if (i == 0) "Start" else "Finish", style = NoopType.caption.copy(textAlign = TextAlign.Center), color = Palette.textTertiary, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

// ── Cards on the front page ─────────────────────────────────────────────────────────────────────

@Composable
private fun SummaryCard(done: DoneSession, library: List<Exercise>, history: List<DoneSession>) {
    val byId = remember(library) { library.associateBy { it.id } }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Session saved", style = NoopType.headline, color = Palette.statusPositive)
            Text("${done.sets.size} sets in ${((done.endMs - done.startMs) / 60_000L).toInt()} minutes.", style = NoopType.subhead, color = Palette.textSecondary)
            for ((id, sets) in done.sets.groupBy { it.exerciseId }) {
                val weightText = sets.mapNotNull { it.weightKg }.maxOrNull()?.let { "${Progression.kg(it)} kg × " } ?: ""
                Text("${byId[id]?.name ?: id}: $weightText${sets.joinToString(", ") { it.reps.toString() }}", style = NoopType.caption, color = Palette.textSecondary)
            }
            val gains = StrengthWeek.gains(history, library).filter { g -> done.sets.any { it.exerciseId == g.first.id } }
            if (gains.isNotEmpty()) {
                Text("Heavier than last time: " + gains.joinToString(", ") { "${it.first.name} +${Progression.kg(it.second)} kg" }, style = NoopType.caption, color = Palette.accent)
            }
        }
    }
}

@Composable
private fun WeekCard(history: List<DoneSession>, library: List<Exercise>) {
    val tally = remember(history) { StrengthWeek.tally(history, library, System.currentTimeMillis()) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Last 7 days", style = NoopType.headline, color = Palette.textPrimary)
            if (tally.sessions == 0) {
                Text("No strength sessions logged yet.", style = NoopType.subhead, color = Palette.textSecondary)
            } else {
                Text("${tally.sessions} session${if (tally.sessions == 1) "" else "s"}, ${tally.minutes} minutes.", style = NoopType.subhead, color = Palette.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for ((area, sets) in tally.setsByArea) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(sets.toString(), style = NoopType.headline, color = if (sets == 0) Palette.textTertiary else Palette.textPrimary)
                            Text(area.label, style = NoopType.caption, color = Palette.textTertiary)
                        }
                    }
                }
                Text("Sets per area.", style = NoopType.caption, color = Palette.textTertiary)
                if (tally.missing.isNotEmpty()) {
                    Text("Not trained this week: ${tally.missing.joinToString(", ") { it.label.lowercase(Locale.US) }}.", style = NoopType.caption, color = Palette.statusWarning)
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(history: List<DoneSession>) {
    if (history.isEmpty()) return
    val format = remember { DateTimeFormatter.ofPattern("EEE d MMM", Locale.US).withZone(ZoneId.systemDefault()) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Recent sessions", style = NoopType.headline, color = Palette.textPrimary)
            for (s in history.sortedByDescending { it.startMs }.take(6)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(format.format(Instant.ofEpochMilli(s.startMs)), style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text("${s.place.label} · ${s.focus.label} · ${s.sets.size} sets", style = NoopType.caption, color = Palette.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun CreditsCard() {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("About the exercises", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
            Text(
                "Instructions and photos are from Free Exercise DB (public domain). Some exercise details are from the MoveKit Open Exercise Database, licensed CC BY 4.0. " +
                    "Everything is stored in the app; nothing is fetched online.",
                style = NoopType.caption,
                color = Palette.textSecondary,
            )
            Text(
                "Sessions follow general strength-training practice. They are no substitute for a trainer watching your form; stop any exercise that hurts.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

// ── Small pieces ────────────────────────────────────────────────────────────────────────────────

@Composable
private fun Label(text: String) {
    Text(text, style = NoopType.caption, color = Palette.textTertiary)
}

@Composable
private fun ChipRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        labels.forEachIndexed { i, label -> PersonalChip(label, i == selected, Modifier.weight(1f)) { onSelect(i) } }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingsToggleRow(title = title, detail = detail, checked = checked, onCheckedChange = onChange)
}

@Composable
private fun Stepper(label: String, value: String, onLess: () -> Unit, onMore: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(label, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
        PersonalChip("−", false, Modifier.widthIn(min = 56.dp), onLess)
        Text(value, style = NoopType.title2.copy(textAlign = TextAlign.Center), color = Palette.textPrimary, modifier = Modifier.widthIn(min = 84.dp))
        PersonalChip("+", false, Modifier.widthIn(min = 56.dp), onMore)
    }
}
