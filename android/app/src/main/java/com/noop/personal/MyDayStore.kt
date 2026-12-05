package com.noop.personal

import android.content.Context
import android.content.SharedPreferences
import com.noop.data.JournalEntry
import com.noop.data.WhoopRepository
import com.noop.ui.JOURNAL_DEVICE_ID
import java.time.LocalDate

/**
 * Persistence for My Day: the stack definition and the per-day taken-log, in their own
 * SharedPreferences file. Deliberately not in Room (see MyDayModels) and deliberately not in the
 * `.noopbak` settings whitelist, which is a byte-identical contract with the Swift apps.
 *
 * Consequence worth knowing: the stack and the tick times are NOT in the app's backup file. The
 * journal rows written by [MyDayActions] are, because they live in the shared database.
 */
class MyDayStore(private val prefs: SharedPreferences) {

    fun config(): MyDayConfig = MyDayCodec.decodeConfig(prefs.getString(KEY_CONFIG, null))

    fun saveConfig(config: MyDayConfig) {
        prefs.edit().putString(KEY_CONFIG, MyDayCodec.encodeConfig(config)).apply()
    }

    fun log(): Map<String, Map<String, Long>> = MyDayCodec.decodeLog(prefs.getString(KEY_LOG, null))

    /** Ids ticked on [day] ("yyyy-MM-dd"). */
    fun takenOn(day: String): Set<String> = log()[day]?.keys.orEmpty()

    /** Tick or untick [ids] on [day]. A tick keeps its first timestamp if the id is already ticked. */
    fun setTaken(day: String, ids: Collection<String>, taken: Boolean, nowMs: Long) {
        val all = HashMap(log())
        val entries = HashMap(all[day].orEmpty())
        for (id in ids) {
            if (taken) { if (id !in entries) entries[id] = nowMs } else entries.remove(id)
        }
        if (entries.isEmpty()) all.remove(day) else all[day] = entries
        // commit(), not apply(): a notification action finishes its broadcast right after this, and
        // the process may be torn down before an async write lands.
        prefs.edit().putString(KEY_LOG, MyDayCodec.encodeLog(all)).commit()
    }

    companion object {
        private const val FILE = "personal_my_day"
        private const val KEY_CONFIG = "config"
        private const val KEY_LOG = "log"

        fun get(context: Context): MyDayStore =
            MyDayStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}

/** The write paths shared by the screen and the reminder notification's "Mark taken" action. */
object MyDayActions {

    /** Tick or untick [ids] for today, then mirror the day's state into the journal. */
    suspend fun setTaken(
        store: MyDayStore,
        repo: WhoopRepository,
        ids: Collection<String>,
        taken: Boolean,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis(),
    ) {
        store.setTaken(today.toString(), ids, taken, nowMs)
        syncJournal(store, repo, today)
    }

    /**
     * Write one journal row per supplement for the day these doses count toward.
     *
     * The journal's convention (see `journalDayKey`) keys a behaviour to the day whose morning
     * recovery it can affect, so something done today is filed under TOMORROW. Following it means the
     * existing effects engine compares each supplement against the following morning's scores with no
     * change to the engine.
     *
     * Every supplement gets a row, ticked or not: the engine splits days into with/without, and a
     * missing row would read as "unknown" instead of "not taken". Rows are only written once something
     * has been ticked or unticked today, so a day the checklist was never touched stays unknown.
     */
    suspend fun syncJournal(store: MyDayStore, repo: WhoopRepository, today: LocalDate = LocalDate.now()) {
        val config = store.config()
        if (config.supplements.isEmpty()) return
        val taken = store.takenOn(today.toString())
        val key = today.plusDays(1).toString()
        repo.upsertJournal(journalRows(config, taken, key))
    }

    /** Pure row builder, split out so the mapping is unit-testable without a database. */
    fun journalRows(config: MyDayConfig, taken: Set<String>, journalDay: String): List<JournalEntry> =
        // Two items can share a name (the same supplement morning and evening) and so share a
        // question, which is the journal's primary key. Fold them: taken if any dose was.
        config.supplements
            .groupBy { it.journalQuestion }
            .map { (question, items) ->
                JournalEntry(JOURNAL_DEVICE_ID, journalDay, question, items.any { it.id in taken })
            }
}
