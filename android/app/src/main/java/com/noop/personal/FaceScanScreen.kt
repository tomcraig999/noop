package com.noop.personal

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.noop.analytics.LabMarkerCategory
import com.noop.ui.AppViewModel
import com.noop.ui.ClockPrefs
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

// Face scan: half a minute of the front camera, read on the phone. It gives a heart rate, which is
// checked against the strap's own, a rough breathing rate, the strength and shape of the pulse, and
// a blood-pressure figure that starts from the wearer's cuff readings. In dim-room mode the screen
// is the lamp and skin colour is read too. No frame is saved and nothing leaves the phone.
//
// Plain English literals on purpose, as on the other fork screens. The numbers and sentences come
// from FaceScanMath, FaceSkin and FaceBp, which are unit-tested. The camera half has been run on the
// wearer's phone in normal light; dim-room mode has not been run by its author.

private const val SETTLE_SECONDS = 3.0
private const val HOLD_AT = 2.0
private const val MEASURE_SECONDS = 30.0
private const val CAMERA_START_SECONDS = 6.0
private const val MIN_STRAP_SAMPLES = 10
private const val HISTORY_ROWS = 6

// Dim-room mode, before measuring: the white screen lights the face while exposure settles and is
// then held; the screen goes dark for a second to see how much light the room adds; then white again.
private const val DIM_HOLD_AT = 2.5
private const val DIM_DARK_UNTIL = 3.5
private const val DIM_DARK_READ_FROM = 3.0
private const val DIM_SETTLE_SECONDS = 4.5
private const val DIM_LIT_READ_SECONDS = 1.0

private enum class ScanPhase { IDLE, SCANNING, WORKING, RESULT }

private class ScanOutcome(
    val reading: ScanReading,
    val check: StrapCheck,
    val strapHeartRate: Int?,
    val estimate: BpEstimate?,
    val cuffReadings: Int,
    val kept: Boolean,
    val dimRoom: Boolean,
    val skin: SkinReading?,
    val skinNote: String?,
    val clockRatio: Double? = null,
    /** The scan's raw colour numbers, kept in memory only, for the share button. */
    val samples: List<RgbSample> = emptyList(),
)

/** Collects the face's average colour from the camera thread while a scan is measuring. */
private class ScanSession {
    private val samples = ArrayList<RgbSample>()
    @Volatile var recording = false
    @Volatile var latest: FrameMean? = null
    @Volatile var frames = 0
    @Volatile var failure: String? = null
    @Volatile var camera: FaceCamera? = null
    @Volatile var skin = SkinAccumulator()
    // The phone's own clock when the first and the latest recorded frame arrived.
    @Volatile private var firstArrival = 0L
    @Volatile private var lastArrival = 0L

    /** Real seconds between the first and last recorded frame arriving. */
    fun wallSeconds(): Double = (lastArrival - firstArrival) / 1e9

    fun reset() {
        firstArrival = 0L
        lastArrival = 0L
        synchronized(samples) { samples.clear() }
        recording = false
        latest = null
        frames = 0
        failure = null
        skin = SkinAccumulator()
    }

    fun onFrame(mean: FrameMean, timeMs: Double) {
        latest = mean
        frames++
        if (recording) {
            val arrived = SystemClock.elapsedRealtimeNanos()
            if (firstArrival == 0L) firstArrival = arrived
            lastArrival = arrived
            synchronized(samples) { samples.add(RgbSample(timeMs, mean.r, mean.g, mean.b)) }
        }
    }

    fun taken(): List<RgbSample> = synchronized(samples) { ArrayList(samples) }
}

