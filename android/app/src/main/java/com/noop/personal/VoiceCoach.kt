package com.noop.personal

/** What the wearer has asked the voice to say. */
data class VoiceSettings(
    val enabled: Boolean = false,
    /** Stay silent unless headphones are connected, so nothing is read out through the phone's speaker. */
    val headphonesOnly: Boolean = true,
    val eachKilometre: Boolean = true,
    /** Minutes between spoken heart-rate readings in a workout; 0 turns them off. */
    val heartRateEveryMinutes: Int = 10,
    /** A workout heart rate at or above this is called out; 0 turns the warning off. */
    val ceilingBpm: Int = 0,
    val zoneCue: ZoneCueMode = ZoneCueMode.VIBRATE,
    /** The pace coach: speaks the running pace against [targetPaceSecPerKm] while the wearer runs. */
    val paceCoach: Boolean = false,
    val targetPaceSecPerKm: Int = 330,
    /** A pace at or faster than this counts as running; slower is the walk there and back. */
    val runPaceSecPerKm: Int = 360,
    val paceEverySeconds: Int = 60,
)

/** How a heart-rate zone alert reaches the wearer. [key] is the stored value and must not change. */
enum class ZoneCueMode(val key: String, val label: String) {
    VIBRATE("vibrate", "Vibrate"),
    VOICE("voice", "Voice"),
    BOTH("both", "Both");

    companion object {
        fun fromKey(key: String?): ZoneCueMode = entries.firstOrNull { it.key == key } ?: VIBRATE
    }
}

/** One moment of a workout as the coach sees it. [activeSeconds] excludes paused time. */
data class VoiceTick(val activeSeconds: Long, val distanceM: Double, val bpm: Int?, val avgBpm: Int?, val gps: Boolean)

/**
 * Decides what to say during a workout. Pure: it is fed one [VoiceTick] at a time and returns the
 * sentences that have just become due, so every rule here runs in a unit test with no phone.
 *
 * A coach that starts part-way through a workout (the app was restarted mid-run) announces nothing
 * for the ground already covered, and gives no time for a kilometre it joined in the middle of:
 * it did not see that kilometre start, so any figure would be made up.
 */
class VoiceCoach(private val settings: VoiceSettings) {
    private var started = false
    private var nextKm = 1
    /** Active seconds at the last kilometre mark, or null when that mark was not observed. */
    private var lastMarkSeconds: Long? = 0L
    private var nextHeartRateAt = 0L
    private var ceilingArmed = true
    private var lastCeilingAt = Long.MIN_VALUE / 2

    fun tick(t: VoiceTick): List<String> {
        val out = ArrayList<String>()
        val every = settings.heartRateEveryMinutes * 60L
        if (!started) {
            started = true
            val done = (t.distanceM / 1000.0).toInt()
            nextKm = done + 1
            // The first kilometre began when the workout did, so its time is known whenever the coach
            // joined. A later kilometre joined part-way through has no known start.
            lastMarkSeconds = if (done == 0) 0L else null
            if (every > 0) nextHeartRateAt = (t.activeSeconds / every + 1) * every
        }

        if (settings.eachKilometre && t.gps) {
            val done = (t.distanceM / 1000.0).toInt()
            if (done >= nextKm) {
                // A jump across more than one mark (a late GPS fix) is one announcement, with no split:
                // the time belongs to several kilometres, not to "the last one".
                val split = if (done == nextKm) lastMarkSeconds?.let { t.activeSeconds - it } else null
                out.add(VoicePhrases.kilometre(done, split, t.bpm))
                nextKm = done + 1
                lastMarkSeconds = t.activeSeconds
            }
        }

        if (every > 0 && t.activeSeconds >= nextHeartRateAt) {
            val minutes = (nextHeartRateAt / 60L).toInt()
            // After a long gap between ticks, say the reading once and move on to the next slot ahead.
            nextHeartRateAt = (t.activeSeconds / every + 1) * every
            t.bpm?.let { out.add(VoicePhrases.heartRate(minutes, it, t.avgBpm)) }
        }

        val ceiling = settings.ceilingBpm
        val bpm = t.bpm
        if (ceiling > 0 && bpm != null) {
            if (bpm <= ceiling - CEILING_REARM_BPM) ceilingArmed = true
            if (bpm >= ceiling && ceilingArmed && t.activeSeconds - lastCeilingAt >= CEILING_QUIET_SECONDS) {
                out.add(VoicePhrases.ceiling(bpm, ceiling))
                ceilingArmed = false
                lastCeilingAt = t.activeSeconds
            }
        }
        return out
    }

