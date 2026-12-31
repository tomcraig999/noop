package com.noop.personal

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** What a portion holds. Energy in kcal, the rest in grams. */
data class Macros(val kcal: Double, val protein: Double, val carbs: Double, val fat: Double, val fibre: Double) {
    operator fun plus(o: Macros) = Macros(kcal + o.kcal, protein + o.protein, carbs + o.carbs, fat + o.fat, fibre + o.fibre)
    operator fun times(f: Double) = Macros(kcal * f, protein * f, carbs * f, fat * f, fibre * f)

    /** Nothing negative, nothing absurd for one portion, and some energy. */
    val plausible: Boolean
        get() = listOf(kcal, protein, carbs, fat, fibre).all { it.isFinite() && it >= 0 } && kcal in 1.0..5000.0 &&
            protein <= 400 && carbs <= 800 && fat <= 400 && fibre <= 150

    companion object {
        val ZERO = Macros(0.0, 0.0, 0.0, 0.0, 0.0)
    }
}

enum class FoodSlot(val key: String, val label: String) {
    BREAKFAST("breakfast", "Breakfast"), LUNCH("lunch", "Lunch"), DINNER("dinner", "Dinner"), SNACK("snack", "Snack");

    /** The meal whose time a dish in this slot sets; a snack sets none. */
    val meal: Meal? get() = Meal.fromKey(key)

    companion object {
        fun fromKey(key: String?): FoodSlot? = entries.firstOrNull { it.key == key }
        fun of(meal: Meal): FoodSlot = fromKey(meal.key) ?: SNACK
    }
}

/**
 * A dish or product the wearer eats often, entered once. [macros] is for one normal portion.
 * [basis] says where the figures came from, so an estimate is never read as a measurement.
 */
data class Dish(
    val id: String,
    val name: String,
    val slots: Set<FoodSlot>,
    val macros: Macros,
    val description: String = "",
    val store: String = "",
    val basis: String = "",
    val photos: List<String> = emptyList(),
    /** The finer breakdown of one portion, keyed as in [FoodNutrients.ALL]. Empty until it has been estimated. */
    val detail: Map<String, Double> = emptyMap(),
    /** The [FoodNutrients.VERSION] the breakdown was worked out under; 0 when there is none. */
    val detailVersion: Int = if (detail.isEmpty()) 0 else FoodNutrients.VERSION,
    /** Ingredients added to the recipe one by one. Their share is already inside [macros] and [detail]. */
    val ingredients: List<Ingredient> = emptyList(),
    /** How many portions the recipe's quantities make; an added ingredient is divided by this. */
    val makes: Double = 1.0,
)

/**
 * One ingredient line of a recipe as the wearer wrote it ("5 strawberries"), with an estimate of what
 * that whole amount contains. Kept so the line can be taken out again by the same figures it went in with.
 */
data class Ingredient(val text: String, val macros: Macros, val detail: Map<String, Double> = emptyMap())

/** A dish's figures for one portion, as the editor holds them while ingredients come and go. */
data class RecipeFigures(val macros: Macros, val detail: Map<String, Double>)

/** Adding and removing recipe ingredients, as arithmetic on one portion's figures. */
object FoodRecipe {
    const val MAX_LINES = 25
    const val MAX_LINE = 80
    const val MIN_MAKES = 0.25
    const val MAX_MAKES = 100.0