@Composable
fun FaceScanScreen(viewModel: AppViewModel, onOpenBloodPressure: () -> Unit = {}) {
    val context = LocalContext.current
    val view = LocalView.current
    val store = remember { FaceScanStore(context) }
    val session = remember { ScanSession() }
    val zone = remember { ZoneId.systemDefault() }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val recentDays by viewModel.recentDays.collectAsState()

    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }

    var phase by remember { mutableStateOf(ScanPhase.IDLE) }
    // Raised on every start and every cancel. The scan below is keyed on it, not on the phase, so the
    // phase can move from scanning to working to result without restarting the scan that moves it.
    var run by remember { mutableStateOf(0) }
    var dimRoom by remember { mutableStateOf(store.dimRoom) }
    var lampOn by remember { mutableStateOf(true) }
    var elapsed by remember { mutableStateOf(0.0) }
    // When measuring began, in seconds from the start of the scan; null while the picture settles.
    var measuringSince by remember { mutableStateOf<Double?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<ScanOutcome?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var scans by remember { mutableStateOf(store.scans()) }
    var cuff by remember { mutableStateOf<List<CuffPoint>>(emptyList()) }
    var journalYes by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }

    LaunchedEffect(Unit) {
        cuff = runCatching {
            withContext(Dispatchers.IO) {
                BpLogic.readings(viewModel.repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
                    .map { CuffPoint(it.takenAt, it.systolic, it.diastolic, it.pulse) }
            }
        }.getOrDefault(emptyList())
        journalYes = runCatching { PersonalData.journalAnswers(viewModel.repo).yes }.getOrDefault(emptyMap())
    }

    DisposableEffect(phase) {
        view.keepScreenOn = phase == ScanPhase.SCANNING
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(run) {
        if (phase != ScanPhase.SCANNING) return@LaunchedEffect
        val dim = dimRoom
        val settle = if (dim) DIM_SETTLE_SECONDS else SETTLE_SECONDS
        // The camera looks the session's skin collector up for every frame, so replacing it here is safe.
        session.reset()
        failure = null
        lampOn = true
        measuringSince = null
        val brightnessHistory = ArrayList<Pair<Double, Double>>()
        var measureStart = 0.0
        val strap = ArrayList<Int>()
        val dark = ArrayList<Double>()
        val lit = ArrayList<Double>()
        val started = SystemClock.elapsedRealtime()
        var held = false
        var measuring = false
        var lastStrapAt = -1.0
        while (true) {
            val now = (SystemClock.elapsedRealtime() - started) / 1000.0
            elapsed = now
            hint = FaceRegion.hint(session.latest)
            val broken = session.failure ?: if (now > CAMERA_START_SECONDS && session.frames == 0) "The camera didn't start. Close other camera apps and try again." else null
            if (broken != null) {
                failure = broken
                phase = ScanPhase.IDLE
                return@LaunchedEffect
            }
            if (dim) {
                if (!held && now >= DIM_HOLD_AT) {
                    session.camera?.holdExposure()
                    held = true
                }
                lampOn = now < DIM_HOLD_AT || now >= DIM_DARK_UNTIL
                val brightness = session.latest?.brightness
                if (brightness != null) {
                    if (now >= DIM_DARK_READ_FROM && now < DIM_DARK_UNTIL) dark.add(brightness)
                    if (measuring && now < measureStart + DIM_LIT_READ_SECONDS) lit.add(brightness)
                }
            } else if (!held && now >= HOLD_AT) {
                session.camera?.holdExposure()
                held = true
            }
            // Brightness is followed from the moment the lamp, if any, is back on for good.
            val watching = if (dim) now >= DIM_DARK_UNTIL else held
            if (!measuring && watching) session.latest?.brightness?.let { brightnessHistory.add(now to it) }
            // Measuring starts once the picture has stopped changing brightness, so the camera's own
            // settling is not recorded as part of the scan.
            if (!measuring && ScanTiming.shouldStart(brightnessHistory, now, settle)) {
                session.recording = true
                session.camera?.collectSkin = dim
                measuring = true
                measureStart = now
                measuringSince = now
            }
            if (measuring && now - lastStrapAt >= 1.0) {
                lastStrapAt = now
                val live = viewModel.live.value
                val bpm = viewModel.bpm.value
                if (live.bonded && live.worn && bpm != null && bpm >= 30) strap.add(bpm)
            }
            if (measuring && now >= measureStart + MEASURE_SECONDS) break
            delay(100)
        }
        session.recording = false
        session.camera?.collectSkin = false
        // Read from the camera before the scanning view, and the camera with it, goes away.
        val colourFixed = session.camera?.colourFixed == true
        phase = ScanPhase.WORKING
        val taken = session.taken()
        val wallSeconds = session.wallSeconds()
        val clockRatio = FaceScanMath.clockRatio(taken, wallSeconds)
        val accumulator = session.skin
        val reading = withContext(Dispatchers.Default) { FaceScanMath.analyse(FaceScanMath.onPhoneClock(taken, wallSeconds)) }
        val strapHeartRate = if (strap.size >= MIN_STRAP_SAMPLES) strap.average() else null
        val heartRate = reading.heartRate
        val nowSeconds = System.currentTimeMillis() / 1000

        var skin: SkinReading? = null
        var skinNote: String? = null
        if (dim) {
            val roomShare = if (dark.isEmpty() || lit.isEmpty()) null else RoomLight.share(dark.average(), lit.average())
            val measured = withContext(Dispatchers.Default) { accumulator.reading() }
            skinNote = FaceScanText.noSkin(colourFixed, roomShare, measured != null)
            if (skinNote == null) skin = measured
        }

        val result = if (heartRate == null) {
            ScanOutcome(reading, StrapCheck.UNCHECKED, strapHeartRate?.roundToInt(), null, cuff.size, kept = false, dimRoom = dim, skin = null, skinNote = null, clockRatio = clockRatio, samples = taken)
        } else {
            val check = FaceBp.check(heartRate, strapHeartRate)
            val basis = FaceBp.basis(cuff, nowSeconds)
            // A scan with a pulse is always kept. One that disagrees with the strap is marked, not dropped:
            // the wearer asked for that, and which of the two is off is not known from here.
            val kept = true
            val estimate = if (kept && basis != null) {
                FaceBp.estimate(basis, heartRate, reading.riseFraction, FaceBp.pairs(scans, cuff))
            } else {
                null
            }
            if (kept) {
                store.add(
                    StoredScan(
                        at = nowSeconds,
                        heartRate = heartRate.roundToInt(),
                        strapHeartRate = strapHeartRate?.roundToInt(),
                        breathing = reading.breathing,
                        quality = reading.quality,
                        riseFraction = reading.riseFraction,
                        systolic = estimate?.systolic,
                        diastolic = estimate?.diastolic,
                        basisSystolic = estimate?.basis?.systolic,
                        basisDiastolic = estimate?.basis?.diastolic,
                        basisPulse = estimate?.basis?.pulse,
                        method = estimate?.method ?: BpMethod.CUFF_ONLY,
                        strength = reading.pulseStrength,
                        rmssd = reading.rmssdMs,
                        shape = reading.pulseShape,
                        redness = skin?.redness,
                        yellowness = skin?.yellowness,
                        evenness = skin?.evenness,
                        shine = skin?.shine,
                        dimRoom = dim,
                    ),
                )
                scans = store.scans()
            }
            ScanOutcome(reading, check, strapHeartRate?.roundToInt(), estimate, cuff.size, kept, dim, skin, skinNote, clockRatio, taken)
        }
        outcome = result
        phase = ScanPhase.RESULT
    }

    val start = {
        store.dimRoom = dimRoom
        phase = ScanPhase.SCANNING
        run++
    }
    val cancel = {
        phase = ScanPhase.IDLE
        run++
    }

    ScreenScaffold(title = "Face scan", subtitle = "A camera reading, for interest") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            when (phase) {
                ScanPhase.IDLE -> IntroCard(
                    allowed = allowed,
                    failure = failure,
                    dimRoom = dimRoom,
                    onDimRoom = { dimRoom = it },
                    onAllow = { askCamera.launch(Manifest.permission.CAMERA) },
                    onStart = { start() },
                )
                ScanPhase.SCANNING -> if (dimRoom) {
                    DimRoomScan(session = session, elapsed = elapsed, since = measuringSince, lampOn = lampOn, hint = hint, onCancel = { cancel() })
                } else {
                    ScanningCard(session = session, elapsed = elapsed, since = measuringSince, hint = hint, onCancel = { cancel() })
                }
                ScanPhase.WORKING -> NoopCard {
                    Text("Reading the recording", style = NoopType.headline, color = Palette.textPrimary)
                }
                ScanPhase.RESULT -> outcome?.let {
                    ResultCard(outcome = it, onAgain = { start() }, onOpenBloodPressure = onOpenBloodPressure)
                }
            }
            if (phase != ScanPhase.SCANNING) {
                BaselineCard(FaceBaseline.lines(scans))
                AccuracyCard(FaceBp.accuracy(FaceBp.pairs(scans, cuff)))
                FaceScanText.strapGap(scans)?.let { StrapGapCard(it) }
                HistoryCard(
                    scans = scans,
                    zone = zone,
                    use24Hour = use24Hour,
                    nights = remember(recentDays) { PersonalData.nightMetrics(recentDays) },
                    journalYes = journalYes,
                )
            }
        }
    }
}

