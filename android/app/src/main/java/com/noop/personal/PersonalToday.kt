package com.noop.personal

import com.noop.R
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.noop.ui.rememberReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

// MARK: - Personal additions to Today and Live (fork-only)
//
// Upstream's Today already leads with the three scores (Charge, Effort, Rest) and its own careful
// state handling, so this fork does not rebuild it. It adds a short stack of cards under the score
// header: a live heart-rate row with a beating heart, the next thing due on My Day, and the latest
// blood pressure. Each is a single composable called from one line in the upstream screen, to keep
// merges with upstream small.

/**
 * Navigation for the fork's cards without threading new callbacks through upstream screen signatures.
 * The app root binds this once ([PersonalNavBinder]); cards call [open] with a destination route.
 */
object PersonalNav {
    const val ROUTE_MY_DAY = "my_day"
    const val ROUTE_BLOOD_PRESSURE = "blood_pressure"
    const val ROUTE_MOVEMENT = "movement"
    const val ROUTE_LIVE = "live"
    const val ROUTE_BODY = "personal_body"
    const val ROUTE_MEALS = "meals"
    const val ROUTE_EXPERIMENTS = "experiments"
    const val ROUTE_WEEK = "personal_week"
    const val ROUTE_HRR = "hrr"

    /** The intent extra a notification uses to name the screen its tap should open. */
    const val EXTRA_ROUTE = "com.noop.personal.ROUTE"
    val ROUTES: Set<String> = setOf(
        ROUTE_MY_DAY, ROUTE_BLOOD_PRESSURE, ROUTE_MOVEMENT, ROUTE_LIVE, ROUTE_MEALS, ROUTE_EXPERIMENTS, ROUTE_WEEK, ROUTE_HRR,
    )

    /** The intent that opens the app at [route]: the ordinary launch intent with the route attached. */
    fun launchIntent(context: android.content.Context, route: String): android.content.Intent =
        com.noop.ui.appLaunchIntent(context).putExtra(EXTRA_ROUTE, route)

    @Volatile
    private var navigate: ((String) -> Unit)? = null

    fun open(route: String) {
        navigate?.invoke(route)
    }

    internal fun bind(handler: ((String) -> Unit)?) {
        navigate = handler
    }
}

/** Mounted once at the app root to connect [PersonalNav] to the real navigator while the UI is alive. */
@Composable
fun PersonalNavBinder(onNavigate: (String) -> Unit) {
    val current by rememberUpdatedState(onNavigate)
    val activity = LocalContext.current as? androidx.activity.ComponentActivity
    DisposableEffect(Unit) {
        PersonalNav.bind { route -> current(route) }
        // A tap on one of the fork's notifications carries the screen to open. It arrives on the launch
        // intent when the app was closed, and as a new intent when it was already running.
        fun consume(intent: android.content.Intent?) {
            val route = intent?.getStringExtra(PersonalNav.EXTRA_ROUTE) ?: return
            intent.removeExtra(PersonalNav.EXTRA_ROUTE)
            if (route in PersonalNav.ROUTES) current(route)
        }
        consume(activity?.intent)
        val listener = androidx.core.util.Consumer<android.content.Intent> { consume(it) }
        activity?.addOnNewIntentListener(listener)
        onDispose {
            activity?.removeOnNewIntentListener(listener)
            PersonalNav.bind(null)
        }
    }
}

// MARK: Live stream hold

/**
 * Keeps the strap's live heart-rate stream on while the Today cards are on screen, and for a short
 * while after they leave it.
 *
 * Upstream only asks the strap to stream while a screen that shows live heart rate is open, because
 * streaming costs strap battery. The strap then needs several seconds to start, which is the wait a
 * wearer sees on opening Live. Asking from Today means the stream is usually already running by the
 * time Live is opened, and the hold after leaving bridges the hop between the two screens so the
 * stream is not stopped and restarted on the way.
 *
 * Tied to the app being in the foreground (resume / pause), NOT merely to the cards being composed:
 * Today is the home screen and stays composed while the app sits in the background for hours, and
 * streaming all that time would drain the strap. Goes through the view model's own reference count,
 * so it cannot fight the screens that also want the stream. Main thread only.
 */