    /** The portions a recipe makes, from what was typed; one when blank or out of range. */
    fun makes(text: String): Double =
        text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in MIN_MAKES..MAX_MAKES } ?: 1.0

    /** The lines worth sending: trimmed, not blank, capped in length and number. */
    fun lines(text: String): List<String> =
        text.lines().map { it.trim().take(MAX_LINE) }.filter { it.isNotEmpty() }.take(MAX_LINES)

    private fun shift(m: Macros, by: Macros, times: Double) = Macros(
        (m.kcal + by.kcal * times).coerceAtLeast(0.0), (m.protein + by.protein * times).coerceAtLeast(0.0),
        (m.carbs + by.carbs * times).coerceAtLeast(0.0), (m.fat + by.fat * times).coerceAtLeast(0.0),
        (m.fibre + by.fibre * times).coerceAtLeast(0.0),
    )

    private fun shift(d: Map<String, Double>, by: Map<String, Double>, times: Double): Map<String, Double> =
        (d.keys + by.keys).associateWith { ((d[it] ?: 0.0) + (by[it] ?: 0.0) * times).coerceAtLeast(0.0) }

    /**
     * One portion's figures after [times] portions' worth of [ingredients] is added (negative takes it
     * out). The finer breakdown moves with the ingredients only when it is complete either way: the
     * dish already has one, or [fromNothing] says the dish is built from ingredients alone. A dish with
     * typed figures and no breakdown keeps none, since part of a breakdown would read as the whole.
     */
    fun moved(now: RecipeFigures, ingredients: List<Ingredient>, times: Double, fromNothing: Boolean): RecipeFigures {
        val carriesDetail = now.detail.isNotEmpty() || fromNothing
        return ingredients.fold(now) { f, i ->
            RecipeFigures(shift(f.macros, i.macros, times), if (carriesDetail) shift(f.detail, i.detail, times) else f.detail)
        }
    }

    fun added(now: RecipeFigures, ingredients: List<Ingredient>, makes: Double, fromNothing: Boolean): RecipeFigures =
        moved(now, ingredients, 1.0 / makes, fromNothing)

    fun removed(now: RecipeFigures, ingredient: Ingredient, makes: Double): RecipeFigures =
        moved(now, listOf(ingredient), -1.0 / makes, fromNothing = false)

    /** The same recipe divided into a different number of portions: only the added ingredients' share changes. */
    fun remade(now: RecipeFigures, ingredients: List<Ingredient>, from: Double, to: Double): RecipeFigures =
        moved(now, ingredients, 1.0 / to - 1.0 / from, fromNothing = false)

    const val INSTRUCTION =
        "You estimate the nutrition of recipe ingredients for a personal food diary. You are given numbered ingredient " +
            "lines, each normally with an amount. For each line estimate what that WHOLE amount contains, from typical " +
            "food composition data, taking it as raw and uncooked unless the line says cooked, tinned, drained or dried. " +
            "If a line gives no amount, assume a typical amount for one home recipe. Reply with JSON only: an object with " +
            "one key, ingredients, an array holding one object per line in the same order. Each object has: name (the " +
            "ingredient and the amount you assumed, in a few words), kcal, protein_g, carbs_g, fat_g, fibre_g (numbers " +
            "for the whole amount on that line), and detail: an object giving for that same whole amount your best " +
            "estimate of each of the keys below. Every value is a number in the unit its key ends with (g, mg, or ug " +
            "for micrograms). methionine_cysteine_g is methionine plus cysteine together, and phenylalanine_tyrosine_g " +
            "is phenylalanine plus tyrosine together. Use 0 where the food has none. Keys: "

    fun request(lines: List<String>): String = lines.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n")

    /** An amount of one ingredient: nothing negative, and no more than a large batch could hold. Water is a fair answer. */
    private fun fits(m: Macros) = listOf(m.kcal, m.protein, m.carbs, m.fat, m.fibre).all { it.isFinite() && it >= 0 } &&
        m.kcal <= 20000 && m.protein <= 1500 && m.carbs <= 3000 && m.fat <= 2000 && m.fibre <= 600

    /**
     * Reads the reply against the lines sent. Null unless there is exactly one usable answer per line,
     * so a line is never given another line's figures. Each ingredient keeps the wearer's own wording.
     */
    fun parse(reply: String, lines: List<String>): List<Ingredient>? = try {
        val o = JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
        val a = o.getJSONArray("ingredients")
        if (a.length() != lines.size || lines.isEmpty()) null
        else lines.mapIndexed { i, line ->
            val x = a.getJSONObject(i)
            fun n(key: String): Double = x.optDouble(key, Double.NaN)
            val m = Macros(n("kcal"), n("protein_g"), n("carbs_g"), n("fat_g"), n("fibre_g").let { if (it.isNaN()) 0.0 else it })
            if (!fits(m)) return null
            Ingredient(line, m, FoodNutrients.sane(FoodNutrients.read(x.optJSONObject("detail")), m, FoodNutrients.FOOD_MAX_TIMES * 4))
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * One thing eaten: when (epoch seconds), what, and how many of the dish's portions ([amount]: 1 is one
 * portion, 0.5 half of one). [macros] is for the amount eaten and is kept as eaten, so editing a dish
 * later does not rewrite history.
 */
data class FoodEntry(val at: Long, val dishId: String, val name: String, val slot: FoodSlot, val amount: Double, val macros: Macros)

/** A day's food added up. */
data class FoodDay(val total: Macros, val entries: List<FoodEntry>) {
    /** Share of the day's energy from protein, carbohydrate and fat, in whole percent that sum to 100. Null with nothing eaten. */
    val split: Triple<Int, Int, Int>? get() = FoodLogic.split(total)
}

/**
 * Daily amounts the wearer has chosen to aim for. Each is optional and none is set until they set it:
 * the app does not pick a target for anyone.
 */
data class FoodGoals(val kcal: Double? = null, val protein: Double? = null, val carbs: Double? = null, val fat: Double? = null, val fibre: Double? = null) {
    val any: Boolean get() = listOf(kcal, protein, carbs, fat, fibre).any { it != null }
}

/** One goal against the day so far. */
data class GoalProgress(val label: String, val unit: String, val eaten: Double, val goal: Double) {
    /** How full the bar is, held between empty and full. */
    val fraction: Float get() = (eaten / goal).coerceIn(0.0, 1.0).toFloat()
    val text: String
        get() {
            val left = goal - eaten
            val tail = when {
                left > 0.5 -> "${FoodLogic.whole(left)} to go"
                left < -0.5 -> "${FoodLogic.whole(-left)} over"
                else -> "reached"
            }
            return "${FoodLogic.whole(eaten)} of ${FoodLogic.whole(goal)} $unit, $tail"
        }
}

/** What the estimate came back with. */
data class FoodEstimate(val name: String, val macros: Macros, val basis: String, val detail: Map<String, Double> = emptyMap())

object FoodLogic {
    const val PROTEIN_KCAL = 4.0
    const val CARB_KCAL = 4.0
    const val FAT_KCAL = 9.0
    const val MAX_DISHES = 200
    const val MAX_ENTRIES = 5000

    /** Energy share by macronutrient. The three shares are of the energy the macros account for, and sum to 100. */
    fun split(m: Macros): Triple<Int, Int, Int>? {
        val p = m.protein * PROTEIN_KCAL
        val c = m.carbs * CARB_KCAL
        val f = m.fat * FAT_KCAL
        val sum = p + c + f
        if (sum <= 0) return null
        val protein = (p / sum * 100).roundToInt()
        val fat = (f / sum * 100).roundToInt()
        return Triple(protein, 100 - protein - fat, fat)
    }

    fun day(entries: List<FoodEntry>, day: String, zone: ZoneId): FoodDay {
        val mine = entries.filter { Instant.ofEpochSecond(it.at).atZone(zone).toLocalDate().toString() == day }.sortedBy { it.at }
        return FoodDay(mine.fold(Macros.ZERO) { a, e -> a + e.macros }, mine)
    }

    fun proteinPerKg(total: Macros, weightKg: Double?): Double? = weightKg?.takeIf { it > 20 }?.let { total.protein / it }

    /** The goals that are set, each against the day's total, in a fixed order. */
    fun progress(total: Macros, goals: FoodGoals): List<GoalProgress> = listOfNotNull(
        goals.kcal?.let { GoalProgress("Energy", "kcal", total.kcal, it) },
        goals.protein?.let { GoalProgress("Protein", "g", total.protein, it) },
        goals.carbs?.let { GoalProgress("Carbs", "g", total.carbs, it) },
        goals.fat?.let { GoalProgress("Fat", "g", total.fat, it) },
        goals.fibre?.let { GoalProgress("Fibre", "g", total.fibre, it) },
    )

    /** A goal as typed: blank clears it, and anything that is not a sensible daily amount is refused (null result, false flag). */
    fun parseGoal(text: String, max: Double): Pair<Double?, Boolean> {
        if (text.isBlank()) return null to true
        val v = text.trim().replace(',', '.').toDoubleOrNull()
        return if (v != null && v > 0 && v <= max) v to true else null to false
    }

    fun encodeGoals(g: FoodGoals): String = JSONObject().apply {
        g.kcal?.let { put("kcal", it) }; g.protein?.let { put("p", it) }; g.carbs?.let { put("c", it) }; g.fat?.let { put("f", it) }; g.fibre?.let { put("fi", it) }
    }.toString()

    fun decodeGoals(text: String?): FoodGoals = try {
        val o = JSONObject(text ?: "{}")
        fun n(k: String): Double? = if (o.has(k)) o.getDouble(k).takeIf { it > 0 } else null
        FoodGoals(n("kcal"), n("p"), n("c"), n("f"), n("fi"))
    } catch (_: Exception) {
        FoodGoals()
    }

    /**
     * The snack to suggest: only when the wearer has set a protein goal and the day is short of it, the
     * snack of theirs that gives the most protein for its energy. With no protein goal, nothing is suggested.
     */
    fun snackSuggestion(dishes: List<Dish>, total: Macros, proteinGoal: Double?): Pair<Dish, Double>? {
        val short = (proteinGoal ?: return null) - total.protein
        if (short < 5) return null
        val best = dishes.filter { FoodSlot.SNACK in it.slots && it.macros.kcal > 0 && it.macros.protein >= 3 }
            .maxByOrNull { it.macros.protein / it.macros.kcal } ?: return null
        return best to short
    }

    /** The dishes offered for a slot: that slot's own first, in the order they were entered. */
    fun dishesFor(dishes: List<Dish>, slot: FoodSlot): List<Dish> = dishes.filter { slot in it.slots }

    const val MIN_AMOUNT = 0.25
    const val MAX_AMOUNT = 6.0
    const val AMOUNT_STEP = 0.25

    fun entry(dish: Dish, slot: FoodSlot, amount: Double, at: Long): FoodEntry {
        val a = amount.coerceIn(MIN_AMOUNT, MAX_AMOUNT)
        return FoodEntry(at, dish.id, dish.name, slot, a, dish.macros * a)
    }

    fun stepAmount(amount: Double, up: Boolean): Double = (amount + if (up) AMOUNT_STEP else -AMOUNT_STEP).coerceIn(MIN_AMOUNT, MAX_AMOUNT)

    /** "1", "1.5", "0.25": the number of portions as it is shown. */
    fun amountText(amount: Double): String = if (amount % 1.0 == 0.0) amount.toInt().toString() else amount.toString().trimEnd('0')

    /** "1 portion", "half a portion", "1.5 portions". */
    fun amountPhrase(amount: Double): String = when (amount) {
        1.0 -> "1 portion"
        0.5 -> "half a portion"
        0.25 -> "a quarter of a portion"
        else -> "${amountText(amount)} portions"
    }

    /** Where a dish is logged when the wearer has not said: the meal that fits the time if the dish is offered there, else the first place it is offered. */
    fun slotFor(dish: Dish, minute: Int): FoodSlot = slotAt(minute).takeIf { it in dish.slots } ?: (FoodSlot.entries.firstOrNull { it in dish.slots } ?: FoodSlot.SNACK)

    /** The slot a snack or meal eaten at this minute of the day most likely belongs to, for the default choice. */
    fun slotAt(minute: Int): FoodSlot = when {
        minute < 10 * 60 + 30 -> FoodSlot.BREAKFAST
        minute < 14 * 60 -> FoodSlot.LUNCH
        else -> FoodSlot.DINNER
    }

    /**
     * Which part of the energy ring a tap landed on. [dx] and [dy] are from the ring's centre; the ring
     * starts at the top and runs clockwise through protein, carbohydrate and fat in [shares] percent.
     */
    fun ringSector(dx: Float, dy: Float, shares: List<Int>?): NutrientGroup? {
        if (shares == null || shares.size != 3) return null
        // Degrees clockwise from straight up.
        val angle = ((Math.toDegrees(kotlin.math.atan2(dx.toDouble(), -dy.toDouble())) % 360) + 360) % 360
        val percent = angle / 360.0 * 100.0
        return when {
            percent < shares[0] -> NutrientGroup.PROTEIN
            percent < shares[0] + shares[1] -> NutrientGroup.CARBS
            else -> NutrientGroup.FAT
        }
    }

    /** Epoch seconds for [minute] of the day on [day]. */
    fun atMinute(day: java.time.LocalDate, minute: Int, zone: ZoneId): Long = day.atStartOfDay(zone).toEpochSecond() + minute.coerceIn(0, 24 * 60 - 1) * 60L

    fun minuteOf(at: Long, zone: ZoneId): Int = Instant.ofEpochSecond(at).atZone(zone).toLocalTime().toSecondOfDay() / 60

    /** The same entry moved to [minute] of its own day. Its food and figures are untouched. */
    fun retime(entry: FoodEntry, minute: Int, zone: ZoneId): FoodEntry =
        entry.copy(at = atMinute(Instant.ofEpochSecond(entry.at).atZone(zone).toLocalDate(), minute, zone))

    /** A time today cannot be later than now: something eaten "at 15:00" at 11:49 is a slip, so it is held at now. */
    fun notAfterNow(minute: Int, nowMinute: Int): Int = minute.coerceAtMost(nowMinute)

    fun whole(v: Double): String = v.roundToInt().toString()

    fun line(m: Macros): String = "${whole(m.kcal)} kcal · protein ${whole(m.protein)} g · carbs ${whole(m.carbs)} g · fat ${whole(m.fat)} g"

    // ---- storage ----

    private fun macros(o: JSONObject) = Macros(o.optDouble("kcal", 0.0), o.optDouble("p", 0.0), o.optDouble("c", 0.0), o.optDouble("f", 0.0), o.optDouble("fi", 0.0))

    private fun put(o: JSONObject, m: Macros) = o.put("kcal", m.kcal).put("p", m.protein).put("c", m.carbs).put("f", m.fat).put("fi", m.fibre)

    fun encodeDishes(dishes: List<Dish>): String = JSONArray().apply {
        for (d in dishes.takeLast(MAX_DISHES)) put(
            put(JSONObject(), d.macros).put("id", d.id).put("name", d.name).put("slots", JSONArray(d.slots.map { it.key }))
                .put("desc", d.description).put("store", d.store).put("basis", d.basis).put("photos", JSONArray(d.photos))
                .put("detail", FoodNutrients.write(d.detail)).put("dv", d.detailVersion).put("makes", d.makes)
                .put("ing", JSONArray().apply { for (i in d.ingredients) put(put(JSONObject(), i.macros).put("t", i.text).put("detail", FoodNutrients.write(i.detail))) }),
        )
    }.toString()

    fun decodeDishes(text: String?): List<Dish> = try {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val slots = o.optJSONArray("slots")?.let { s -> (0 until s.length()).mapNotNull { FoodSlot.fromKey(s.optString(it)) } }.orEmpty().toSet()
            val photos = o.optJSONArray("photos")?.let { p -> (0 until p.length()).map { p.optString(it) } }.orEmpty()
            val id = o.optString("id")
            if (id.isEmpty() || slots.isEmpty()) null
            else {
                val detail = FoodNutrients.read(o.optJSONObject("detail"))
                // A breakdown stored before versions were recorded was worked out under the first list.
                val ingredients = o.optJSONArray("ing")?.let { g ->
                    (0 until g.length()).mapNotNull { n -> g.optJSONObject(n)?.let { Ingredient(it.optString("t"), macros(it), FoodNutrients.read(it.optJSONObject("detail"))) } }
                }.orEmpty()
                val makes = o.optDouble("makes", 1.0).takeIf { it in FoodRecipe.MIN_MAKES..FoodRecipe.MAX_MAKES } ?: 1.0
                Dish(id, o.optString("name"), slots, macros(o), o.optString("desc"), o.optString("store"), o.optString("basis"), photos, detail, if (detail.isEmpty()) 0 else o.optInt("dv", 1), ingredients, makes)
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun encodeEntries(entries: List<FoodEntry>): String = JSONArray().apply {
        for (e in entries.sortedBy { it.at }.takeLast(MAX_ENTRIES)) put(
            put(JSONObject(), e.macros).put("at", e.at).put("dish", e.dishId).put("name", e.name).put("slot", e.slot.key).put("amount", e.amount),
        )
    }.toString()

    fun decodeEntries(text: String?): List<FoodEntry> = try {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val slot = FoodSlot.fromKey(o.optString("slot")) ?: return@mapNotNull null
            // Build 54 and 55 stored a named size; it reads back as the amount it stood for.
            val amount = if (o.has("amount")) o.getDouble("amount") else when (o.optString("portion")) { "small" -> 0.75; "large" -> 1.5; else -> 1.0 }
            FoodEntry(o.getLong("at"), o.optString("dish"), o.optString("name"), slot, amount, macros(o))
        }
    } catch (_: Exception) {
        emptyList()
    }

    // ---- the dishes the app starts with ----

    /**
     * The wearer's breakfast as he described it, worked out from standard food-composition tables
     * (USDA FoodData Central values per 100 g, rounded). Quantities by volume were converted at the
     * usual densities, so the totals are an estimate of the recipe, not a measurement of a bowl.
     */
    private const val PORRIDGE_REST =
        "half a cup of water, a quarter cup of unsweetened soy milk, a quarter teaspoon of cinnamon, 2 tbsp wheat germ, " +
            "1 tbsp flaxseed, 1 tsp dried parsley, 1 tbsp walnuts, 1 tsp beetroot powder, 1 tsp pomegranate, 1 tbsp raisins, " +
            "5 strawberries, a quarter cup of blueberries, half a cup of caldo verde greens"
    private const val TABLES = "Energy, protein, carbs, fat and fibre worked out from standard food tables for the recipe as written. The finer breakdown is an AI estimate from typical food composition, for the raw ingredients."

    /**
     * Figures a starting dish had in an earlier build. A stored copy that still carries one of these has
     * not been edited by the wearer, so it is brought up to the current recipe; an edited one is left alone.
     */
    val SEED_BEFORE: Map<String, List<Macros>> = mapOf(
        // Before the strawberries, blueberries and greens were added (builds 54 to 58).
        "seed-amaranth-porridge" to listOf(Macros(397.0, 15.4, 54.7, 15.0, 10.2)),
        "seed-oat-groat-porridge" to listOf(Macros(398.0, 16.7, 53.9, 14.8, 11.9)),
    )

    /** The starting dishes of the first food build. An install that was seeded before ids were recorded has exactly these. */
    val FIRST_SEED_IDS: Set<String> = setOf("seed-amaranth-porridge", "seed-oat-groat-porridge", "seed-broccoli-cauliflower-bean-soup")

    /**
     * The starting dishes still to be added to a stored list: those never offered to it before. [offered]
     * is every starting dish's id that has been added at some point, so one the wearer deleted stays deleted.
     */
    fun newSeeds(offered: Set<String>): List<Dish> = SEED.filter { it.id !in offered }

    /** A stored dish brought up to date with its starting recipe, when it is an unedited earlier version of it. Photos and slots are kept. */
    fun refreshed(stored: Dish): Dish {
        val seed = SEED.firstOrNull { it.id == stored.id } ?: return stored
        // The batch size is part of the starting recipe. It reaches a stored copy until the wearer adds to it.
        val stored = if (stored.ingredients.isEmpty() && stored.makes == 1.0 && seed.makes != 1.0) stored.copy(makes = seed.makes) else stored
        return when {
            SEED_BEFORE[stored.id].orEmpty().any { it == stored.macros } ->
                stored.copy(macros = seed.macros, description = seed.description, basis = seed.basis, detail = seed.detail, detailVersion = FoodNutrients.VERSION)
            // Same recipe as the current one, but its breakdown is missing or predates the current list.
            stored.detail.isEmpty() || (stored.macros == seed.macros && stored.detailVersion < FoodNutrients.VERSION) ->
                stored.copy(detail = seed.detail, detailVersion = FoodNutrients.VERSION)
            else -> stored
        }
    }

    val SEED: List<Dish> = listOf(
        Dish(
            "seed-amaranth-porridge", "Amaranth porridge", setOf(FoodSlot.BREAKFAST),
            Macros(kcal = 449.0, protein = 17.1, carbs = 66.2, fat = 15.8, fibre = 13.7),
            description = "A quarter cup of amaranth, pressure cooked, with $PORRIDGE_REST.", basis = TABLES,
            detail = mapOf(
                "histidine_g" to 0.42, "isoleucine_g" to 0.71, "leucine_g" to 1.06, "lysine_g" to 0.88,
                "methionine_cysteine_g" to 0.58, "phenylalanine_tyrosine_g" to 1.24, "threonine_g" to 0.65, "tryptophan_g" to 0.21,
                "valine_g" to 0.81, "glycine_g" to 1.25, "arginine_g" to 1.3, "saturated_g" to 1.98, "monounsaturated_g" to 2.78, "polyunsaturated_g" to 9.38,
                "omega3_g" to 3.22, "omega6_g" to 6.08, "sugars_g" to 15.96, "vitamin_a_ug" to 133.65,
                "thiamin_mg" to 0.58, "riboflavin_mg" to 0.39, "niacin_mg" to 2.54, "vitamin_b6_mg" to 0.68,
                "folate_ug" to 147.7, "vitamin_b12_ug" to 0.2, "vitamin_c_mg" to 73.22, "vitamin_d_ug" to 0.6,
                "vitamin_e_mg" to 3.61, "vitamin_k_ug" to 150.26, "calcium_mg" to 284.18, "iron_mg" to 7.19,
                "magnesium_mg" to 241.24, "zinc_mg" to 4.18, "potassium_mg" to 886.61, "selenium_ug" to 22.38,
                "iodine_ug" to 5.0, "salt_g" to 0.1,
            ),
        ),
        Dish(
            "seed-oat-groat-porridge", "Oat groat porridge", setOf(FoodSlot.BREAKFAST),
            Macros(kcal = 450.0, protein = 18.4, carbs = 65.4, fat = 15.6, fibre = 15.4),
            description = "A quarter cup of oat groats, pressure cooked, with $PORRIDGE_REST.", basis = TABLES,
            detail = mapOf(
                "histidine_g" to 0.42, "isoleucine_g" to 0.76, "leucine_g" to 1.28, "lysine_g" to 0.84,
                "methionine_cysteine_g" to 0.67, "phenylalanine_tyrosine_g" to 1.4, "threonine_g" to 0.66, "tryptophan_g" to 0.24,
                "valine_g" to 0.94, "glycine_g" to 0.9, "arginine_g" to 1.38, "saturated_g" to 1.88, "monounsaturated_g" to 3.28, "polyunsaturated_g" to 9.58,
                "omega3_g" to 3.29, "omega6_g" to 6.18, "sugars_g" to 16.56, "vitamin_a_ug" to 98.65,
                "thiamin_mg" to 0.74, "riboflavin_mg" to 0.36, "niacin_mg" to 2.68, "vitamin_b6_mg" to 0.45,
                "folate_ug" to 128.7, "vitamin_b12_ug" to 0.2, "vitamin_c_mg" to 72.12, "vitamin_d_ug" to 0.6,
                "vitamin_e_mg" to 3.71, "vitamin_k_ug" to 150.86, "calcium_mg" to 245.18, "iron_mg" to 5.79,
                "magnesium_mg" to 198.24, "zinc_mg" to 4.58, "potassium_mg" to 809.61, "selenium_ug" to 28.58,
                "iodine_ug" to 2.0, "salt_g" to 0.1,
            ),
        ),
        // A fifth of the batch. Taken as: a medium cauliflower (about 590 g) and broccoli head (about 450 g),
        // two 10 g stock cubes, two cups of shredded caldo verde greens, two cups of cooked beans, unsweetened soy milk.
        Dish(
            "seed-broccoli-cauliflower-bean-soup", "Broccoli, cauliflower and bean soup", setOf(FoodSlot.LUNCH),
            Macros(kcal = 196.0, protein = 14.1, carbs = 32.5, fat = 2.9, fibre = 10.6),
            description = "2 cups from a batch of about 10 cups: 1 cauliflower, 1 broccoli head, 2 vegetable stock cubes, 2 cups caldo verde greens, " +
                "2 cups cooked cannellini beans, 1 cup soya milk, 6 cups water.",
            basis = TABLES,
            detail = mapOf(
                "histidine_g" to 0.37, "isoleucine_g" to 0.57, "leucine_g" to 1.0, "lysine_g" to 0.88,
                "methionine_cysteine_g" to 0.33, "phenylalanine_tyrosine_g" to 0.97, "threonine_g" to 0.55, "tryptophan_g" to 0.16,
                "valine_g" to 0.73, "glycine_g" to 0.48, "arginine_g" to 0.84, "saturated_g" to 0.44, "monounsaturated_g" to 0.41, "polyunsaturated_g" to 1.39,
                "omega3_g" to 0.4, "omega6_g" to 0.99, "sugars_g" to 4.6, "vitamin_a_ug" to 190.0,
                "thiamin_mg" to 0.34, "riboflavin_mg" to 0.29, "niacin_mg" to 1.97, "vitamin_b6_mg" to 0.57,
                "folate_ug" to 263.0, "vitamin_b12_ug" to 0.0, "vitamin_c_mg" to 169.0, "vitamin_d_ug" to 0.0,
                "vitamin_e_mg" to 1.4, "vitamin_k_ug" to 215.0, "calcium_mg" to 241.0, "iron_mg" to 3.9,
                "magnesium_mg" to 100.0, "zinc_mg" to 1.8, "potassium_mg" to 1136.0, "selenium_ug" to 5.0,
                "iodine_ug" to 0.0, "salt_g" to 2.25,
            ),
            // A batch of about 10 cups, eaten 2 cups at a time.
            makes = 5.0,
        ),
        // Taken as: 40 g rocket, half a red pepper (60 g), a medium carrot (61 g), a third of a beetroot (27 g),
        // a celery stick (40 g), 13 g of low-salt soy sauce, a teaspoon each of olive oil (4.5 g) and honey (7 g), a 3 g garlic clove.
        Dish(
            "seed-rocket-salad", "Rocket, pepper and carrot salad", setOf(FoodSlot.LUNCH, FoodSlot.DINNER),
            Macros(kcal = 147.0, protein = 3.8, carbs = 22.7, fat = 5.2, fibre = 5.2),
            description = "40 g rocket (2 cups), half a red pepper, 1 carrot, a third of a beetroot, 1 celery stick, 1 tbsp rice vinegar, " +
                "three quarters of a tablespoon of low-salt soy sauce, 1 tsp olive oil, 1 tsp honey, 1 garlic clove.",
            basis = TABLES,
            detail = mapOf(
                "histidine_g" to 0.09, "isoleucine_g" to 0.16, "leucine_g" to 0.26, "lysine_g" to 0.22,
                "methionine_cysteine_g" to 0.11, "phenylalanine_tyrosine_g" to 0.28, "threonine_g" to 0.16, "tryptophan_g" to 0.05,
                "valine_g" to 0.21, "glycine_g" to 0.17, "arginine_g" to 0.27, "saturated_g" to 0.8, "monounsaturated_g" to 3.4, "polyunsaturated_g" to 0.8,
                "omega3_g" to 0.1, "omega6_g" to 0.7, "sugars_g" to 14.3, "vitamin_a_ug" to 709.0,
                "thiamin_mg" to 0.11, "riboflavin_mg" to 0.15, "niacin_mg" to 1.5, "vitamin_b6_mg" to 0.33,
                "folate_ug" to 122.0, "vitamin_b12_ug" to 0.0, "vitamin_c_mg" to 89.0, "vitamin_d_ug" to 0.0,
                "vitamin_e_mg" to 2.2, "vitamin_k_ug" to 69.0, "calcium_mg" to 110.0, "iron_mg" to 1.7,
                "magnesium_mg" to 52.0, "zinc_mg" to 0.7, "potassium_mg" to 718.0, "selenium_ug" to 1.1,
                "iodine_ug" to 2.0, "salt_g" to 1.2,
            ),
        ),
    )

    // ---- the estimate ----

    val ESTIMATE_INSTRUCTION: String =
        "You estimate the nutrition of one portion of a food for a personal food diary. You are given a description " +
            "and sometimes photos: a product's packaging, its nutrition label, or a plate of food. If a nutrition label " +
            "is readable, use its figures and scale them to the portion described; if no portion is described, use the " +
            "label's serving size, or a typical single serving. If there is no label, estimate from typical food " +
            "composition. Reply with JSON only, with these keys: name (a short name for the food), kcal, protein_g, " +
            "carbs_g, fat_g, fibre_g (numbers for ONE portion), and basis (one or two plain sentences saying the " +
            "portion you assumed and whether the figures come from a label or are an estimate)." +
            FoodNutrients.DETAIL_REQUEST + FoodNutrients.KEY_LIST + "."

    fun estimateRequest(name: String, description: String, store: String): String = buildString {
        append("Food: ").append(name.ifBlank { "not named" }).append('\n')
        if (description.isNotBlank()) append("Description and portion: ").append(description.trim()).append('\n')
        if (store.isNotBlank()) append("Bought at: ").append(store.trim()).append('\n')
    }

    /** Reads the model's reply. Accepts the JSON bare or inside a code fence; null when the figures are missing or implausible. */
    fun parseEstimate(reply: String): FoodEstimate? = try {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        val o = JSONObject(reply.substring(start, end + 1))
        fun n(key: String): Double = o.optDouble(key, Double.NaN)
        val m = Macros(n("kcal"), n("protein_g"), n("carbs_g"), n("fat_g"), n("fibre_g").let { if (it.isNaN()) 0.0 else it })
        if (m.plausible) FoodEstimate(o.optString("name").trim(), m, o.optString("basis").trim(), FoodNutrients.sane(FoodNutrients.read(o.optJSONObject("detail")), m, FoodNutrients.FOOD_MAX_TIMES)) else null
    } catch (_: Exception) {
        null
    }
}
