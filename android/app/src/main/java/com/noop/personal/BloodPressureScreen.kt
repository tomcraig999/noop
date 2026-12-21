package com.noop.personal

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.analytics.LabMarkerCategory
import com.noop.ui.AppViewModel
import com.noop.ui.ClockPrefs
import com.noop.ui.LineSeries
import com.noop.ui.MultiLineChart
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow
import com.noop.ui.StepperField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// MARK: - Blood pressure (fork-only)
//
// A quick manual log for home readings: three numbers, saved in two taps, with an optional second
// reading that is averaged in. Below the form: morning and evening averages, a 30-day trend, the
// wearer's own target, and recent readings with delete.
//
// Readings live in the Lab Book's table (see BloodPressureModels), so the Lab Book lists them too.
// Plain English literals on purpose, as on My Day: this screen exists only in a personal fork.

private const val SUMMARY_DAYS = 7
private const val TREND_DAYS = 30
private const val RECENT_COUNT = 14
private const val TIME_STEP_MINUTES = 5

/** The wearer's own target, in its own small preferences file (not in the backup whitelist). */
class BpPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("personal_bp", Context.MODE_PRIVATE)
    fun target(): BpTarget = BpTarget(prefs.getInt("target_sys", 0), prefs.getInt("target_dia", 0))
    fun saveTarget(target: BpTarget) {
        prefs.edit().putInt("target_sys", target.systolic).putInt("target_dia", target.diastolic).apply()
    }
}

