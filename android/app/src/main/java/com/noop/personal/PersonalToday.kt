package com.noop.personal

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
    DisposableEffect(Unit) {
        PersonalNav.bind { route -> current(route) }
        onDispose { PersonalNav.bind(null) }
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
fun BeatingHeart(bpm: Int?, size: Dp, modifier: Modifier = Modifier, showRings: Boolean = false) {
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
                    radius = (w / 2f) * (0.62f + 0.75f * p),
                    center = Offset(w / 2f, h / 2f),
                    style = Stroke(width = w * 0.012f),
                )
            }
        }
        scale(HeartBeat.scale(phase), pivot = Offset(w / 2f, h / 2f)) {
            drawPath(heartPath(w, h), color)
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
        Box(contentAlignment = Alignment.Center, modifier = Modifier.height(210.dp).fillMaxWidth()) {
            BeatingHeart(bpm = bpm, size = 150.dp, showRings = true)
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

/** The fork's cards under Today's score header. Called from one line in the upstream Today screen. */
@Composable
fun PersonalTodayCards(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val bpm by viewModel.bpm.collectAsState()
    val live by viewModel.live.collectAsState()

    val myDayStore = remember { MyDayStore.get(context) }
    val movementStore = remember { MovementStore.get(context) }

    var config by remember { mutableStateOf(myDayStore.config()) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var taken by remember { mutableStateOf(myDayStore.takenOn(today.toString())) }
    var nowMinute by remember { mutableStateOf(LocalTime.now().toSecondOfDay() / 60) }
    var moveEntries by remember { mutableStateOf(movementStore.entries()) }
    var readings by remember { mutableStateOf<List<BpReading>>(emptyList()) }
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
    val bpLogged = BpLogic.loggedPeriods(readings, todayKey, zone).map { BpLogic.slotFor(it) }.toSet()
    val views = MyDayLogic.slots(config, taken, nowMinute, bpLogged)
    val covered = MovementLogic.mealsCovered(MovementLogic.entriesOn(moveEntries, todayKey, zone)).size

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {

        // Live heart rate: one tap from the home screen to the Live screen.
        NoopCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = "Open live heart rate") { PersonalNav.open(PersonalNav.ROUTE_LIVE) },
            ) {
                BeatingHeart(bpm = bpm, size = 30.dp)
                Spacer(Modifier.width(12.dp))
                if (HeartBeat.periodMs(bpm) != null) {
                    Text("$bpm", style = NoopType.title2.copy(fontWeight = FontWeight.Bold), color = Palette.textPrimary)
                    Spacer(Modifier.width(6.dp))
                    Text("bpm right now", style = NoopType.subhead, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                } else {
                    // Say only what is known: with a link the strap is starting its stream (it takes a
                    // few seconds after being asked); without one there is nothing to wait for.
                    Text(if (live.connected) "Reading pulse…" else "Strap not connected", style = NoopType.subhead, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                }
                Text(
                    "Live heart rate ›",
                    style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = Palette.accent,
                )
            }
        }

        // My Day: progress, the next thing due, and after-meal movement.
        val focus = PersonalTodayLogic.focusSlot(views)
        NoopCard(tint = if (focus?.status == SlotStatus.DUE) Palette.statusWarning else null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open My Day") { PersonalNav.open(PersonalNav.ROUTE_MY_DAY) },
                ) {
                    Text("My Day", style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text(
                        PersonalTodayLogic.progressText(views) + " ›",
                        style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = Palette.accent,
                    )
                }
                if (focus != null) {
                    val names = focus.remaining.map { it.name } +
                        (if (focus.bpRequired && !focus.bpLogged) listOf("Blood pressure") else emptyList())
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                (if (focus.status == SlotStatus.DUE) "DUE NOW" else "NEXT") + " · " +
                                    MyDayLogic.formatMinute(focus.minute, use24Hour),
                                style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = if (focus.status == SlotStatus.DUE) Palette.statusWarning else Palette.accent,
                            )
                            Text(focus.slot.label, style = NoopType.body, color = Palette.textPrimary)
                            Text(names.joinToString(", "), style = NoopType.subhead, color = Palette.textTertiary)
                        }
                        if (focus.remaining.isNotEmpty()) {
                            Spacer(Modifier.width(10.dp))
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
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable(onClickLabel = "Open Movement") { PersonalNav.open(PersonalNav.ROUTE_MOVEMENT) },
                ) {
                    Text("After-meal movement", style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                    Text(
                        "$covered of ${MovementLogic.DAILY_TARGET} today ›",
                        style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (covered >= MovementLogic.DAILY_TARGET) Palette.statusPositive else Palette.accent,
                    )
                }
            }
        }

        // Blood pressure: only once it is in use (a slot expects it, or a reading exists).
        val latest = readings.firstOrNull()
        if (latest != null || config.bpSlots.isNotEmpty()) {
            NoopCard {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "Open blood pressure") { PersonalNav.open(PersonalNav.ROUTE_BLOOD_PRESSURE) },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Blood pressure", style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                        Text(
                            "Log reading ›",
                            style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = Palette.accent,
                        )
                    }
                    if (latest == null) {
                        Text("No readings yet", style = NoopType.subhead, color = Palette.textTertiary)
                    } else {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                "${latest.systolic}/${latest.diastolic}",
                                style = NoopType.title1.copy(fontWeight = FontWeight.Bold),
                                color = Palette.textPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                PersonalTodayLogic.whenLabel(latest.takenAt, today, use24Hour, zone),
                                style = NoopType.subhead,
                                color = Palette.textTertiary,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        val week = BpLogic.average(BpLogic.within(readings, BpLogic.lastDays(today, 7).toSet(), zone))
                        if (week != null) {
                            Text(
                                "7-day average ${week.first}/${week.second}",
                                style = NoopType.subhead,
                                color = Palette.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Pure helpers for the Today cards. */
object PersonalTodayLogic {

    /** The slot to feature: the earliest one that is due, otherwise the next one ahead. null when
     *  everything is done or nothing is set up. */
    fun focusSlot(views: List<SlotView>): SlotView? =
        views.firstOrNull { it.status == SlotStatus.DUE } ?: views.firstOrNull { it.status == SlotStatus.NEXT }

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