    companion object {
        /** Heart rate must fall this far under the limit before the warning can be given again. */
        const val CEILING_REARM_BPM = 5
        const val CEILING_QUIET_SECONDS = 60L
    }
}

/** The sentences, written to be heard: numbers spoken as words would say them, no symbols. */
object VoicePhrases {
    fun kilometre(km: Int, splitSeconds: Long?, bpm: Int?): String {
        val parts = ArrayList<String>()
        parts.add(if (km == 1) "1 kilometre" else "$km kilometres")
        splitSeconds?.takeIf { it > 0 }?.let { parts.add("Last kilometre, ${duration(it)}") }
        bpm?.let { parts.add("Heart rate $it") }
        return parts.joinToString(". ") + "."
    }

    fun heartRate(minutes: Int, bpm: Int, avgBpm: Int?): String {
        val average = avgBpm?.takeIf { it > 0 }?.let { " Average $it." } ?: ""
        return "${minutesText(minutes)}. Heart rate $bpm.$average"
    }

    fun ceiling(bpm: Int, limit: Int): String = "Heart rate $bpm. Above your limit of $limit."

    /** Zone 5 reached, or back down to zone 1. null for any other change, which has no alert. */
    fun zone(zone: Int): String? = when {
        zone >= 5 -> "Top heart rate zone. Ease off."
        zone <= 1 -> "Heart rate back in zone 1."
        else -> null
    }

    const val TEST = "This is how announcements will sound. 3 kilometres. Last kilometre, 6 minutes 24. Heart rate 152."

    /** "6 minutes 24" / "58 seconds" / "1 hour 2 minutes". */
    fun duration(seconds: Long): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return when {
            h > 0 -> "$h ${if (h == 1L) "hour" else "hours"}" + (if (m > 0) " $m ${if (m == 1L) "minute" else "minutes"}" else "")
            m > 0 -> "$m ${if (m == 1L) "minute" else "minutes"}" + (if (s > 0) " $s" else "")
            else -> "$s seconds"
        }
    }

    private fun minutesText(minutes: Int): String = duration(minutes * 60L)
}

/** Whether the voice may speak right now, and if not, why: the settings screen says which. */
enum class VoiceState { READY, OFF, NO_HEADPHONES }

object VoiceRules {
    fun state(settings: VoiceSettings, headphonesConnected: Boolean): VoiceState = when {
        !settings.enabled -> VoiceState.OFF
        settings.headphonesOnly && !headphonesConnected -> VoiceState.NO_HEADPHONES
        else -> VoiceState.READY
    }

    /**
     * A zone alert is due. Returns (speak, vibrate). In Voice mode the strap still vibrates whenever the
     * voice cannot speak (switched off, or no headphones), so an alert is never dropped altogether.
     */
    fun zoneCue(mode: ZoneCueMode, state: VoiceState): Pair<Boolean, Boolean> {
        val canSpeak = state == VoiceState.READY
        return when (mode) {
            ZoneCueMode.VIBRATE -> false to true
            ZoneCueMode.VOICE -> canSpeak to !canSpeak
            ZoneCueMode.BOTH -> canSpeak to true
        }
    }
}
