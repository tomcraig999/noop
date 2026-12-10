package com.noop.personal

import android.content.Context
import com.noop.data.JournalEntry
import com.noop.data.WhoopRepository
import com.noop.ui.JOURNAL_DEVICE_ID
import com.noop.ui.loadJournalCatalogItems
import com.noop.ui.removeJournalItem
import com.noop.ui.saveJournalCatalogItems
import java.time.LocalDate
import java.time.ZoneId

/**
 * Journal questions the fork can answer from what is already logged, so they are not asked twice.
 *
 * - "Did you take magnesium?" is the journal's long-standing question; the checklist's own question
 *   for the same pill is "Did you take Magnesium glycinate?". The tick now answers both, so the long
 *   history under the first name carries on, and the hand-asked copy is taken off the form.
 * - "Did you eat close to bedtime?" is answered from the meal log and the night's start when both are
 *   known, and only when nothing is written for that day yet: an answer given by hand is never
 *   replaced. With no last meal logged the question is left for the wearer, because the nights that
 *   matter here (a late restaurant meal) are the ones most likely to go unlogged.
 * - "Did you have caffeine late in the day?" was yes once in 124 days. It is taken off the form; the
 *   answers already given stay, and the journal's own editor can put it back.
 */
object PersonalJournalAuto {
    const val MAGNESIUM_QUESTION = "Did you take magnesium?"
    const val LATE_EATING_QUESTION = "Did you eat close to bedtime?"
    const val LATE_CAFFEINE_QUESTION = "Did you have caffeine late in the day?"
    /** Eating within this long of falling asleep is "close to bedtime": the same line the Meals screen draws. */
    const val CLOSE_MINUTES = MealInsights.DEFAULT_GAP_MINUTES

    private const val PREFS = "personal_journal"
    private const val KEY_TIDIED = "catalogTidied20"
    private const val KEY_LATE_EATING_DAYS = "lateEatingDays"
    private const val KEY_MAGNESIUM_FROM = "magnesiumFrom"
    private const val KEEP_DAYS = 400L

    fun isMagnesium(s: Supplement): Boolean = s.name.contains("magnesium", ignoreCase = true)

    /**
     * The extra row that keeps the old magnesium question answered from the checklist, or null when
     * the stack holds no magnesium or a supplement already uses that very question.
     */
    fun magnesiumAlias(config: MyDayConfig, taken: Set<String>, journalDay: String): JournalEntry? {
        val items = config.supplements.filter { isMagnesium(it) }
        if (items.isEmpty() || items.any { it.journalQuestion.equals(MAGNESIUM_QUESTION, ignoreCase = true) }) return null
        return JournalEntry(JOURNAL_DEVICE_ID, journalDay, MAGNESIUM_QUESTION, items.any { it.id in taken })
    }

    /** Whether the last meal was close to bedtime; null when either time is unknown or they do not belong together. */
    fun ateCloseToBedtime(lastMealAt: Long?, sleepStart: Long?): Boolean? {
        if (lastMealAt == null || sleepStart == null) return null
        val gap = (sleepStart - lastMealAt) / 60L
        if (gap < 0 || gap > 12 * 60) return null
        return gap < CLOSE_MINUTES
    }

    /** The questions the fork may answer, for the "has the journal been filled in by hand" check. */
    fun questions(config: MyDayConfig): Set<String> =
        setOf(LATE_EATING_QUESTION) + (if (config.supplements.any { isMagnesium(it) }) setOf(MAGNESIUM_QUESTION) else emptySet())

    /** "journal day|question" for every late-eating answer the app wrote. */
    fun lateEatingAnswers(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_LATE_EATING_DAYS, emptySet()).orEmpty().map { "$it|$LATE_EATING_QUESTION" }.toSet()

    /** The first journal day the checklist answered the old magnesium question, or null if it never has. */
    fun magnesiumFrom(context: Context): String? = prefs(context).getString(KEY_MAGNESIUM_FROM, null)

    /**
     * Everything above in one call, safe to repeat: the one-time form tidy, the day the checklist took
     * over the magnesium question, and yesterday's late-eating answer. Run by the half-hourly worker and
     * when the journal opens, so the app's answer is in place before the form is read.
     */
    suspend fun sync(context: Context, repo: WhoopRepository, today: LocalDate = LocalDate.now()) {
        runCatching { tidyCatalogOnce(context) }
        runCatching {
            val p = prefs(context)
            if (p.getString(KEY_MAGNESIUM_FROM, null) == null && MyDayStore.get(context).config().supplements.any { isMagnesium(it) }) {
                p.edit().putString(KEY_MAGNESIUM_FROM, today.toString()).apply()
            }
        }
        runCatching { syncLateEating(context, repo, today) }
    }

    /**
     * Answers yesterday's "ate close to bedtime" under today, from yesterday's last logged meal and the
     * start of the night that ended today. Writes only when the day has no answer to that question.
     */
    suspend fun syncLateEating(context: Context, repo: WhoopRepository, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val key = today.toString()
        val existing = runCatching { repo.journal(JOURNAL_DEVICE_ID, key, key) }.getOrNull() ?: return
        if (existing.any { it.question == LATE_EATING_QUESTION }) return
        val meal = MealInsights.lastMeal(MovementStore.get(context).meals(), today.minusDays(1).toString(), zone) ?: return
        val deviceId = (context.applicationContext as? com.noop.NoopApplication)?.activeDeviceId ?: return
        val start = PersonalData.sleepTimes(repo, deviceId, zone).firstOrNull { it.first == key }?.second ?: return
        val close = ateCloseToBedtime(meal.at, start) ?: return
        repo.upsertJournal(listOf(JournalEntry(JOURNAL_DEVICE_ID, key, LATE_EATING_QUESTION, close)))
        val p = prefs(context)
        val cutoff = today.minusDays(KEEP_DAYS).toString()
        val days = p.getStringSet(KEY_LATE_EATING_DAYS, emptySet()).orEmpty().filter { it >= cutoff }.toSet() + key
        p.edit().putStringSet(KEY_LATE_EATING_DAYS, days).apply()
    }

    /**
     * One-time: takes the duplicated magnesium question (only when the stack holds magnesium) and the
     * late-caffeine question off the journal form. Hidden, not deleted: every answer already given stays.
     */
    fun tidyCatalogOnce(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_TIDIED, false)) return
        var items = loadJournalCatalogItems(context)
        items = removeJournalItem(items, LATE_CAFFEINE_QUESTION)
        if (MyDayStore.get(context).config().supplements.any { isMagnesium(it) }) items = removeJournalItem(items, MAGNESIUM_QUESTION)
        saveJournalCatalogItems(context, items)
        p.edit().putBoolean(KEY_TIDIED, true).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