@Composable
private fun IntroCard(
    allowed: Boolean,
    failure: String?,
    dimRoom: Boolean,
    onDimRoom: (Boolean) -> Unit,
    onAllow: () -> Unit,
    onStart: () -> Unit,
) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("How it works")
            Text(
                "The front camera watches the colour of your face for about 35 seconds and reads your pulse from it. It starts measuring once the picture has settled.",
                style = NoopType.body,
                color = Palette.textPrimary,
            )
            Text(
                "It runs on the phone. No picture or video is saved, and nothing is sent anywhere.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Text(
                "The blood pressure figure is an estimate that starts from your cuff readings. It is for interest, and is kept out of your blood pressure log.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PersonalChip("Normal light", selected = !dimRoom, modifier = Modifier.weight(1f)) { onDimRoom(false) }
                PersonalChip("Dim room", selected = dimRoom, modifier = Modifier.weight(1f)) { onDimRoom(true) }
            }
            Text(
                if (dimRoom) {
                    "Adds skin colour. Darken the room: the screen turns white at full brightness and lights your face, and goes dark for a second to check the room. Hold the phone about a forearm away. Scan at about the same time each day so the figures can be compared."
                } else {
                    "Sit still in even light with the phone resting on something at face height. Skin colour is not measured in this mode, because the light differs from day to day."
                },
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            failure?.let { Text(it, style = NoopType.subhead, color = Palette.statusWarning) }
            if (allowed) {
                NoopButton(text = "Start scan", fullWidth = true, onClick = onStart)
            } else {
                Text("The scan needs the camera.", style = NoopType.subhead, color = Palette.textPrimary)
                NoopButton(text = "Allow the camera", fullWidth = true, onClick = onAllow)
            }
        }
    }
}