object PersonalLiveHold {
    const val HOLD_MS = 20_000L

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var held = false
    private var pending: Runnable? = null

    fun acquire(viewModel: AppViewModel) {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        if (!held) {
            held = true
            viewModel.requestRealtimeHr()
        }
    }

    fun releaseLater(viewModel: AppViewModel) {
        if (!held || pending != null) return
        val release = Runnable {
            pending = null
            if (held) {
                held = false
                viewModel.releaseRealtimeHr()
            }
        }
        pending = release
        handler.postDelayed(release, HOLD_MS)
    }
}

// MARK: Beating heart

/** Pure animation maths for the heart, split out so the timing is unit-testable. */
object HeartBeat {
    /** Milliseconds per beat at [bpm], or null when there is no usable reading. */
    fun periodMs(bpm: Int?): Int? = if (bpm != null && bpm in 25..250) 60_000 / bpm else null

    /**
     * The heart's scale at [phase] (0..1 through one beat): a strong pulse, a weaker second one (the
     * "lub-dub"), then rest for the second half of the beat. Always 1.0 at both ends, so it loops.
     */
    fun scale(phase: Float): Float {
        val p = ((phase % 1f) + 1f) % 1f
        return when {
            p < 0.12f -> lerp(1f, 1.14f, p / 0.12f)
            p < 0.24f -> lerp(1.14f, 1f, (p - 0.12f) / 0.12f)
            p < 0.36f -> lerp(1f, 1.07f, (p - 0.24f) / 0.12f)
            p < 0.50f -> lerp(1.07f, 1f, (p - 0.36f) / 0.14f)
            else -> 1f
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)
}

/**
 * A heart that beats in time with [bpm]. The phase is advanced frame by frame against the current
 * period, so a changing heart rate speeds it up or slows it down smoothly instead of restarting it.
 * Still (and grey) when there is no reading; still when the system has animations switched off.
 */
@Composable
fun BeatingHeart(bpm: Int?, size: Dp, modifier: Modifier = Modifier, showRings: Boolean = false, rendered: Boolean = false) {
    // The rendered heart: the pictures of one beat that ship with the app, in place of the drawn outline.
    val sheet = if (rendered) ImageBitmap.imageResource(R.drawable.heart_beat) else null
    val reduceMotion = rememberReduceMotion()
    val period = HeartBeat.periodMs(bpm)
    val beating = period != null && !reduceMotion
    val periodState by rememberUpdatedState(period ?: 1000)
    var phase by remember { mutableStateOf(0f) }

    LaunchedEffect(beating) {
        if (!beating) {
            phase = 0f
            return@LaunchedEffect
        }
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsedMs = (now - last) / 1_000_000f
            last = now
            phase = (phase + elapsedMs / periodState) % 1f
        }
    }

    val color = if (period != null) Palette.statusCritical else Palette.textTertiary
    val description = if (bpm != null && period != null) "Heart rate $bpm beats per minute" else "No live heart rate"
    Canvas(modifier = modifier.size(size).clearAndSetSemantics { contentDescription = description }) {
        val w = this.size.width
        val h = this.size.height
        if (showRings && beating) {
            // Two rings rippling outward once per beat, the second a third of a beat behind the first.
            for (offset in listOf(0f, 0.33f)) {
                val p = (phase + offset) % 1f
                drawCircle(
                    color = color.copy(alpha = (1f - p) * 0.45f),
                    radius = (w / 2f) * (if (sheet != null) 0.55f + 0.42f * p else 0.62f + 0.75f * p),
                    center = Offset(w / 2f, h / 2f),
                    style = Stroke(width = w * 0.012f),
                )
            }
        }
        if (sheet != null) {
            // The model squeezes by itself from picture to picture, so it is not also scaled. With no
            // reading it rests on its first picture, faded.
            val frame = if (beating) ScaleBody.heartFrame(phase.toDouble()) else 0
            val ih = h
            val iw = ih * ScaleBody.HEART_FRAME_WIDTH / ScaleBody.HEART_FRAME_HEIGHT
            drawImage(
                sheet,
                srcOffset = IntOffset(frame % ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_WIDTH, frame / ScaleBody.HEART_COLUMNS * ScaleBody.HEART_FRAME_HEIGHT),
                srcSize = IntSize(ScaleBody.HEART_FRAME_WIDTH, ScaleBody.HEART_FRAME_HEIGHT),
                dstOffset = IntOffset(((w - iw) / 2f).toInt(), 0),
                dstSize = IntSize(iw.toInt(), ih.toInt()),
                alpha = if (period != null) 1f else 0.4f,
                filterQuality = FilterQuality.High,
            )
        } else {
            scale(HeartBeat.scale(phase), pivot = Offset(w / 2f, h / 2f)) {
                drawPath(heartPath(w, h), color)
            }
        }
    }
}

