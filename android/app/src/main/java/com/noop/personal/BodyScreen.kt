package com.noop.personal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyWaterMassRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.noop.ingest.HealthConnectImporter
import com.noop.ui.AppViewModel
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ProfileStore
import com.noop.ui.ScreenScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.reflect.KClass

private data class BodyState(val access: BodyAccess, val readings: List<BodyReading>, val imported: Boolean, val steps: StepsCheck?, val grants: Set<String> = emptySet())

private val BODY_TYPES: Map<BodyKind, KClass<out Record>> = mapOf(
    BodyKind.WEIGHT to WeightRecord::class,
    BodyKind.BODY_FAT to BodyFatRecord::class,
    BodyKind.LEAN_MASS to LeanBodyMassRecord::class,
    BodyKind.BONE_MASS to BoneMassRecord::class,
    BodyKind.BODY_WATER to BodyWaterMassRecord::class,
    BodyKind.RESTING_ENERGY to BasalMetabolicRateRecord::class,
)

private val EXTRA_PERMISSIONS: Set<String> = BodyKind.EXTRA.mapTo(linkedSetOf()) { HealthPermission.getReadPermission(BODY_TYPES.getValue(it)) }

/**
 * Body measurements straight from Health Connect, with a plain account of why none are showing when
 * none are. The read is made here, each time the screen opens, so what it shows is what Health Connect
 * holds now and which app wrote it; the app's ordinary import is then run so the rest of NOOP catches up.
 */
