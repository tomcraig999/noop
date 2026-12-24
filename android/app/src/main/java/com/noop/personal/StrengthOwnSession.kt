package com.noop.personal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlin.math.roundToInt

/** The way in from the strength screen: a short card that says what is already laid out, if anything. */
@Composable
internal fun OwnSessionCard(store: StrengthStore, library: List<Exercise>, onOpen: () -> Unit) {
    val saved = remember { store.customPicks }
    val names = remember(saved) {
        val byId = library.associateBy { it.id }
        saved.mapNotNull { byId[it.exerciseId]?.name }
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Pick my own exercises", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                if (names.isEmpty()) "Choose the exercises yourself and set the sets and repetitions for each."
                else "Last time: ${names.joinToString(", ")}.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            NoopButton(if (names.isEmpty()) "Choose exercises" else "Open my list", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onOpen)
        }
    }
}

/**
 * The list the user builds: exercises in the order they will be done, each with its own sets and
 * repetitions, and a picker underneath to add more. Every change is saved, so the list is still
 * there after the session and the next time the screen is opened.
 */
@Composable
internal fun OwnSessionBuilder(
    viewModel: AppViewModel,
    store: StrengthStore,
    library: List<Exercise>,
    onReview: (SessionPlan) -> Unit,
    onBack: () -> Unit,
) {
    val today by viewModel.today.collectAsState()
    val byId = remember(library) { library.associateBy { it.id } }
    var picks by remember { mutableStateOf(store.customPicks.filter { it.exerciseId in byId }) }
    var place by remember { mutableStateOf(store.place) }
    var query by remember { mutableStateOf("") }
    var area by remember { mutableStateOf<BodyArea?>(null) }
    var myKitOnly by remember { mutableStateOf(true) }
    var showAll by remember { mutableStateOf(false) }

    fun update(next: List<CustomPick>) {
        picks = next
        store.customPicks = next
    }

    val kit = if (place == Place.GYM) Kit.GYM else store.homeKit + Kit.NONE
    val plan = CustomSession.plan(picks, library, place, kit, Effort.from(today?.recovery))

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("My session", style = NoopType.headline, color = Palette.textPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (p in Place.entries) PersonalChip(p.label, p == place, Modifier.weight(1f)) { place = p; store.place = p }
            }
            if (picks.isEmpty()) {
                Text("Nothing chosen yet. Add exercises from the list below.", style = NoopType.subhead, color = Palette.textSecondary)
            } else {
                Text(
                    "${plan.items.size} exercise${if (plan.items.size == 1) "" else "s"}, ${plan.sets} sets, about ${(plan.seconds / 60.0).roundToInt()} minutes with the warm-up and rests.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            picks.forEachIndexed { index, pick ->
                val exercise = byId[pick.exerciseId] ?: return@forEachIndexed
                HorizontalDivider(color = Palette.hairlineStrong)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${index + 1}. ${exercise.name}", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                        Text(
                            exercise.muscles.joinToString(", ") + if (exercise.availableWith(kit)) "" else " · needs ${exercise.needs.filter { it !in kit }.joinToString(", ") { it.label.lowercase() }}",
                            style = NoopType.caption,
                            color = Palette.textSecondary,
                        )
                    }
                    if (index > 0) PersonalChip("↑", false, Modifier.widthIn(min = 44.dp)) { update(CustomSession.move(picks, pick.exerciseId, -1)) }
                    if (index < picks.lastIndex) PersonalChip("↓", false, Modifier.widthIn(min = 44.dp)) { update(CustomSession.move(picks, pick.exerciseId, 1)) }
                    PersonalChip("✕", false, Modifier.widthIn(min = 44.dp)) { update(CustomSession.remove(picks, pick.exerciseId)) }
                }
                Count("Sets", "${pick.sets}", { update(CustomSession.replace(picks, CustomSession.withSets(pick, pick.sets - 1))) }) {
                    update(CustomSession.replace(picks, CustomSession.withSets(pick, pick.sets + 1)))
                }
                if (exercise.timed) {
                    Count("Seconds held", "${pick.holdSeconds}", { update(CustomSession.replace(picks, CustomSession.withHold(pick, pick.holdSeconds - CustomSession.HOLD_STEP))) }) {
                        update(CustomSession.replace(picks, CustomSession.withHold(pick, pick.holdSeconds + CustomSession.HOLD_STEP)))
                    }
                } else {
                    Count(if (exercise.oneSided) "Reps each side" else "Reps", "${pick.reps}", { update(CustomSession.replace(picks, CustomSession.withReps(pick, pick.reps - 1))) }) {
                        update(CustomSession.replace(picks, CustomSession.withReps(pick, pick.reps + 1)))
                    }
                }
            }
            HorizontalDivider(color = Palette.hairlineStrong)
            NoopButton("Review and start", fullWidth = true, enabled = plan.items.isNotEmpty()) { onReview(plan) }
            if (picks.isNotEmpty()) NoopButton("Clear the list", kind = NoopButtonKind.Tertiary, fullWidth = true) { update(emptyList()) }
            NoopButton("Back", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onBack)
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Add exercises", style = NoopType.headline, color = Palette.textPrimary)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; showAll = false },
                label = { Text("Search by name or muscle") },
                singleLine = true,
                colors = personalFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            val areas: List<BodyArea?> = listOf(null) + BodyArea.entries
            for (row in areas.chunked(4)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    for (a in row) PersonalChip(a?.label ?: "All", a == area, Modifier.weight(1f)) { area = a; showAll = false }
                    // Keeps the chips of a short last row the same width as those above.
                    repeat(4 - row.size) { Column(Modifier.weight(1f)) {} }
                }
            }
            if (place == Place.HOME) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PersonalChip("My home kit", myKitOnly, Modifier.weight(1f)) { myKitOnly = true; showAll = false }
                    PersonalChip("Everything", !myKitOnly, Modifier.weight(1f)) { myKitOnly = false; showAll = false }
                }
            }
            val found = CustomSession.search(library, query, area, if (place == Place.HOME && myKitOnly) kit else null)
            val shown = if (showAll) found else found.take(SHOWN_AT_FIRST)
            if (found.isEmpty()) Text("No exercise matches.", style = NoopType.subhead, color = Palette.textSecondary)
            var heading: Slot? = null
            for (exercise in shown) {
                if (exercise.slot != heading) {
                    heading = exercise.slot
                    Text(exercise.slot.label, style = NoopType.caption, color = Palette.textTertiary, modifier = Modifier.padding(top = 4.dp))
                }
                val chosen = picks.any { it.exerciseId == exercise.id }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = if (chosen) "Remove ${exercise.name}" else "Add ${exercise.name}") {
                            update(if (chosen) CustomSession.remove(picks, exercise.id) else CustomSession.add(picks, exercise))
                        }
                        .padding(vertical = 6.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(exercise.name, style = NoopType.subhead, color = Palette.textPrimary)
                        Text(
                            exercise.muscles.joinToString(", ") + " · " + exercise.needs.joinToString(", ") { it.label.lowercase() },
                            style = NoopType.caption,
                            color = Palette.textSecondary,
                        )
                    }
                    Text(
                        if (chosen) "Added ✓" else "Add",
                        style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (chosen) Palette.textTertiary else Palette.accent,
                    )
                }
            }
            if (found.size > shown.size) {
                NoopButton("Show all ${found.size}", kind = NoopButtonKind.Tertiary, fullWidth = true) { showAll = true }
            }
            if (picks.size >= CustomSession.MAX_EXERCISES) {
                Text("That is the most one session holds (${CustomSession.MAX_EXERCISES}).", style = NoopType.caption, color = Palette.textTertiary)
            }
        }
    }
}

@Composable
private fun Count(label: String, value: String, onLess: () -> Unit, onMore: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(label, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
        PersonalChip("−", false, Modifier.widthIn(min = 52.dp), onLess)
        Text(value, style = NoopType.headline.copy(textAlign = TextAlign.Center), color = Palette.textPrimary, modifier = Modifier.widthIn(min = 56.dp))
        PersonalChip("+", false, Modifier.widthIn(min = 52.dp), onMore)
    }
}

private const val SHOWN_AT_FIRST = 30
