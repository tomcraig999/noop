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
import com.noop.ui.ActiveWorkoutStore
import com.noop.ui.appLaunchIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The two Movement reminders.
 *
 *  - SESSION: when a session has run for the configured time (90 minutes by default) a notification
 *    asks whether it is finished. "Just finished" saves it ending now; "Still going" asks again in
 *    half an hour; tapping the notification opens the app to set an earlier end time.
 *
 *  - AFTER-MEAL NUDGE: a set time after each meal (the usual time, or the moment "I've just eaten"
 *    was tapped) a notification suggests moving, with one-tap actions that log the first two presets
 *    at their last-used amounts. Nothing is raised for a meal that already has movement logged.
 *
 * Both use one-shot `setAndAllowWhileIdle` alarms, re-armed on fire, app start, boot and any change,
 * the same approach as MyDayReminder.
 */
object MovementReminder {

    const val ACTION_SESSION_CHECK = "com.noop.personal.action.SESSION_CHECK"
    const val ACTION_SESSION_FINISH = "com.noop.personal.action.SESSION_FINISH"
    const val ACTION_SESSION_SNOOZE = "com.noop.personal.action.SESSION_SNOOZE"
    const val ACTION_MEAL_NUDGE = "com.noop.personal.action.MEAL_NUDGE"
    const val ACTION_MEAL_LOG = "com.noop.personal.action.MEAL_LOG"
    const val ACTION_MEAL_SKIP = "com.noop.personal.action.MEAL_SKIP"
    const val EXTRA_MEAL = "meal"
    const val EXTRA_PRESET = "preset"
    const val EXTRA_START_MS = "startMs"

    private const val CHANNEL_ID = "personal_movement"
    private const val REQ_SESSION_ALARM = 7500
    private const val REQ_SESSION_FINISH = 7501
    private const val REQ_SESSION_SNOOZE = 7502
    private const val REQ_OPEN = 7503
    private const val REQ_MEAL_ALARM_BASE = 7510
    private const val REQ_MEAL_ACTION_BASE = 7520
    private const val NOTIF_SESSION = 5400
    private const val NOTIF_MEAL_BASE = 5410

    // MARK: Session

    /**
     * Arm (or re-arm) the "still exercising?" check, or cancel it when no session is running. It is
     * due at the later of (start + the configured minutes) and the stored next-check time.
     */
    fun scheduleSession(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val store = MovementStore.get(app)
        val session = store.session()
        val pi = sessionAlarmIntent(app, session?.startMs ?: 0L)
        am.cancel(pi)
        if (session == null) return
        val at = sessionCheckAtMs(
            session.startMs, store.config().sessionReminderMinutes, store.sessionNextCheckMs(), System.currentTimeMillis(),
        )
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }

    /** Pure: when the check is due. Never in the past; a few seconds ahead at the least. */
    fun sessionCheckAtMs(startMs: Long, reminderMinutes: Int, nextCheckMs: Long, nowMs: Long): Long =
        maxOf(startMs + reminderMinutes * 60_000L, nextCheckMs, nowMs + 5_000L)

    /** Push the next check out by the snooze interval and re-arm. Used after asking and after "Still going". */
    fun snoozeSession(context: Context) {
        val app = context.applicationContext
        MovementStore.get(app).setSessionNextCheckMs(
            System.currentTimeMillis() + MovementLogic.STILL_GOING_SNOOZE_MINUTES * 60_000L,
        )
        scheduleSession(app)
    }

