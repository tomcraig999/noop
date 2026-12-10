package com.noop.personal

import android.content.Context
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.analytics.AnalyticsEngine
import com.noop.data.SleepSession
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Nights the wearer has said are right as recorded, so the question is not asked of them again. */
private object SleepStartAnswers {
    private const val PREFS = "personal_ui"
    private const val KEY = "sleepStartLeftAlone"

    fun leftAlone(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()

    fun leaveAlone(context: Context, key: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY, (leftAlone(context) + key).toList().takeLast(200).toSet()).apply()
    }
}

/**
 * Shown under the night's hero when that night is recorded as starting well before the wearer's usual
 * bedtime. It asks; it changes nothing until tapped. [onTrim] is the Sleep screen's own time edit, so a
 * trim here is exactly what the pencil editor would do with the same times.
 */
@Composable
fun SleepStartCard(
    session: SleepSession?,
    onsetTs: Long?,
    wakeTs: Long?,
    group: List<SleepSession>,
    allSleeps: List<SleepSession>,
    onTrim: (SleepSession, Long, Long) -> Unit,
) {
    session ?: return
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val start = onsetTs ?: session.effectiveStartTs
    val end = wakeTs ?: session.endTs
    val key = SleepStartCheck.key(session.deviceId, session.startTs)
    var answered by remember(key) { mutableStateOf(key in SleepStartAnswers.leftAlone(context)) }
    if (answered) return

    val early = remember(key, start, end, allSleeps.size) {
        val others = allSleeps
            .filterNot { it.deviceId == session.deviceId && it.startTs == session.startTs }
            .sortedByDescending { it.endTs }
            .take(60)
            .map { it.effectiveStartTs to it.endTs }
        val stages = group.ifEmpty { listOf(session) }.flatMap { AnalyticsEngine.decodeStages(it.stagesJSON) }
        SleepStartCheck.check(start, end, stages, SleepStartCheck.usualBedtimeMinute(others, zone), zone)
    } ?: return

    val clock = remember { DateTimeFormatter.ofPattern("HH:mm") }
    fun at(ts: Long): String = Instant.ofEpochSecond(ts).atZone(zone).format(clock)
    val usual = "%02d:%02d".format(early.usualMinute / 60, early.usualMinute % 60)

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Check this night's start")
            Text("Recorded from ${at(early.recordedStart)}", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "You usually fall asleep around $usual. If you were resting before bed, the time before " +
                    "${at(early.suggestedStart)} is counted as sleep and lifts this night's hours and Recovery. " +
                    (if (early.fromStages) "${at(early.suggestedStart)} is where the last spell awake before your usual bedtime ended."
                    else "${at(early.suggestedStart)} is your usual bedtime; this night's stages show no clear point."),
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NoopButton(text = "Start at ${at(early.suggestedStart)}", modifier = Modifier.weight(1f)) {
                    onTrim(session, early.suggestedStart, end)
                    SleepStartAnswers.leaveAlone(context, key)
                    answered = true
                }
                NoopButton(text = "It's right", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    SleepStartAnswers.leaveAlone(context, key)
                    answered = true
                }
            }
            Text("For any other time, use the pencil on the night above.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}