@Composable
private fun ScanningCard(session: ScanSession, elapsed: Double, since: Double?, hint: String?, onCancel: () -> Unit) {
    val measuring = since != null
    val progress = if (since == null) 0f else ((elapsed - since) / MEASURE_SECONDS).coerceIn(0.0, 1.0).toFloat()
    val left = if (since == null) 0 else (since + MEASURE_SECONDS - elapsed).coerceAtLeast(0.0).roundToInt()
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                when {
                    measuring -> "Hold still. $left seconds left."
                    elapsed >= SETTLE_SECONDS -> "Hold still. Waiting for the picture to settle."
                    else -> "Line your face up in the oval"
                },
                style = NoopType.headline,
                color = Palette.textPrimary,
            )
            Text(
                hint ?: "The picture looks usable.",
                style = NoopType.subhead,
                color = if (hint == null) Palette.textSecondary else Palette.statusWarning,
            )
            CameraWithOval(
                session = session,
                fixedColour = false,
                progress = progress,
                scrim = Palette.surfaceBase.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth(),
            )
            NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onCancel)
        }
    }
}

/**
 * The dim-room scan fills the screen, because here the screen is the lamp: the more of it that is
 * white, the more evenly the face is lit. White and black are literal colours for that reason; they
 * are light and its absence, not styling.
 */