@Composable
fun BloodPressureScreen(viewModel: AppViewModel, onOpenFaceScan: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val use24Hour = remember { ClockPrefs.uses24Hour(context) }
    val bpPrefs = remember { BpPrefs(context) }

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

    var target by remember { mutableStateOf(bpPrefs.target()) }
    var savedMessage by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<Long?>(null) }

    val today = LocalDate.now()
    val summaryDays = remember(today) { BpLogic.lastDays(today, SUMMARY_DAYS).toSet() }
    val trendDays = remember(today) { BpLogic.lastDays(today, TREND_DAYS) }

    ScreenScaffold(title = "Blood pressure", subtitle = "Manual log") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            LogCard(
                use24Hour = use24Hour,
                savedMessage = savedMessage,
                onSave = { takenAt, systolic, diastolic, pulse, note ->
                    scope.launch {
                        val ok = runCatching {
                            withContext(Dispatchers.IO) {
                                viewModel.repo.upsertLabMarkers(BpLogic.rows(takenAt, systolic, diastolic, pulse, note, zone))
                            }
                        }.isSuccess
                        savedMessage = if (ok) "Saved $systolic/$diastolic" else "Couldn't save that reading. Try again."
                        reloadKey++
                    }
                },
            )

            if (onOpenFaceScan != null) {
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel("Face scan")
                        Text(
                            "A face scan taken up to ${FaceBp.PAIR_WINDOW_SECONDS / 60} minutes before a cuff reading is compared with it. Scan first, then log the cuff.",
                            style = NoopType.subhead,
                            color = Palette.textSecondary,
                        )
                        NoopButton(text = "Scan first", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onOpenFaceScan)
                    }
                }
            }

            SummaryCard(readings = readings, summaryDays = summaryDays, target = target, use24Hour = use24Hour, zone = zone)

            val (sysSeries, diaSeries) = BpLogic.dailySeries(readings, trendDays, zone)
            if (sysSeries.size >= 2) {
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel("Last $TREND_DAYS days")
                        MultiLineChart(
                            series = listOf(
                                LineSeries(sysSeries, Palette.accent),
                                LineSeries(diaSeries, Palette.textSecondary),
                            ),
                            modifier = Modifier.height(140.dp),
                        )
                        Text(
                            "Daily average. Upper line systolic, lower line diastolic. Days without a reading are skipped.",
                            style = NoopType.footnote,
                            color = Palette.textTertiary,
                        )
                    }
                }
            }

            var eveningReminder by remember { mutableStateOf(BpEveningReminder.enabled(context)) }
            NoopCard {
                SettingsToggleRow(
                    title = "Remind me to take an evening reading",
                    detail = "A notification between 18:00 and 21:00, at most twice a week, until two evening readings a week are being logged.",
                    checked = eveningReminder,
                    onCheckedChange = {
                        eveningReminder = it
                        BpEveningReminder.setEnabled(context, it)
                    },
                )
            }
            TargetCard(target = target) { updated ->
                target = updated
                bpPrefs.saveTarget(updated)
            }

            if (readings.isNotEmpty()) {
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel("Recent readings")
                        for (reading in readings.take(RECENT_COUNT)) {
                            ReadingRow(
                                reading = reading,
                                use24Hour = use24Hour,
                                zone = zone,
                                confirming = pendingDelete == reading.takenAt,
                                onAskDelete = { pendingDelete = reading.takenAt },
                                onCancelDelete = { pendingDelete = null },
                                onConfirmDelete = {
                                    pendingDelete = null
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                for (id in reading.rowIds) viewModel.repo.deleteLabMarker(id)
                                            }
                                        }
                                        savedMessage = null
                                        reloadKey++
                                    }
                                },
                            )
                        }
                        if (readings.size > RECENT_COUNT) {
                            Text(
                                "Older readings are in the Lab Book.",
                                style = NoopType.footnote,
                                color = Palette.textTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogCard(
    use24Hour: Boolean,
    savedMessage: String?,
    onSave: (takenAt: Long, systolic: Int, diastolic: Int, pulse: Int?, note: String?) -> Unit,
) {
    var sys by remember { mutableStateOf("") }
    var dia by remember { mutableStateOf("") }
    var pulse by remember { mutableStateOf("") }
    var second by remember { mutableStateOf(false) }
    var sys2 by remember { mutableStateOf("") }
    var dia2 by remember { mutableStateOf("") }
    var pulse2 by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    // null = "now", resolved at the moment of saving. A minute-of-day once the stepper is used.
    var minuteOverride by remember { mutableStateOf<Int?>(null) }

    val s1 = sys.toIntOrNull()
    val d1 = dia.toIntOrNull()
    val p1 = pulse.toIntOrNull()
    val s2 = sys2.toIntOrNull()
    val d2 = dia2.toIntOrNull()
    val p2 = pulse2.toIntOrNull()

    val started = sys.isNotEmpty() || dia.isNotEmpty()
    val error: String? = when {
        !started -> null
        else -> BpLogic.validate(s1, d1, p1)
            ?: if (second && (sys2.isNotEmpty() || dia2.isNotEmpty())) {
                BpLogic.validate(s2, d2, p2)?.let { "Second reading: $it" }
            } else {
                null
            }
    }
    val secondUsable = second && s2 != null && d2 != null
    val canSave = started && error == null && s1 != null && d1 != null

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Log a reading")
            NumberRow(sys, { sys = it }, dia, { dia = it }, pulse, { pulse = it })

            SettingsToggleRow(
                title = "Take a second reading",
                detail = "Wait a minute, measure again, and the average of the two is saved.",
                checked = second,
                onCheckedChange = { second = it },
            )
            if (second) {
                NumberRow(sys2, { sys2 = it }, dia2, { dia2 = it }, pulse2, { pulse2 = it })
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Time", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                val nowMinute = LocalTime.now().toSecondOfDay() / 60
                StepperField(
                    value = minuteOverride?.let { MyDayLogic.formatMinute(it, use24Hour) } ?: "Now",
                    accessibility = "Time of reading",
                    onMinus = { minuteOverride = ((minuteOverride ?: nowMinute) - TIME_STEP_MINUTES).coerceAtLeast(0) },
                    onPlus = {
                        val next = (minuteOverride ?: nowMinute) + TIME_STEP_MINUTES
                        // Stepping forward to the present goes back to "now"; a reading can't be in the future.
                        minuteOverride = if (next >= nowMinute) null else next
                    },
                )
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(120) },
                label = { Text("Note (optional)") },
                singleLine = true,
                colors = bpFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            if (error != null) {
                Text(error, style = NoopType.subhead, color = Palette.statusWarning)
            }

            NoopButton(text = "Save reading", fullWidth = true, enabled = canSave) {
                if (s1 == null || d1 == null) return@NoopButton
                val systolic = BpLogic.mean(s1, if (secondUsable) s2 else null)
                val diastolic = BpLogic.mean(d1, if (secondUsable) d2 else null)
                val pulseValue = when {
                    p1 != null && secondUsable && p2 != null -> BpLogic.mean(p1, p2)
                    else -> p1 ?: if (secondUsable) p2 else null
                }
                val typedNote = note.trim()
                val fullNote = when {
                    !secondUsable -> typedNote
                    typedNote.isEmpty() -> "Average of 2 readings"
                    else -> "$typedNote (average of 2 readings)"
                }
                val zone = ZoneId.systemDefault()
                val takenAt = minuteOverride
                    ?.let { LocalDate.now().atStartOfDay(zone).plusMinutes(it.toLong()).toEpochSecond() }
                    ?: (System.currentTimeMillis() / 1000L)
                onSave(takenAt, systolic, diastolic, pulseValue, fullNote.ifEmpty { null })
                sys = ""; dia = ""; pulse = ""
                sys2 = ""; dia2 = ""; pulse2 = ""
                note = ""
                second = false
                minuteOverride = null
            }

            if (savedMessage != null && !started) {
                Text(savedMessage, style = NoopType.subhead, color = Palette.statusPositive)
            }
        }
    }
}

@Composable
private fun NumberRow(
    sys: String,
    onSys: (String) -> Unit,
    dia: String,
    onDia: (String) -> Unit,
    pulse: String,
    onPulse: (String) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        NumberField("Systolic", sys, onSys, Modifier.weight(1f))
        NumberField("Diastolic", dia, onDia, Modifier.weight(1f))
        NumberField("Pulse", pulse, onPulse, Modifier.weight(1f))
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onChange(typed.filter { it.isDigit() }.take(3)) },
        label = { Text(label) },
        singleLine = true,
        textStyle = NoopType.title1.copy(textAlign = TextAlign.Center, color = Palette.textPrimary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = bpFieldColors(),
        modifier = modifier,
    )
}

