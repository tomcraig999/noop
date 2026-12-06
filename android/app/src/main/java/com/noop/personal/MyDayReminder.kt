package com.noop.personal

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.noop.NoopApplication
import com.noop.R
import com.noop.analytics.LabMarkerCategory
import com.noop.ui.appLaunchIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Slot reminders for My Day: one notification per supplement slot, at the slot's time, with a
 * "Mark taken" action that ticks the whole slot without opening the app.
 *
 * Scheduling: one one-shot alarm per active slot, re-armed each time it fires, on app start, on
 * boot, and whenever the stack or a slot time changes. `setAndAllowWhileIdle` is used so the
 * reminder still arrives when the phone is dozing; it needs no exact-alarm permission, and the
 * system may still deliver it a few minutes late, which is fine for this purpose.
 *
 * A slot that is already fully ticked when its alarm fires raises nothing.
 */
object MyDayReminder {

    const val ACTION_REMIND = "com.noop.personal.action.MY_DAY_REMIND"
    const val ACTION_MARK = "com.noop.personal.action.MY_DAY_MARK"
    const val EXTRA_SLOT = "slot"
    private const val CHANNEL_ID = "personal_my_day"
    private const val ALARM_REQUEST_BASE = 7400
    private const val MARK_REQUEST_BASE = 7410
    private const val OPEN_REQUEST = 7420
    private const val NOTIF_ID_BASE = 5300

    /** Cancel every slot alarm, then arm the ones the current config calls for. Safe to call often. */
    fun reschedule(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (slot in DaySlot.entries) am.cancel(alarmIntent(app, slot))
        val config = MyDayStore.get(app).config()
        if (!config.remindersEnabled) return
        val now = LocalDateTime.now()
        for (slot in config.activeSlots) {
            val at = nextOccurrenceMillis(config.minuteFor(slot), now)
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(app, slot))
            }
        }
    }

    /** Epoch millis of the next time the clock reads [minute]-of-day, strictly after [now]. */
    fun nextOccurrenceMillis(minute: Int, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): Long {
        var at = now.toLocalDate().atStartOfDay().plusMinutes(minute.toLong())
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.atZone(zone).toInstant().toEpochMilli()
    }

    /** What a slot's reminder says. null = nothing left to do, so raise nothing. */
    data class Content(val title: String, val body: String, val offerMarkTaken: Boolean)

    /**
     * Pure wording for a slot's reminder from what is still outstanding. "Mark taken" is offered only
     * when supplements remain, since a blood pressure reading cannot be marked from a notification.
     */
    fun content(slotLabel: String, remainingNames: List<String>, bpPending: Boolean): Content? {
        if (remainingNames.isEmpty() && !bpPending) return null
        val parts = remainingNames + (if (bpPending) listOf("Blood pressure reading") else emptyList())
        val title = when {
            remainingNames.isEmpty() -> "$slotLabel blood pressure"
            bpPending -> "$slotLabel checklist"
            else -> "$slotLabel supplements"
        }
        return Content(title, parts.joinToString(", "), offerMarkTaken = remainingNames.isNotEmpty())
    }

    /**
     * Raise the slot's reminder, unless nothing is outstanding. [bpLoggedSlots] names the slots that
     * already have a blood pressure reading today; the caller reads that from the database.
     */
    fun fire(context: Context, slot: DaySlot, bpLoggedSlots: Set<DaySlot> = emptySet()) {
        val app = context.applicationContext
        val store = MyDayStore.get(app)
        val config = store.config()
        if (!config.remindersEnabled) return
        val taken = store.takenOn(LocalDate.now().toString())
        val remaining = config.inSlot(slot).filterNot { it.id in taken }
        val bpPending = config.expectsBp(slot) && slot !in bpLoggedSlots
        val content = content(slot.label, remaining.map { it.name }, bpPending) ?: return
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return
        ensureChannel(app)
        runCatching {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val open = PendingIntent.getActivity(app, OPEN_REQUEST, PersonalNav.launchIntent(app, PersonalNav.ROUTE_MY_DAY), flags)
            val builder = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_heart)
                .setContentTitle(content.title)
                .setContentText(content.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
            if (content.offerMarkTaken) {
                val mark = PendingIntent.getBroadcast(
                    app,
                    MARK_REQUEST_BASE + slot.ordinal,
                    Intent(app, MyDayReceiver::class.java).setAction(ACTION_MARK).putExtra(EXTRA_SLOT, slot.key),
                    flags,
                )
                builder.addAction(0, "Mark taken", mark)
            }
            NotificationManagerCompat.from(app).notify(NOTIF_ID_BASE + slot.ordinal, builder.build())
        }
    }

    fun dismiss(context: Context, slot: DaySlot) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(NOTIF_ID_BASE + slot.ordinal) }
    }

    private fun alarmIntent(context: Context, slot: DaySlot): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_BASE + slot.ordinal,
            Intent(context, MyDayReceiver::class.java).setAction(ACTION_REMIND).putExtra(EXTRA_SLOT, slot.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "My Day reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Reminders for each supplement slot, with a Mark taken button."
                    setShowBadge(false)
                },
            )
        }
    }
}

/** Receives the slot alarms, the notification's "Mark taken" action, and boot (alarms do not survive one). */
class MyDayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            MyDayReminder.ACTION_REMIND -> {
                val slot = DaySlot.fromKey(intent.getStringExtra(MyDayReminder.EXTRA_SLOT))
                val app = context.applicationContext
                // Re-arm first: it needs no I/O, and it must happen even if the lookup below fails.
                MyDayReminder.reschedule(app)
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        MyDayReminder.fire(app, slot, bpLoggedToday(app))
                    } finally {
                        pending.finish()
                    }
                }
            }
            MyDayReminder.ACTION_MARK -> {
                val slot = DaySlot.fromKey(intent.getStringExtra(MyDayReminder.EXTRA_SLOT))
                val app = context.applicationContext
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val store = MyDayStore.get(app)
                        val ids = store.config().inSlot(slot).map { it.id }
                        val repo = (app as? NoopApplication)?.repository
                        if (repo != null) {
                            MyDayActions.setTaken(store, repo, ids, taken = true)
                        } else {
                            store.setTaken(LocalDate.now().toString(), ids, true, System.currentTimeMillis())
                        }
                        MyDayReminder.dismiss(app, slot)
                    } catch (_: Exception) {
                        // A failed journal write must not crash a broadcast; the tick itself is
                        // already saved, and the next change from the screen re-syncs the journal.
                    } finally {
                        pending.finish()
                    }
                }
            }
            Intent.ACTION_BOOT_COMPLETED -> MyDayReminder.reschedule(context)
        }
    }

    /** Slots with a blood pressure reading today. Empty on any failure, which errs toward reminding. */
    private suspend fun bpLoggedToday(app: Context): Set<DaySlot> = runCatching {
        val repo = (app as? NoopApplication)?.repository ?: return emptySet()
        val rows = repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw)
        BpLogic.loggedPeriods(BpLogic.readings(rows), LocalDate.now().toString()).map { BpLogic.slotFor(it) }.toSet()
    }.getOrDefault(emptySet())
}