@Composable
private fun DimRoomScan(session: ScanSession, elapsed: Double, since: Double?, lampOn: Boolean, hint: String?, onCancel: () -> Unit) {
    val measuring = since != null
    val progress = if (since == null) 0f else ((elapsed - since) / MEASURE_SECONDS).coerceIn(0.0, 1.0).toFloat()
    val left = if (since == null) 0 else (since + MEASURE_SECONDS - elapsed).coerceAtLeast(0.0).roundToInt()
    val lamp = if (lampOn) Color.White else Color.Black
    val ink = if (lampOn) Color.Black else Color.White
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullBrightness()
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            modifier = Modifier.fillMaxSize().background(lamp).padding(24.dp),
        ) {
            Text(
                when {
                    !lampOn -> "Checking the room's light"
                    measuring -> "Hold still. $left seconds left."
                    elapsed >= DIM_SETTLE_SECONDS -> "Hold still. Waiting for the picture to settle."
                    else -> "Line your face up in the oval"
                },
                style = NoopType.headline,
                color = ink,
            )
            CameraWithOval(
                session = session,
                fixedColour = true,
                progress = progress,
                scrim = lamp,
                modifier = Modifier.fillMaxWidth(0.6f),
            )
            Text(hint ?: "The picture looks usable.", style = NoopType.subhead, color = ink)
            NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, onClick = onCancel)
        }
    }
}

/** Turns the screen to full brightness while it is shown, for this window and the one behind it. */
@Composable
private fun FullBrightness() {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        val windows = listOfNotNull((view.parent as? DialogWindowProvider)?.window, activityWindow(context))
        for (window in windows) setBrightness(window, WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL)
        view.keepScreenOn = true
        onDispose {
            for (window in windows) setBrightness(window, WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }
    }
}

private fun setBrightness(window: Window, level: Float) {
    runCatching { window.attributes = window.attributes.apply { screenBrightness = level } }
}

private fun activityWindow(context: Context): Window? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current.window
        current = current.baseContext
    }
    return null
}

/**
 * The camera's picture in its own upright 3:4 shape with the oval over it, so the oval drawn here is
 * the region that is read. Everything outside the oval is covered by [scrim].
 */
@Composable
private fun CameraWithOval(session: ScanSession, fixedColour: Boolean, progress: Float, scrim: Color, modifier: Modifier) {
    Box(modifier = modifier.aspectRatio(3f / 4f).clip(RoundedCornerShape(16.dp))) {
        CameraPicture(session = session, fixedColour = fixedColour, modifier = Modifier.fillMaxSize())
        val ring = Palette.hairlineStrong
        val done = Palette.accent
        Canvas(modifier = Modifier.fillMaxSize()) {
            val oval = Rect(
                left = size.width * (0.5f - FaceRegion.GUIDE_HALF_WIDTH.toFloat()),
                top = size.height * (0.5f - FaceRegion.GUIDE_HALF_HEIGHT.toFloat()),
                right = size.width * (0.5f + FaceRegion.GUIDE_HALF_WIDTH.toFloat()),
                bottom = size.height * (0.5f + FaceRegion.GUIDE_HALF_HEIGHT.toFloat()),
            )
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, Size(size.width, size.height)))
                addOval(oval)
            }
            drawPath(outside, scrim)
            val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            drawOval(ring, topLeft = oval.topLeft, size = oval.size, style = stroke)
            if (progress > 0f) {
                drawArc(done, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false, topLeft = oval.topLeft, size = oval.size, style = stroke)
            }
        }
    }
}

