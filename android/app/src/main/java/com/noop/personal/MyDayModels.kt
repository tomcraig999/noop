package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject

/*
 * MyDayModels.kt — the pure model behind the personal "My Day" checklist (fork-only, Android-only).
 *
 * A supplement stack is defined once (name, dose, time-of-day slot). Each day the wearer ticks items
 * off; a slot is done when every item in it is ticked. Nothing here touches Android, so the whole file
 * runs in the plain-JVM unit suite.
 *
 * Storage lives OUTSIDE the Room database on purpose (see MyDayStore): upstream changes its schema
 * often, and a fork-only table would turn every upstream migration into a merge conflict. The one
 * thing written to the shared database is a journal row per supplement (see MyDayActions), which uses
 * the existing `journal` table unchanged.
 */

/** A time-of-day slot a supplement is taken in. [key] is the persisted value and must never change. */
enum class DaySlot(val key: String, val label: String, val defaultMinute: Int) {
    MORNING("morning", "Morning", 7 * 60 + 30),
    MIDDAY("midday", "Midday", 13 * 60),
    EVENING("evening", "Evening", 21 * 60);

    companion object {
        fun fromKey(key: String?): DaySlot = entries.firstOrNull { it.key == key } ?: MORNING
    }
}

/** One item in the stack. [id] is the stable key the taken-log stores, so a rename keeps its history. */
data class Supplement(
    val id: String,
    val name: String,
    val dose: String,
    val slot: DaySlot,
) {
    /** The journal question this item is logged under, in the phrasing the journal's own starter
     *  questions use ("Did you take magnesium?"), so the effects engine treats it like any other. */
    val journalQuestion: String get() = "Did you take ${name.trim()}?"
}

data class MyDayConfig(
    val supplements: List<Supplement> = emptyList(),
    val slotMinutes: Map<DaySlot, Int> = emptyMap(),
    val remindersEnabled: Boolean = true,
    /** Slots that also expect a blood pressure reading. Only MORNING and EVENING are meaningful. */
    val bpSlots: Set<DaySlot> = emptySet(),
) {
    /** Minute-of-day the slot's reminder fires at. */
    fun minuteFor(slot: DaySlot): Int = (slotMinutes[slot] ?: slot.defaultMinute).coerceIn(0, 24 * 60 - 1)

    fun inSlot(slot: DaySlot): List<Supplement> = supplements.filter { it.slot == slot }

    fun expectsBp(slot: DaySlot): Boolean = slot in bpSlots && slot != DaySlot.MIDDAY

    /** Slots with something to do (a supplement or a blood pressure reading), in day order. Empty
     *  slots are not shown or reminded. */
    val activeSlots: List<DaySlot> get() = DaySlot.entries.filter { inSlot(it).isNotEmpty() || expectsBp(it) }
}

enum class SlotStatus { DONE, DUE, NEXT, LATER }

/** One slot as the screen draws it. */
data class SlotView(
    val slot: DaySlot,
    val minute: Int,
    val items: List<Supplement>,
    val takenIds: Set<String>,
    val status: SlotStatus,
    /** Whether this slot expects a blood pressure reading, and whether today's is logged. */
    val bpRequired: Boolean = false,
    val bpLogged: Boolean = false,
) {
    val done: Boolean get() = status == SlotStatus.DONE
    val remaining: List<Supplement> get() = items.filterNot { it.id in takenIds }
}

object MyDayLogic {

    /**
     * The day's slots with a status each. DONE = every item ticked and, where the slot expects one,
     * a blood pressure reading logged ([bpLogged] names the slots that have one today). DUE = not done
     * and its time has passed. Of the slots still ahead, the earliest is NEXT and the rest are LATER.
     */
    fun slots(
        config: MyDayConfig,
        taken: Set<String>,
        nowMinute: Int,
        bpLogged: Set<DaySlot> = emptySet(),
    ): List<SlotView> {
        var nextAssigned = false
        return config.activeSlots.map { slot ->
            val items = config.inSlot(slot)
            val minute = config.minuteFor(slot)
            val bpRequired = config.expectsBp(slot)
            val bpDone = slot in bpLogged
            val done = items.all { it.id in taken } && (!bpRequired || bpDone)
            val status = when {
                done -> SlotStatus.DONE
                minute <= nowMinute -> SlotStatus.DUE
                !nextAssigned -> { nextAssigned = true; SlotStatus.NEXT }
                else -> SlotStatus.LATER
            }
            SlotView(slot, minute, items, taken.intersect(items.map { it.id }.toSet()), status, bpRequired, bpDone)
        }
    }

    /** (done slots, total slots) for the progress line. */
    fun progress(views: List<SlotView>): Pair<Int, Int> = views.count { it.done } to views.size

