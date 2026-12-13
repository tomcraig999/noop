package com.noop.personal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Street map tiles from OpenStreetMap, for drawing under a route.
 *
 * This is the one thing in the fork that uses the network, and it does so only when the wearer has
 * the street map switched on and opens a workout with a route. A request names a map square
 * (zoom, column, row), about a kilometre or more across; it carries no route, no times and no account.
 * The server still learns which squares were asked for, which is roughly where the workout was.
 *
 * It follows the OpenStreetMap tile usage policy: the documented HTTPS address, a User-Agent naming
 * this app, a disk cache kept well past the seven-day minimum and refreshed with a conditional
 * request, only the tiles a route actually sits on (never an area in advance), and the credit drawn
 * on the map.
 */
object MapTileStore {
    const val CREDIT = "© OpenStreetMap contributors"
    private const val USER_AGENT = "NOOP-personal-fork/1 (Android; single-user personal build)"
    /** A cached tile is used as it is for this long, then re-checked with the server. */
    private const val FRESH_MS = 30L * 86_400_000L
    private const val TIMEOUT_MS = 8_000

    private val memory = LruCache<String, Bitmap>(24)

    fun url(z: Int, x: Int, y: Int): String = "https://tile.openstreetmap.org/$z/$x/$y.png"

    private fun file(context: Context, z: Int, x: Int, y: Int): File =
        File(File(context.cacheDir, "map-tiles/$z/$x").apply { mkdirs() }, "$y.png")

    /** Whether a cached tile of this age is used without asking the server. */
    fun fresh(ageMs: Long): Boolean = ageMs in 0 until FRESH_MS

    /** The tile, from memory, disk or the network in that order. null when it cannot be had. */
    suspend fun bitmap(context: Context, z: Int, x: Int, y: Int): Bitmap? = withContext(Dispatchers.IO) {
        val key = "$z/$x/$y"
        memory.get(key)?.let { return@withContext it }
        val cached = file(context.applicationContext, z, x, y)
        val have = cached.isFile && cached.length() > 0
        if (!have || !fresh(System.currentTimeMillis() - cached.lastModified())) {
            runCatching { fetch(z, x, y, cached, have) }
        }
        val bitmap = if (cached.isFile && cached.length() > 0) runCatching { BitmapFactory.decodeFile(cached.path) }.getOrNull() else null
        bitmap?.also { memory.put(key, it) }
    }

    private fun fetch(z: Int, x: Int, y: Int, into: File, have: Boolean) {
        val connection = URL(url(z, x, y)).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (have) {
                val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
                connection.setRequestProperty("If-Modified-Since", format.format(Date(into.lastModified())))
            }
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    val bytes = connection.inputStream.use { it.readBytes() }
                    if (bytes.isNotEmpty()) {
                        val temp = File(into.parentFile, into.name + ".part")
                        temp.writeBytes(bytes)
                        temp.renameTo(into)
                    }
                }
                // Unchanged: the copy on disk is good for another period.
                HttpURLConnection.HTTP_NOT_MODIFIED -> into.setLastModified(System.currentTimeMillis())
            }
        } finally {
            connection.disconnect()
        }
    }
}
