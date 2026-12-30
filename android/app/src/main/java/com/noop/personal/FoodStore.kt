package com.noop.personal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.noop.ai.AiKeyStore
import com.noop.ai.AiProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The wearer's dishes and what was eaten, kept on the phone. Photos are files in the app's own storage. */
class FoodStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The starting dishes are added once; deleting one afterwards sticks. */
    fun dishes(): List<Dish> {
        if (!prefs.getBoolean("seeded", false)) {
            prefs.edit().putString("dishes", FoodLogic.encodeDishes(FoodLogic.SEED + FoodLogic.decodeDishes(prefs.getString("dishes", null))))
                .putBoolean("seeded", true).apply()
        }
        return FoodLogic.decodeDishes(prefs.getString("dishes", null))
    }

    fun save(dish: Dish) {
        val all = dishes()
        val next = if (all.any { it.id == dish.id }) all.map { if (it.id == dish.id) dish else it } else all + dish
        prefs.edit().putString("dishes", FoodLogic.encodeDishes(next)).apply()
    }

    fun delete(dish: Dish) {
        prefs.edit().putString("dishes", FoodLogic.encodeDishes(dishes().filterNot { it.id == dish.id })).apply()
        dish.photos.forEach { runCatching { File(it).delete() } }
    }

    fun entries(): List<FoodEntry> = FoodLogic.decodeEntries(prefs.getString("entries", null))

    fun add(entry: FoodEntry) = prefs.edit().putString("entries", FoodLogic.encodeEntries(entries() + entry)).apply()

    fun remove(entry: FoodEntry) = prefs.edit().putString("entries", FoodLogic.encodeEntries(entries() - entry)).apply()

    /** Copies a picked or taken photo into the app's storage, turned upright and no larger than [MAX_SIDE]. Null if it cannot be read. */
    fun importPhoto(uri: Uri): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val raw = app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val turn = app.contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val scale = (MAX_SIDE.toFloat() / maxOf(raw.width, raw.height)).coerceAtMost(1f)
        val matrix = Matrix().apply { postScale(scale, scale); postRotate(turn) }
        val out = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        val dir = File(app.filesDir, "food").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        file.absolutePath
    }.getOrNull()

    /** Where the camera writes a new photo before it is imported. Under a folder the app already shares with the camera. */
    fun captureFile(): File = File(File(app.cacheDir, "recaps").apply { mkdirs() }, "food-capture.jpg")

    companion object {
        const val PREFS = "personal_food"
        const val MAX_SIDE = 1280
    }
}

/**
 * Asks Google Gemini to estimate one portion's nutrition from a description and photos.
 *
 * This is the fork's second use of the network (the first is map tiles under a route). It runs only
 * when the wearer taps the estimate button, sends only the text and photos of that one dish, and uses
 * the Gemini key already saved for the AI Coach. Nothing else leaves the phone.
 */
object FoodEstimator {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val JSON = "application/json".toMediaType()
    const val MAX_PHOTOS = 3

    fun hasKey(context: Context): Boolean = AiKeyStore.read(context, AiProvider.GEMINI) != null

    /** The request body. Pure, so its shape can be tested. [photos] are base64 JPEGs. */
    fun body(name: String, description: String, store: String, photos: List<String>): String {
        val parts = JSONArray().put(JSONObject().put("text", FoodLogic.estimateRequest(name, description, store)))
        for (p in photos.take(MAX_PHOTOS)) parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", p)))
        return JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", FoodLogic.ESTIMATE_INSTRUCTION))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            // Room for a thinking model's hidden tokens as well as the short JSON reply.
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 4096).put("responseMimeType", "application/json"))
            .toString()
    }

    /** The text of the model's reply, its parts joined. */
    fun replyText(response: String): String = runCatching {
        val parts = JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        buildString { if (parts != null) for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty()) }
    }.getOrDefault("")

    suspend fun estimate(context: Context, name: String, description: String, store: String, photoPaths: List<String>): Result<FoodEstimate> =
        withContext(Dispatchers.IO) {
            val key = AiKeyStore.read(context, AiProvider.GEMINI)
                ?: return@withContext Result.failure(Exception("No Gemini key is saved. Add one under AI Coach in Settings, with Google Gemini chosen."))
            runCatching {
                val photos = photoPaths.take(MAX_PHOTOS).mapNotNull { path -> runCatching { android.util.Base64.encodeToString(File(path).readBytes(), android.util.Base64.NO_WRAP) }.getOrNull() }
                val request = Request.Builder()
                    .url("${AiProvider.GEMINI.endpoint}/${AiProvider.GEMINI.defaultModel}:generateContent")
                    .addHeader("x-goog-api-key", key)
                    .addHeader("content-type", "application/json")
                    .post(body(name, description, store, photos).toRequestBody(JSON))
                    .build()
                http.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code !in 200..299) {
                        val reason = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                        throw Exception("Gemini answered ${resp.code}." + if (reason.isNotBlank()) " ${reason.take(160)}" else "")
                    }
                    FoodLogic.parseEstimate(replyText(text)) ?: throw Exception("Gemini's reply had no usable figures. Add a clearer photo or more detail and try again.")
                }
            }
        }
}
