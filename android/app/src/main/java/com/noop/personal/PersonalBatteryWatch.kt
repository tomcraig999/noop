package com.noop.personal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.noop.NoopApplication
import com.noop.R
import com.noop.analytics.BatteryEstimator
import com.noop.ui.NoopPrefs
import com.noop.ui.appLaunchIntent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/*
 * PersonalBatteryWatch.kt — a fork-only safety net for the strap battery.
 *
 * Upstream's battery alerts (15%, 12%, the 24-hour estimate, the bedtime check) all run on the live
 * connection: they are evaluated when a reading ARRIVES. If the phone stops hearing from the strap
 * while it still has charge (the background service was closed by the phone's battery saver, Bluetooth
 * was off, the strap was out of range), no reading arrives, nothing is evaluated, and the strap runs
 * flat in silence. Upstream's own out-of-contact check only speaks when the LAST reading was already
 * at or under 15%.
 *
 * This fills that gap from the other side. Twice an hour, independent of the connection, it takes the
 * last reading the app banked and how long ago that was, and asks two questions:
 *
 *   1. PROJECTED LOW: at the strap's measured drain rate, has it probably reached 15% by now?
 *   2. LOST CONTACT: has the app heard nothing at all for many hours?
 *
 * Either raises one notification per silence (keyed on the last reading's timestamp, so a new reading
 * re-arms both). The wording says "probably" and "last heard from" because these are estimates from a
 * stale reading, not a measurement.
 */
object PersonalBatteryLogic {

    /** The strap is being heard from if its last reading is younger than this; live alerts cover it. */
    const val CONNECTED_WINDOW_SECONDS = 45L * 60L
    /** Silence longer than this raises the lost-contact alert. */
    const val LOST_CONTACT_SECONDS = 6L * 3600L
    const val LOW_THRESHOLD_PCT = 15.0

    enum class Kind { NONE, PROJECTED_LOW, LOST_CONTACT }

    data class Decision(val kind: Kind, val projectedPct: Int? = null, val silentHours: Int = 0)

    /**
     * Where the battery has probably got to. [remainingHoursAtLast] is the app's own runtime estimate
     * at the last reading; draining [lastSoc] to empty over that time gives the rate. null when there is
     * no usable estimate. Never below zero.
     */
    fun projectedSoc(lastSoc: Double, remainingHoursAtLast: Double?, secondsSince: Long): Double? {
        if (remainingHoursAtLast == null || remainingHoursAtLast <= 0.0 || lastSoc <= 0.0) return null
        val ratePerHour = lastSoc / remainingHoursAtLast
        return (lastSoc - ratePerHour * (secondsSince / 3600.0)).coerceAtLeast(0.0)
    }

    /**
     * What, if anything, to say.
     *
     * @param lowAlertedTs / [lostAlertedTs] the last-reading timestamps each alert already fired for.
     */
    fun decide(
        lastSoc: Double?,
        lastTsSec: Long?,
        lastCharging: Boolean?,
        remainingHoursAtLast: Double?,
        nowSec: Long,
        lowAlertedTs: Long,
        lostAlertedTs: Long,
    ): Decision {
        if (lastSoc == null || lastTsSec == null) return Decision(Kind.NONE)
        val since = nowSec - lastTsSec
        // A future timestamp is a clock problem; a recent one means the strap is in contact.
        if (since < CONNECTED_WINDOW_SECONDS) return Decision(Kind.NONE)
        // On the charger when last seen: it was gaining charge, so neither projection nor alarm applies.
        if (lastCharging == true) return Decision(Kind.NONE)
        val silentHours = (since / 3600L).toInt()

        // Already at or under the line when last seen is upstream's stale alert's job, not this one's.
        if (lastSoc > LOW_THRESHOLD_PCT && lowAlertedTs != lastTsSec) {
            val projected = projectedSoc(lastSoc, remainingHoursAtLast, since)
            if (projected != null && projected <= LOW_THRESHOLD_PCT) {
                return Decision(Kind.PROJECTED_LOW, projected.roundToInt(), silentHours)
            }
        }
        if (since >= LOST_CONTACT_SECONDS && lostAlertedTs != lastTsSec && lowAlertedTs != lastTsSec) {
            return Decision(Kind.LOST_CONTACT, null, silentHours)
        }
        return Decision(Kind.NONE)
    }

    fun title(kind: Kind): String = when (kind) {
        Kind.PROJECTED_LOW -> "Strap battery is probably low"
        Kind.LOST_CONTACT -> "No contact with your strap"
        Kind.NONE -> ""
    }

