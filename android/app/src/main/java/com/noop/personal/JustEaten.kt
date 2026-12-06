package com.noop.personal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.noop.R
import com.noop.ui.ClockPrefs

/** What every one-tap surface says after recording a meal: "Dinner noted at 19:42". */
internal fun eatenText(context: Context, eaten: MovementActions.Eaten): String =
    "${eaten.meal.label} noted at ${MyDayLogic.formatMinute(eaten.minute, ClockPrefs.uses24Hour(context))}"

/** The Quick Settings tile: one tap in the notification shade records the meal, without opening the app. */
class JustEatenTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "Just eaten"
            updateTile()
        }
    }

    override fun onClick() {
        val text = runCatching { eatenText(applicationContext, MovementActions.justEatenNow(applicationContext)) }
            .getOrDefault("Could not record the meal")
        Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
    }
}

/** A screenless activity behind the launcher shortcut: records the meal, says so, and closes. */
class JustEatenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = runCatching { eatenText(applicationContext, MovementActions.justEatenNow(applicationContext)) }
            .getOrDefault("Could not record the meal")
        Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** Publishes the "Just eaten" entry shown when the app icon is long-pressed. */
object JustEatenShortcut {
    private const val ID = "personal_just_eaten"

    fun publish(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, JustEatenActivity::class.java).setAction(Intent.ACTION_VIEW)
        val shortcut = ShortcutInfoCompat.Builder(app, ID)
            .setShortLabel("Just eaten")
            .setLongLabel("I've just eaten")
            .setIcon(IconCompat.createWithResource(app, R.drawable.ic_stat_heart))
            .setIntent(intent)
            .build()
        ShortcutManagerCompat.pushDynamicShortcut(app, shortcut)
    }
}