@Composable
fun BodyScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    var state by remember { mutableStateOf<BodyState?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var scaleTest by remember { mutableStateOf(false) }
    var direct by remember { mutableStateOf(ScaleStore(context).weighIns()) }
    val profile = remember {
        com.noop.ui.ProfileStore.from(context).let { p ->
            val age = java.time.Period.between(Instant.ofEpochMilli(p.dateOfBirthMillis).atZone(ZoneId.systemDefault()).toLocalDate(), java.time.LocalDate.now()).years
            ScaleBody.Profile(p.heightCm, p.sex, age.takeIf { it in 10..110 })
        }
    }
    val scaleStore = remember { ScaleStore(context) }
    var bodyVersion by remember { mutableIntStateOf(0) }
    val workouts by viewModel.workouts.collectAsState()
    val liveBpm by viewModel.bpm.collectAsState()
    val strap by viewModel.live.collectAsState()
    val today by viewModel.today.collectAsState()
    val permissionLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { reload++ }

    LaunchedEffect(reload) {
        state = withContext(Dispatchers.IO) { loadBody(context, viewModel) }
    }

    ScreenScaffold(title = "Body", subtitle = "Weight and body fat from your scale, by way of Health Connect") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            if (scaleTest) {
                ScaleProbeView { scaleTest = false }
                return@Column
            }
            val s = state
            if (s == null) {
                NoopCard { Text("Asking Health Connect…", style = NoopType.subhead, color = Palette.textSecondary) }
                return@Column
            }
            val now = System.currentTimeMillis()
            val diagnosis = BodyLogic.diagnose(s.access, s.readings, now)
            // Read again whenever a tape measurement or a scan figure is saved.
            val tape = remember(bodyVersion) { scaleStore.tapes().lastOrNull() }
            val correction = remember(bodyVersion, direct) { ScaleBody.correction(scaleStore.scan, scaleStore.tapes().lastOrNull(), direct, profile) }
            val offset = correction.offset
            val zone = remember { ZoneId.systemDefault() }
            val ends = remember(workouts) { workouts.map { it.endTs * 1000L } }
            val conditionOf = { w: ScaleProtocol.WeighIn -> ScaleBody.condition(w.atMs, zone, ends) }
            val all = ScaleBody.withDirect(s.readings, direct, profile, offset)
            val newest = direct.lastOrNull()
            val latestWeight = all.filter { it.kind == BodyKind.WEIGHT }.maxByOrNull { it.atMs }
            BodyMapCard(
                // Body figures belong to the newest weigh-in only if that weigh-in is also the newest weight on record.
                estimate = newest?.takeIf { latestWeight == null || it.atMs >= latestWeight.atMs }?.let { ScaleBody.estimate(it, profile, offset) },
                weightKg = latestWeight?.value,
                otherBodyFatPct = all.filter { it.kind == BodyKind.BODY_FAT }.maxByOrNull { it.atMs }?.value,
                tape = tape,
                profile = profile,
                trend = ScaleBody.trend(direct, profile, offset, System.currentTimeMillis(), conditionOf),
                beat = ScaleBody.beat(liveBpm, strap.bonded, strap.worn, today?.restingHr),
                anchor = correction.anchor,
            )
            InsideCard(
                beat = ScaleBody.beat(liveBpm, strap.bonded, strap.worn, today?.restingHr),
                breathsPerMinute = today?.respRateBpm,
                hrvMs = today?.avgHrv,
                oxygenPct = today?.spo2Pct,
                waistRatio = tape?.let { ScaleBody.waistToHeight(it, profile) },
            )
            HeartCard(ScaleBody.beat(liveBpm, strap.bonded, strap.worn, today?.restingHr))
            WeighInCard(profile, offset, conditionOf, onSaved = { direct = scaleStore.weighIns() }, onOpenTest = { scaleTest = true })
            TapeCard(scaleStore, profile) { bodyVersion++ }
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        diagnosis.title,
                        style = NoopType.headline,
                        color = if (diagnosis.problem == BodyProblem.NONE) Palette.statusPositive else Palette.statusWarning,
                    )
                    Text(diagnosis.detail, style = NoopType.subhead, color = Palette.textSecondary)
                    if (diagnosis.problem == BodyProblem.NO_PERMISSION) {
                        NoopButton("Allow weight and body fat", fullWidth = true) {
                            switchOn(context, s.grants, HealthConnectImporter.ImportCategory.BODY_COMPOSITION)
                            permissionLauncher.launch(HealthConnectImporter.permissionsFor(setOf(HealthConnectImporter.ImportCategory.BODY_COMPOSITION)))
                        }
                    }
                    NoopButton("Check again", kind = NoopButtonKind.Secondary, fullWidth = true) { state = null; reload++ }
                }
            }
            AccessCard(s) { permissionLauncher.launch(EXTRA_PERMISSIONS) }
            s.steps?.let { check ->
                val steps = BodyLogic.diagnoseSteps(check, now)
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Steps", style = NoopType.caption, color = Palette.textTertiary)
                        Text(steps.title, style = NoopType.headline, color = if (steps.problem == StepsProblem.NONE) Palette.statusPositive else Palette.statusWarning)
                        Text(steps.detail, style = NoopType.subhead, color = Palette.textSecondary)
                        if (steps.problem == StepsProblem.NO_PERMISSION || steps.problem == StepsProblem.GROUP_OFF) {
                            NoopButton("Allow steps", fullWidth = true) {
                                switchOn(context, s.grants, HealthConnectImporter.ImportCategory.ACTIVITY)
                                if (steps.problem == StepsProblem.NO_PERMISSION) {
                                    permissionLauncher.launch(HealthConnectImporter.permissionsFor(setOf(HealthConnectImporter.ImportCategory.ACTIVITY)))
                                } else {
                                    state = null; reload++
                                }
                            }
                        }
                    }
                }
            }
            if (all.isNotEmpty()) {
                LatestCard(all)
                HistoryCard(all)
            }
        }
    }
}

/**
 * Switches one more group on without switching any off. A phone that has never stored a choice is first
 * given the groups its existing permissions imply, so adding one group cannot drop another by default.
 */
private fun switchOn(context: android.content.Context, grants: Set<String>, category: HealthConnectImporter.ImportCategory) {
    HealthConnectImporter.migrateSelectionFromGrants(context, grants)
    HealthConnectImporter.setSelectedCategories(context, HealthConnectImporter.selectedCategories(context) + category)
}

