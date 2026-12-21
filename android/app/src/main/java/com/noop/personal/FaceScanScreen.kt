package com.noop.personal

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

// Face scan: half a minute of the front camera, read on the phone. It gives a heart rate, which is
// checked against the strap's own, a rough breathing rate, and a blood-pressure figure that starts
// from the wearer's cuff readings. No frame is saved and nothing leaves the phone.
//
// Plain English literals on purpose, as on the other fork screens. The numbers and sentences come
// from FaceScanMath and FaceBp, which are unit-tested; the camera half below has not been run on a
// phone by its author.

private const val SETTLE_SECONDS = 3.0
private const val MEASURE_SECONDS = 30.0
private const val CAMERA_START_SECONDS = 6.0
private const val MIN_STRAP_SAMPLES = 10
private const val HISTORY_ROWS = 6

private enum class ScanPhase { IDLE, SCANNING, WORKING, RESULT }

private class ScanOutcome(
    val reading: ScanReading,
    val check: StrapCheck,
    val strapHeartRate: Int?,
    val estimate: BpEstimate?,
    val cuffReadings: Int,
    val kept: Boolean,
)

/** Collects the face's average colour from the camera thread while a scan is measuring. */
private class ScanSession {
    private val samples = ArrayList<RgbSample>()
    @Volatile var recording = false
    @Volatile var latest: FrameMean? = null
    @Volatile var frames = 0
    @Volatile var failure: String? = null
    @Volatile var camera: FaceCamera? = null

    fun reset() {
        synchronized(samples) { samples.clear() }
        recording = false
        latest = null
        frames = 0
        failure = null
    }

    fun onFrame(mean: FrameMean, timeMs: Double) {
        latest = mean
        frames++
        if (recording) synchronized(samples) { samples.add(RgbSample(timeMs, mean.r, mean.g, mean.b)) }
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

    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }

    var phase by remember { mutableStateOf(ScanPhase.IDLE) }
    // Raised on every start and every cancel. The scan below is keyed on it, not on the phase, so the
    // phase can move from scanning to working to result without restarting the scan that moves it.
    var run by remember { mutableStateOf(0) }
    var elapsed by remember { mutableStateOf(0.0) }
    var hint by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<ScanOutcome?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var scans by remember { mutableStateOf(store.scans()) }
    var cuff by remember { mutableStateOf<List<CuffPoint>>(emptyList()) }

    LaunchedEffect(Unit) {
        cuff = runCatching {
            withContext(Dispatchers.IO) {
                BpLogic.readings(viewModel.repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
                    .map { CuffPoint(it.takenAt, it.systolic, it.diastolic, it.pulse) }
            }
        }.getOrDefault(emptyList())
    }

    DisposableEffect(phase) {
        view.keepScreenOn = phase == ScanPhase.SCANNING
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(run) {
        if (phase != ScanPhase.SCANNING) return@LaunchedEffect
        session.reset()
        failure = null
        val strap = ArrayList<Int>()
        val started = SystemClock.elapsedRealtime()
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
            if (!measuring && now >= SETTLE_SECONDS) {
                session.camera?.holdExposure()
                session.recording = true
                measuring = true
            }
            if (measuring && now - lastStrapAt >= 1.0) {
                lastStrapAt = now
                val live = viewModel.live.value
                val bpm = viewModel.bpm.value
                if (live.bonded && live.worn && bpm != null && bpm >= 30) strap.add(bpm)
            }
            if (now >= SETTLE_SECONDS + MEASURE_SECONDS) break
            delay(200)
        }
        session.recording = false
        phase = ScanPhase.WORKING
        val samples = session.taken()
        val reading = withContext(Dispatchers.Default) { FaceScanMath.analyse(samples) }
        val strapHeartRate = if (strap.size >= MIN_STRAP_SAMPLES) strap.average() else null
        val heartRate = reading.heartRate
        val nowSeconds = System.currentTimeMillis() / 1000
        val result = if (heartRate == null) {
            ScanOutcome(reading, StrapCheck.UNCHECKED, strapHeartRate?.roundToInt(), null, cuff.size, kept = false)
        } else {
            val check = FaceBp.check(heartRate, strapHeartRate)
            val basis = FaceBp.basis(cuff, nowSeconds)
            val kept = check != StrapCheck.MISMATCH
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
                    ),
                )
                scans = store.scans()
            }
            ScanOutcome(reading, check, strapHeartRate?.roundToInt(), estimate, cuff.size, kept)
        }
        outcome = result
        phase = ScanPhase.RESULT
    }

    ScreenScaffold(title = "Face scan", subtitle = "A camera reading, for interest") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            when (phase) {
                ScanPhase.IDLE -> IntroCard(
                    allowed = allowed,
                    failure = failure,
                    onAllow = { askCamera.launch(Manifest.permission.CAMERA) },
                    onStart = {
                        phase = ScanPhase.SCANNING
                        run++
                    },
                )
                ScanPhase.SCANNING -> ScanningCard(
                    session = session,
                    elapsed = elapsed,
                    hint = hint,
                    onCancel = {
                        phase = ScanPhase.IDLE
                        run++
                    },
                )
                ScanPhase.WORKING -> NoopCard {
                    Text("Reading the recording", style = NoopType.headline, color = Palette.textPrimary)
                }
                ScanPhase.RESULT -> outcome?.let {
                    ResultCard(
                        outcome = it,
                        onAgain = {
                            phase = ScanPhase.SCANNING
                            run++
                        },
                        onOpenBloodPressure = onOpenBloodPressure,
                    )
                }
            }
            if (phase != ScanPhase.SCANNING) {
                AccuracyCard(FaceBp.accuracy(FaceBp.pairs(scans, cuff)))
                HistoryCard(scans = scans, zone = zone, use24Hour = use24Hour)
            }
        }
    }
}

