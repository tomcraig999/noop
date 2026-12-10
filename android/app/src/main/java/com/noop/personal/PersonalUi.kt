package com.noop.personal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import android.content.Context
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.noop.ui.rememberReduceMotion
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.noop.ui.NoopType
import com.noop.ui.Palette

/**
 * The number of this fork's own build, shown at the foot of My Day. Upstream's version name does not
 * change between personal builds, so this is the only way to tell on the phone which one is installed.
 * Raise it by one for every build handed over.
 */
const val PERSONAL_BUILD = 20

/** A selectable pill used for small either/or choices (slot, unit, meal, sport, preset). */
@Composable
internal fun PersonalChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (selected) Palette.accentMuted else Palette.surfaceInset, shape)
            .border(1.dp, if (selected) Palette.accent else Palette.hairlineStrong, shape)
            .clickable(onClickLabel = label, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
            color = Palette.textPrimary,
        )
    }
}

@Composable
internal fun personalFieldColors() = OutlinedTextFieldDefaults.colors(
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

/**
 * The small capitals heading every personal card opens with, on Today and on the fork's own screens,
 * so that a card reads the same wherever it appears.
 */
@Composable
internal fun PersonalCardLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = Palette.textSecondary,
) {
    Text(text.uppercase(), style = NoopType.overline, color = color, modifier = modifier, maxLines = 1)
}

/**
 * The fork's look. With calm colours on, colour is kept for things that carry a state: the three
 * scores, the status tones, sleep stages, heart-rate zones and the red of the heart. The per-metric
 * accents upstream uses to decorate tiles, icons and trend lines (cyan, purple, amber) are drawn in
 * neutral tones instead. The three tones differ in lightness, so a chart that tells two of those
 * series apart by colour can still tell them apart.
 *
 * Read by three getters in the upstream palette and nothing else. Off until [init] runs, so unit
 * tests and previews see upstream's own colours.
 */
object PersonalLook {
    private const val PREFS = "personal_ui"
    private const val KEY_CALM = "calm_colours"
    private var appContext: Context? = null

    var calmColours by mutableStateOf(false)
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        calmColours = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CALM, true)
    }

    fun useCalmColours(on: Boolean) {
        calmColours = on
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean(KEY_CALM, on)?.apply()
    }

    /** The neutral stand-ins, brightest first. [t] is how far each sits from primary towards tertiary text. */
    fun neutral(primary: Color, tertiary: Color, t: Float): Color = lerp(primary, tertiary, t.coerceIn(0f, 1f))

    const val TONE_BRIGHT = 0.25f
    const val TONE_MID = 0.6f
    const val TONE_DIM = 0.9f
}

/** How long the fork's small transitions take. */
const val PERSONAL_MOTION_MS = 320

/** A short ease for the fork's own transitions, or an instant change when the system has animations off. */
@Composable
internal fun <T> personalMotion(durationMs: Int = PERSONAL_MOTION_MS): FiniteAnimationSpec<T> =
    if (rememberReduceMotion()) snap() else tween(durationMillis = durationMs, easing = FastOutSlowInEasing)

/** True while a card should draw its content with no surface of its own. Read by NoopCard. */
val LocalPersonalFlatCard = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * Holds upstream's summary card inside the Today score card: a hairline, then the summary drawn flat,
 * so the rings and the verdict read as one card.
 */
@Composable
fun HeroSummary(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        androidx.compose.material3.HorizontalDivider(color = Palette.hairline)
        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 12.dp))
        androidx.compose.runtime.CompositionLocalProvider(LocalPersonalFlatCard provides true) { content() }
    }
}

/** The line under a journal comparison that names the other answers falling on the same days. */
@Composable
fun OverlapNoteLine(text: String) {
    Text(
        text,
        style = NoopType.footnote,
        color = Palette.textSecondary,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}