private suspend fun loadBody(context: android.content.Context, viewModel: AppViewModel): BodyState {
    if (HealthConnectImporter.sdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
        return BodyState(BodyAccess(false, false, emptySet()), emptyList(), false, null)
    }
    val client = HealthConnectImporter.client(context)
    val grants = runCatching { client.permissionController.getGrantedPermissions() }.getOrDefault(emptySet())
    val granted = BODY_TYPES.filterValues { HealthPermission.getReadPermission(it) in grants }.keys
    val categoryOn = HealthConnectImporter.ImportCategory.BODY_COMPOSITION in HealthConnectImporter.selectedCategories(context)
    val now = Instant.now()
    val filter = TimeRangeFilter.between(now.minusSeconds(BodyLogic.WINDOW_DAYS * 86_400L), now)
    val readings = ArrayList<BodyReading>()
    val failed = HashSet<BodyKind>()
    for (kind in granted) {
        runCatching {
            when (kind) {
                BodyKind.WEIGHT -> readEvery(client, WeightRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.weight.inKilograms, it.metadata.dataOrigin.packageName))
                }
                BodyKind.BODY_FAT -> readEvery(client, BodyFatRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.percentage.value, it.metadata.dataOrigin.packageName))
                }
                BodyKind.LEAN_MASS -> readEvery(client, LeanBodyMassRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.mass.inKilograms, it.metadata.dataOrigin.packageName))
                }
                BodyKind.BONE_MASS -> readEvery(client, BoneMassRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.mass.inKilograms, it.metadata.dataOrigin.packageName))
                }
                BodyKind.BODY_WATER -> readEvery(client, BodyWaterMassRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.mass.inKilograms, it.metadata.dataOrigin.packageName))
                }
                BodyKind.RESTING_ENERGY -> readEvery(client, BasalMetabolicRateRecord::class, filter) {
                    readings.add(BodyReading(kind, it.time.toEpochMilli(), it.basalMetabolicRate.inKilocaloriesPerDay, it.metadata.dataOrigin.packageName))
                }
            }
        }.onFailure { failed.add(kind) }
    }
    // Today's steps, read the way the Today page reads them, so this screen can say what that read finds.
    val stepsGranted = HealthPermission.getReadPermission(StepsRecord::class) in grants
    val zone = java.time.ZoneId.systemDefault()
    val midnight = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant()
    val todayBySource = HashMap<String, Long>()
    var newest: Long? = null
    val stepsFailed = stepsGranted && runCatching {
        readEvery(client, StepsRecord::class, TimeRangeFilter.between(now.minusSeconds(7 * 86_400L), now)) { r ->
            val source = r.metadata.dataOrigin.packageName
            if (source == context.packageName) return@readEvery
            newest = maxOf(newest ?: 0L, r.endTime.toEpochMilli())
            if (!r.startTime.isBefore(midnight)) todayBySource[source] = (todayBySource[source] ?: 0L) + r.count
        }
    }.isFailure
    val steps = StepsCheck(
        categoryOn = HealthConnectImporter.ImportCategory.ACTIVITY in HealthConnectImporter.selectedCategories(context),
        granted = stepsGranted,
        failed = stepsFailed,
        todayBySource = todayBySource,
        newestMs = newest,
    )

    // Health Connect has a weight NOOP has not stored yet: run the app's own import so the weight used
    // for calories and the Health page catch up. Not run otherwise, since an import rewrites each day's
    // row; today's steps are then topped up again, as the Today page would on its next refresh.
    val newestWeightDay = BodyLogic.latest(readings, BodyKind.WEIGHT)?.let { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate().toString() }
    val storedWeightDay = runCatching {
        viewModel.repo.appleDaily(HealthConnectImporter.HC_DEVICE, "0000-01-01", "9999-12-31").filter { it.weightKg != null }.maxOfOrNull { it.day }
    }.getOrNull()
    val imported = newestWeightDay != null && categoryOn && (storedWeightDay == null || storedWeightDay < newestWeightDay) && runCatching {
        HealthConnectImporter.import(context, viewModel.repo, ProfileStore.from(context).heightCm)
    }.isSuccess
    runCatching { HealthConnectImporter.refreshTodaySteps(context, viewModel.repo) }
    return BodyState(BodyAccess(true, categoryOn, granted, failed), readings, imported, steps, grants)
}