@Composable
private fun SummaryCard(
    readings: List<BpReading>,
    summaryDays: Set<String>,
    target: BpTarget,
    use24Hour: Boolean,
    zone: ZoneId,
) {
    val latest = readings.firstOrNull()
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (latest == null) {
                Text("No readings yet", style = NoopType.headline, color = Palette.textPrimary)
                Text(
                    "Your latest reading and your morning and evening averages appear here.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                return@Column
            }
            PersonalCardLabel("Latest reading")
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "${latest.systolic}/${latest.diastolic}",
                    style = NoopType.title1.copy(fontWeight = FontWeight.Bold),
                    color = Palette.textPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "mmHg" + (latest.pulse?.let { " · pulse $it" } ?: ""),
                    style = NoopType.subhead,
                    color = Palette.textTertiary,
                )
            }
            Text(whenText(latest.takenAt, use24Hour, zone), style = NoopType.subhead, color = Palette.textSecondary)

            val recent = BpLogic.within(readings, summaryDays, zone)
            val periods = BpLogic.periodAverages(readings, summaryDays, zone)
            if (recent.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("Last $SUMMARY_DAYS days", style = NoopType.subhead, color = Palette.textTertiary)
                for (period in BpPeriod.entries) {
                    val avg = periods[period]
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("${period.label} average", style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                        Text(
                            avg?.let { "${it.first}/${it.second}" } ?: "No readings",
                            style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
                            color = if (avg != null) Palette.textPrimary else Palette.textTertiary,
                        )
                    }
                }
                val overall = BpLogic.average(recent)
                when (BpLogic.withinTarget(overall, target)) {
                    true -> Text(
                        "Overall ${overall?.first}/${overall?.second}: at or under your target of ${target.systolic}/${target.diastolic}.",
                        style = NoopType.subhead,
                        color = Palette.statusPositive,
                    )
                    false -> Text(
                        "Overall ${overall?.first}/${overall?.second}: above your target of ${target.systolic}/${target.diastolic}.",
                        style = NoopType.subhead,
                        color = Palette.statusWarning,
                    )
                    null -> {}
                }
            }
        }
    }
}

@Composable
private fun TargetCard(target: BpTarget, onChange: (BpTarget) -> Unit) {
    var sys by remember { mutableStateOf(if (target.systolic > 0) target.systolic.toString() else "") }
    var dia by remember { mutableStateOf(if (target.diastolic > 0) target.diastolic.toString() else "") }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("My target")
            Text(
                "Optional. Enter the upper limit you want to stay at or under, such as one agreed with your doctor. " +
                    "The app has no built-in ranges and judges nothing on its own.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sys,
                    onValueChange = { typed ->
                        sys = typed.filter { it.isDigit() }.take(3)
                        onChange(BpTarget(sys.toIntOrNull() ?: 0, dia.toIntOrNull() ?: 0))
                    },
                    label = { Text("Systolic") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = bpFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = dia,
                    onValueChange = { typed ->
                        dia = typed.filter { it.isDigit() }.take(3)
                        onChange(BpTarget(sys.toIntOrNull() ?: 0, dia.toIntOrNull() ?: 0))
                    },
                    label = { Text("Diastolic") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = bpFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ReadingRow(
    reading: BpReading,
    use24Hour: Boolean,
    zone: ZoneId,
    confirming: Boolean,
    onAskDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "${reading.systolic}/${reading.diastolic}" + (reading.pulse?.let { " · $it bpm" } ?: ""),
                style = NoopType.body.copy(fontWeight = FontWeight.SemiBold),
                color = Palette.textPrimary,
            )
            Text(
                whenText(reading.takenAt, use24Hour, zone) + (reading.note?.let { " · $it" } ?: ""),
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
        if (confirming) {
            NoopButton(text = "Delete", kind = NoopButtonKind.Destructive, onClick = onConfirmDelete)
            Spacer(Modifier.width(8.dp))
            NoopButton(text = "Keep", kind = NoopButtonKind.Secondary, onClick = onCancelDelete)
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .width(48.dp)
                    .clickable(onClickLabel = "Delete this reading", onClick = onAskDelete),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Delete this reading", tint = Palette.textTertiary)
            }
        }
    }
}

/** "Today, 07:42" / "Yesterday, 21:10" / "Sat 5 Dec, 07:42". */
private fun whenText(takenAt: Long, use24Hour: Boolean, zone: ZoneId): String {
    val at = Instant.ofEpochSecond(takenAt).atZone(zone)
    val time = MyDayLogic.formatMinute(at.toLocalTime().toSecondOfDay() / 60, use24Hour)
    val today = LocalDate.now(zone)
    val day = when (at.toLocalDate()) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
    }
    return "$day, $time"
}

@Composable
private fun bpFieldColors() = OutlinedTextFieldDefaults.colors(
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
