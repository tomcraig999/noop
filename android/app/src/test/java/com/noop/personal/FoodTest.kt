package com.noop.personal

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

class FoodTest {
    private val utc = ZoneId.of("UTC")
    private fun at(day: String, hour: Int, minute: Int = 0) = LocalDate.parse(day).atTime(hour, minute).atZone(utc).toEpochSecond()
    private val porridge = FoodLogic.SEED.first { it.id == "seed-amaranth-porridge" }
    private val soup = FoodLogic.SEED.first { it.id == "seed-broccoli-cauliflower-bean-soup" }
    private val salad = FoodLogic.SEED.first { it.id == "seed-rocket-salad" }
    private val yoghurt = Dish("y", "Soy yoghurt", setOf(FoodSlot.SNACK), Macros(90.0, 9.0, 4.0, 4.0, 1.0))
    private val biscuit = Dish("b", "Oat biscuit", setOf(FoodSlot.SNACK), Macros(120.0, 2.0, 18.0, 5.0, 1.0))

    @Test fun theStartingDishesAreWhatTheRecipesAddUpTo() {
        assertEquals(setOf("Amaranth porridge", "Oat groat porridge", "Broccoli, cauliflower and bean soup", "Rocket, pepper and carrot salad"), FoodLogic.SEED.map { it.name }.toSet())
        for (d in FoodLogic.SEED) {
            assertTrue(d.name, d.macros.plausible)
            // Energy must agree with the macros it is made of (4, 4 and 9 kcal per gram) to within 12%: a
            // slip in one ingredient's arithmetic shows up here.
            val fromMacros = d.macros.protein * 4 + d.macros.carbs * 4 + d.macros.fat * 9
            assertTrue("${d.name}: ${d.macros.kcal} against $fromMacros", abs(fromMacros - d.macros.kcal) / d.macros.kcal < 0.12)
            assertTrue(d.basis.contains("estimate", ignoreCase = true))
        }
        assertEquals(setOf(FoodSlot.BREAKFAST), porridge.slots)
        assertEquals(setOf(FoodSlot.LUNCH), soup.slots)
    }

    @Test fun theEnergySplitIsOfTheMacrosAndSumsToAHundred() {
        // 20 g protein (80 kcal), 50 g carbs (200), 20 g fat (180): 17%, 43%, 39% of 460.
        assertEquals(Triple(17, 44, 39), FoodLogic.split(Macros(460.0, 20.0, 50.0, 20.0, 5.0)))
        for (d in FoodLogic.SEED + yoghurt + biscuit) FoodLogic.split(d.macros)!!.let { (p, c, f) -> assertEquals(d.name, 100, p + c + f) }
        assertNull(FoodLogic.split(Macros.ZERO))
    }

