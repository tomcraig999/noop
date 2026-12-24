package com.noop.personal

import android.content.Context

/** The strength trainer's history and settings, in their own preferences file like the fork's other stores. */
class StrengthStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The bundled exercise library; empty if the asset cannot be read. */
    fun library(): List<Exercise> = listOf("exercises.json", "extra_exercises.json").flatMap { name ->
        runCatching { app.assets.open("strength/$name").bufferedReader().use { ExerciseLibrary.decode(it.readText()) } }.getOrDefault(emptyList())
    }

    /** Hand-built movements for the exercises two photos cannot explain, by exercise id. */
    fun motions(): Map<String, Motion> = runCatching {
        app.assets.open("strength/motions.json").bufferedReader().use { MotionLibrary.decode(it.readText()) }
    }.getOrDefault(emptyMap())

    fun sessions(): List<DoneSession> = StrengthCodec.decode(prefs.getString("sessions", null))

    fun add(session: DoneSession) {
        prefs.edit().putString("sessions", StrengthCodec.encode((sessions() + session).takeLast(KEEP))).apply()
    }

    /** The session in progress, if the app was closed part-way through one. */
    var open: OpenSession?
        get() = OpenSessionCodec.decode(prefs.getString("open", null))
        set(value) {
            if (value == null) prefs.edit().remove("open").apply()
            else prefs.edit().putString("open", OpenSessionCodec.encode(value)).apply()
        }

    var homeKit: Set<Kit>
        get() = prefs.getStringSet("homeKit", null)?.mapNotNull { Kit.fromKey(it) }?.toSet()?.plus(Kit.NONE) ?: Kit.HOME_DEFAULT
        set(value) = prefs.edit().putStringSet("homeKit", value.map { it.name }.toSet()).apply()

    /** Exercises the user asked never to be given. */
    var excluded: Set<String>
        get() = prefs.getStringSet("excluded", null)?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet("excluded", value).apply()

    var place: Place
        get() = runCatching { Place.valueOf(prefs.getString("place", null) ?: "") }.getOrDefault(Place.GYM)
        set(value) = prefs.edit().putString("place", value.name).apply()

    var minutes: Int
        get() = prefs.getInt("minutes", 20)
        set(value) = prefs.edit().putInt("minutes", value).apply()

    /** Rest ends when heart rate has come back down, where the strap gives one. */
    var restByHeartRate: Boolean
        get() = prefs.getBoolean("restByHr", true)
        set(value) = prefs.edit().putBoolean("restByHr", value).apply()

    /** The exercises, sets and repetitions last laid out by hand, so the same session is one tap away. */
    var customPicks: List<CustomPick>
        get() = CustomSession.decode(prefs.getString("customPicks", null))
        set(value) = prefs.edit().putString("customPicks", CustomSession.encode(value)).apply()

    companion object {
        const val FILE = "personal_strength"
        const val KEEP = 400
    }
}
