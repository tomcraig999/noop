package com.noop.personal

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.noop.ui.AppViewModel
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.TodaySection
import com.noop.ui.rememberReduceMotion

/**
 * How this fork arranges Today. The scores and the plain-English summary lead, the personal cards
 * follow, and every other upstream section sits behind one "Everything else" row that stays shut
 * until it is opened. The choice is remembered in the fork's own preferences file, outside the backup.
 */
object PersonalTodayLayout {
    private const val PREFS = "personal_ui"
    private const val KEY_EXPANDED = "today_everything_else_open"

    /** The sections that stay above the personal cards. Start-session rides with them so that the
     *  default order is untouched; it renders nothing unless its beta switch is on. */
    private val primary = setOf(TodaySection.HERO, TodaySection.LIVE_SESSION, TodaySection.SYNTHESIS)

    private var appContext: Context? = null

    /** Whether the folded sections are showing. Compose state, so Today redraws when it flips. */
    var expanded by mutableStateOf(false)
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        expanded = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_EXPANDED, false)
    }

    fun toggle() {
        expanded = !expanded
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean(KEY_EXPANDED, expanded)?.apply()
    }

    fun isPrimary(section: TodaySection): Boolean = section in primary

    /**
     * The order to draw [sections] in. On today the leading sections are pulled to the front, each group
     * keeping the wearer's own order; a past day is returned exactly as given.
     */
    fun arrange(sections: List<TodaySection>, today: Boolean): List<TodaySection> =
        if (!today) sections else sections.filter { isPrimary(it) } + sections.filterNot { isPrimary(it) }
}

/** The personal cards and the fold row, as two list items. Called from the upstream Today list. */
fun personalTodayItems(scope: LazyListScope, viewModel: AppViewModel) {
    scope.item(key = "personal_today_cards") { PersonalTodayCards(viewModel) }
    scope.item(key = "personal_today_week") { LinkRow("My week", "Report and experiments ›") { PersonalNav.open(PersonalNav.ROUTE_WEEK) } }
    scope.item(key = "personal_today_fold") { EverythingElseRow() }
}

@Composable
private fun EverythingElseRow() {
    val open = PersonalTodayLayout.expanded
    NoopCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clickable(onClickLabel = if (open) "Hide everything else" else "Show everything else") {
                    PersonalTodayLayout.toggle()
                },
        ) {
            Text("Everything else", style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1f))
            Text(
                if (open) "Hide" else "Key metrics, workouts, heart rate ›",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }
}

/**
 * A small trend line with a dot on the latest value. Draws nothing with fewer than two values. The
 * line carries no colour meaning: it shows direction only.
 */
@Composable
internal fun Sparkline(
    values: List<Double>,
    description: String,
    modifier: Modifier = Modifier,
    width: Dp = 96.dp,
    height: Dp = 36.dp,
    color: Color = Palette.textSecondary,
) {
    // Drawn in from left to right the first time it appears; the dot lands once the line has arrived.
    val reduceMotion = rememberReduceMotion()
    val reveal = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduceMotion) reveal.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing))
    }
    Canvas(modifier = modifier.size(width, height).clearAndSetSemantics { contentDescription = description }) {
        val points = SparklineMath.points(values, size.width, size.height, inset = 4.dp.toPx())
        if (points.size < 2) return@Canvas
        val path = Path().apply {
            moveTo(points.first().first, points.first().second)
            points.drop(1).forEach { lineTo(it.first, it.second) }
        }
        clipRect(right = size.width * reveal.value) {
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (reveal.value >= 0.98f) {
            drawCircle(color, radius = 3.dp.toPx(), center = Offset(points.last().first, points.last().second))
        }
    }
}

/** Where the points of a trend line fall, split out so it can be tested without a canvas. */
object SparklineMath {
    /** Evenly spaced x, y scaled between the series' own low and high; a flat series sits mid-height. */
    fun points(values: List<Double>, width: Float, height: Float, inset: Float): List<Pair<Float, Float>> {
        if (values.size < 2) return emptyList()
        val low = values.min()
        val high = values.max()
        val span = high - low
        val usableW = width - inset * 2
        val usableH = height - inset * 2
        return values.mapIndexed { i, v ->
            val x = inset + usableW * i / (values.size - 1)
            val t = if (span <= 0.0) 0.5 else (v - low) / span
            x to (inset + usableH * (1f - t.toFloat()))
        }
    }
}

/** Horizontal breathing room between a figure and what sits beside it. */
@Composable
internal fun Gap(width: Dp) = Spacer(Modifier.width(width))

/** A one-line card that opens another screen. */
@Composable
private fun LinkRow(title: String, trailing: String, onClick: () -> Unit) {
    NoopCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClickLabel = "Open $title", onClick = onClick),
        ) {
            Text(title, style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1f))
            Text(trailing, style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}
