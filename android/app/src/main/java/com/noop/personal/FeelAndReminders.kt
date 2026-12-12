package com.noop.personal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.noop.analytics.LabMarkerCategory
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The morning rating: one tap, 1 (rough) to 5 (great), kept by day. Recovery follows HRV almost
 * exactly on this wearer's history, so it is one measurement; the rating is the only thing that can
 * say whether that measurement tracks how the day actually feels.
 */
class FeelStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun ratings(): Map<String, Int> = runCatching {
        val o = JSONObject(prefs.getString(KEY, null) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getInt(it) }.filterValues { it in 1..5 }
    }.getOrDefault(emptyMap())

    fun rate(day: String, rating: Int) {
        val o = JSONObject()
        (ratings() + (day to rating.coerceIn(1, 5))).toSortedMap().entries.toList().takeLast(KEEP).forEach { o.put(it.key, it.value) }
        prefs.edit().putString(KEY, o.toString()).apply()
    }

    companion object {
        const val FILE = "personal_feel"
        private const val KEY = "ratings"
        private const val KEEP = 800
    }
}

/** Today's one-tap rating. Shown until today is rated, then gone until tomorrow. */
@Composable
fun FeelCard() {
    val context = LocalContext.current
    val store = remember { FeelStore(context) }
    val today = remember { LocalDate.now().toString() }
    var rated by remember { mutableStateOf(store.ratings().containsKey(today)) }
    if (rated) return
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("How did you feel this morning?")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                for (n in 1..5) {
                    PersonalChip("$n", selected = false, modifier = Modifier.weight(1f)) {
                        store.rate(today, n)
                        rated = true
                    }
                }
            }
            Text("1 is rough, 5 is great. Rate it before you look at Recovery.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

/** The evening blood pressure nudge. Checked by the half-hourly worker; quiet unless [BpReminderLogic.due]. */
object BpEveningReminder {
    private const val PREFS = "personal_bp"
    private const val KEY_ENABLED = "evening_reminder"
    private const val KEY_SENT = "evening_reminder_sent"
    private const val CHANNEL_ID = "personal_bp_evening"
    private const val NOTIF_ID = 5610
    private const val REQ_OPEN = 7710

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    suspend fun maybeNotify(context: Context, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!enabled(app) || now.hour !in BpReminderLogic.FROM_HOUR until BpReminderLogic.UNTIL_HOUR) return
        val repo = (app as? com.noop.NoopApplication)?.repository ?: return
        val readings = runCatching {
            BpLogic.readings(repo.labMarkersByCategory(BP_DEVICE_ID, LabMarkerCategory.BLOOD_PRESSURE.raw))
        }.getOrNull() ?: return
        // Someone who has never logged a reading is not using the feature, and is not nagged about it.
        if (readings.isEmpty()) return
        val times = readings.map { Instant.ofEpochSecond(it.takenAt).atZone(zone).toLocalDateTime() }
        if (!BpReminderLogic.due(now, times, prefs.getString(KEY_SENT, null), true)) return
        prefs.edit().putString(KEY_SENT, now.toLocalDate().toString()).apply()
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Evening blood pressure", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            app, REQ_OPEN, PersonalNav.launchIntent(app, PersonalNav.ROUTE_BLOOD_PRESSURE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "An evening reading now and then lets the app compare your mornings with your evenings."
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(com.noop.R.drawable.ic_stat_heart)
            .setContentTitle("Evening blood pressure")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(NOTIF_ID, notification) }
    }
}
