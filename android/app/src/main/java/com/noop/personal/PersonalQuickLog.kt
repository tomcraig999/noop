package com.noop.personal

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.ClockPrefs
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.StepperField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

private enum class QuickForm { NONE, NAP, RECOVERY }

internal fun clockText(context: Context, seconds: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    MyDayLogic.formatMinute(Instant.ofEpochSecond(seconds).atZone(zone).toLocalTime().toSecondOfDay() / 60, ClockPrefs.uses24Hour(context))

/**
 * Today's quick log: the three things worth recording the moment they happen. "Just eaten" is a
 * single tap with nothing to choose (the meal is taken from the time of day) and can be nudged
 * earlier or undone from the line that confirms it. A nap and a heat session each open a two-line form.
 */
@Composable
fun QuickLogCard(viewModel: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf(QuickForm.NONE) }
    var eaten by remember { mutableStateOf<MovementActions.Eaten?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Quick log")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NoopButton(text = "Just eaten", modifier = Modifier.weight(1.3f)) {
                    eaten = MovementActions.justEatenNow(context)
                    message = null
                    form = QuickForm.NONE
                }
                NoopButton(text = "Nap", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    form = if (form == QuickForm.NAP) QuickForm.NONE else QuickForm.NAP
                }
                NoopButton(text = "Sauna", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    form = if (form == QuickForm.RECOVERY) QuickForm.NONE else QuickForm.RECOVERY
                }
            }

            eaten?.let { e ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                    Text(eatenText(context, e) + ".", style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                    TextAction("5 min earlier") { eaten = MovementActions.shiftEaten(context, e, 5) }
                    TextAction("Undo") {
                        MovementActions.undoEaten(context, e)
                        eaten = null
                        message = "Meal removed."
                    }
                }
            }

            AnimatedVisibility(visible = form == QuickForm.NAP) {
                NapForm(
                    onSave = { start, end ->
                        form = QuickForm.NONE
                        message = "Nap saved, ${clockText(context, start)} to ${clockText(context, end)}. It appears on the Sleep screen."
                        scope.launch { viewModel.addManualNap(start, end) }
                    },
                )
            }
            AnimatedVisibility(visible = form == QuickForm.RECOVERY) {
                RecoveryForm(
                    onSave = { session ->
                        form = QuickForm.NONE
                        message = "${session.kind.label} saved, ${session.minutes} min. Its heart rate is left out of Effort."
                        scope.launch {
                            withContext(Dispatchers.IO) { MovementActions.logRecovery(MovementStore.get(context), viewModel.repo, session) }
                            viewModel.personalRescore()
                        }
                    },
                )
            }
            message?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }
        }
    }
}

@Composable
private fun TextAction(text: String, onClick: () -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.heightIn(min = 44.dp).clickable(onClick = onClick)) {
        Text("  $text  ", style = NoopType.subhead, color = Palette.accent)
    }
}

/** "Woke up" and "Slept for", then save. */
@Composable
internal fun NapForm(onSave: (start: Long, end: Long) -> Unit) {
    var slept by remember { mutableStateOf(NapLogic.DEFAULT_MINUTES) }
    var wokeAgo by remember { mutableStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Slept for", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
            StepperField(
                value = "$slept min",
                accessibility = "How long the nap lasted",
                onMinus = { slept = (slept - NapLogic.STEP_MINUTES).coerceAtLeast(NapLogic.STEP_MINUTES) },
                onPlus = { slept = (slept + NapLogic.STEP_MINUTES).coerceAtMost(NapLogic.MAX_MINUTES) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Woke up", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
            StepperField(
                value = if (wokeAgo == 0) "Now" else "$wokeAgo min ago",
                accessibility = "How long ago you woke",
                onMinus = { wokeAgo = (wokeAgo + NapLogic.STEP_MINUTES).coerceAtMost(12 * 60) },
                onPlus = { wokeAgo = (wokeAgo - NapLogic.STEP_MINUTES).coerceAtLeast(0) },
            )
        }
        NoopButton(text = "Save nap", fullWidth = true) {
            NapLogic.window(slept, wokeAgo, System.currentTimeMillis() / 1000L)?.let { onSave(it.first, it.second) }
        }
    }
}

/** Which heat session, how long it lasted and when it ended, then save. */
@Composable
internal fun RecoveryForm(onSave: (RecoverySession) -> Unit) {
    var kind by remember { mutableStateOf(RecoveryKind.SAUNA) }
    var minutes by remember { mutableStateOf(RecoveryLogic.DEFAULT_MINUTES) }
    var finishedAgo by remember { mutableStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            for (option in RecoveryKind.entries) {
                PersonalChip(option.label, selected = option == kind, modifier = Modifier.weight(1f)) { kind = option }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Lasted", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
            StepperField(
                value = "$minutes min",
                accessibility = "How long it lasted",
                onMinus = { minutes = (minutes - RecoveryLogic.STEP_MINUTES).coerceAtLeast(RecoveryLogic.STEP_MINUTES) },
                onPlus = { minutes = (minutes + RecoveryLogic.STEP_MINUTES).coerceAtMost(RecoveryLogic.MAX_MINUTES) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Finished", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
            StepperField(
                value = if (finishedAgo == 0) "Now" else "$finishedAgo min ago",
                accessibility = "How long ago it finished",
                onMinus = { finishedAgo = (finishedAgo + RecoveryLogic.STEP_MINUTES).coerceAtMost(12 * 60) },
                onPlus = { finishedAgo = (finishedAgo - RecoveryLogic.STEP_MINUTES).coerceAtLeast(0) },
            )
        }
        NoopButton(text = "Save ${kind.label.lowercase()}", fullWidth = true) {
            RecoveryLogic.session(kind, minutes, finishedAgo, System.currentTimeMillis() / 1000L)?.let(onSave)
        }
    }
}

/** A logged heat session as one row with a remove control. */
@Composable
internal fun RecoveryRow(session: RecoverySession, onRemove: () -> Unit) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
        Text(
            RecoveryLogic.describe(session) { clockText(context, it) },
            style = NoopType.subhead,
            color = Palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp).clickable(onClickLabel = "Remove ${session.kind.label}", onClick = onRemove),
        ) {
            Icon(Icons.Filled.Close, contentDescription = null, tint = Palette.textTertiary, modifier = Modifier.size(20.dp))
        }
    }
}