    fun dismissSession(context: Context) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(NOTIF_SESSION) }
    }

    /** Raise "Still exercising?" if the session the alarm was armed for is still the one running. */
    fun fireSession(context: Context, armedStartMs: Long) {
        val app = context.applicationContext
        val store = MovementStore.get(app)
        val session = store.session() ?: return
        if (armedStartMs != 0L && session.startMs != armedStartMs) return
        if (session.native) {
            // A session started with the app's own tracker: only remind while that tracker still holds
            // it. If it has gone, the session ended normally, so forget our marker and say nothing.
            val live = ActiveWorkoutStore.from(app).load()
            if (live == null || live.startMs != session.startMs) {
                store.saveSession(null)
                return
            }
        }
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return
        ensureChannel(app)
        runCatching {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val open = PendingIntent.getActivity(app, REQ_OPEN, PersonalNav.launchIntent(app, PersonalNav.ROUTE_MOVEMENT), flags)
            val minutes = ((System.currentTimeMillis() - session.startMs) / 60_000L).coerceAtLeast(0)
            val started = MyDayLogic.formatMinute(
                java.time.Instant.ofEpochMilli(session.startMs).atZone(ZoneId.systemDefault()).toLocalTime().toSecondOfDay() / 60,
                android.text.format.DateFormat.is24HourFormat(app),
            )
            val body = if (session.native) {
                "${session.sport} started at $started, $minutes minutes ago. Open the app to end it."
            } else {
                "${session.sport} started at $started, $minutes minutes ago. Tap to set an earlier end time."
            }
            val builder = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_heart)
                .setContentTitle("Still exercising?")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
            if (!session.native) {
                builder.addAction(0, "Just finished", broadcast(app, ACTION_SESSION_FINISH, REQ_SESSION_FINISH) {
                    putExtra(EXTRA_START_MS, session.startMs)
                })
            }
            builder.addAction(0, "Still going", broadcast(app, ACTION_SESSION_SNOOZE, REQ_SESSION_SNOOZE) {
                putExtra(EXTRA_START_MS, session.startMs)
            })
            NotificationManagerCompat.from(app).notify(NOTIF_SESSION, builder.build())
        }
        // Asked once; ask again after the snooze interval if it goes unanswered, and never sooner.
        snoozeSession(app)
    }

    // MARK: After-meal nudges

    /** Cancel and re-arm the nudge for every meal from today's meal times. Safe to call often. */
    fun scheduleMeals(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (meal in Meal.entries) am.cancel(mealAlarmIntent(app, meal))
        val store = MovementStore.get(app)
        val config = store.config()
        if (!config.nudgesEnabled) return
        val now = LocalDateTime.now()
        val times = MovementLogic.mealTimes(config, store.overrides())
        for (meal in Meal.entries) {
            val at = nextNudgeMillis(times.getValue(meal), config.usualMinute(meal), config.nudgeDelayMinutes, now)
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, mealAlarmIntent(app, meal)) }
        }
    }

    /**
     * When the next nudge for a meal is due. Today's nudge uses [todayMinute] (which may be an "I've
     * just eaten" time); once that has passed, the next one is tomorrow at the USUAL time, because an
     * override only ever applies to the day it was made.
     */
    fun nextNudgeMillis(
        todayMinute: Int,
        usualMinute: Int,
        delayMinutes: Int,
        now: LocalDateTime,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val today = now.toLocalDate().atStartOfDay().plusMinutes((todayMinute + delayMinutes).toLong())
        val at = if (today.isAfter(now)) today
        else now.toLocalDate().plusDays(1).atStartOfDay().plusMinutes((usualMinute + delayMinutes).toLong())
        return at.atZone(zone).toInstant().toEpochMilli()
    }

    /** Raise the nudge for [meal] unless it already has movement logged today. */
    fun fireMeal(context: Context, meal: Meal) {
        val app = context.applicationContext
        val store = MovementStore.get(app)
        val config = store.config()
        if (!config.nudgesEnabled) return
        val all = store.entries()
        val today = LocalDate.now()
        if (meal in MovementLogic.mealsCovered(MovementLogic.entriesOn(all, today.toString()))) return
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return
        ensureChannel(app)
        runCatching {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val open = PendingIntent.getActivity(app, REQ_OPEN, PersonalNav.launchIntent(app, PersonalNav.ROUTE_MOVEMENT), flags)
            val streak = MovementLogic.streak(MovementLogic.daysWithAfterMeal(all), today)
            val body = MovementLogic.nudgeBody(streak)
            val builder = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_heart)
                .setContentTitle(MovementLogic.nudgeTitle(meal))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
            // One-tap logging for the first two presets, at the amounts last used.
            config.presets.take(2).forEachIndexed { index, preset ->
                val amount = config.amountFor(preset)
                val request = REQ_MEAL_ACTION_BASE + meal.ordinal * 4 + index
                builder.addAction(0, "Done: " + preset.describe(amount), broadcast(app, ACTION_MEAL_LOG, request) {
                    putExtra(EXTRA_MEAL, meal.key)
                    putExtra(EXTRA_PRESET, preset.id)
                })
            }
            builder.addAction(0, "Skip", broadcast(app, ACTION_MEAL_SKIP, REQ_MEAL_ACTION_BASE + meal.ordinal * 4 + 3) {
                putExtra(EXTRA_MEAL, meal.key)
            })
            NotificationManagerCompat.from(app).notify(NOTIF_MEAL_BASE + meal.ordinal, builder.build())
        }
    }

    fun dismissMeal(context: Context, meal: Meal) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(NOTIF_MEAL_BASE + meal.ordinal) }
    }

    /** Everything that needs re-arming after a boot or an app start. */
    fun rescheduleAll(context: Context) {
        scheduleMeals(context)
        scheduleSession(context)
    }

    // MARK: Plumbing

    private fun broadcast(context: Context, action: String, request: Int, extras: Intent.() -> Unit = {}): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            request,
            Intent(context, MovementReceiver::class.java).setAction(action).apply(extras),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun sessionAlarmIntent(context: Context, startMs: Long): PendingIntent =
        broadcast(context, ACTION_SESSION_CHECK, REQ_SESSION_ALARM) { putExtra(EXTRA_START_MS, startMs) }

    private fun mealAlarmIntent(context: Context, meal: Meal): PendingIntent =
        broadcast(context, ACTION_MEAL_NUDGE, REQ_MEAL_ALARM_BASE + meal.ordinal) { putExtra(EXTRA_MEAL, meal.key) }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Movement reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "After-meal movement nudges and the check on a session left running."
                    setShowBadge(false)
                },
            )
        }
    }
}