    /**
     * Share of supplement doses taken over [days] (day keys "yyyy-MM-dd"), as a whole percent, judged
     * against the CURRENT stack. null when there is no stack or no days. A day with no log entry counts
     * as nothing taken, which is what a missed day is.
     */
    fun adherencePercent(config: MyDayConfig, log: Map<String, Map<String, Long>>, days: List<String>): Int? {
        val ids = config.supplements.map { it.id }.toSet()
        if (ids.isEmpty() || days.isEmpty()) return null
        val taken = days.sumOf { day -> log[day]?.keys?.count { it in ids } ?: 0 }
        return Math.round(100.0 * taken / (ids.size * days.size)).toInt()
    }

    /** "07:30" or "7:30 AM". */
    fun formatMinute(minute: Int, use24Hour: Boolean): String {
        val m = ((minute % (24 * 60)) + 24 * 60) % (24 * 60)
        val h = m / 60
        val mm = m % 60
        if (use24Hour) return "%02d:%02d".format(h, mm)
        val h12 = when (val r = h % 12) { 0 -> 12; else -> r }
        return "%d:%02d %s".format(h12, mm, if (h < 12) "AM" else "PM")
    }

    /** Step a slot time by [delta] minutes, wrapping round midnight. */
    fun stepMinute(minute: Int, delta: Int): Int = (((minute + delta) % (24 * 60)) + 24 * 60) % (24 * 60)

    /** A stable id for a new supplement: a slug of its name, suffixed when the slug is already used. */
    /** The stack with [item] in it: in place of the item that has its id, or added at the end. A changed item keeps its place and its id. */
    fun withSupplement(stack: List<Supplement>, item: Supplement): List<Supplement> =
        if (stack.any { it.id == item.id }) stack.map { if (it.id == item.id) item else it } else stack + item

    fun newId(existing: Set<String>, name: String): String {
        val slug = name.trim().lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("")
            .trim('-').replace(Regex("-+"), "-").ifEmpty { "item" }
        if (slug !in existing) return slug
        var n = 2
        while ("$slug-$n" in existing) n++
        return "$slug-$n"
    }
}

/** JSON encode/decode for the config and the taken-log. Tolerant: a corrupt blob decodes as empty. */
object MyDayCodec {

    /** How many days of taken-log are kept. Older days are dropped on save. */
    const val LOG_RETENTION_DAYS = 400

    fun encodeConfig(config: MyDayConfig): String {
        val items = JSONArray()
        for (s in config.supplements) {
            items.put(
                JSONObject().put("id", s.id).put("name", s.name).put("dose", s.dose).put("slot", s.slot.key),
            )
        }
        val minutes = JSONObject()
        for ((slot, minute) in config.slotMinutes) minutes.put(slot.key, minute)
        return JSONObject()
            .put("supplements", items)
            .put("slotMinutes", minutes)
            .put("remindersEnabled", config.remindersEnabled)
            .put("bpSlots", JSONArray(config.bpSlots.map { it.key }.sorted()))
            .toString()
    }

    fun decodeConfig(raw: String?): MyDayConfig {
        if (raw.isNullOrBlank()) return MyDayConfig()
        return try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("supplements") ?: JSONArray()
            val items = ArrayList<Supplement>()
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val name = row.optString("name")
                if (id.isBlank() || name.isBlank()) continue
                items.add(Supplement(id, name, row.optString("dose"), DaySlot.fromKey(row.optString("slot"))))
            }
            val minutes = HashMap<DaySlot, Int>()
            val m = o.optJSONObject("slotMinutes")
            if (m != null) {
                for (slot in DaySlot.entries) if (m.has(slot.key)) minutes[slot] = m.optInt(slot.key, slot.defaultMinute)
            }
            val bp = HashSet<DaySlot>()
            val bpArr = o.optJSONArray("bpSlots")
            if (bpArr != null) {
                for (i in 0 until bpArr.length()) {
                    DaySlot.entries.firstOrNull { it.key == bpArr.optString(i) }?.let { bp.add(it) }
                }
            }
            MyDayConfig(items, minutes, o.optBoolean("remindersEnabled", true), bp)
        } catch (_: Exception) {
            MyDayConfig()
        }
    }

    /** day key -> (supplement id -> epoch millis it was ticked). */
    fun encodeLog(log: Map<String, Map<String, Long>>): String {
        val o = JSONObject()
        for (day in log.keys.sorted().takeLast(LOG_RETENTION_DAYS)) {
            val entries = log[day].orEmpty()
            if (entries.isEmpty()) continue
            val d = JSONObject()
            for ((id, at) in entries) d.put(id, at)
            o.put(day, d)
        }
        return o.toString()
    }

    fun decodeLog(raw: String?): Map<String, Map<String, Long>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val o = JSONObject(raw)
            val out = HashMap<String, Map<String, Long>>()
            for (day in o.keys()) {
                val d = o.optJSONObject(day) ?: continue
                val entries = HashMap<String, Long>()
                for (id in d.keys()) entries[id] = d.optLong(id, 0L)
                if (entries.isNotEmpty()) out[day] = entries
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
