package com.noop.personal

import android.content.Context
import com.noop.protocol.DeviceFamily
import java.time.ZoneId

/**
 * The running store behind [LightBuckets]. The sync path offers every stored WHOOP 4.0 record as it
 * is decoded; this keeps a ten-minute mean in memory and writes it to the fork's own preferences file
 * every so often. Does nothing until [init] has run, so unit tests of the sync path are unaffected.
 *
 * A record seen twice (a re-sync) is counted twice, which leaves a bucket's mean where it was.
 */
object LightLog {
    private const val PREFS = "personal_light"
    private const val KEY = "buckets"
    private const val SAVE_EVERY_MS = 20_000L

    private var appContext: Context? = null
    private val lock = Any()
    private var buckets: HashMap<Long, Pair<Long, Int>>? = null
    private var dirty = false
    private var lastSaveMs = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Called from the stored-record extraction for every decoded record. Cheap when not applicable. */
    fun offer(family: DeviceFamily, version: Int?, frame: ByteArray, ts: Long) {
        val app = appContext ?: return
        if (family != DeviceFamily.WHOOP4 || version == null || version !in LightBuckets.VERSIONS) return
        if (!LightBuckets.keepsHour(LightBuckets.hourOf(ts, ZoneId.systemDefault()))) return
        val value = LightBuckets.read(frame) ?: return
        synchronized(lock) {
            val map = loaded(app)
            val key = LightBuckets.bucketOf(ts)
            val old = map[key]
            map[key] = if (old == null) value.toLong() to 1 else (old.first + value) to (old.second + 1)
            dirty = true
            val now = System.currentTimeMillis()
            if (now - lastSaveMs > SAVE_EVERY_MS) save(app, map, now)
        }
    }

    /** Writes anything still in memory. Called from the fork's background check and before reading. */
    fun flush() {
        val app = appContext ?: return
        synchronized(lock) { if (dirty) save(app, loaded(app), System.currentTimeMillis()) }
    }

    /** Ten-minute bucket start (epoch seconds) to mean raw level. */
    fun means(): Map<Long, Double> {
        val app = appContext ?: return emptyMap()
        synchronized(lock) { return LightBuckets.means(HashMap(loaded(app))) }
    }

    private fun loaded(app: Context): HashMap<Long, Pair<Long, Int>> =
        buckets ?: HashMap(LightBuckets.decode(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)))
            .also { buckets = it }

    private fun save(app: Context, map: Map<Long, Pair<Long, Int>>, nowMs: Long) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, LightBuckets.encode(map, nowMs / 1000L)).apply()
        dirty = false
        lastSaveMs = nowMs
    }
}