/** A heart outline on a 100 x 92 design grid, fitted and centred into [w] x [h]. */
private fun heartPath(w: Float, h: Float): Path {
    val s = minOf(w / 100f, h / 92f) * 0.92f
    val dx = (w - 100f * s) / 2f
    val dy = (h - 92f * s) / 2f
    fun x(v: Float) = dx + v * s
    fun y(v: Float) = dy + v * s
    return Path().apply {
        moveTo(x(50f), y(88f))
        cubicTo(x(20f), y(62f), x(4f), y(44f), x(4f), y(28f))
        cubicTo(x(4f), y(14f), x(15f), y(4f), x(28f), y(4f))
        cubicTo(x(37f), y(4f), x(45f), y(9f), x(50f), y(17f))
        cubicTo(x(55f), y(9f), x(63f), y(4f), x(72f), y(4f))
        cubicTo(x(85f), y(4f), x(96f), y(14f), x(96f), y(28f))
        cubicTo(x(96f), y(44f), x(80f), y(62f), x(50f), y(88f))
        close()
    }
}

/** The large heart and number at the top of the Live screen. */
@Composable
fun LiveHeartHeader(bpm: Int?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.height(250.dp).fillMaxWidth()) {
            BeatingHeart(bpm = bpm, size = 230.dp, showRings = true, rendered = true)
        }
        if (HeartBeat.periodMs(bpm) != null) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "$bpm",
                    style = NoopType.title1.copy(fontSize = 64.sp, lineHeight = 68.sp, fontWeight = FontWeight.Bold),
                    color = Palette.textPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("bpm", style = NoopType.headline, color = Palette.textTertiary, modifier = Modifier.padding(bottom = 10.dp))
            }
        } else {
            Text("No live reading", style = NoopType.headline, color = Palette.textSecondary)
            Text("Connect the strap to see your pulse here.", style = NoopType.subhead, color = Palette.textTertiary)
        }
    }
}

// MARK: Today cards

/**
 * The fork's cards on Today, drawn as one list item under the scores and summary. Every card follows
 * one template: a small heading, one large figure, one line of context, and at most one button.
 */
