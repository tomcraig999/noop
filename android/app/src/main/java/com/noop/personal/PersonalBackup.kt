package com.noop.personal

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Carries the fork's own data inside the app's backup file.
 *
 * Everything this fork stores outside the database lives in a few SharedPreferences files: the
 * supplement stack and its tick history, the movement and meal logs, the blood pressure target, the
 * look and layout choices, and the evening light log. None of that is in upstream's `settings.json`
 * whitelist, which is a fixed contract shared with the iOS app and is left exactly as it is. Instead
 * the export writes one extra ZIP entry, [ENTRY_NAME], and the import reads it back. An importer that
 * does not know the entry skips it, so the file stays a valid backup for the upstream app.
 */
object PersonalBackup {

    const val ENTRY_NAME = "personal-fork.json"
    const val FORMAT = 1
    private const val MAX_BYTES = 8L * 1024 * 1024

    /** Every preferences file the fork owns. Notification bookkeeping (battery watch) is left out. */
    val FILES: List<String> = listOf(
        "personal_my_day", "personal_movement", "personal_bp", "personal_ui", "personal_light", "personal_week",
        "personal_voice", "personal_feel", "personal_journal", "personal_face", "personal_strength", "personal_scale",
        "personal_food",
    )

    /** The entry's JSON for the current state of [FILES]. */
    fun export(context: Context): String {
        val app = context.applicationContext
        return encode(FILES.associateWith { app.getSharedPreferences(it, Context.MODE_PRIVATE).all })
    }

    /** Pure: `{format, files: {name: {key: {t, v}}}}`, every value tagged with its type. */
    fun encode(files: Map<String, Map<String, Any?>>): String {
        val out = JSONObject()
        for ((name, values) in files) {
            val file = JSONObject()
            for ((key, value) in values) {
                val cell = when (value) {
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value)
                    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                    else -> null // string sets are not used by the fork
                }
                if (cell != null) file.put(key, cell)
            }
            out.put(name, file)
        }
        return JSONObject().put("format", FORMAT).put("files", out).toString()
    }

    /** Pure: the typed values back out of [raw], only for file names in [allowed]. Empty on bad input. */
    fun decode(raw: String, allowed: Collection<String> = FILES): Map<String, Map<String, Any>> = try {
        val files = JSONObject(raw).optJSONObject("files") ?: JSONObject()
        val out = LinkedHashMap<String, Map<String, Any>>()
        for (name in files.keys()) {
            if (name !in allowed) continue
            val file = files.optJSONObject(name) ?: continue
            val values = LinkedHashMap<String, Any>()
            for (key in file.keys()) {
                val cell = file.optJSONObject(key) ?: continue
                val value: Any? = when (cell.optString("t")) {
                    "s" -> cell.optString("v")
                    "b" -> cell.optBoolean("v")
                    "i" -> cell.optInt("v")
                    "l" -> cell.optLong("v")
                    "f" -> cell.optDouble("v").toFloat()
                    else -> null
                }
                if (value != null) values[key] = value
            }
            out[name] = values
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }

    /**
     * Replaces the fork's stored data with what [raw] holds, file by file. A file the backup does not
     * mention is left alone. Returns how many files were restored.
     */
    fun restore(context: Context, raw: String): Int {
        val app = context.applicationContext
        val files = decode(raw)
        for ((name, values) in files) {
            val edit = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for ((key, value) in values) {
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                }
            }
            edit.commit()
        }
        if (files.isNotEmpty()) {
            // Bring the in-memory state and the alarms in line with what was just written.
            runCatching { PersonalTodayLayout.init(app) }
            runCatching { PersonalLook.init(app) }
            runCatching { MyDayReminder.reschedule(app) }
            runCatching { MovementReminder.rescheduleAll(app) }
        }
        return files.size
    }

    /**
     * Finds the fork's entry in the backup at [uri] and restores it. Called by the import once the
     * database has landed. A backup made by the upstream app has no such entry, and nothing happens.
     */
    fun restoreFromBackup(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ZipInputStream(stream).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.substringAfterLast('/') == ENTRY_NAME) {
                        val buffer = ByteArrayOutputStream()
                        val chunk = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = zip.read(chunk)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) return@runCatching 0
                            buffer.write(chunk, 0, n)
                        }
                        return@runCatching restore(context, buffer.toString(Charsets.UTF_8.name()))
                    }
                    entry = zip.nextEntry
                }
            }
        }
        0
    }.getOrDefault(0)
}