/** The camera's picture, mirrored, drawn from the same frames that are being read. */
@Composable
private fun CameraPicture(session: ScanSession, fixedColour: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    DisposableEffect(Unit) {
        val camera = FaceCamera(
            context = context.applicationContext,
            onFrame = { mean, timeMs -> session.onFrame(mean, timeMs) },
            onPicture = { picture = it },
            onFailure = { session.failure = it },
            fixedColour = fixedColour,
            skin = { session.skin },
        )
        session.camera = camera
        camera.open()
        onDispose {
            session.camera = null
            camera.close()
        }
    }
    Box(modifier = modifier.background(Palette.surfaceInset)) {
        picture?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "Front camera",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ResultCard(outcome: ScanOutcome, onAgain: () -> Unit, onOpenBloodPressure: () -> Unit) {
    val reading = outcome.reading
    val heartRate = reading.heartRate?.roundToInt()
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("This scan")
            if (heartRate == null) {
                Text(
                    FaceScanText.problem(reading.problem ?: ScanProblem.NO_PULSE),
                    style = NoopType.body,
                    color = Palette.textPrimary,
                )
            } else {
                Figure(label = "Heart rate, by camera", value = "$heartRate", unit = "bpm")
                Text(
                    FaceScanText.strap(outcome.check, heartRate, outcome.strapHeartRate),
                    style = NoopType.subhead,
                    color = if (outcome.check == StrapCheck.MISMATCH) Palette.statusWarning else Palette.textSecondary,
                )
                if (outcome.kept) {
                    Figure(label = "Breathing", value = FaceScanText.breathing(reading.breathing), unit = "")
                    Text(FaceScanText.breathingSigns(reading), style = NoopType.caption, color = Palette.textTertiary)
                    val estimate = outcome.estimate
                    if (estimate != null) {
                        Figure(label = "Blood pressure, estimated", value = "${estimate.systolic}/${estimate.diastolic}", unit = "mmHg")
                        Text(FaceScanText.basis(estimate), style = NoopType.subhead, color = Palette.textSecondary)
                        Text(
                            "An estimate, not a measurement. A cuff reading within ${FaceBp.PAIR_WINDOW_SECONDS / 60} minutes, before or after, is compared with it.",
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                    } else {
                        Text(FaceScanText.noBasis(outcome.cuffReadings), style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    reading.rmssdMs?.let { Figure(label = "Daytime HRV", value = "${it.roundToInt()}", unit = "ms") }
                    FaceScanText.variation(reading)?.let { Text(it, style = NoopType.caption, color = Palette.textTertiary) }
                    reading.pulseStrength?.let {
                        Figure(label = "Pulse strength", value = String.format(Locale.US, "%.1f", it), unit = "")
                    }
                    reading.pulseShape?.let {
                        Figure(label = "Pulse shape, second ripple against the beat", value = "${(it * 100).roundToInt()}", unit = "%")
                    }
                    val skin = outcome.skin
                    if (skin != null) {
                        Figure(label = "Skin redness", value = String.format(Locale.US, "%.1f", skin.redness), unit = "")
                        Figure(label = "Skin yellowness", value = String.format(Locale.US, "%.1f", skin.yellowness), unit = "")
                        Figure(label = "Blotchiness", value = String.format(Locale.US, "%.1f", skin.evenness), unit = "")
                        Figure(label = "Shine", value = String.format(Locale.US, "%.1f", skin.shine), unit = "%")
                        Text(
                            "These figures mean something only against your own earlier scans, shown below.",
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                    }
                    outcome.skinNote?.let { Text(it, style = NoopType.subhead, color = Palette.statusWarning) }
                }
                Text(FaceScanText.detail(reading, outcome.clockRatio), style = NoopType.caption, color = Palette.textTertiary)
            }
            if (outcome.kept) {
                NoopButton(text = "Log a cuff reading", fullWidth = true, onClick = onOpenBloodPressure)
            }
            NoopButton(text = "Scan again", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onAgain)
            if (outcome.samples.isNotEmpty()) {
                val context = LocalContext.current
                NoopButton(text = "Share this scan's numbers", kind = NoopButtonKind.Secondary, fullWidth = true) {
                    shareNumbers(context, outcome)
                }
                Text(
                    "A text file of the face's average colour in each frame, for working out a reading that looks wrong. No picture is in it, and it goes only where you send it.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
            }
        }
    }
}

private fun shareNumbers(context: Context, outcome: ScanOutcome) {
    runCatching {
        val dir = File(context.cacheDir, "recaps").apply { mkdirs() }
        val file = File(dir, "face-scan-numbers.csv")
        file.writeText(
            FaceScanExport.csv(outcome.samples, outcome.reading, outcome.clockRatio, outcome.strapHeartRate, outcome.dimRoom, PERSONAL_BUILD),
        )
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share scan numbers").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun Figure(label: String, value: String, unit: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = NoopType.caption, color = Palette.textSecondary)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, style = NoopType.title2, color = Palette.textPrimary)
            if (unit.isNotEmpty()) Text(unit, style = NoopType.subhead, color = Palette.textSecondary)
        }
    }
}

@Composable
private fun BaselineCard(lines: List<BaselineLine>) {
    if (lines.isEmpty()) return
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Latest scan against your usual")
            for (line in lines) {
                val flagged = line.status == BaselineStatus.HIGHER || line.status == BaselineStatus.LOWER
                Text(
                    FaceBaseline.text(line),
                    style = NoopType.subhead,
                    color = if (flagged) Palette.statusWarning else Palette.textPrimary,
                )
            }
            Text(
                "Your usual is the middle of your last ${FaceBaseline.WINDOW} scans that have the figure. A figure is marked only when it is outside the range those scans covered.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun StrapGapCard(text: String) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Strap against camera")
            Text(text, style = NoopType.subhead, color = Palette.textPrimary)
        }
    }
}

@Composable
private fun AccuracyCard(accuracy: ScanAccuracy?) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Scan against cuff")
            for (line in FaceScanText.accuracy(accuracy)) {
                Text(line, style = NoopType.subhead, color = Palette.textPrimary)
            }
        }
    }
}