@Composable
fun PersonalTodayCards(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val bpm by viewModel.bpm.collectAsState()
    val live by viewModel.live.collectAsState()
    val recentDays by viewModel.recentDays.collectAsState()

    val myDayStore = remember { MyDayStore.get(context) }
    val movementStore = remember { MovementStore.get(context) }
    val bpPrefs = remember { BpPrefs(context) }

    var config by remember { mutableStateOf(myDayStore.config()) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var taken by remember { mutableStateOf(myDayStore.takenOn(today.toString())) }
    var nowMinute by remember { mutableStateOf(LocalTime.now().toSecondOfDay() / 60) }
    var moveEntries by remember { mutableStateOf(movementStore.entries()) }
    var readings by remember { mutableStateOf<List<BpReading>>(emptyList()) }
    var bpTarget by remember { mutableStateOf(bpPrefs.target()) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(reloadKey) {
        readings = runCatching {
            withContext(Dispatchers.IO) {
                BpLogic.readings(
                    viewModel.repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun reload() {
        reloadKey++
        today = LocalDate.now()
        config = myDayStore.config()
        taken = myDayStore.takenOn(today.toString())
        moveEntries = movementStore.entries()
        bpTarget = bpPrefs.target()
        nowMinute = LocalTime.now().toSecondOfDay() / 60
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    reload()
                    PersonalLiveHold.acquire(viewModel)
                }
                Lifecycle.Event.ON_PAUSE -> PersonalLiveHold.releaseLater(viewModel)
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // The observer replays ON_RESUME when added to an already-resumed screen, which acquires the
        // stream; leaving the screen (or scrolling these cards away) lets it go after the hold.
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            PersonalLiveHold.releaseLater(viewModel)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            nowMinute = LocalTime.now().toSecondOfDay() / 60
            if (LocalDate.now() != today) reload()
        }
    }

    val todayKey = today.toString()
    val todayReadings = BpLogic.within(readings, setOf(todayKey), zone)
    val bpLogged = BpLogic.loggedPeriods(readings, todayKey, zone).map { BpLogic.slotFor(it) }.toSet()
    val views = MyDayLogic.slots(config, taken, nowMinute, bpLogged)
    val todayMoves = MovementLogic.entriesOn(moveEntries, todayKey, zone)
    val covered = MovementLogic.mealsCovered(todayMoves).size
    val focus = PersonalTodayLogic.focusSlot(views)
    val myDayDone = views.isNotEmpty() && focus == null
    val movementDone = covered >= MovementLogic.DAILY_TARGET

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {

        // Next up: the one thing due now or next. Folds to a single ticked line once the day is done.
        val stage = when {
            views.isEmpty() -> STAGE_SETUP
            focus != null -> STAGE_FOCUS
            else -> STAGE_DONE
        }
        val fade = personalMotion<Float>()
        AnimatedContent(
            targetState = stage,
            transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
            label = "next-up",
        ) { shown ->
        when {
            shown == STAGE_SETUP -> NoopCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open My Day") { PersonalNav.open(PersonalNav.ROUTE_MY_DAY) },
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PersonalCardLabel("My Day")
                        Text("Add your supplements", style = NoopType.headline, color = Palette.textPrimary)
                    }
                    Text("›", style = NoopType.title2, color = Palette.textTertiary)
                }
            }
            shown == STAGE_FOCUS && focus != null -> {
                val due = focus.status == SlotStatus.DUE
                val signal = if (due) Palette.statusWarning else Palette.accent
                val names = focus.remaining.map { it.name } +
                    (if (focus.bpRequired && !focus.bpLogged) listOf("Blood pressure") else emptyList())
                NoopCard(tint = signal) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Open My Day") { PersonalNav.open(PersonalNav.ROUTE_MY_DAY) },
                        ) {
                            PersonalCardLabel(
                                (if (due) "Due now" else "Next up") + " · " + MyDayLogic.formatMinute(focus.minute, use24Hour),
                                color = signal,
                                modifier = Modifier.weight(1f),
                            )
                            Text(PersonalTodayLogic.progressText(views) + " ›", style = NoopType.caption, color = Palette.textTertiary)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    PersonalTodayLogic.nextUpTitle(focus.slot.label, focus.remaining.isNotEmpty()),
                                    style = NoopType.headline,
                                    color = Palette.textPrimary,
                                )
                                Text(names.joinToString(", "), style = NoopType.subhead, color = Palette.textSecondary)
                            }
                            Gap(10.dp)
                            if (focus.remaining.isNotEmpty()) {
                                NoopButton(text = "Mark taken") {
                                    val ids = focus.remaining.map { it.id }
                                    taken = taken + ids
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                MyDayActions.setTaken(myDayStore, viewModel.repo, ids, true, today)
                                            }
                                        }
                                        taken = myDayStore.takenOn(today.toString())
                                        MyDayReminder.dismiss(context, focus.slot)
                                    }
                                }
                            } else {
                                NoopButton(text = "Log reading") { PersonalNav.open(PersonalNav.ROUTE_BLOOD_PRESSURE) }
                            }
                        }
                    }
                }
            }
            else -> NoopCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open My Day") { PersonalNav.open(PersonalNav.ROUTE_MY_DAY) },
                ) {
                    DoneTick()
                    Gap(12.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            if (movementDone) "All done today" else "My Day done",
                            style = NoopType.headline,
                            color = Palette.textPrimary,
                        )
                        Text(
                            PersonalTodayLogic.doneSummary(
                                supplements = config.supplements.size,
                                readings = todayReadings.size,
                                moves = if (movementDone) todayMoves.size else 0,
                            ),
                            style = NoopType.subhead,
                            color = Palette.textTertiary,
                        )
                    }
                    Text("›", style = NoopType.title2, color = Palette.textTertiary)
                }
            }
        }
        }

        // A workout left running distorts everything built on workouts, so say so here.
        val workoutRows by viewModel.workouts.collectAsState()
        val leftAlone = remember(reloadKey) { movementStore.leftAlone() }
        val unfinished = workoutRows.count { WorkoutGuard.isSuspect(it) && WorkoutGuard.key(it) !in leftAlone }
        if (unfinished > 0) {
            NoopCard(tint = Palette.statusWarning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open Movement") { PersonalNav.open(PersonalNav.ROUTE_MOVEMENT) },
                ) {
                    Text(
                        if (unfinished == 1) "1 workout looks unfinished" else "$unfinished workouts look unfinished",
                        style = NoopType.body,
                        color = Palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text("Fix ›", style = NoopType.subhead, color = Palette.statusWarning)
                }
            }
        }

        // Quick log: a meal in one tap and a nap. Always here, whatever else is done.
        FeelCard()
        QuickLogCard(viewModel)

        // Live heart rate: one slim row, one tap to the Live screen.
        NoopCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(onClickLabel = "Open live heart rate") { PersonalNav.open(PersonalNav.ROUTE_LIVE) },
            ) {
                BeatingHeart(bpm = bpm, size = 30.dp)
                Gap(12.dp)
                if (HeartBeat.periodMs(bpm) != null) {
                    Text("$bpm", style = NoopType.title2.copy(fontWeight = FontWeight.Bold), color = Palette.textPrimary)
                    Gap(6.dp)
                    Text("bpm right now", style = NoopType.subhead, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                } else {
                    // Say only what is known: with a link the strap is starting its stream (it takes a
                    // few seconds after being asked); without one there is nothing to wait for.
                    Text(
                        if (live.connected) "Reading pulse…" else "Strap not connected",
                        style = NoopType.subhead,
                        color = Palette.textTertiary,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text("›", style = NoopType.title2, color = Palette.textTertiary)
            }
        }

        // The body: one slim row, one tap to the figure that turns.
        NoopCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(onClickLabel = "Open the body") { PersonalNav.open(PersonalNav.ROUTE_BODY) },
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Your body", style = NoopType.body.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                    Text("Turn it, look under the skin, see inside", style = NoopType.subhead, color = Palette.textTertiary)
                }
                Text("›", style = NoopType.title2, color = Palette.textTertiary)
            }
        }

        // Meals: one slim row, one tap to the food diary and the meal times.
        NoopCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(onClickLabel = "Open Meals") { PersonalNav.open(PersonalNav.ROUTE_MEALS) },
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Meals", style = NoopType.body.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                    Text("Log food, see today's nutrients, add recipes", style = NoopType.subhead, color = Palette.textTertiary)
                }
                Text("›", style = NoopType.title2, color = Palette.textTertiary)
            }
        }

        // Blood pressure: only once it is in use (a slot expects it, or a reading exists).
        val latest = readings.firstOrNull()
        if (latest != null || config.bpSlots.isNotEmpty()) {
            NoopCard {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "Open blood pressure") { PersonalNav.open(PersonalNav.ROUTE_BLOOD_PRESSURE) },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel("Blood pressure", modifier = Modifier.weight(1f))
                        if (latest != null) {
                            Text(
                                PersonalTodayLogic.whenLabel(latest.takenAt, today, use24Hour, zone),
                                style = NoopType.caption,
                                color = Palette.textTertiary,
                            )
                        }
                    }
                    if (latest == null) {
                        Text("No readings yet", style = NoopType.headline, color = Palette.textPrimary)
                        Text("Tap to log your first one.", style = NoopType.subhead, color = Palette.textSecondary)
                    } else {
                        val weekDays = BpLogic.lastDays(today, 7)
                        val week = BpLogic.average(BpLogic.within(readings, weekDays.toSet(), zone))
                        val systolic = BpLogic.dailySeries(readings, weekDays, zone).first
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.weight(1f)) {
                                Text("${latest.systolic}/${latest.diastolic}", style = NoopType.title1, color = Palette.textPrimary)
                                if (latest.pulse != null) {
                                    Gap(8.dp)
                                    Text(
                                        "pulse ${latest.pulse}",
                                        style = NoopType.subhead,
                                        color = Palette.textTertiary,
                                        modifier = Modifier.padding(bottom = 4.dp),
                                    )
                                }
                            }
                            Sparkline(systolic, description = "Systolic over the last 7 days")
                        }
                        PersonalTodayLogic.bpContext(week, BpLogic.withinTarget(week, bpTarget))?.let {
                            Text(it, style = NoopType.subhead, color = Palette.textSecondary)
                        }
                    }
                }
            }
        }

        // HRV and resting heart rate, each against the wearer's own recent average.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            val hrv = PersonalTodayLogic.vital(recentDays.map { it.day to it.avgHrv }, todayKey)
            val rhr = PersonalTodayLogic.vital(recentDays.map { it.day to it.restingHr?.toDouble() }, todayKey)
            VitalCard(
                label = "HRV",
                unit = "ms",
                vital = hrv,
                context = PersonalTodayLogic.percentContext(hrv),
                modifier = Modifier.weight(1f),
            )
            VitalCard(
                label = "Resting HR",
                unit = "bpm",
                vital = rhr,
                context = PersonalTodayLogic.absoluteContext(rhr, "bpm"),
                modifier = Modifier.weight(1f),
            )
        }

        // Load: the day's heart-rate work before Effort's logarithm, against the wearer's usual day.
        val loadContext = androidx.compose.ui.platform.LocalContext.current
        val load = remember(recentDays, todayKey) {
            val denominator = com.noop.analytics.StrainScorer.logMapDenominator(
                com.noop.ui.NoopPrefs.effortMethod(loadContext), com.noop.ui.ProfileStore.from(loadContext).sex,
            )
            LoadMath.view(recentDays.map { it.day to it.strain }, todayKey, denominator)
        }
        if (load != null) {
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Load")
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(LoadMath.headline(load), style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                        Sparkline(load.recent, description = "Load over the last two weeks")
                    }
                    Text(LoadMath.detail(load), style = NoopType.subhead, color = Palette.textSecondary)
                    Text(
                        "Load doubles when the work doubles. Effort is the same work on a compressed scale, so it moves much less from day to day.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
        }

        // After-meal movement, until all three meals are covered and it joins the ticked line above.
        if (!(myDayDone && movementDone)) {
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel("Movement after meals", modifier = Modifier.weight(1f))
                        MealDots(done = covered, total = MovementLogic.DAILY_TARGET)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "$covered of ${MovementLogic.DAILY_TARGET} today",
                                style = NoopType.headline,
                                color = Palette.textPrimary,
                            )
                            Text(
                                PersonalTodayLogic.lastMoveText(todayMoves.maxByOrNull { it.at }),
                                style = NoopType.subhead,
                                color = Palette.textSecondary,
                            )
                        }
                        Gap(10.dp)
                        NoopButton(text = "Log", kind = NoopButtonKind.Secondary) { PersonalNav.open(PersonalNav.ROUTE_MOVEMENT) }
                    }
                }
            }
        }
    }
}

