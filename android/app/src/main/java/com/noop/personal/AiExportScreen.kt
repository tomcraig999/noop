package com.noop.personal

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SAVED_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)

/** AI export: one file holding the wearer's data, saved daily to a place they choose, or shared on demand. */
@Composable
fun AiExportScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AiExportStore(context) }
    var target by remember { mutableStateOf(store.target) }
    var daily by remember { mutableStateOf(store.daily) }
    var period by remember { mutableStateOf(store.periodDays) }
    var lastSaved by remember { mutableStateOf(store.lastSavedMs) }
    var error by remember { mutableStateOf(store.lastError) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun saveNow() {
        busy = true
        scope.launch {
            val result = AiExporter.save(context, viewModel.repo)
            lastSaved = store.lastSavedMs
            error = store.lastError
            note = when (result) {
                is ExportResult.Saved -> "Saved, ${result.bytes / 1024} KB."
                is ExportResult.Failed -> null
                ExportResult.NoTarget -> "Choose a file first."
            }
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri: Uri? ->
        if (uri != null) {
            // Ask to keep access after the app restarts. Local folders grant this; a cloud provider may
            // not, in which case the first background write fails and the screen says so.
            val kept = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            store.target = uri.toString()
            target = store.target
            note = if (kept) null else "This location did not grant lasting access, so the daily save may fail. Share now still works."
            saveNow()
        }
    }

    ScreenScaffold(title = "AI export", subtitle = "Your data as one file any AI agent can read") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Share now")
                    Text(
                        "Builds the file and opens the share menu, to send it to Drive or straight to an AI app.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    NoopButton(text = if (busy) "Working…" else "Share now", fullWidth = true) {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                runCatching { AiExporter.shareIntent(context, viewModel.repo) }
                                    .onSuccess { context.startActivity(Intent.createChooser(it, "Share NOOP data export")) }
                                    .onFailure { note = "Could not build the file: ${it.message ?: it.javaClass.simpleName}" }
                                busy = false
                            }
                        }
                    }
                }
            }

            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Save every day")
                    Text(
                        if (target == null) {
                            "Choose where the file lives. The app overwrites that one file each day. Pick a Google Drive location " +
                                "to try saving straight to Drive, or a folder on the phone that a sync app uploads."
                        } else {
                            "A file is chosen. The app overwrites it each day."
                        },
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    val err = error
                    when {
                        err != null -> Text("Last save failed: $err", style = NoopType.subhead, color = Palette.statusWarning)
                        lastSaved > 0L -> Text(
                            "Last saved " + Instant.ofEpochMilli(lastSaved).atZone(ZoneId.systemDefault()).format(SAVED_AT) + ".",
                            style = NoopType.subhead,
                            color = Palette.textSecondary,
                        )
                    }
                    note?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        NoopButton(
                            text = if (target == null) "Choose file" else "Choose again",
                            kind = NoopButtonKind.Secondary,
                            modifier = Modifier.weight(1f),
                        ) { picker.launch(AiExportBuilder.FILE_NAME) }
                        if (target != null) {
                            NoopButton(text = "Save now", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                                if (!busy) saveNow()
                            }
                        }
                    }
                    SettingsToggleRow(
                        title = "Save automatically each day",
                        detail = "Checked in the background every half hour; writes once a day.",
                        checked = daily,
                        onCheckedChange = {
                            daily = it
                            store.daily = it
                        },
                    )
                }
            }

            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("How much history")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        for (option in AiExportBuilder.PERIODS) {
                            PersonalChip("$option days", selected = option == period, modifier = Modifier.weight(1f)) {
                                period = option
                                store.periodDays = option
                            }
                        }
                    }
                }
            }

            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("What is in the file")
                    Text(
                        "Daily recovery, effort, sleep, HRV and resting heart rate; workouts; blood pressure; your supplement stack and what you ticked; " +
                            "movement, meals and journal answers; and this week's report. It opens with a plain-English guide so an agent knows what each number means.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Text(
                        "The file contains health data. Whoever can open it can read it, and an AI agent that reads it sends it to that company's servers. " +
                            "Nothing leaves the phone until you share the file or it is saved somewhere that syncs.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
        }
    }
}
