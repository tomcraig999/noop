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
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.Record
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

private data class BodyState(val access: BodyAccess, val readings: List<BodyReading>, val imported: Boolean)

private val BODY_TYPES: Map<BodyKind, KClass<out Record>> = mapOf(
    BodyKind.WEIGHT to WeightRecord::class,
    BodyKind.BODY_FAT to BodyFatRecord::class,
    BodyKind.LEAN_MASS to LeanBodyMassRecord::class,
)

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
    val permissionLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { reload++ }

    LaunchedEffect(reload) {
        state = withContext(Dispatchers.IO) { loadBody(context, viewModel) }
    }

    ScreenScaffold(title = "Body", subtitle = "Weight and body fat from your scale, by way of Health Connect") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            val s = state
            if (s == null) {
                NoopCard { Text("Asking Health Connect…", style = NoopType.subhead, color = Palette.textSecondary) }
                return@Column
            }
            val now = System.currentTimeMillis()
            val diagnosis = BodyLogic.diagnose(s.access, s.readings, now)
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
                            val categories = HealthConnectImporter.selectedCategories(context) + HealthConnectImporter.ImportCategory.BODY_COMPOSITION
                            HealthConnectImporter.setSelectedCategories(context, categories)
                            permissionLauncher.launch(HealthConnectImporter.permissionsFor(setOf(HealthConnectImporter.ImportCategory.BODY_COMPOSITION)))
                        }
                    }
                    NoopButton("Check again", kind = NoopButtonKind.Secondary, fullWidth = true) { state = null; reload++ }
                }
            }
            AccessCard(s)
            if (s.readings.isNotEmpty()) {
                LatestCard(s.readings)
                HistoryCard(s.readings)
            }
        }
    }
}

private suspend fun loadBody(context: android.content.Context, viewModel: AppViewModel): BodyState {
    if (HealthConnectImporter.sdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
        return BodyState(BodyAccess(false, false, emptySet()), emptyList(), false)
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
            }
        }.onFailure { failed.add(kind) }
    }
    // Health Connect has something and the group is on: run the app's own import so the weight used
    // for calories, the Today tile and the Health page catch up with what is shown here.
    val imported = readings.isNotEmpty() && categoryOn && runCatching {
        HealthConnectImporter.import(context, viewModel.repo, ProfileStore.from(context).heightCm)
    }.isSuccess
    return BodyState(BodyAccess(true, categoryOn, granted, failed), readings, imported)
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
private fun AccessCard(s: BodyState) {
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
            Text("Health Connect has no field for visceral fat, muscle, bone or water, so a scale's app cannot pass those on this way.", style = NoopType.caption, color = Palette.textTertiary)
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
                        Text(format.format(Instant.ofEpochMilli(figure.latest.atMs).atZone(zone)), style = NoopType.caption, color = Palette.textTertiary)
                        if (figure.change != null && figure.changeDays != null) {
                            Text("${BodyLogic.signed(figure.change)} ${kind.unit} in ${figure.changeDays} days", style = NoopType.caption, color = Palette.textSecondary)
                        }
                    }
                    Text("${BodyLogic.number(figure.latest.value)} ${kind.unit}", style = NoopType.title2, color = Palette.textPrimary)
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
                for (kind in BodyKind.entries) Text("${kind.label} ${kind.unit}", style = NoopType.caption, color = Palette.textTertiary, modifier = Modifier.weight(1f))
            }
            for ((day, byKind) in days) {
                Row(Modifier.fillMaxWidth()) {
                    Text(format.format(LocalDate.ofEpochDay(day)), style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1.4f))
                    for (kind in BodyKind.entries) {
                        Text(byKind[kind]?.let { BodyLogic.number(it.value) } ?: "–", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