/** Receives the Movement alarms, their notification actions, and boot. */
class MovementReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            MovementReminder.ACTION_SESSION_CHECK ->
                MovementReminder.fireSession(app, intent.getLongExtra(MovementReminder.EXTRA_START_MS, 0L))

            MovementReminder.ACTION_SESSION_SNOOZE -> {
                MovementReminder.dismissSession(app)
                MovementReminder.snoozeSession(app)
            }

            MovementReminder.ACTION_SESSION_FINISH -> {
                val armed = intent.getLongExtra(MovementReminder.EXTRA_START_MS, 0L)
                async {
                    val store = MovementStore.get(app)
                    val session = store.session()
                    if (session != null && !session.native && session.startMs == armed) {
                        val row = MovementActions.workoutRow(session, System.currentTimeMillis())
                        val repo = (app as? NoopApplication)?.repository
                        // Only forget the session once the workout is safely written (or cannot be one).
                        if (row == null) {
                            store.saveSession(null)
                        } else if (repo != null && runCatching { repo.saveManualWorkout(row) }.isSuccess) {
                            store.saveSession(null)
                        }
                    }
                    MovementReminder.dismissSession(app)
                    MovementReminder.scheduleSession(app)
                }
            }

            MovementReminder.ACTION_MEAL_NUDGE -> {
                Meal.fromKey(intent.getStringExtra(MovementReminder.EXTRA_MEAL))?.let { MovementReminder.fireMeal(app, it) }
                MovementReminder.scheduleMeals(app)
            }

            MovementReminder.ACTION_MEAL_LOG -> {
                val meal = Meal.fromKey(intent.getStringExtra(MovementReminder.EXTRA_MEAL))
                val presetId = intent.getStringExtra(MovementReminder.EXTRA_PRESET)
                async {
                    val store = MovementStore.get(app)
                    val config = store.config()
                    val preset = presetId?.let { config.preset(it) }
                    if (preset != null) {
                        MovementActions.log(store, (app as? NoopApplication)?.repository, preset, config.amountFor(preset), meal)
                    }
                    if (meal != null) MovementReminder.dismissMeal(app, meal)
                }
            }

            MovementReminder.ACTION_MEAL_SKIP ->
                Meal.fromKey(intent.getStringExtra(MovementReminder.EXTRA_MEAL))?.let { MovementReminder.dismissMeal(app, it) }

            Intent.ACTION_BOOT_COMPLETED -> MovementReminder.rescheduleAll(app)
        }
    }

    /** Run [block] off the main thread and hold the broadcast open until it finishes. */
    private fun async(block: suspend () -> Unit) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                block()
            } catch (_: Exception) {
                // A failed write must not crash a broadcast; the screen shows the true state on next open.
            } finally {
                pending.finish()
            }
        }
    }
}