/** One half-width figure: heading, value and unit, then a line of context beside a 7-day trend. */
@Composable
private fun VitalCard(label: String, unit: String, vital: Vital, context: String, modifier: Modifier = Modifier) {
    NoopCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel(label)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    vital.current?.let { Math.round(it).toString() } ?: "–",
                    style = NoopType.title2.copy(fontWeight = FontWeight.Bold),
                    color = Palette.textPrimary,
                )
                Gap(6.dp)
                Text(unit, style = NoopType.subhead, color = Palette.textTertiary, modifier = Modifier.padding(bottom = 3.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(context, style = NoopType.caption, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                Sparkline(vital.week, description = "$label over the last 7 days", width = 56.dp, height = 24.dp)
            }
        }
    }
}

/** One dot per meal, filled for each meal already followed by some movement. A dot fills in as its
 *  meal is covered. */
@Composable
private fun MealDots(done: Int, total: Int) {
    val filled = Palette.accent
    val empty = Palette.hairlineStrong
    val level by animateFloatAsState(targetValue = done.toFloat(), animationSpec = personalMotion(), label = "meal-dots")
    Canvas(
        modifier = Modifier
            .size(width = (total * 12 + (total - 1) * 6).dp, height = 12.dp)
            .clearAndSetSemantics { contentDescription = "$done of $total meals followed by movement" },
    ) {
        val r = 6.dp.toPx()
        repeat(total) { i ->
            val t = (level - i).coerceIn(0f, 1f)
            drawCircle(lerp(empty, filled, t), radius = r, center = Offset(r + i * 18.dp.toPx(), r))
        }
    }
}

