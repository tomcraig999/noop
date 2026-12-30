package com.noop.personal

import org.json.JSONObject

enum class NutrientGroup(val title: String) {
    PROTEIN("Protein: amino acids"),
    FAT("Fat: what kind"),
    CARBS("Carbohydrate: sugars and fibre"),
    VITAMINS("Vitamins"),
    MINERALS("Minerals"),
}

/**
 * One figure in the breakdown behind the energy ring. [perDay] is a published daily reference in
 * [unit]; [mgPerKg] is one that scales with body weight. A reference is something to read the figure
 * against. It is not a goal, and the wearer's own goals are separate.
 */
class Nutrient(val key: String, val label: String, val unit: String, val group: NutrientGroup, val perDay: Double? = null, val mgPerKg: Double? = null)

/** What one supplement in the stack contains per dose, and what that was worked out from. */
data class SupplementContent(val name: String, val dose: String, val detail: Map<String, Double>, val basis: String, val version: Int = FoodNutrients.VERSION)

/** A day's breakdown: every nutrient's total, the part of it that came from supplements, and what could not be counted. */
data class DayDetail(
    val totals: Map<String, Double>,
    val fromSupplements: Map<String, Double>,
    /** Foods eaten today whose dish has no breakdown yet, so they are missing from [totals]. */
    val foodsWithout: List<String>,
    /** Supplements ticked today whose contents have not been worked out, so they are missing too. */
    val supplementsWithout: List<String>,
    /** Foods eaten today whose breakdown was worked out before the list last grew: counted, but short of the newer figures. */
    val foodsOutdated: List<String> = emptyList(),
)

object FoodNutrients {
    private fun aa(key: String, label: String, mgPerKg: Double) = Nutrient(key, label, "g", NutrientGroup.PROTEIN, mgPerKg = mgPerKg)

    /**
     * References: for amino acids, the adult requirements in the WHO/FAO/UNU 2007 report (mg per kg of
     * body weight per day), which gives methionine with cysteine and phenylalanine with tyrosine as
     * pairs; for vitamins, minerals, saturates, sugars and salt, the daily reference intakes printed
     * on food labels in the EU (Regulation 1169/2011, Annex XIII).
     */
    val ALL: List<Nutrient> = listOf(
        aa("histidine_g", "Histidine", 10.0),
        aa("isoleucine_g", "Isoleucine", 20.0),
        aa("leucine_g", "Leucine", 39.0),
        aa("lysine_g", "Lysine", 30.0),
        aa("methionine_cysteine_g", "Methionine + cysteine", 15.0),
        aa("phenylalanine_tyrosine_g", "Phenylalanine + tyrosine", 25.0),
        aa("threonine_g", "Threonine", 15.0),
        aa("tryptophan_g", "Tryptophan", 4.0),
        aa("valine_g", "Valine", 26.0),
        // Not essential, so there is no requirement to set them against; shown as plain totals.
        Nutrient("glycine_g", "Glycine", "g", NutrientGroup.PROTEIN),
        Nutrient("arginine_g", "Arginine", "g", NutrientGroup.PROTEIN),
        Nutrient("saturated_g", "Saturated", "g", NutrientGroup.FAT, perDay = 20.0),
        Nutrient("monounsaturated_g", "Monounsaturated", "g", NutrientGroup.FAT),
        Nutrient("polyunsaturated_g", "Polyunsaturated", "g", NutrientGroup.FAT),
        Nutrient("omega3_g", "Omega-3", "g", NutrientGroup.FAT),
        Nutrient("omega6_g", "Omega-6", "g", NutrientGroup.FAT),
        Nutrient("sugars_g", "Sugars", "g", NutrientGroup.CARBS, perDay = 90.0),
        Nutrient("vitamin_a_ug", "Vitamin A", "µg", NutrientGroup.VITAMINS, perDay = 800.0),
        Nutrient("thiamin_mg", "B1 (thiamin)", "mg", NutrientGroup.VITAMINS, perDay = 1.1),
        Nutrient("riboflavin_mg", "B2 (riboflavin)", "mg", NutrientGroup.VITAMINS, perDay = 1.4),
        Nutrient("niacin_mg", "B3 (niacin)", "mg", NutrientGroup.VITAMINS, perDay = 16.0),
        Nutrient("vitamin_b6_mg", "B6", "mg", NutrientGroup.VITAMINS, perDay = 1.4),
        Nutrient("folate_ug", "Folate", "µg", NutrientGroup.VITAMINS, perDay = 200.0),
        Nutrient("vitamin_b12_ug", "B12", "µg", NutrientGroup.VITAMINS, perDay = 2.5),
        Nutrient("vitamin_c_mg", "Vitamin C", "mg", NutrientGroup.VITAMINS, perDay = 80.0),
        Nutrient("vitamin_d_ug", "Vitamin D", "µg", NutrientGroup.VITAMINS, perDay = 5.0),
        Nutrient("vitamin_e_mg", "Vitamin E", "mg", NutrientGroup.VITAMINS, perDay = 12.0),
        Nutrient("vitamin_k_ug", "Vitamin K", "µg", NutrientGroup.VITAMINS, perDay = 75.0),
        Nutrient("calcium_mg", "Calcium", "mg", NutrientGroup.MINERALS, perDay = 800.0),
        Nutrient("iron_mg", "Iron", "mg", NutrientGroup.MINERALS, perDay = 14.0),
        Nutrient("magnesium_mg", "Magnesium", "mg", NutrientGroup.MINERALS, perDay = 375.0),
        Nutrient("zinc_mg", "Zinc", "mg", NutrientGroup.MINERALS, perDay = 10.0),
        Nutrient("potassium_mg", "Potassium", "mg", NutrientGroup.MINERALS, perDay = 2000.0),
        Nutrient("selenium_ug", "Selenium", "µg", NutrientGroup.MINERALS, perDay = 55.0),
        Nutrient("iodine_ug", "Iodine", "µg", NutrientGroup.MINERALS, perDay = 150.0),
        Nutrient("salt_g", "Salt", "g", NutrientGroup.MINERALS, perDay = 6.0),
    )
    private val BY_KEY = ALL.associateBy { it.key }