    fun body(kind: Kind, lastPct: Int, lastSeen: String, decision: Decision): String = when (kind) {
        Kind.PROJECTED_LOW ->
            "It was $lastPct% when the app last heard from it ($lastSeen). At its usual drain that is about " +
                "${decision.projectedPct}% now. Charge it, and open the app so it can reconnect."
        Kind.LOST_CONTACT ->
            "The app last heard from it $lastSeen, ${decision.silentHours} hours ago, at $lastPct%. " +
                "Battery alerts can't work until it reconnects. Open the app."
        Kind.NONE -> ""
    }
}

/** The periodic check. Scheduled once from the Application; survives reboots through WorkManager. */
class PersonalBatteryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        runCatching { check(applicationContext) }
        // The same half-hourly wake-up also writes out the light log and posts the weekly report when due.
        runCatching { LightLog.flush() }
        runCatching { PersonalWeekNotifier.maybeNotify(applicationContext) }
        // Close off yesterday's supplement answers even on a day nothing is ticked.
        runCatching {
            (applicationContext as? com.noop.NoopApplication)?.repository?.let {
                MyDayActions.syncJournal(MyDayStore.get(applicationContext), it)
            }
        }
        runCatching {
            (applicationContext as? com.noop.NoopApplication)?.repository?.let { PersonalJournalAuto.sync(applicationContext, it) }
        }
        runCatching { BpEveningReminder.maybeNotify(applicationContext) }
        runCatching { AiExporter.maybeDaily(applicationContext) }
        return Result.success()
    }

    companion object {
        private const val WORK = "personal.batteryWatch"
        private const val PREFS = "personal_battery"
        private const val KEY_LOW_TS = "lowAlertedTs"
        private const val KEY_LOST_TS = "lostAlertedTs"
        private const val CHANNEL_ID = "personal_battery"
        private const val NOTIF_ID = 5500
        private const val REQ_OPEN = 7600

        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<PersonalBatteryWorker>(30L, TimeUnit.MINUTES).build()
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
            }
        }

        suspend fun check(context: Context) {
            val app = context.applicationContext as? NoopApplication ?: return
            // The same master switch as upstream's battery alerts: off there means off here.
            if (!NoopPrefs.batteryAlerts(app)) return
            val deviceId = app.deviceRegistry.activeDeviceId() ?: return
            val last = app.repository.latestBattery(deviceId) ?: return
            val nowSec = System.currentTimeMillis() / 1000L
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

            // The app's own runtime estimate, from the same two weeks of readings its badge uses. With no
            // measured slope it falls back to a rated life; the shorter (WHOOP 4.0) figure is used so an
            // unknown strap is warned about early rather than late.
            val samples = app.repository.batterySamples(deviceId, nowSec - 14L * 86_400L, nowSec, limit = 2_000)
                .mapNotNull { s -> s.soc?.let { s.ts to it } }
            val estimate = BatteryEstimator.estimate(samples, BatteryEstimator.ratedLifeHoursWhoop4)

            val decision = PersonalBatteryLogic.decide(
                lastSoc = last.soc,
                lastTsSec = last.ts,
                lastCharging = last.charging,
                remainingHoursAtLast = estimate?.remainingHours,
                nowSec = nowSec,
                lowAlertedTs = prefs.getLong(KEY_LOW_TS, 0L),
                lostAlertedTs = prefs.getLong(KEY_LOST_TS, 0L),
            )
            if (decision.kind == PersonalBatteryLogic.Kind.NONE) return
            // Advance the gate even if the notification cannot be shown, so it never loops.
            prefs.edit().putLong(
                if (decision.kind == PersonalBatteryLogic.Kind.PROJECTED_LOW) KEY_LOW_TS else KEY_LOST_TS,
                last.ts,
            ).apply()
            if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return
            ensureChannel(app)
            runCatching {
                val lastSeen = Instant.ofEpochSecond(last.ts).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault()))
                val body = PersonalBatteryLogic.body(decision.kind, (last.soc ?: 0.0).roundToInt(), lastSeen, decision)
                val open = PendingIntent.getActivity(
                    app, REQ_OPEN, appLaunchIntent(app),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val n = NotificationCompat.Builder(app, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_heart)
                    .setContentTitle(PersonalBatteryLogic.title(decision.kind))
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setContentIntent(open)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .build()
                NotificationManagerCompat.from(app).notify(NOTIF_ID, n)
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            runCatching {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
                mgr.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Strap battery watch", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Warns when the strap is probably low, or has been out of contact for hours."
                    },
                )
            }
        }
    }
}
