package com.noop.personal

import kotlin.math.ln
import kotlin.math.pow

/** A day's load beside the wearer's usual. [ratio] is null until there are enough earlier days. */
data class LoadView(val today: Double, val usual: Double?, val ratio: Double?, val recent: List<Double>)

/**
 * Load: the same heart-rate work Effort is built from, before Effort's logarithm is applied.
 *
 * Effort is `100 x ln(load + 1) / ln(D)`. The logarithm makes the first active minutes count for most
 * of the score, so on this wearer's days a rest day and a hard run land within ten points of each
 * other. Load undoes exactly that step and nothing else: twice the work is twice the Load. It is read
 * from the stored Effort, so the two can never be worked out from different heart-rate data.
 *
 * [denominator] is the D that belongs to the scoring method in use (StrainScorer.logMapDenominator).
 * A day whose Effort was imported from WHOOP's own Day Strain was never a load on this scale, so its
 * Load is only a rough equivalent; the comparison below uses the most recent days, which the app
 * scored itself.
 */
object LoadMath {
    const val USUAL_DAYS = 28
    const val MIN_USUAL_DAYS = 7

    fun fromEffort(effort: Double, denominator: Double): Double {
        if (effort <= 0.0 || !(denominator > 1.0)) return 0.0
        return (denominator.pow(effort / 100.0) - 1.0).coerceAtLeast(0.0)
    }

    /** The inverse, used by the tests to show the two agree. */
    fun toEffort(load: Double, denominator: Double): Double =
        if (load <= 0.0 || !(denominator > 1.0)) 0.0 else 100.0 * ln(load + 1.0) / ln(denominator)

    /**
     * [todayKey]'s load against the middle of the [USUAL_DAYS] scored days before it. [efforts] is day
     * key -> stored Effort. null when today has no Effort yet.
     */
    fun view(efforts: List<Pair<String, Double?>>, todayKey: String, denominator: Double): LoadView? {
        val known = efforts.mapNotNull { (day, e) -> e?.let { day to fromEffort(it, denominator) } }.sortedBy { it.first }
        val today = known.lastOrNull { it.first == todayKey } ?: return null
        val earlier = known.filter { it.first < todayKey }.takeLast(USUAL_DAYS).map { it.second }
        val usual = if (earlier.size >= MIN_USUAL_DAYS) MealInsights.median(earlier) else null
        val ratio = usual?.takeIf { it > 0.0 }?.let { today.second / it }
        return LoadView(today.second, usual, ratio, (earlier.takeLast(13) + today.second))
    }

    /** "1.6x your usual day" / "About your usual day" / "A fifth of your usual day". */
    fun headline(view: LoadView): String {
        val r = view.ratio ?: return "${Math.round(view.today)}"
        return when {
            r >= 0.9 && r <= 1.1 -> "About your usual day"
            r < 0.1 -> "Almost nothing so far"
            else -> String.format(java.util.Locale.US, "%.1f× your usual day", r)
        }
    }

    fun detail(view: LoadView): String {
        val usual = view.usual
            ?: return "Load ${Math.round(view.today)} so far. A usual day appears after $MIN_USUAL_DAYS scored days."
        return "Load ${Math.round(view.today)} so far today. Your usual full day is ${Math.round(usual)}."
    }
}