private suspend fun <T : Record> readEvery(client: HealthConnectClient, type: KClass<T>, filter: TimeRangeFilter, onRecord: (T) -> Unit) {
    var token: String? = null
    do {
        val response = client.readRecords(ReadRecordsRequest(recordType = type, timeRangeFilter = filter, pageToken = token))
        response.records.forEach(onRecord)
        token = response.pageToken
    } while (token != null)
}

@Composable
private fun AccessCard(s: BodyState, onAllowExtras: () -> Unit) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("What Health Connect holds", style = NoopType.headline, color = Palette.textPrimary)
            Text("Last ${BodyLogic.WINDOW_DAYS} days, from every app.", style = NoopType.caption, color = Palette.textTertiary)
            for (kind in BodyKind.entries) {
                val of = s.readings.filter { it.kind == kind }
                val text = when {
                    !s.access.available -> "not read"
                    kind !in s.access.granted -> "not allowed"
                    kind in s.access.failed -> "read failed"
                    of.isEmpty() -> "none"
                    else -> "${of.size} from " + of.map { BodyLogic.sourceName(it.source) }.distinct().joinToString(", ")
                }
                Row(Modifier.fillMaxWidth()) {
                    Text(kind.label, style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text(text, style = NoopType.subhead, color = if (of.isEmpty()) Palette.statusWarning else Palette.textSecondary)
                }
            }
            if (s.imported) Text("Copied into NOOP just now.", style = NoopType.caption, color = Palette.textTertiary)
            if (s.access.available && BodyKind.EXTRA.any { it !in s.access.granted }) {
                NoopButton("Allow bone, water and resting energy", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onAllowExtras)
            }
            Text(
                "Health Connect has no field for visceral fat or muscle, so no app can pass those on this way. " +
                    "Bone, water and resting energy have fields, but appear only if the app with your weigh-ins writes them.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun LatestCard(readings: List<BodyReading>) {
    val zone = remember { ZoneId.systemDefault() }
    val format = remember { DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.US) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Latest", style = NoopType.headline, color = Palette.textPrimary)
            for (kind in BodyKind.entries) {
                val figure = BodyLogic.figure(readings, kind) ?: continue
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(kind.label, style = NoopType.subhead, color = Palette.textSecondary)
                        Text(
                            format.format(Instant.ofEpochMilli(figure.latest.atMs).atZone(zone)) + ", " + BodyLogic.sourceName(figure.latest.source),
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                        if (figure.change != null && figure.changeDays != null) {
                            Text("${BodyLogic.signed(figure.change)} ${kind.unit} in ${figure.changeDays} days", style = NoopType.caption, color = Palette.textSecondary)
                        }
                    }
                    Text("${BodyLogic.shown(kind, figure.latest.value)} ${kind.unit}", style = NoopType.title2, color = Palette.textPrimary)
                }
            }
            BodyLogic.fatMassKg(readings)?.let {
                HorizontalDivider(color = Palette.hairlineStrong)
                Text("Fat mass ${BodyLogic.number(it)} kg, worked out from weight and body fat.", style = NoopType.caption, color = Palette.textSecondary)
            }
        }
    }
}

@Composable
private fun HistoryCard(readings: List<BodyReading>) {
    val zone = remember { ZoneId.systemDefault() }
    val offset = remember { zone.rules.getOffset(Instant.now()).totalSeconds * 1000L }
    val format = remember { DateTimeFormatter.ofPattern("EEE d MMM", Locale.US) }
    val days = remember(readings) { BodyLogic.byDay(readings, offset).take(14) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Weigh-ins", style = NoopType.headline, color = Palette.textPrimary)
            Row(Modifier.fillMaxWidth()) {
                Text("Day", style = NoopType.caption, color = Palette.textTertiary, modifier = Modifier.weight(1.4f))
                for (kind in BodyKind.MAIN) Text("${kind.label} ${kind.unit}", style = NoopType.caption, color = Palette.textTertiary, modifier = Modifier.weight(1f))
            }
            for ((day, byKind) in days) {
                Row(Modifier.fillMaxWidth()) {
                    Text(format.format(LocalDate.ofEpochDay(day)), style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1.4f))
                    for (kind in BodyKind.MAIN) {
                        Text(byKind[kind]?.let { BodyLogic.number(it.value) } ?: "–", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