@Composable
private fun HistoryCard(
    scans: List<StoredScan>,
    zone: ZoneId,
    use24Hour: Boolean,
    nights: Map<String, NightMetric>,
    journalYes: Map<String, Set<String>>,
) {
    if (scans.isEmpty()) return
    val formatter = remember(use24Hour) {
        DateTimeFormatter.ofPattern(if (use24Hour) "d MMM HH:mm" else "d MMM h:mm a", Locale.getDefault())
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Recent scans")
            for (scan in scans.takeLast(HISTORY_ROWS).reversed()) {
                val moment = Instant.ofEpochSecond(scan.at).atZone(zone)
                val day = moment.toLocalDate().toString()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(formatter.format(moment), style = NoopType.subhead, color = Palette.textSecondary)
                        val pressure = if (scan.systolic != null && scan.diastolic != null) "  ${scan.systolic}/${scan.diastolic} est." else ""
                        val strap = scan.strapHeartRate
                        val gap = if (strap != null && FaceBp.check(scan.heartRate.toDouble(), strap.toDouble()) == StrapCheck.MISMATCH) " (strap $strap)" else ""
                        Text("${scan.heartRate} bpm$gap$pressure", style = NoopType.subhead, color = Palette.textPrimary)
                    }
                    val skin = if (scan.redness != null && scan.yellowness != null) {
                        String.format(Locale.US, "Redness %.1f · yellowness %.1f", scan.redness, scan.yellowness)
                    } else {
                        null
                    }
                    val note = listOfNotNull(skin, FaceDay.note(day, nights[day], journalYes).takeIf { it.isNotEmpty() }).joinToString(" · ")
                    if (note.isNotEmpty()) Text(note, style = NoopType.caption, color = Palette.textTertiary)
                }
            }
        }
    }
}