    /**
     * Goes up whenever the list above gains a figure. A breakdown worked out under an earlier list lacks
     * the new figures, so it is flagged for working out again and never read as "this food has none".
     * 2: glycine and arginine added.
     */
    const val VERSION = 2

    fun of(group: NutrientGroup): List<Nutrient> = ALL.filter { it.group == group }

    /** The reference amount for one day, in the nutrient's own unit, or null when there is none (or the weight it needs is unknown). */
    fun reference(n: Nutrient, weightKg: Double?): Double? =
        n.perDay ?: n.mgPerKg?.let { perKg -> weightKg?.takeIf { it > 20 }?.let { perKg * it / 1000.0 } }

    fun referenceSource(group: NutrientGroup): String = when (group) {
        NutrientGroup.PROTEIN -> "The bars are against the WHO adult requirement for your body weight. That is a published minimum, not a goal."
        else -> "The bars are against the daily reference intakes printed on EU food labels. They are a yardstick, not a goal."
    }

    /** A figure as shown: whole numbers from 100 up, one decimal from 10, two below 1 where it would otherwise read as nothing. */
    fun format(value: Double, unit: String): String {
        val text = when {
            value >= 100 -> Math.round(value).toString()
            value >= 10 -> "%.0f".format(value)
            value >= 1 -> "%.1f".format(value)
            value > 0 -> "%.2f".format(value)
            else -> "0"
        }
        return "$text $unit"
    }

