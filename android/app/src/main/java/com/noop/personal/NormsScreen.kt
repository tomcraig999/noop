package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ProfileStore
import com.noop.ui.ScreenScaffold
import java.time.LocalDate

private const val NORM_WINDOW_DAYS = 30L

/** How you compare: the wearer's 30-day averages beside published figures, each with its source named. */
@Composable
fun NormsScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val days by viewModel.recentDays.collectAsState()
    val profile = remember { ProfileStore.from(context) }
    val age = profile.age
    val sex = profile.sex

    val cutoff = LocalDate.now().minusDays(NORM_WINDOW_DAYS).toString()
    val recent = days.filter { it.day >= cutoff }
    val rows = listOfNotNull(
        Norms.hrv(Norms.average(recent.mapNotNull { it.avgHrv }), age, sex),
        Norms.restingHr(Norms.average(recent.mapNotNull { it.restingHr?.toDouble() }), sex),
        Norms.sleep(Norms.average(recent.mapNotNull { it.totalSleepMin })),
        Norms.breathing(Norms.average(recent.mapNotNull { it.respRateBpm })),
    )

    ScreenScaffold(title = "How you compare", subtitle = "Your last 30 days beside published figures") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                "Compared as: age $age, ${sex.ifBlank { "sex not set" }}. Change these under Settings if they are wrong.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            for (row in rows) {
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        PersonalCardLabel(row.title)
                        Text(row.yours, style = NoopType.title1, color = Palette.textPrimary)
                        for (line in row.lines) Text(line, style = NoopType.subhead, color = Palette.textSecondary)
                        Text("Source: ${row.source}", style = NoopType.caption, color = Palette.textTertiary)
                    }
                }
            }
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalCardLabel("Reading these")
                    Text(
                        "People who wear a WHOOP are fitter than the population at large, so their averages are a high bar. " +
                            "The US study is closer to ordinary adults.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Text(
                        "This app works out HRV itself from the strap's heartbeats, so your figure may not match what WHOOP's own app would show. " +
                            "In the US study, age, sex, weight and sleep together explained under a tenth of the difference between people, " +
                            "so your own trend says more than any of these.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                    Text(
                        "Recovery, the Sleep score and Effort are not compared: they are this app's own calculations and no outside figure is like for like. " +
                            "Nothing here leaves your phone; the reference figures are stored in the app.",
                        style = NoopType.caption,
                        color = Palette.textTertiary,
                    )
                }
            }
        }
    }
}
