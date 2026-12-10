package com.noop.personal

/** One answer that falls on mostly the same nights as another. */
data class OverlapNote(val other: String, val shared: Int, val of: Int)

/**
 * Journal answers that travel together. On this wearer's history seven of the eight nights with
 * alcohol were also nights sharing the bed, and five were also late-eating nights: each answer alone
 * shows the same drop in HRV, and no comparison of one answer can say which of them caused it.
 * Showing that beside the comparison is the honest half of the result.
 *
 * An answer that is yes nearly every day overlaps with everything and explains nothing, so [other]
 * must itself be uncommon: its own yes-rate has to be under [MAX_BASE_RATE].
 */
object JournalOverlap {
    const val MIN_YES_DAYS = 4
    const val MIN_SHARE = 0.6
    const val MAX_BASE_RATE = 0.35
    const val MAX_OWN_RATE = 0.6
    const val MAX_NOTES = 2

    /**
     * For each question with at least [MIN_YES_DAYS] yes days, the other questions whose yes days cover
     * at least [MIN_SHARE] of them. [yes] and [no] are question -> day keys.
     */
    fun notes(yes: Map<String, Set<String>>, no: Map<String, Set<String>>): Map<String, List<OverlapNote>> {
        val out = HashMap<String, List<OverlapNote>>()
        for ((question, days) in yes) {
            if (days.size < MIN_YES_DAYS) continue
            // An answer that is itself yes on most days has no real "without" side to compare, and a
            // few such days in a row line up with anything by chance.
            val ownAnswered = days.size + (no[question]?.size ?: 0)
            if (days.size.toDouble() / ownAnswered > MAX_OWN_RATE) continue
            val found = ArrayList<OverlapNote>()
            for ((other, otherDays) in yes) {
                if (other == question) continue
                val answered = otherDays.size + (no[other]?.size ?: 0)
                if (answered == 0 || otherDays.size.toDouble() / answered > MAX_BASE_RATE) continue
                // Only days on which the other question was answered at all can count either way.
                val comparable = days.count { it in otherDays || no[other]?.contains(it) == true }
                if (comparable < MIN_YES_DAYS) continue
                val shared = days.count { it in otherDays }
                if (shared.toDouble() / comparable >= MIN_SHARE) found.add(OverlapNote(other, shared, comparable))
            }
            if (found.isNotEmpty()) {
                out[question] = found.sortedWith(compareByDescending<OverlapNote> { it.shared.toDouble() / it.of }.thenBy { it.other }).take(MAX_NOTES)
            }
        }
        return out
    }

    /** "7 of these 8 nights were also "Did you share your bed?" nights, so this result may belong to either." */
    fun text(notes: List<OverlapNote>): String {
        val parts = notes.map { "${it.shared} of ${it.of} were also “${it.other}” days" }
        return "Same days as another answer: " + parts.joinToString("; ") + ". This comparison cannot tell them apart."
    }
}