    @Test fun aDayAddsUpOnlyItsOwnEntriesAndAPortionScalesTheFigures() {
        val entries = listOf(
            FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, 1.5, at("2026-12-30", 13)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, 1.0, at("2026-12-29", 13)),
        )
        val day = FoodLogic.day(entries, "2026-12-30", utc)
        assertEquals(2, day.entries.size)
        assertEquals(porridge.macros.kcal + 196.0 * 1.5, day.total.kcal, 1e-9)
        assertEquals(porridge.macros.protein + 14.1 * 1.5, day.total.protein, 1e-9)
        assertTrue(FoodLogic.day(entries, "2026-12-28", utc).entries.isEmpty())
        assertNull(FoodLogic.day(emptyList(), "2026-12-30", utc).split)
    }

    @Test fun aLoggedEntryKeepsItsFiguresWhenTheDishIsChangedLater() {
        val entry = FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8))
        val back = FoodLogic.decodeEntries(FoodLogic.encodeEntries(listOf(entry)))
        assertEquals(listOf(entry), back)
        // The entry carries its own macros and name; it does not look the dish up again.
        assertEquals(porridge.macros, back.single().macros)
        assertTrue(FoodLogic.decodeEntries("not json").isEmpty())
    }

    @Test fun dishesSurviveStorageWithTheirPhotosAndSlots() {
        val d = Dish("id1", "Toast with mushroom pate", setOf(FoodSlot.SNACK, FoodSlot.BREAKFAST), Macros(134.0, 4.5, 20.4, 3.8, 2.2), "one slice", "Gleba", "Gemini's estimate.", listOf("/a.jpg", "/b.jpg"))
        assertEquals(listOf(d) + FoodLogic.SEED, FoodLogic.decodeDishes(FoodLogic.encodeDishes(listOf(d) + FoodLogic.SEED)))
        assertTrue(FoodLogic.decodeDishes(null).isEmpty())
        assertEquals(listOf(porridge, FoodLogic.SEED[1]), FoodLogic.dishesFor(FoodLogic.SEED, FoodSlot.BREAKFAST))
        assertEquals(listOf(soup, salad), FoodLogic.dishesFor(FoodLogic.SEED, FoodSlot.LUNCH))
        assertEquals(listOf(salad), FoodLogic.dishesFor(FoodLogic.SEED, FoodSlot.DINNER))
    }

    @Test fun noGoalExistsUntilTheWearerSetsOneAndASnackIsSuggestedOnlyAgainstTheirOwnProteinGoal() {
        val dishes = FoodLogic.SEED + yoghurt + biscuit
        val eaten = Macros(600.0, 30.0, 80.0, 20.0, 10.0)
        // The reported fault: the app must not invent a protein target. With no goals set there is no
        // progress to show and nothing is suggested, whatever the wearer weighs.
        assertFalse(FoodGoals().any)
        assertTrue(FoodLogic.progress(eaten, FoodGoals()).isEmpty())
        assertNull(FoodLogic.snackSuggestion(dishes, eaten, null))
        assertFalse(FoodLogic.decodeGoals(null).any)
        // With the wearer's own goal of 100 g, the snack with most protein for its energy is offered.
        val (dish, short) = FoodLogic.snackSuggestion(dishes, eaten, 100.0)!!
        assertEquals(yoghurt, dish)
        assertEquals(70.0, short, 1e-9)
        assertNull(FoodLogic.snackSuggestion(dishes, Macros(2000.0, 98.0, 250.0, 60.0, 30.0), 100.0))   // within 5 g
        assertNull(FoodLogic.snackSuggestion(FoodLogic.SEED, Macros.ZERO, 100.0))                        // no snacks entered
        assertEquals(0.5, FoodLogic.proteinPerKg(Macros(0.0, 33.0, 0.0, 0.0, 0.0), 66.0)!!, 1e-9)
    }

    @Test fun goalsAreTheWearersOwnNumbersAndProgressIsReadAgainstThem() {
        val goals = FoodGoals(kcal = 2200.0, protein = 110.0, fibre = 40.0)
        assertEquals(goals, FoodLogic.decodeGoals(FoodLogic.encodeGoals(goals)))
        val progress = FoodLogic.progress(Macros(1100.0, 121.0, 150.0, 40.0, 39.8), goals)
        // Only the goals that are set appear: no carbs or fat row.
        assertEquals(listOf("Energy", "Protein", "Fibre"), progress.map { it.label })
        assertEquals("1100 of 2200 kcal, 1100 to go", progress[0].text)
        assertEquals(0.5f, progress[0].fraction, 1e-6f)
        assertEquals("121 of 110 g, 11 over", progress[1].text)
        assertEquals(1f, progress[1].fraction, 0f)
        assertEquals("40 of 40 g, reached", progress[2].text)
        // Typed goals: blank clears, nonsense is refused.
        assertEquals(110.0 to true, FoodLogic.parseGoal(" 110 ", 500.0))
        assertEquals(null to true, FoodLogic.parseGoal("", 500.0))
        assertEquals(null to false, FoodLogic.parseGoal("lots", 500.0))
        assertEquals(null to false, FoodLogic.parseGoal("-5", 500.0))
        assertEquals(null to false, FoodLogic.parseGoal("9000", 500.0))
    }

    @Test fun theDefaultSlotFollowsTheClockAndADishSlotMapsToItsMeal() {
        assertEquals(FoodSlot.BREAKFAST, FoodLogic.slotAt(8 * 60))
        assertEquals(FoodSlot.LUNCH, FoodLogic.slotAt(12 * 60 + 30))
        assertEquals(FoodSlot.DINNER, FoodLogic.slotAt(15 * 60 + 30))
        assertEquals(Meal.LUNCH, FoodSlot.LUNCH.meal)
        assertNull(FoodSlot.SNACK.meal)
        assertEquals(FoodSlot.DINNER, FoodSlot.of(Meal.DINNER))
    }

    @Test fun anEstimateIsReadFromTheReplyAndNonsenseIsRefused() {
        val reply = """{"name": "Sourdough toast with mushroom pate", "kcal": 134, "protein_g": 4.5, "carbs_g": 20.4, "fat_g": 3.8, "fibre_g": 2.2, "basis": "Label for 18 g of pate; bread estimated."}"""
        val e = FoodLogic.parseEstimate(reply)!!
        assertEquals("Sourdough toast with mushroom pate", e.name)
        assertEquals(Macros(134.0, 4.5, 20.4, 3.8, 2.2), e.macros)
        assertEquals("Label for 18 g of pate; bread estimated.", e.basis)
        // Wrapped in a code fence, and with no fibre figure.
        assertEquals(0.0, FoodLogic.parseEstimate("```json\n{\"kcal\": 90, \"protein_g\": 9, \"carbs_g\": 4, \"fat_g\": 4}\n```")!!.macros.fibre, 0.0)
        assertNull(FoodLogic.parseEstimate("I can't tell from this photo."))
        assertNull(FoodLogic.parseEstimate("""{"kcal": 134, "protein_g": 4.5}"""))
        assertNull(FoodLogic.parseEstimate("""{"kcal": -5, "protein_g": 1, "carbs_g": 1, "fat_g": 1}"""))
        assertNull(FoodLogic.parseEstimate("""{"kcal": 90000, "protein_g": 1, "carbs_g": 1, "fat_g": 1}"""))
        assertFalse(Macros(0.0, 0.0, 0.0, 0.0, 0.0).plausible)
    }

    private val asked = FoodLogic.estimateRequest("Mushroom pate", "a tablespoon on toast", "Gleba")
    private val four = listOf("AAAA", "BBBB", "CCCC", "DDDD")

    @Test fun theGeminiRequestCarriesOnlyTheDishTextAndItsPhotos() {
        val body = JSONObject(FoodEstimator.geminiBody(FoodLogic.ESTIMATE_INSTRUCTION, asked, four))
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(asked, parts.getJSONObject(0).getString("text"))
        // At most three photos go, each as an inline JPEG.
        assertEquals(1 + FoodEstimator.MAX_PHOTOS, parts.length())
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"))
        assertEquals("application/json", body.getJSONObject("generationConfig").getString("responseMimeType"))
        assertEquals(setOf("system_instruction", "contents", "generationConfig"), body.keys().asSequence().toSet())
    }

    @Test fun theOpenAiRequestSendsPhotosAsDataAddressesAndNoRejectedSettings() {
        val body = JSONObject(FoodEstimator.openAiBody("gpt-5-mini", FoodLogic.ESTIMATE_INSTRUCTION, asked, four, jsonMode = true))
        // The newer models refuse temperature and max_tokens, so neither is sent.
        assertEquals(setOf("model", "messages", "response_format"), body.keys().asSequence().toSet())
        assertEquals("gpt-5-mini", body.getString("model"))
        val messages = body.getJSONArray("messages")
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertTrue("JSON mode needs the word in the instructions", messages.getJSONObject(0).getString("content").contains("JSON"))
        val content = messages.getJSONObject(1).getJSONArray("content")
        assertEquals(asked, content.getJSONObject(0).getString("text"))
        assertEquals(1 + FoodEstimator.MAX_PHOTOS, content.length())
        assertEquals("data:image/jpeg;base64,AAAA", content.getJSONObject(1).getJSONObject("image_url").getString("url"))
        // A custom server gets the same shape without the JSON-mode switch it may not know.
        assertFalse(JSONObject(FoodEstimator.openAiBody("llava", "instruction", "x", emptyList(), jsonMode = false)).has("response_format"))
        assertEquals("http://localhost:11434/v1/chat/completions", FoodEstimator.customChatUrl("http://localhost:11434/v1/"))
        assertEquals("http://host/v1/chat/completions", FoodEstimator.customChatUrl("http://host/v1/chat/completions"))
    }

    @Test fun theAnthropicRequestPutsPhotosBeforeTheText() {
        val body = JSONObject(FoodEstimator.anthropicBody("claude-sonnet-4-6", FoodLogic.ESTIMATE_INSTRUCTION, asked, four))
        assertEquals(setOf("model", "max_tokens", "system", "messages"), body.keys().asSequence().toSet())
        val content = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(FoodEstimator.MAX_PHOTOS + 1, content.length())
        val source = content.getJSONObject(0).getJSONObject("source")
        assertEquals(listOf("base64", "image/jpeg", "AAAA"), listOf(source.getString("type"), source.getString("media_type"), source.getString("data")))
        assertEquals(asked, content.getJSONObject(FoodEstimator.MAX_PHOTOS).getString("text"))
    }

    @Test fun eachProvidersReplyIsReadInItsOwnShape() {
        val figures = """{\"kcal\": 90, \"protein_g\": 9, \"carbs_g\": 4, \"fat_g\": 4}"""
        val gemini = """{"candidates":[{"content":{"parts":[{"text":"{\"kcal\": 90, "},{"text":"\"protein_g\": 9, \"carbs_g\": 4, \"fat_g\": 4}"}]}}]}"""
        val openAi = """{"choices":[{"message":{"role":"assistant","content":"$figures"}}]}"""
        val anthropic = """{"content":[{"type":"text","text":"$figures"}]}"""
        val expected = Macros(90.0, 9.0, 4.0, 4.0, 0.0)
        assertEquals(expected, FoodLogic.parseEstimate(FoodEstimator.replyText(com.noop.ai.AiProvider.GEMINI, gemini))!!.macros)
        assertEquals(expected, FoodLogic.parseEstimate(FoodEstimator.replyText(com.noop.ai.AiProvider.OPENAI, openAi))!!.macros)
        assertEquals(expected, FoodLogic.parseEstimate(FoodEstimator.replyText(com.noop.ai.AiProvider.CUSTOM, openAi))!!.macros)
        assertEquals(expected, FoodLogic.parseEstimate(FoodEstimator.replyText(com.noop.ai.AiProvider.ANTHROPIC, anthropic))!!.macros)
        // One provider's reply read as another's gives nothing, not a wrong figure.
        assertEquals("", FoodEstimator.replyText(com.noop.ai.AiProvider.OPENAI, gemini))
        for (p in com.noop.ai.AiProvider.entries) assertEquals("", FoodEstimator.replyText(p, "{}"))
    }

    @Test fun theExportGivesEachDaysTotalsSplitAndItems() {
        val entries = listOf(
            FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8, 10)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, 1.0, at("2026-12-30", 13)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, 1.0, at("2026-11-01", 13)),
        )
        val input = ExportInput(
            generatedAt = LocalDateTime.of(2026, 12, 30, 18, 0), periodDays = 30, age = 48, sex = "male", days = emptyList(), workouts = emptyList(),
            readings = emptyList(), stack = MyDayConfig(), takenLog = emptyMap(), moves = emptyList(), meals = emptyList(), journal = emptyList(),
            summaryLines = emptyList(), zone = utc, food = entries, dishes = FoodLogic.SEED,
        )
        val food = AiExportBuilder.foodJson(input, "2026-12-01", utc)
        assertEquals(1, food.length())   // the November day is before the cutoff
        val day = food.getJSONObject(0)
        assertEquals("2026-12-30", day.getString("day"))
        assertEquals(Math.round(porridge.macros.kcal + 196.0), day.getLong("kcal"))
        assertEquals(porridge.macros.protein + 14.1, day.getDouble("protein_g"), 0.051)
        assertEquals(100, day.getInt("protein_pct_of_energy") + day.getInt("carbs_pct_of_energy") + day.getInt("fat_pct_of_energy"))
        val first = day.getJSONArray("items").getJSONObject(0)
        assertEquals("08:10", first.getString("time"))
        assertEquals("Amaranth porridge", first.getString("what"))
        assertEquals("breakfast", first.getString("eaten_as"))
        // The finer breakdown rides along: porridge plus soup.
        assertEquals(porridge.detail.getValue("calcium_mg") + soup.detail.getValue("calcium_mg"), day.getJSONObject("nutrients").getDouble("calcium_mg"), 0.01)
        assertFalse(day.has("nutrients_do_not_include"))
        assertTrue(PersonalBackup.FILES.contains(FoodStore.PREFS))
    }

    @Test fun anEntryCanBeLoggedForEarlierAndMovedWithoutChangingWhatItWas() {
        val day = LocalDate.parse("2026-12-30")
        assertEquals(at("2026-12-30", 8), FoodLogic.atMinute(day, 8 * 60, utc))
        // The reported fault: porridge logged at 11:49 that was eaten at about 08:00.
        val logged = FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 11, 49))
        val moved = FoodLogic.retime(logged, 8 * 60, utc)
        assertEquals(at("2026-12-30", 8), moved.at)
        assertEquals(8 * 60, FoodLogic.minuteOf(moved.at, utc))
        assertEquals(logged.copy(at = moved.at), moved)
        // It stays on its own day, and the day's totals do not change.
        assertEquals(FoodLogic.day(listOf(logged), "2026-12-30", utc).total, FoodLogic.day(listOf(moved), "2026-12-30", utc).total)
        // A time later than now is held at now; an earlier one is kept.
        assertEquals(11 * 60 + 49, FoodLogic.notAfterNow(15 * 60, 11 * 60 + 49))
        assertEquals(8 * 60, FoodLogic.notAfterNow(8 * 60, 11 * 60 + 49))
        assertEquals(FoodSlot.BREAKFAST, FoodLogic.slotAt(8 * 60))
    }

    @Test fun aNewProductCanBeLoggedStraightAwayInAnyNumberOfPortions() {
        // The reported case: a bag of microwave popcorn, estimated per bag, of which half was eaten as a snack.
        val popcorn = Dish("p", "Microwave popcorn", setOf(FoodSlot.SNACK), Macros(430.0, 8.0, 50.0, 22.0, 9.0))
        val entry = FoodLogic.entry(popcorn, FoodLogic.slotFor(popcorn, 15 * 60), 0.5, at("2026-12-30", 15))
        assertEquals(FoodSlot.SNACK, entry.slot)
        assertEquals(215.0, entry.macros.kcal, 1e-9)
        assertEquals(4.0, entry.macros.protein, 1e-9)
        // It joins the day's total with breakfast and lunch.
        val day = FoodLogic.day(listOf(FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8)), FoodLogic.entry(soup, FoodSlot.LUNCH, 1.0, at("2026-12-30", 13)), entry), "2026-12-30", utc)
        assertEquals(porridge.macros.kcal + 196.0 + 215.0, day.total.kcal, 1e-9)
        // Quarter steps between a quarter and six portions.
        assertEquals(0.75, FoodLogic.stepAmount(1.0, up = false), 0.0)
        assertEquals(FoodLogic.MIN_AMOUNT, FoodLogic.stepAmount(0.25, up = false), 0.0)
        assertEquals(FoodLogic.MAX_AMOUNT, FoodLogic.stepAmount(6.0, up = true), 0.0)
        assertEquals(listOf("1", "1.5", "0.25", "2"), listOf(1.0, 1.5, 0.25, 2.0).map { FoodLogic.amountText(it) })
        assertEquals(listOf("1 portion", "half a portion", "a quarter of a portion", "1.5 portions"), listOf(1.0, 0.5, 0.25, 1.5).map { FoodLogic.amountPhrase(it) })
        // A dish offered at two meals goes to the one that fits the time, else to the first it is offered at.
        val both = popcorn.copy(slots = setOf(FoodSlot.LUNCH, FoodSlot.DINNER))
        assertEquals(FoodSlot.DINNER, FoodLogic.slotFor(both, 16 * 60))
        assertEquals(FoodSlot.LUNCH, FoodLogic.slotFor(both, 8 * 60))
        // Entries saved by the earlier builds, with a named size, read back as the amount it stood for.
        val old = """[{"kcal":294,"p":21.1,"c":48.7,"f":4.3,"fi":15.9,"at":1,"dish":"d","name":"Soup","slot":"lunch","portion":"large"}]"""
        assertEquals(1.5, FoodLogic.decodeEntries(old).single().amount, 0.0)
    }

    @Test fun theRequestTextIsTheDishAndNothingElse() {
        assertEquals("Food: Mushroom pate\nDescription and portion: a tablespoon on toast\nBought at: Gleba\n", asked)
        // The instruction asks for every figure in the breakdown by its key.
        for (n in FoodNutrients.ALL) assertTrue(n.key, FoodLogic.ESTIMATE_INSTRUCTION.contains(n.key))
    }

    @Test fun theBreakdownListCoversAminoAcidsFatsVitaminsAndMineralsWithPublishedReferences() {
        assertEquals(11, FoodNutrients.of(NutrientGroup.PROTEIN).size)
        // Glycine and arginine are not essential: shown as totals with nothing to set them against.
        assertEquals(listOf("Glycine", "Arginine"), FoodNutrients.of(NutrientGroup.PROTEIN).takeLast(2).map { it.label })
        assertNull(FoodNutrients.reference(FoodNutrients.ALL.first { it.key == "glycine_g" }, 66.0))
        assertEquals(listOf("Saturated", "Monounsaturated", "Polyunsaturated", "Omega-3", "Omega-6"), FoodNutrients.of(NutrientGroup.FAT).map { it.label })
        assertEquals(11, FoodNutrients.of(NutrientGroup.VITAMINS).size)
        assertEquals(8, FoodNutrients.of(NutrientGroup.MINERALS).size)
        assertEquals(FoodNutrients.ALL.size, FoodNutrients.ALL.map { it.key }.toSet().size)
        fun n(key: String) = FoodNutrients.ALL.first { it.key == key }
        // WHO adult requirement: leucine 39 mg per kg, so 2.574 g a day at 66 kg; unknown without a weight.
        assertEquals(2.574, FoodNutrients.reference(n("leucine_g"), 66.0)!!, 1e-9)
        assertNull(FoodNutrients.reference(n("leucine_g"), null))
        // EU label reference intakes.
        assertEquals(80.0, FoodNutrients.reference(n("vitamin_c_mg"), null)!!, 0.0)
        assertEquals(2.5, FoodNutrients.reference(n("vitamin_b12_ug"), 66.0)!!, 0.0)
        assertEquals(20.0, FoodNutrients.reference(n("saturated_g"), 66.0)!!, 0.0)
        assertNull(FoodNutrients.reference(n("omega3_g"), 66.0))
        assertEquals(listOf("215 µg", "14 mg", "2.3 g", "0.19 g", "0 mg"), listOf(FoodNutrients.format(215.0, "µg"), FoodNutrients.format(14.2, "mg"), FoodNutrients.format(2.25, "g"), FoodNutrients.format(0.19, "g"), FoodNutrients.format(0.0, "mg")))
    }

    @Test fun theStartingDishesCarryABreakdownThatFitsTheirOwnFigures() {
        for (d in FoodLogic.SEED) {
            assertEquals(d.name, FoodNutrients.ALL.size, d.detail.size)
            // Nothing in the breakdown contradicts the dish's own protein, fat and carbohydrate.
            assertEquals(d.name, d.detail, FoodNutrients.sane(d.detail, d.macros, FoodNutrients.FOOD_MAX_TIMES))
            val fats = d.detail.getValue("saturated_g") + d.detail.getValue("monounsaturated_g") + d.detail.getValue("polyunsaturated_g")
            assertTrue(d.name, fats <= d.macros.fat && fats > d.macros.fat * 0.6)
        }
        // Storage keeps it.
        assertEquals(FoodLogic.SEED, FoodLogic.decodeDishes(FoodLogic.encodeDishes(FoodLogic.SEED)))
    }

    @Test fun aBreakdownThatContradictsTheFoodIsDroppedNotShown() {
        val macros = Macros(200.0, 10.0, 20.0, 8.0, 3.0)
        val raw = mapOf(
            "saturated_g" to 2.0, "polyunsaturated_g" to 30.0,          // more than all the fat there is
            "sugars_g" to 5.0, "leucine_g" to 0.8, "lysine_g" to -1.0,
            "vitamin_c_mg" to 40.0, "vitamin_b12_ug" to 900.0,           // 360 times the daily reference, in a food
            "made_up" to 3.0,
        )
        assertEquals(mapOf("leucine_g" to 0.8, "saturated_g" to 2.0, "sugars_g" to 5.0, "vitamin_c_mg" to 40.0), FoodNutrients.sane(raw, macros, FoodNutrients.FOOD_MAX_TIMES))
        // Amino acids adding up to more protein than the food has are dropped together.
        val tooMuch = FoodNutrients.of(NutrientGroup.PROTEIN).associate { it.key to 1.5 }
        assertTrue(FoodNutrients.sane(tooMuch, macros, FoodNutrients.FOOD_MAX_TIMES).isEmpty())
        // The same B12 is believable in a supplement.
        assertEquals(mapOf("vitamin_b12_ug" to 900.0), FoodNutrients.sane(mapOf("vitamin_b12_ug" to 900.0), null, FoodNutrients.SUPPLEMENT_MAX_TIMES))
        // The estimate's reply carries the breakdown through the same check.
        val reply = """{"kcal": 200, "protein_g": 10, "carbs_g": 20, "fat_g": 8, "detail": {"saturated_g": 2, "polyunsaturated_g": 30, "calcium_mg": 120}}"""
        assertEquals(mapOf("saturated_g" to 2.0, "calcium_mg" to 120.0), FoodLogic.parseEstimate(reply)!!.detail)
    }

    @Test fun theDaysBreakdownAddsFoodByAmountAndSupplementsByDoseAndNamesWhatItCouldNotCount() {
        val popcorn = Dish("p", "Microwave popcorn", setOf(FoodSlot.SNACK), Macros(430.0, 8.0, 50.0, 22.0, 9.0))   // no breakdown yet
        val entries = listOf(
            FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, 2.0, at("2026-12-30", 13)),
            FoodLogic.entry(popcorn, FoodSlot.SNACK, 0.5, at("2026-12-30", 15)),
        )
        val magnesium = SupplementContent("Magnesium glycinate", "400 mg", mapOf("magnesium_mg" to 56.0), "400 mg of the compound is about 56 mg of magnesium.")
        val day = FoodNutrients.day(entries, FoodLogic.SEED + popcorn, listOf("Magnesium glycinate" to magnesium, "Creatine" to SupplementContent("Creatine", "5 g", emptyMap(), ""), "Vitamin D3" to null))
        val expected = porridge.detail.getValue("magnesium_mg") + 2 * soup.detail.getValue("magnesium_mg") + 56.0
        assertEquals(expected, day.totals.getValue("magnesium_mg"), 1e-9)
        assertEquals(mapOf("magnesium_mg" to 56.0), day.fromSupplements)
        assertEquals(porridge.detail.getValue("leucine_g") + 2 * soup.detail.getValue("leucine_g"), day.totals.getValue("leucine_g"), 1e-9)
        // The popcorn and the unworked supplement are named, not guessed.
        assertEquals(listOf("Microwave popcorn"), day.foodsWithout)
        assertEquals(listOf("Vitamin D3"), day.supplementsWithout)
    }

    @Test fun supplementContentsAreReadPerItemAndDroppedWhenTheDoseChanges() {
        val stack = listOf(Supplement("a", "Magnesium glycinate", "400 mg", DaySlot.EVENING), Supplement("b", "Vitamin D3", "2000 IU", DaySlot.MORNING), Supplement("c", "Creatine", "5 g", DaySlot.MORNING))
        assertEquals("id a: Magnesium glycinate, dose: 400 mg\nid b: Vitamin D3, dose: 2000 IU\nid c: Creatine, dose: 5 g", FoodNutrients.supplementRequest(stack))
        val reply = """{"items":[{"id":"a","detail":{"magnesium_mg":56},"basis":"Elemental magnesium."},{"id":"b","detail":{"vitamin_d_ug":50},"basis":"2000 IU is 50 micrograms."},{"id":"c","detail":{},"basis":"None of these."},{"id":"zz","detail":{"iron_mg":5}}]}"""
        val read = FoodNutrients.parseSupplements(reply, stack)!!
        assertEquals(setOf("a", "b", "c"), read.keys)
        assertEquals(mapOf("vitamin_d_ug" to 50.0), read.getValue("b").detail)
        assertTrue(read.getValue("c").detail.isEmpty())
        assertEquals(read, FoodNutrients.decodeSupplements(FoodNutrients.encodeSupplements(read)))
        // Same name and dose: used. Dose changed on My Day: the old figures are not used.
        assertEquals(read.getValue("a"), FoodNutrients.contentFor(stack[0], read))
        assertNull(FoodNutrients.contentFor(stack[0].copy(dose = "200 mg"), read))
        assertNull(FoodNutrients.parseSupplements("sorry", stack))
        assertTrue(FoodNutrients.decodeSupplements(null).isEmpty())
    }

    @Test fun aTapOnTheRingOpensThePartUnderIt() {
        val shares = listOf(20, 50, 30)   // protein from the top to 72 degrees, carbs to 252, fat to 360
        assertEquals(NutrientGroup.PROTEIN, FoodLogic.ringSector(10f, -50f, shares))    // just right of straight up
        assertEquals(NutrientGroup.CARBS, FoodLogic.ringSector(50f, 10f, shares))       // right-hand side
        assertEquals(NutrientGroup.CARBS, FoodLogic.ringSector(0f, 50f, shares))        // straight down, 180 degrees
        assertEquals(NutrientGroup.FAT, FoodLogic.ringSector(-50f, 0f, shares))         // left-hand side, 270 degrees
        assertEquals(NutrientGroup.FAT, FoodLogic.ringSector(-5f, -50f, shares))        // just left of straight up
        assertNull(FoodLogic.ringSector(10f, 10f, null))
    }

    @Test fun thePorridgeRecipesIncludeTheBerriesAndGreensAndAnUneditedStoredCopyIsBroughtUpToDate() {
        // 5 strawberries (60 g), a quarter cup of blueberries (37 g) and half a cup of greens (34 g) add about 52 kcal.
        assertEquals(449.0, porridge.macros.kcal, 0.0)
        assertEquals(450.0, FoodLogic.SEED[1].macros.kcal, 0.0)
        assertTrue(porridge.description.contains("5 strawberries, a quarter cup of blueberries, half a cup of caldo verde greens"))
        assertTrue("the berries and greens bring vitamin C", porridge.detail.getValue("vitamin_c_mg") > 60)
        assertTrue("the greens bring vitamin K", porridge.detail.getValue("vitamin_k_ug") > 130)
        // A copy saved by an earlier build, untouched: it becomes the current recipe and keeps its photo.
        val stored = porridge.copy(macros = Macros(397.0, 15.4, 54.7, 15.0, 10.2), description = "old", detail = emptyMap(), photos = listOf("/p.jpg"))
        assertEquals(porridge.copy(photos = listOf("/p.jpg")), FoodLogic.refreshed(stored))
        // One the wearer changed (different figures) keeps their figures.
        val edited = porridge.copy(macros = Macros(420.0, 16.0, 60.0, 15.0, 11.0), description = "mine")
        assertEquals(edited, FoodLogic.refreshed(edited))
        // A dish of the wearer's own is never touched.
        assertEquals(yoghurt, FoodLogic.refreshed(yoghurt))
    }

    @Test fun aStartingDishAddedInALaterBuildReachesAnExistingListOnceAndADeletedOneStaysDeleted() {
        assertEquals(147.0, salad.macros.kcal, 0.0)
        // A phone that got the first three dishes: only the salad is new to it.
        assertEquals(listOf(salad), FoodLogic.newSeeds(FoodLogic.FIRST_SEED_IDS))
        // A fresh install gets all of them; one that has been offered every dish gets none, even if it deleted some.
        assertEquals(FoodLogic.SEED, FoodLogic.newSeeds(emptySet()))
        assertTrue(FoodLogic.newSeeds(FoodLogic.SEED.map { it.id }.toSet()).isEmpty())
        assertTrue(FoodLogic.SEED.map { it.id }.containsAll(FoodLogic.FIRST_SEED_IDS))
    }

    @Test fun aSupplementsDoseCanBeChangedInPlaceKeepingItsIdAndHistory() {
        val stack = listOf(Supplement("mag", "Magnesium glycinate", "400 mg", DaySlot.EVENING), Supplement("d3", "Vitamin D3", "2000 IU", DaySlot.MORNING))
        val changed = MyDayLogic.withSupplement(stack, Supplement("mag", "Magnesium glycinate", "200 mg", DaySlot.EVENING))
        assertEquals(listOf("mag", "d3"), changed.map { it.id })
        assertEquals("200 mg", changed.first().dose)
        // A new id is added at the end.
        assertEquals(listOf("mag", "d3", "zinc"), MyDayLogic.withSupplement(stack, Supplement("zinc", "Zinc", "15 mg", DaySlot.EVENING)).map { it.id })
        // The contents worked out for 400 mg are not used for 200 mg.
        val known = mapOf("mag" to SupplementContent("Magnesium glycinate", "400 mg", mapOf("magnesium_mg" to 56.0), ""))
        assertNull(FoodNutrients.contentFor(changed.first(), known))
    }

    @Test fun aLabelPhotoGivesTheNameTheServingAndWhatItContains() {
        val reply = """{"name": "Solgar Magnesium Citrate", "dose": "2 tablets", "detail": {"magnesium_mg": 400, "made_up": 9, "vitamin_d_ug": -1}, "basis": "Per 2 tablets: 400 mg magnesium."}"""
        val read = FoodNutrients.parseLabel(reply)!!
        assertEquals("Solgar Magnesium Citrate", read.name)
        assertEquals("2 tablets", read.dose)
        assertEquals(mapOf("magnesium_mg" to 400.0), read.detail)
        // Saved with the label's serving: the contents go with it, under the name as saved.
        assertEquals(read.copy(name = "Magnesium citrate"), FoodNutrients.contentToKeep(read, "Magnesium citrate", "2 tablets"))
        // Saved as one tablet where the label was read for two: nothing is kept, so half is not counted as a whole.
        assertNull(FoodNutrients.contentToKeep(read, "Solgar Magnesium Citrate", "1 tablet"))
        assertNull(FoodNutrients.contentToKeep(null, "x", "y"))
        // Not a supplement, or unreadable.
        assertNull(FoodNutrients.parseLabel("""{"name": "", "dose": "", "detail": {}}"""))
        assertNull(FoodNutrients.parseLabel("no label here"))
        // Long text is held to the form's limits.
        val long = FoodNutrients.parseLabel("""{"name": "${"N".repeat(90)}", "dose": "${"d".repeat(70)}", "detail": {}}""")!!
        assertEquals(FoodNutrients.MAX_NAME to FoodNutrients.MAX_DOSE, long.name.length to long.dose.length)
        for (n in FoodNutrients.ALL) assertTrue(n.key, (FoodNutrients.LABEL_INSTRUCTION + FoodNutrients.KEY_LIST).contains(n.key))
    }

    @Test fun aBreakdownFromBeforeTheListGrewIsFlaggedAndNeverReadAsNone() {
        // A dish estimated when the list had no glycine or arginine, as stored by an earlier build (no version recorded).
        val stored = """[{"kcal":430,"p":8,"c":50,"f":22,"fi":9,"id":"p","name":"Microwave popcorn","slots":["snack"],"detail":{"leucine_g":0.6,"saturated_g":9}}]"""
        val popcorn = FoodLogic.decodeDishes(stored).single()
        assertEquals(1, popcorn.detailVersion)
        val day = FoodNutrients.day(listOf(FoodLogic.entry(popcorn, FoodSlot.SNACK, 1.0, at("2026-12-30", 15)), FoodLogic.entry(porridge, FoodSlot.BREAKFAST, 1.0, at("2026-12-30", 8))), FoodLogic.SEED + popcorn, emptyList())
        // It is still counted for what it has, and named as short of the newer figures.
        assertEquals(listOf("Microwave popcorn"), day.foodsOutdated)
        assertTrue(day.foodsWithout.isEmpty())
        assertEquals(0.6 + porridge.detail.getValue("leucine_g"), day.totals.getValue("leucine_g"), 1e-9)
        // The starting dishes carry both new figures and are current.
        for (d in FoodLogic.SEED) {
            assertEquals(FoodNutrients.VERSION, d.detailVersion)
            assertTrue(d.name, d.detail.getValue("glycine_g") > 0 && d.detail.getValue("arginine_g") > 0)
        }
        // A starting dish stored under the earlier list, recipe unchanged, picks them up.
        val older = porridge.copy(detail = porridge.detail - "glycine_g" - "arginine_g", detailVersion = 1)
        assertEquals(porridge, FoodLogic.refreshed(older))
        // The version survives storage, and a dish with no breakdown has none.
        assertEquals(1, FoodLogic.decodeDishes(FoodLogic.encodeDishes(listOf(popcorn))).single().detailVersion)
        assertEquals(0, yoghurt.detailVersion)
        // Supplement contents worked out under the earlier list are not used until worked out again.
        val glycine = Supplement("g", "Glycine", "3 g", DaySlot.EVENING)
        assertNull(FoodNutrients.contentFor(glycine, mapOf("g" to SupplementContent("Glycine", "3 g", emptyMap(), "None of these.", version = 1))))
        assertNotNull(FoodNutrients.contentFor(glycine, mapOf("g" to SupplementContent("Glycine", "3 g", mapOf("glycine_g" to 3.0), "3 g of glycine."))))
        assertEquals(1, FoodNutrients.decodeSupplements("""{"g":{"name":"Glycine","dose":"3 g","basis":"","detail":{}}}""").getValue("g").version)
    }

    @Test fun oneMealsNutrientsAreItsDishsTimesTheAmountEaten() {
        val two = FoodLogic.entry(soup, FoodSlot.LUNCH, 2.0, at("2026-12-30", 13))
        val own = FoodNutrients.forEntry(two, FoodLogic.SEED)
        assertEquals(soup.detail.size, own.size)
        assertEquals(2 * soup.detail.getValue("vitamin_c_mg"), own.getValue("vitamin_c_mg"), 1e-9)
        assertEquals(2 * soup.detail.getValue("glycine_g"), own.getValue("glycine_g"), 1e-9)
        // The meal's own figures and the day's agree when it is the only thing eaten.
        assertEquals(own, FoodNutrients.day(listOf(two), FoodLogic.SEED, emptyList()).totals)
        // A dish with no breakdown, or one deleted since, gives nothing: never another dish's figures.
        assertTrue(FoodNutrients.forEntry(FoodLogic.entry(yoghurt, FoodSlot.SNACK, 1.0, 0), FoodLogic.SEED + yoghurt).isEmpty())
        assertTrue(FoodNutrients.forEntry(two, emptyList()).isEmpty())
    }

    @Test fun ingredientsGoIntoAPortionAndComeOutAgainByTheSameFigures() {
        val berries = Ingredient("5 strawberries", Macros(19.0, 0.4, 4.6, 0.2, 1.2), mapOf("vitamin_c_mg" to 35.0, "sugars_g" to 2.9))
        val onion = Ingredient("1 onion", Macros(44.0, 1.2, 10.3, 0.1, 1.9), mapOf("vitamin_c_mg" to 8.0))
        val porridge = FoodLogic.SEED.first { it.id == "seed-amaranth-porridge" }
        val start = RecipeFigures(porridge.macros, porridge.detail)

        // One portion: the whole line is added, breakdown and all.
        val with = FoodRecipe.added(start, listOf(berries), 1.0, fromNothing = false)
        assertEquals(porridge.macros.kcal + 19.0, with.macros.kcal, 1e-9)
        assertEquals(porridge.detail.getValue("vitamin_c_mg") + 35.0, with.detail.getValue("vitamin_c_mg"), 1e-9)
        val back = FoodRecipe.removed(with, berries, 1.0)
        assertEquals(porridge.macros.kcal, back.macros.kcal, 1e-9)
        assertEquals(porridge.detail.getValue("sugars_g"), back.detail.getValue("sugars_g"), 1e-9)

        // A batch: the soup makes five portions, so a portion gains a fifth of the onion.
        assertEquals(5.0, soup.makes, 0.0)
        val soupWith = FoodRecipe.added(RecipeFigures(soup.macros, soup.detail), listOf(onion), soup.makes, fromNothing = false)
        assertEquals(soup.macros.kcal + 44.0 / 5, soupWith.macros.kcal, 1e-9)
        // Dividing the same batch into ten changes only the onion's share.
        val tenths = FoodRecipe.remade(soupWith, listOf(onion), 5.0, 10.0)
        assertEquals(soup.macros.kcal + 44.0 / 10, tenths.macros.kcal, 1e-9)

        // A recipe built from nothing takes its whole breakdown from its ingredients.
        val built = FoodRecipe.added(RecipeFigures(Macros.ZERO, emptyMap()), listOf(berries, onion), 2.0, fromNothing = true)
        assertEquals(31.5, built.macros.kcal, 1e-9)
        assertEquals(21.5, built.detail.getValue("vitamin_c_mg"), 1e-9)
        // A dish with typed figures and no breakdown keeps none: part of one would read as the whole.
        val typed = FoodRecipe.added(RecipeFigures(Macros(90.0, 9.0, 4.0, 4.0, 1.0), emptyMap()), listOf(berries), 1.0, fromNothing = false)
        assertEquals(109.0, typed.macros.kcal, 1e-9)
        assertTrue(typed.detail.isEmpty())
        // Taking out more than is there stops at nothing.
        assertEquals(0.0, FoodRecipe.removed(RecipeFigures(Macros(5.0, 0.0, 1.0, 0.0, 0.0), emptyMap()), berries, 1.0).macros.kcal, 0.0)

        assertEquals(1.0, FoodRecipe.makes(""), 0.0)
        assertEquals(2.5, FoodRecipe.makes("2,5"), 0.0)
        assertEquals(1.0, FoodRecipe.makes("0"), 0.0)
        assertEquals(listOf("5 strawberries", "1 onion"), FoodRecipe.lines(" 5 strawberries \n\n1 onion\n"))
    }

    @Test fun ingredientReplyIsReadLineForLineOrNotAtAll() {
        val lines = listOf("5 strawberries", "half a cup of water")
        val good = """```json
            {"ingredients":[
              {"name":"strawberries, 60 g","kcal":19,"protein_g":0.4,"carbs_g":4.6,"fat_g":0.2,"fibre_g":1.2,"detail":{"vitamin_c_mg":35,"sugars_g":2.9,"vitamin_a_ug":-4}},
              {"name":"water, 120 ml","kcal":0,"protein_g":0,"carbs_g":0,"fat_g":0,"fibre_g":0,"detail":{}}
            ]}```"""
        val read = FoodRecipe.parse(good, lines)!!
        // The wearer's own wording is kept, water is a fair answer, and a negative figure is dropped.
        assertEquals(lines, read.map { it.text })
        assertEquals(19.0, read[0].macros.kcal, 0.0)
        assertEquals(setOf("vitamin_c_mg", "sugars_g"), read[0].detail.keys)
        assertEquals(0.0, read[1].macros.kcal, 0.0)
        // One answer short, or one absurd answer: nothing is used, so no line gets another's figures.
        assertNull(FoodRecipe.parse("""{"ingredients":[{"kcal":19,"protein_g":0.4,"carbs_g":4.6,"fat_g":0.2}]}""", lines))
        assertNull(FoodRecipe.parse(good.replace("\"kcal\":19", "\"kcal\":-19"), lines))
        assertNull(FoodRecipe.parse("sorry", lines))
        assertEquals("1. 5 strawberries\n2. half a cup of water", FoodRecipe.request(lines))
        assertTrue(FoodRecipe.INSTRUCTION.endsWith("Keys: "))
    }

    @Test fun addedIngredientsAndTheBatchSizeSurviveStorage() {
        val berries = Ingredient("5 strawberries", Macros(19.0, 0.4, 4.6, 0.2, 1.2), mapOf("vitamin_c_mg" to 35.0))
        val dish = yoghurt.copy(ingredients = listOf(berries), makes = 2.0)
        val back = FoodLogic.decodeDishes(FoodLogic.encodeDishes(listOf(dish))).single()
        assertEquals(listOf(berries), back.ingredients)
        assertEquals(2.0, back.makes, 0.0)
        // A dish stored before recipes had ingredients reads as one portion with none added.
        val old = FoodLogic.decodeDishes(FoodLogic.encodeDishes(listOf(yoghurt)).replace(Regex(",\"makes\":[0-9.]+"), "").replace(",\"ing\":[]", "")).single()
        assertTrue(old.ingredients.isEmpty())
        assertEquals(1.0, old.makes, 0.0)
        // The soup's batch size reaches a copy stored before it was recorded, and leaves one the wearer has added to alone.
        assertEquals(5.0, FoodLogic.refreshed(soup.copy(makes = 1.0)).makes, 0.0)
        assertEquals(1.0, FoodLogic.refreshed(soup.copy(makes = 1.0, ingredients = listOf(berries))).makes, 0.0)
    }
}