    /**
     * Reads a breakdown and keeps only what holds together. A figure that is negative, or larger than
     * the macro it is part of, is dropped; the amino acids are dropped together if they add up to more
     * protein than the food has, since one bad figure there makes the rest untrustworthy. [maxTimesReference]
     * is how many times its daily reference a vitamin or mineral may be: small for a food, large for a supplement.
     */
    fun sane(raw: Map<String, Double>, macros: Macros?, maxTimesReference: Double): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (n in ALL) {
            val v = raw[n.key] ?: continue
            if (!v.isFinite() || v < 0) continue
            val limit = when {
                n.group == NutrientGroup.VITAMINS || n.group == NutrientGroup.MINERALS -> (n.perDay ?: Double.MAX_VALUE) * maxTimesReference
                macros == null -> Double.MAX_VALUE
                n.group == NutrientGroup.FAT -> macros.fat * 1.15 + 0.2
                n.group == NutrientGroup.CARBS -> macros.carbs * 1.15 + 0.2
                else -> macros.protein * 0.3 + 0.1
            }
            if (v <= limit) out[n.key] = v
        }
        if (macros != null) {
            val amino = of(NutrientGroup.PROTEIN).mapNotNull { out[it.key] }.sum()
            if (amino > macros.protein * 0.75 + 0.2) of(NutrientGroup.PROTEIN).forEach { out.remove(it.key) }
        }
        return out
    }

    fun read(o: JSONObject?): Map<String, Double> {
        o ?: return emptyMap()
        val out = LinkedHashMap<String, Double>()
        for (n in ALL) if (o.has(n.key)) o.optDouble(n.key, Double.NaN).takeIf { it.isFinite() }?.let { out[n.key] = it }
        return out
    }

    fun write(detail: Map<String, Double>): JSONObject = JSONObject().apply { for ((k, v) in detail) if (BY_KEY.containsKey(k)) put(k, v) }

    /**
     * Adds up a day. Each food's breakdown is its dish's, times the amount eaten; a dish with no
     * breakdown (or one since deleted) is named in [DayDetail.foodsWithout] and left out, never guessed.
     * Supplements ticked that day add one dose each.
     */
    fun day(entries: List<FoodEntry>, dishes: List<Dish>, supplementsTaken: List<Pair<String, SupplementContent?>>): DayDetail {
        val byId = dishes.associateBy { it.id }
        val totals = HashMap<String, Double>()
        val supplements = HashMap<String, Double>()
        val foodsWithout = LinkedHashSet<String>()
        val foodsOutdated = LinkedHashSet<String>()
        for (e in entries) {
            val dish = byId[e.dishId]
            val detail = dish?.detail.orEmpty()
            if (detail.isEmpty()) { foodsWithout.add(e.name); continue }
            if (dish != null && dish.detailVersion < VERSION) foodsOutdated.add(e.name)
            for ((k, v) in detail) totals[k] = (totals[k] ?: 0.0) + v * e.amount
        }
        val supplementsWithout = ArrayList<String>()
        for ((name, content) in supplementsTaken) {
            if (content == null) { supplementsWithout.add(name); continue }
            for ((k, v) in content.detail) {
                totals[k] = (totals[k] ?: 0.0) + v
                supplements[k] = (supplements[k] ?: 0.0) + v
            }
        }
        return DayDetail(totals, supplements, foodsWithout.toList(), supplementsWithout, foodsOutdated.toList())
    }

    /**
     * One logged item's own breakdown: its dish's figures times the amount eaten. Empty when the dish
     * has no breakdown or has since been deleted.
     */
    fun forEntry(entry: FoodEntry, dishes: List<Dish>): Map<String, Double> =
        dishes.firstOrNull { it.id == entry.dishId }?.detail.orEmpty().mapValues { it.value * entry.amount }

    /** The keys as the estimate is asked for them, with the two amino-acid pairs spelled out. */
    val KEY_LIST: String = ALL.joinToString(", ") { it.key }

    const val DETAIL_REQUEST =
        " Also include detail: an object giving, for the same ONE portion, your best estimate of each of these from " +
            "typical food composition data, using the label wherever it states a figure. Every value is a number in the " +
            "unit its key ends with (g, mg, or ug for micrograms). methionine_cysteine_g is methionine plus cysteine " +
            "together, and phenylalanine_tyrosine_g is phenylalanine plus tyrosine together. Use 0 where the food has none. Keys: "

    // ---- supplements ----

    const val SUPPLEMENT_INSTRUCTION =
        "You are given a person's supplement stack: each item's name and the dose they take at one time. For each item, " +
            "say what one dose contains, in the keys listed. Use the dose as written. Where a dose names a compound " +
            "(for example magnesium glycinate 400 mg), work out the elemental amount of the nutrient and say so. Items that " +
            "contain none of the listed nutrients (creatine, ashwagandha, probiotics and the like) get an empty detail object. " +
            "Reply with JSON only: an object with one key, items, an array in the same order as given, each element an " +
            "object with id (as given), detail (an object using only the listed keys, numbers in the unit each key ends " +
            "with, where ug means micrograms; leave out keys that are zero) and basis (one short plain sentence on what " +
            "you assumed). Keys: "

    const val LABEL_INSTRUCTION =
        "You are shown photos of a food supplement's packaging: the front, the supplement facts panel, or both. Read what " +
            "it is and what one serving contains. Reply with JSON only, with these keys: name (the product's name with its " +
            "brand, at most 60 characters), dose (one serving exactly as the label gives it, such as 2 capsules or 1 scoop " +
            "(5 g), at most 40 characters), detail (an object giving what that ONE serving contains, using only the keys " +
            "listed, numbers in the unit each key ends with, where ug means micrograms; convert IU to micrograms or " +
            "milligrams; leave out anything the label does not state) and basis (one short plain sentence naming the " +
            "serving and the main contents you read). If the photos do not show a supplement, reply with an empty name. Keys: "

    const val MAX_NAME = 60
    const val MAX_DOSE = 40

    /** What a label photo gave: the name and serving as printed, and one serving's contents. Null when nothing usable was read. */
    fun parseLabel(reply: String): SupplementContent? = try {
        val o = JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
        val name = o.optString("name").trim().take(MAX_NAME)
        if (name.isEmpty()) null
        else SupplementContent(name, o.optString("dose").trim().take(MAX_DOSE), sane(read(o.optJSONObject("detail")), null, SUPPLEMENT_MAX_TIMES), o.optString("basis").trim())
    } catch (_: Exception) {
        null
    }

    /**
     * What to keep of a label's contents when the item is saved: they hold only if the dose saved is
     * the serving they were read for. A changed dose means a different amount, so nothing is kept and
     * the contents are worked out afresh later.
     */
    fun contentToKeep(read: SupplementContent?, savedName: String, savedDose: String): SupplementContent? =
        read?.takeIf { it.dose == savedDose }?.copy(name = savedName)

    fun supplementRequest(stack: List<Supplement>): String = stack.joinToString("\n") { "id ${it.id}: ${it.name.trim()}, dose: ${it.dose.trim().ifBlank { "not stated" }}" }

    /** A supplement may be many times a daily reference (B12 commonly is), so the cap is wide; it still refuses nonsense. */
    const val SUPPLEMENT_MAX_TIMES = 2000.0
    const val FOOD_MAX_TIMES = 30.0

    fun parseSupplements(reply: String, stack: List<Supplement>): Map<String, SupplementContent>? = try {
        val o = JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
        val items = o.getJSONArray("items")
        val byId = stack.associateBy { it.id }
        val out = LinkedHashMap<String, SupplementContent>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val s = byId[item.optString("id")] ?: continue
            out[s.id] = SupplementContent(s.name, s.dose, sane(read(item.optJSONObject("detail")), null, SUPPLEMENT_MAX_TIMES), item.optString("basis").trim())
        }
        out.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    fun encodeSupplements(map: Map<String, SupplementContent>): String = JSONObject().apply {
        for ((id, c) in map) put(id, JSONObject().put("name", c.name).put("dose", c.dose).put("basis", c.basis).put("v", c.version).put("detail", write(c.detail)))
    }.toString()

    fun decodeSupplements(text: String?): Map<String, SupplementContent> = try {
        val o = JSONObject(text ?: "{}")
        o.keys().asSequence().associateWith { id ->
            val c = o.getJSONObject(id)
            // Contents stored before versions were recorded were worked out under the first list.
            SupplementContent(c.optString("name"), c.optString("dose"), read(c.optJSONObject("detail")), c.optString("basis"), c.optInt("v", 1))
        }
    } catch (_: Exception) {
        emptyMap()
    }

    /**
     * The contents to use for a stack item: what was worked out for it, as long as its name and dose
     * are still the ones that was worked out from and it was worked out under the current list. A changed
     * dose makes the old figures wrong, and an older list lacks the newer figures, so neither is used.
     */
    fun contentFor(s: Supplement, known: Map<String, SupplementContent>): SupplementContent? =
        known[s.id]?.takeIf { it.name == s.name && it.dose == s.dose && it.version == VERSION }
}
