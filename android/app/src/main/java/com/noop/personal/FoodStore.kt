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

    /** Each starting dish is added once, when a build first carries it; deleting one afterwards sticks. */
    fun dishes(): List<Dish> {
        val offered = prefs.getStringSet("seededIds", null) ?: if (prefs.getBoolean("seeded", false)) FoodLogic.FIRST_SEED_IDS else emptySet()
        val fresh = FoodLogic.newSeeds(offered)
        if (fresh.isNotEmpty() || !prefs.contains("seededIds")) {
            prefs.edit().putString("dishes", FoodLogic.encodeDishes(FoodLogic.decodeDishes(prefs.getString("dishes", null)) + fresh))
                .putStringSet("seededIds", offered + fresh.map { it.id }).putBoolean("seeded", true).apply()
        }
        // A starting dish saved by an earlier build is brought up to its current recipe, unless the wearer edited it.
        return FoodLogic.decodeDishes(prefs.getString("dishes", null)).map { FoodLogic.refreshed(it) }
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

    /** What each supplement in the stack contains, by its id, as last worked out. */
    fun supplementContents(): Map<String, SupplementContent> = FoodNutrients.decodeSupplements(prefs.getString("supplements", null))

    fun saveSupplementContents(map: Map<String, SupplementContent>) = prefs.edit().putString("supplements", FoodNutrients.encodeSupplements(map)).apply()

    fun goals(): FoodGoals = FoodLogic.decodeGoals(prefs.getString("goals", null))

    fun saveGoals(goals: FoodGoals) = prefs.edit().putString("goals", FoodLogic.encodeGoals(goals)).apply()

    fun entries(): List<FoodEntry> = FoodLogic.decodeEntries(prefs.getString("entries", null))

    fun add(entry: FoodEntry) = prefs.edit().putString("entries", FoodLogic.encodeEntries(entries() + entry)).apply()

    fun replace(old: FoodEntry, new: FoodEntry) = prefs.edit().putString("entries", FoodLogic.encodeEntries(entries() - old + new)).apply()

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
 * Asks the AI Coach's provider to estimate one portion's nutrition from a description and photos.
 *
 * This is the fork's second use of the network (the first is map tiles under a route). It runs only
 * when the wearer taps the estimate button, sends only the text and photos of that one dish, and goes
 * to whichever provider, model and key the AI Coach is set up with. Nothing else leaves the phone.
 */
object FoodEstimator {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
    private val JSON = "application/json".toMediaType()
    const val MAX_PHOTOS = 3

    /** The provider the AI Coach uses, when it is ready to be called: a key is saved, or it is a custom server with an address. */
    fun provider(context: Context): AiProvider? {
        val provider = AiKeyStore.readProvider(context)
        val ready = if (provider == AiProvider.CUSTOM) AiKeyStore.readCustomBaseUrl(context).isNotBlank() else AiKeyStore.read(context, provider) != null
        return provider.takeIf { ready }
    }

    /** Google's shape. Pure, so it can be tested. [photos] are base64 JPEGs. */
    fun geminiBody(instruction: String, text: String, photos: List<String>): String {
        val parts = JSONArray().put(JSONObject().put("text", text))
        for (p in photos.take(MAX_PHOTOS)) parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", p)))
        return JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            // Room for a thinking model's hidden tokens as well as the short JSON reply.
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 8192).put("responseMimeType", "application/json"))
            .toString()
    }

    /**
     * OpenAI's chat shape, also spoken by custom servers. No temperature and no token cap are sent:
     * OpenAI's newer models reject the classic forms of both, and the reply is a few lines of JSON.
     * [jsonMode] asks for a JSON object; it is left out for a custom server, which may not know it.
     */
    fun openAiBody(model: String, instruction: String, text: String, photos: List<String>, jsonMode: Boolean): String {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
        for (p in photos.take(MAX_PHOTOS)) {
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$p")))
        }
        val body = JSONObject().put("model", model).put(
            "messages",
            JSONArray().put(JSONObject().put("role", "system").put("content", instruction)).put(JSONObject().put("role", "user").put("content", content)),
        )
        if (jsonMode) body.put("response_format", JSONObject().put("type", "json_object"))
        return body.toString()
    }

    /** Anthropic's shape: photos first, then the text. */
    fun anthropicBody(model: String, instruction: String, text: String, photos: List<String>): String {
        val content = JSONArray()
        for (p in photos.take(MAX_PHOTOS)) {
            content.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", p)))
        }
        content.put(JSONObject().put("type", "text").put("text", text))
        return JSONObject().put("model", model).put("max_tokens", 4096).put("system", instruction)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content))).toString()
    }

    /** The text of the model's reply, whichever provider's shape it came in. Empty when there is none. */
    fun replyText(provider: AiProvider, response: String): String = runCatching {
        val o = JSONObject(response)
        when (provider) {
            AiProvider.GEMINI -> {
                val parts = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                buildString { if (parts != null) for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty()) }
            }
            AiProvider.ANTHROPIC -> {
                val blocks = o.optJSONArray("content")
                buildString { if (blocks != null) for (i in 0 until blocks.length()) append(blocks.optJSONObject(i)?.optString("text").orEmpty()) }
            }
            AiProvider.OPENAI, AiProvider.CUSTOM -> o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
        }
    }.getOrDefault("")

    /** A custom server's chat address from the address the wearer typed, which may or may not already end in the chat path. */
    fun customChatUrl(base: String): String = base.trim().trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" }

    /** One question to the coach's service: [instruction] and [text], with photos if any. Returns the reply's text, or throws with a reason fit to show. */
    private fun ask(context: Context, instruction: String, text: String, photoPaths: List<String>): Pair<AiProvider, String> {
        val provider = provider(context) ?: throw Exception("The AI Coach has no key saved. Add one under AI Coach in Settings and this will use it.")
        val key = AiKeyStore.read(context, provider)
        val model = AiKeyStore.readModel(context, provider)
        val photos = photoPaths.take(MAX_PHOTOS).mapNotNull { path -> runCatching { android.util.Base64.encodeToString(File(path).readBytes(), android.util.Base64.NO_WRAP) }.getOrNull() }
        val builder = Request.Builder().addHeader("content-type", "application/json")
        val body = when (provider) {
            AiProvider.GEMINI -> {
                builder.url("${provider.endpoint}/$model:generateContent").addHeader("x-goog-api-key", key!!)
                geminiBody(instruction, text, photos)
            }
            AiProvider.ANTHROPIC -> {
                builder.url(provider.endpoint).addHeader("x-api-key", key!!).addHeader("anthropic-version", "2023-06-01")
                anthropicBody(model, instruction, text, photos)
            }
            AiProvider.OPENAI -> {
                builder.url(provider.endpoint).addHeader("Authorization", "Bearer ${key!!}")
                openAiBody(model, instruction, text, photos, jsonMode = true)
            }
            AiProvider.CUSTOM -> {
                builder.url(customChatUrl(AiKeyStore.readCustomBaseUrl(context)))
                if (!key.isNullOrBlank()) {
                    when (AiKeyStore.readCustomAuthHeader(context)) {
                        com.noop.ai.CustomAiAuthHeader.BEARER -> builder.addHeader("Authorization", "Bearer $key")
                        com.noop.ai.CustomAiAuthHeader.X_API_KEY -> builder.addHeader("x-api-key", key)
                    }
                }
                openAiBody(model, instruction, text, photos, jsonMode = false)
            }
        }
        return http.newCall(builder.post(body.toRequestBody(JSON)).build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) {
                val reason = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                throw Exception("${provider.displayName} answered ${resp.code}." + if (reason.isNotBlank()) " ${reason.take(200)}" else "")
            }
            provider to replyText(provider, raw)
        }
    }

    suspend fun estimate(context: Context, name: String, description: String, store: String, photoPaths: List<String>): Result<FoodEstimate> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (provider, reply) = ask(context, FoodLogic.ESTIMATE_INSTRUCTION, FoodLogic.estimateRequest(name, description, store), photoPaths)
                FoodLogic.parseEstimate(reply) ?: throw Exception("${provider.displayName}'s reply had no usable figures. Add a clearer photo or more detail and try again.")
            }
        }

    /** Works out what each recipe ingredient line contains. Sends only the lines. */
    suspend fun ingredients(context: Context, lines: List<String>): Result<List<Ingredient>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (provider, reply) = ask(context, FoodRecipe.INSTRUCTION + FoodNutrients.KEY_LIST + ".", FoodRecipe.request(lines), emptyList())
                FoodRecipe.parse(reply, lines) ?: throw Exception("${provider.displayName}'s reply did not have usable figures for every line. Try again, or add the lines a few at a time.")
            }
        }

    /** Reads a supplement from photos of its label: its name, one serving, and what that serving contains. Sends only the photos. */
    suspend fun supplementLabel(context: Context, photoPaths: List<String>): Result<SupplementContent> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (provider, reply) = ask(context, FoodNutrients.LABEL_INSTRUCTION + FoodNutrients.KEY_LIST + ".", "Read this supplement's label.", photoPaths)
                FoodNutrients.parseLabel(reply) ?: throw Exception("${provider.displayName} could not read a supplement from that photo. Try a sharper photo of the label.")
            }
        }

    /** Works out what one dose of each item in the stack contains. Sends only the items' names and doses. */
    suspend fun supplements(context: Context, stack: List<Supplement>): Result<Map<String, SupplementContent>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (provider, reply) = ask(context, FoodNutrients.SUPPLEMENT_INSTRUCTION + FoodNutrients.KEY_LIST + ".", FoodNutrients.supplementRequest(stack), emptyList())
                FoodNutrients.parseSupplements(reply, stack) ?: throw Exception("${provider.displayName}'s reply could not be read. Try again.")
            }
        }
}