@Composable
private fun IntroCard(allowed: Boolean, failure: String?, onAllow: () -> Unit, onStart: () -> Unit) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("How it works")
            Text(
                "The front camera watches the colour of your face for about 35 seconds and reads your pulse from it.",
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
            Text(
                "Sit still in even light with the phone resting on something at face height.",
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
private fun ScanningCard(session: ScanSession, elapsed: Double, hint: String?, onCancel: () -> Unit) {
    val measuring = elapsed >= SETTLE_SECONDS
    val progress = ((elapsed - SETTLE_SECONDS) / MEASURE_SECONDS).coerceIn(0.0, 1.0).toFloat()
    val left = (SETTLE_SECONDS + MEASURE_SECONDS - elapsed).coerceAtLeast(0.0).roundToInt()
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                if (measuring) "Hold still. $left seconds left." else "Line your face up in the oval",
                style = NoopType.headline,
                color = Palette.textPrimary,
            )
            Text(
                hint ?: "The picture looks usable.",
                style = NoopType.subhead,
                color = if (hint == null) Palette.textSecondary else Palette.statusWarning,
            )
            // 3:4, the camera's own upright shape, so the oval drawn here is the region that is read.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(16.dp)),
            ) {
                CameraPicture(session = session, modifier = Modifier.fillMaxSize())
                val scrim = Palette.surfaceBase.copy(alpha = 0.55f)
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
            NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onCancel)
        }
    }
}

/** The camera's picture, mirrored, drawn from the same frames that are being read. */
@Composable
private fun CameraPicture(session: ScanSession, modifier: Modifier) {
    val context = LocalContext.current
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    DisposableEffect(Unit) {
        val camera = FaceCamera(
            context = context.applicationContext,
            onFrame = { mean, timeMs -> session.onFrame(mean, timeMs) },
            onPicture = { picture = it },
            onFailure = { session.failure = it },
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
                    Figure(label = "Breathing, rough", value = FaceScanText.breathing(reading.breathing), unit = "")
                    val estimate = outcome.estimate
                    if (estimate != null) {
                        Figure(label = "Blood pressure, estimated", value = "${estimate.systolic}/${estimate.diastolic}", unit = "mmHg")
                        Text(FaceScanText.basis(estimate), style = NoopType.subhead, color = Palette.textSecondary)
                        Text(
                            "An estimate, not a measurement. Take a cuff reading in the next ${FaceBp.PAIR_WINDOW_SECONDS / 60} minutes to compare the two.",
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                    } else {
                        Text(FaceScanText.noBasis(outcome.cuffReadings), style = NoopType.subhead, color = Palette.textSecondary)
                    }
                }
                Text(
                    "Signal ${(reading.quality * 100).roundToInt()} of 100. ${(reading.framesPerSecond).roundToInt()} frames a second.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
            }
            if (outcome.kept) {
                NoopButton(text = "Log a cuff reading", fullWidth = true, onClick = onOpenBloodPressure)
            }
            NoopButton(text = "Scan again", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onAgain)
        }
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
private fun HistoryCard(scans: List<StoredScan>, zone: ZoneId, use24Hour: Boolean) {
    if (scans.isEmpty()) return
    val formatter = remember(use24Hour) {
        DateTimeFormatter.ofPattern(if (use24Hour) "d MMM HH:mm" else "d MMM h:mm a", Locale.getDefault())
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Recent scans")
            for (scan in scans.takeLast(HISTORY_ROWS).reversed()) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        formatter.format(Instant.ofEpochSecond(scan.at).atZone(zone)),
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    val pressure = if (scan.systolic != null && scan.diastolic != null) "  ${scan.systolic}/${scan.diastolic} est." else ""
                    Text("${scan.heartRate} bpm$pressure", style = NoopType.subhead, color = Palette.textPrimary)
                }
            }
        }
    }
}