/** The filled tick shown when the day's list is complete. It grows in, then the tick is drawn. */
@Composable
private fun DoneTick() {
    val fill = Palette.accent
    val mark = Palette.surfaceInset
    val reduceMotion = rememberReduceMotion()
    val progress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduceMotion) progress.animateTo(1f, tween(durationMillis = 520, easing = FastOutSlowInEasing))
    }
    Canvas(modifier = Modifier.size(28.dp).clearAndSetSemantics {}) {
        val p = progress.value
        val w = size.width
        drawCircle(fill, radius = w / 2f * DoneTickMath.circleScale(p))
        val (first, second) = DoneTickMath.strokes(p)
        val a = Offset(w * 0.29f, w * 0.52f)
        val b = Offset(w * 0.43f, w * 0.66f)
        val c = Offset(w * 0.71f, w * 0.34f)
        if (first > 0f) {
            val path = Path().apply {
                moveTo(a.x, a.y)
                lineTo(a.x + (b.x - a.x) * first, a.y + (b.y - a.y) * first)
                if (second > 0f) lineTo(b.x + (c.x - b.x) * second, b.y + (c.y - b.y) * second)
            }
            drawPath(path, mark, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** The timing of the completion tick, split out so it can be tested. */
object DoneTickMath {
    /** The disc grows from 70% to full size over the first half. */
    fun circleScale(p: Float): Float = 0.7f + 0.3f * (p.coerceIn(0f, 1f) * 2f).coerceAtMost(1f)

    /** How much of the tick's short and long strokes are drawn at [p]: short first, then long. */
    fun strokes(p: Float): Pair<Float, Float> {
        val c = p.coerceIn(0f, 1f)
        return ((c - 0.3f) / 0.3f).coerceIn(0f, 1f) to ((c - 0.6f) / 0.4f).coerceIn(0f, 1f)
    }
}

private const val STAGE_SETUP = "setup"
private const val STAGE_FOCUS = "focus"
private const val STAGE_DONE = "done"

/** A daily figure with what it is measured against: the latest value, the baseline, the week's values. */
data class Vital(val current: Double?, val baseline: Double?, val week: List<Double>)

/** Pure helpers for the Today cards. */
object PersonalTodayLogic {

    /** The slot to feature: the earliest one that is due, otherwise the next one ahead. null when
     *  everything is done or nothing is set up. */
    fun focusSlot(views: List<SlotView>): SlotView? =
        views.firstOrNull { it.status == SlotStatus.DUE } ?: views.firstOrNull { it.status == SlotStatus.NEXT }

    /** "Midday supplements", or "Morning blood pressure" when only the reading is left. */
    fun nextUpTitle(slotLabel: String, hasSupplements: Boolean): String =
        if (hasSupplements) "$slotLabel supplements" else "$slotLabel blood pressure"

    /** "8 supplements · 2 readings · 3 movement breaks", leaving out whatever counts zero. */
    fun doneSummary(supplements: Int, readings: Int, moves: Int): String {
        fun part(n: Int, one: String, many: String) = if (n <= 0) null else if (n == 1) "1 $one" else "$n $many"
        return listOfNotNull(
            part(supplements, "supplement", "supplements"),
            part(readings, "reading", "readings"),
            part(moves, "movement break", "movement breaks"),
        ).joinToString(" · ").ifEmpty { "Nothing left to do" }
    }

    /** "10-minute walk after breakfast." / "30 squats." / a prompt when nothing is logged yet. */
    fun lastMoveText(entry: MoveEntry?): String {
        if (entry == null) return "Nothing yet. A short walk after a meal counts."
        val what = when (entry.unit) {
            MoveUnit.MINUTES -> "${entry.amount}-minute ${entry.label.lowercase()}"
            MoveUnit.REPS -> "${entry.amount} ${entry.label.lowercase()}"
        }
        return what + (entry.meal?.let { " after ${it.label.lowercase()}" } ?: "") + "."
    }

    /** The line under the blood pressure figure; null when there is no reading in the last 7 days. */
    fun bpContext(week: Pair<Int, Int>?, inTarget: Boolean?): String? {
        if (week == null) return null
        val base = "7-day average ${week.first}/${week.second}"
        return when (inTarget) {
            true -> "$base, in your target range."
            false -> "$base, above your target."
            null -> "$base."
        }
    }

    /** How many earlier values a baseline needs before a comparison is shown. */
    const val BASELINE_MIN_DAYS = 7
    private const val BASELINE_WINDOW_DAYS = 30

    /**
     * Reads one daily figure out of [series] (day key to value, any order, gaps allowed). The current
     * value is the newest one dated today or yesterday, since last night's figure is stored against
     * either depending on when it was scored. The baseline is the mean of up to 30 earlier values and is
     * null with fewer than [BASELINE_MIN_DAYS] of them. The week is the last 7 values up to the current one.
     */
    fun vital(series: List<Pair<String, Double?>>, todayKey: String): Vital {
        val known = series.mapNotNull { (day, v) -> v?.let { day to it } }
            .filter { it.first <= todayKey }
            .sortedBy { it.first }
        val yesterday = runCatching { LocalDate.parse(todayKey).minusDays(1).toString() }.getOrNull()
        val last = known.lastOrNull()
        val current = last?.takeIf { it.first == todayKey || it.first == yesterday }
        val earlier = (if (current != null) known.dropLast(1) else known).takeLast(BASELINE_WINDOW_DAYS)
        val baseline = if (earlier.size >= BASELINE_MIN_DAYS) earlier.map { it.second }.average() else null
        return Vital(current?.second, baseline, known.takeLast(7).map { it.second })
    }

    /** "9% above average" / "On your average", for a figure best read as a proportion (HRV). */
    fun percentContext(vital: Vital): String {
        val current = vital.current ?: return "No reading yet"
        val baseline = vital.baseline?.takeIf { it > 0 } ?: return "Building your average"
        val pct = Math.round((current - baseline) / baseline * 100).toInt()
        return when {
            pct >= 3 -> "$pct% above average"
            pct <= -3 -> "${-pct}% below average"
            else -> "On your average"
        }
    }

    /** "3 bpm below average" / "On your average", for a figure best read in its own unit (resting HR). */
    fun absoluteContext(vital: Vital, unit: String): String {
        val current = vital.current ?: return "No reading yet"
        val baseline = vital.baseline ?: return "Building your average"
        val diff = Math.round(current - baseline).toInt()
        return when {
            diff >= 1 -> "$diff $unit above average"
            diff <= -1 -> "${-diff} $unit below average"
            else -> "On your average"
        }
    }

    fun progressText(views: List<SlotView>): String {
        if (views.isEmpty()) return "Set up"
        val (done, total) = MyDayLogic.progress(views)
        return if (done == total) "All done" else "$done of $total done"
    }

    /** "Today 07:42" / "Yesterday 21:10" / "3 days ago". */
    fun whenLabel(takenAt: Long, today: LocalDate, use24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
        val at = Instant.ofEpochSecond(takenAt).atZone(zone)
        val time = MyDayLogic.formatMinute(at.toLocalTime().toSecondOfDay() / 60, use24Hour)
        val days = java.time.temporal.ChronoUnit.DAYS.between(at.toLocalDate(), today)
        return when {
            days <= 0L -> "Today $time"
            days == 1L -> "Yesterday $time"
            else -> "$days days ago"
        }
    }
}
