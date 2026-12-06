package com.noop.personal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.ScreenScaffold
import com.noop.ui.SettingsToggleRow
import com.noop.ui.UnitPrefs
import com.noop.ui.WeeklyDigestContent
import com.noop.ui.buildWeeklyDigest
import com.noop.ui.effortDisplayFactor

/** My week: the app's own week in review, followed by the fork's blood pressure, supplements, movement and meals. */
@Composable
fun PersonalWeekScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val days by viewModel.recentDays.collectAsState()
    var sections by remember { mutableStateOf<List<WeekSection>?>(null) }
    var notify by remember { mutableStateOf(PersonalWeekNotifier.enabled(context)) }

    LaunchedEffect(Unit) { sections = PersonalWeekNotifier.sections(context, viewModel.repo) }

    ScreenScaffold(title = "My week", subtitle = "Monday to today, against the week before") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            val digest = buildWeeklyDigest(days, effortDisplayFactor = effortDisplayFactor(UnitPrefs.effortScale(context)))
            if (!digest.isEmpty) NoopCard { WeeklyDigestContent(digest = digest, compact = false) }

            val s = sections
            when {
                s == null -> NoopCard { Text("Reading your week…", style = NoopType.subhead, color = Palette.textSecondary) }
                s.isEmpty() -> NoopCard {
                    Text(
                        "Nothing logged this week yet. Blood pressure, supplements, movement and meals appear here as you log them.",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                }
                else -> for (section in s) {
                    NoopCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            PersonalCardLabel(section.title)
                            Text(section.headline, style = NoopType.title1, color = Palette.textPrimary)
                            for (line in section.lines) Text(line, style = NoopType.subhead, color = Palette.textSecondary)
                        }
                    }
                }
            }

            NoopCard {
                SettingsToggleRow(
                    title = "Tell me on Sunday evening",
                    detail = "One notification from 18:00 on Sunday with the week's headline figures.",
                    checked = notify,
                    onCheckedChange = {
                        notify = it
                        PersonalWeekNotifier.setEnabled(context, it)
                    },
                )
            }
        }
    }
}
