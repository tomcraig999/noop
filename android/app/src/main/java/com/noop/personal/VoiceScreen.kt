package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow

private val HEART_RATE_INTERVALS = listOf(0, 5, 10, 15, 20, 30)
private const val CEILING_MIN = 100
private const val CEILING_MAX = 220
private const val CEILING_STEP = 5

/** Voice: spoken announcements during a workout, and a spoken form of the heart-rate zone alert. */
@Composable
fun VoiceScreen() {
    val context = LocalContext.current
    val store = remember { VoiceStore(context) }
    var settings by remember { mutableStateOf(store.settings()) }
    var headphones by remember { mutableStateOf(VoiceOutput.headphonesConnected(context)) }
    var note by remember { mutableStateOf<String?>(null) }

    fun update(next: VoiceSettings) {
        settings = next
        store.save(next)
    }

    ScreenScaffold(title = "Voice", subtitle = "Spoken announcements in place of a glance at the screen") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Voice")
                    SettingsToggleRow(
                        title = "Spoken announcements",
                        detail = "Read out by the phone's own text-to-speech. Nothing is sent anywhere.",
                        checked = settings.enabled,
                        onCheckedChange = { update(settings.copy(enabled = it)) },
                    )
                    SettingsToggleRow(
                        title = "Only with headphones connected",
                        detail = "Stays silent unless Bluetooth or wired headphones are connected, so nothing plays through the phone's speaker.",
                        checked = settings.headphonesOnly,
                        onCheckedChange = { update(settings.copy(headphonesOnly = it)) },
                    )
                    Text(
                        if (headphones) "Headphones are connected now." else "No headphones are connected now.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    NoopButton(text = "Test the voice", kind = NoopButtonKind.Secondary, fullWidth = true) {
                        headphones = VoiceOutput.headphonesConnected(context)
                        // The test obeys the headphones rule, so it shows exactly what a run would do.
                        note = when (VoiceOutput.say(context, VoicePhrases.TEST, settings.copy(enabled = true))) {
                            VoiceState.READY -> "Speaking now. If you hear nothing, check the media volume."
                            VoiceState.NO_HEADPHONES -> "Not spoken: no headphones are connected."
                            VoiceState.OFF -> null
                        }
                    }
                    note?.let { Text(it, style = NoopType.subhead, color = Palette.textPrimary) }
                    VoiceOutput.problem?.let { Text(it, style = NoopType.subhead, color = Palette.statusWarning) }
                }
            }

            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("During a workout")
                    SettingsToggleRow(
                        title = "Each kilometre",
                        detail = "Distance, the time for the last kilometre and your heart rate. Needs a workout started with GPS.",
                        checked = settings.eachKilometre,
                        onCheckedChange = { update(settings.copy(eachKilometre = it)) },
                    )
                    StepperRow(
                        label = "Heart rate every",
                        value = if (settings.heartRateEveryMinutes == 0) "Off" else "${settings.heartRateEveryMinutes} minutes",
                        onDown = { update(settings.copy(heartRateEveryMinutes = stepList(HEART_RATE_INTERVALS, settings.heartRateEveryMinutes, -1))) },
                        onUp = { update(settings.copy(heartRateEveryMinutes = stepList(HEART_RATE_INTERVALS, settings.heartRateEveryMinutes, 1))) },
                    )
                    StepperRow(
                        label = "Warn when heart rate reaches",
                        value = if (settings.ceilingBpm == 0) "Off" else "${settings.ceilingBpm} bpm",
                        onDown = { update(settings.copy(ceilingBpm = stepCeiling(settings.ceilingBpm, -1))) },
                        onUp = { update(settings.copy(ceilingBpm = stepCeiling(settings.ceilingBpm, 1))) },
                    )
                    Text(
                        "Changes apply from the next workout you start. Music is lowered while a sentence is spoken.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }

            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Heart-rate zone alert")
                    Text(
                        "The strap buzzes when you climb into the top zone, and when you drop back to zone 1 if that is switched on. " +
                            "Choose how that alert reaches you. The alert itself is switched on under Automations.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        for (mode in ZoneCueMode.entries) {
                            PersonalChip(mode.label, selected = mode == settings.zoneCue, modifier = Modifier.weight(1f)) {
                                update(settings.copy(zoneCue = mode))
                            }
                        }
                    }
                    Text(
                        "With Voice, the strap still vibrates whenever the voice cannot speak, so an alert is never lost.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
        }
    }
}

private fun stepList(values: List<Int>, current: Int, delta: Int): Int {
    val i = values.indexOf(current).takeIf { it >= 0 } ?: values.indexOf(10)
    return values[(i + delta).coerceIn(0, values.lastIndex)]
}

/** Off, then 100 to 220 in fives. Stepping up from Off starts at 160, a usable first guess. */
private fun stepCeiling(current: Int, delta: Int): Int = when {
    current == 0 && delta > 0 -> 160
    current == 0 -> 0
    current + delta * CEILING_STEP < CEILING_MIN -> 0
    else -> (current + delta * CEILING_STEP).coerceAtMost(CEILING_MAX)
}

@Composable
private fun StepperRow(label: String, value: String, onDown: () -> Unit, onUp: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = NoopType.caption, color = Palette.textTertiary)
            Text(value, style = NoopType.headline, color = Palette.textPrimary)
        }
        NoopButton(text = "−", kind = NoopButtonKind.Secondary, onClick = onDown)
        NoopButton(text = "+", kind = NoopButtonKind.Secondary, onClick = onUp)
    }
}
