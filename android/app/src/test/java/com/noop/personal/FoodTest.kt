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
    private val yoghurt = Dish("y", "Soy yoghurt", setOf(FoodSlot.SNACK), Macros(90.0, 9.0, 4.0, 4.0, 1.0))
    private val biscuit = Dish("b", "Oat biscuit", setOf(FoodSlot.SNACK), Macros(120.0, 2.0, 18.0, 5.0, 1.0))

    @Test fun theStartingDishesAreWhatTheRecipesAddUpTo() {
        assertEquals(setOf("Amaranth porridge", "Oat groat porridge", "Broccoli, cauliflower and bean soup"), FoodLogic.SEED.map { it.name }.toSet())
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
            FoodLogic.entry(porridge, FoodSlot.BREAKFAST, Portion.NORMAL, at("2026-12-30", 8)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, Portion.LARGE, at("2026-12-30", 13)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, Portion.NORMAL, at("2026-12-29", 13)),
        )
        val day = FoodLogic.day(entries, "2026-12-30", utc)
        assertEquals(2, day.entries.size)
        assertEquals(397.0 + 196.0 * 1.5, day.total.kcal, 1e-9)
        assertEquals(15.4 + 14.1 * 1.5, day.total.protein, 1e-9)
        assertEquals(0.75, Portion.SMALL.factor, 0.0)
        assertTrue(FoodLogic.day(entries, "2026-12-28", utc).entries.isEmpty())
        assertNull(FoodLogic.day(emptyList(), "2026-12-30", utc).split)
    }

    @Test fun aLoggedEntryKeepsItsFiguresWhenTheDishIsChangedLater() {
        val entry = FoodLogic.entry(porridge, FoodSlot.BREAKFAST, Portion.NORMAL, at("2026-12-30", 8))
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
        assertEquals(listOf(soup), FoodLogic.dishesFor(FoodLogic.SEED, FoodSlot.LUNCH))
    }

    @Test fun aSnackIsSuggestedOnlyWhenProteinIsShortAndOnlyFromTheWearersSnacks() {
        val dishes = FoodLogic.SEED + yoghurt + biscuit
        // 66 kg: the aim is 105.6 g. With 30 g eaten, the snack with most protein for its energy is offered.
        val (dish, short) = FoodLogic.snackSuggestion(dishes, Macros(600.0, 30.0, 80.0, 20.0, 10.0), 66.0)!!
        assertEquals(yoghurt, dish)
        assertEquals(75.6, short, 1e-9)
        assertNull(FoodLogic.snackSuggestion(dishes, Macros(2000.0, 104.0, 250.0, 60.0, 30.0), 66.0))
        assertNull(FoodLogic.snackSuggestion(FoodLogic.SEED, Macros.ZERO, 66.0))   // no snacks entered
        assertNull(FoodLogic.snackSuggestion(dishes, Macros.ZERO, null))          // weight unknown, no aim
        assertEquals(0.5, FoodLogic.proteinPerKg(Macros(0.0, 33.0, 0.0, 0.0, 0.0), 66.0)!!, 1e-9)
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

    @Test fun theRequestCarriesOnlyTheDishTextAndItsPhotos() {
        val body = JSONObject(FoodEstimator.body("Mushroom pate", "a tablespoon on toast", "Gleba", listOf("AAAA", "BBBB", "CCCC", "DDDD")))
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("Food: Mushroom pate\nDescription and portion: a tablespoon on toast\nBought at: Gleba\n", parts.getJSONObject(0).getString("text"))
        // At most three photos go, each as an inline JPEG.
        assertEquals(1 + FoodEstimator.MAX_PHOTOS, parts.length())
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"))
        assertEquals("application/json", body.getJSONObject("generationConfig").getString("responseMimeType"))
        assertEquals(setOf("system_instruction", "contents", "generationConfig"), body.keys().asSequence().toSet())
        val reply = """{"candidates":[{"content":{"parts":[{"text":"{\"kcal\": 90, "},{"text":"\"protein_g\": 9, \"carbs_g\": 4, \"fat_g\": 4}"}]}}]}"""
        assertNotNull(FoodLogic.parseEstimate(FoodEstimator.replyText(reply)))
        assertEquals("", FoodEstimator.replyText("{}"))
    }

    @Test fun theExportGivesEachDaysTotalsSplitAndItems() {
        val entries = listOf(
            FoodLogic.entry(porridge, FoodSlot.BREAKFAST, Portion.NORMAL, at("2026-12-30", 8, 10)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, Portion.NORMAL, at("2026-12-30", 13)),
            FoodLogic.entry(soup, FoodSlot.LUNCH, Portion.NORMAL, at("2026-11-01", 13)),
        )
        val input = ExportInput(
            generatedAt = LocalDateTime.of(2026, 12, 30, 18, 0), periodDays = 30, age = 48, sex = "male", days = emptyList(), workouts = emptyList(),
            readings = emptyList(), stack = MyDayConfig(), takenLog = emptyMap(), moves = emptyList(), meals = emptyList(), journal = emptyList(),
            summaryLines = emptyList(), zone = utc, food = entries,
        )
        val food = AiExportBuilder.foodJson(input, "2026-12-01", utc)
        assertEquals(1, food.length())   // the November day is before the cutoff
        val day = food.getJSONObject(0)
        assertEquals("2026-12-30", day.getString("day"))
        assertEquals(593L, day.getLong("kcal"))
        assertEquals(29.5, day.getDouble("protein_g"), 1e-9)
        assertEquals(100, day.getInt("protein_pct_of_energy") + day.getInt("carbs_pct_of_energy") + day.getInt("fat_pct_of_energy"))
        val first = day.getJSONArray("items").getJSONObject(0)
        assertEquals("08:10", first.getString("time"))
        assertEquals("Amaranth porridge", first.getString("what"))
        assertEquals("breakfast", first.getString("eaten_as"))
        assertTrue(PersonalBackup.FILES.contains(FoodStore.PREFS))
    }
}
