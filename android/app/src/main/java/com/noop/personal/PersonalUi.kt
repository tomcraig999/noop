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
import androidx.compose.runtime.Composable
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
const val PERSONAL_BUILD = 9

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
