package com.noop.personal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** The weight the protein figures are set against: the newest scale weigh-in, else the profile's. */
internal fun foodWeightKg(context: Context): Double? =
    PersonalKeyMetrics.scaleDays(context).lastOrNull()?.weightKg ?: com.noop.ui.ProfileStore.from(context).weightKg.takeIf { it > 20 }

/**
 * Food on the Meals screen: today's totals, one-tap logging from the wearer's own dishes, and the
 * dish list. [onMealLogged] is the Meals screen's own "save a meal at this minute", so logging a
 * breakfast, lunch or dinner dish also records that meal's time exactly as "I've just eaten" would.
 */
@Composable
fun FoodCards(onMealLogged: (Meal, Int) -> Unit) {
    val context = LocalContext.current
    val store = remember { FoodStore(context) }
    val zone = remember { ZoneId.systemDefault() }
    var version by remember { mutableIntStateOf(0) }
    val dishes = remember(version) { store.dishes() }
    val entries = remember(version) { store.entries() }
    val weight = remember { foodWeightKg(context) }
    var editing by remember { mutableStateOf<Dish?>(null) }
    var adding by remember { mutableStateOf(false) }
    val log: (Dish, FoodSlot, Double, Int) -> Unit = { dish, slot, amount, minute ->
        store.add(FoodLogic.entry(dish, slot, amount, FoodLogic.atMinute(LocalDate.now(), minute, zone)))
        slot.meal?.let { onMealLogged(it, minute) }
        version++
    }

    val goals = remember(version) { store.goals() }
    val today = LocalDate.now().toString()
    val foodDay = FoodLogic.day(entries, today, zone)
    // Supplements ticked on My Day today, each with what one dose contains if that has been worked out.
    val stack = remember(version) { MyDayStore.get(context).config().supplements }
    val known = remember(version) { store.supplementContents() }
    val taken = remember(version) { MyDayStore.get(context).takenOn(today) }
    val detail = remember(version, foodDay) {
        FoodNutrients.day(foodDay.entries, dishes, stack.filter { it.id in taken }.map { it.name to FoodNutrients.contentFor(it, known) })
    }
    FoodTodayCard(
        foodDay, dishes, weight, goals,
        breakdown = { group ->
            NutrientPanel(
                group = group, total = foodDay.total, detail = detail, weightKg = weight, store = store, stack = stack, known = known,
                missingDishes = dishes.filter { d -> d.detailVersion < FoodNutrients.VERSION && foodDay.entries.any { it.dishId == d.id } },
                onChanged = { version++ },
            )
        },
        onGoals = { store.saveGoals(it); version++ },
        onRemove = { store.remove(it); version++ },
        onRetime = { entry, minute ->
            store.replace(entry, FoodLogic.retime(entry, minute, zone))
            // The meal's own time follows, so the after-meal figures use when it was really eaten.
            entry.slot.meal?.let { onMealLogged(it, minute) }
            version++
        },
    )
    FoodLogCard(
        dishes = dishes,
        onLog = { dish, slot, amount, minute -> log(dish, slot, amount, minute) },
        onEdit = { editing = it; adding = false },
        onAdd = { adding = true; editing = null },
    )
    if (adding || editing != null) {
        DishEditor(
            store = store,
            original = editing,
            onLog = log,
            onDone = { adding = false; editing = null; version++ },
        )
    }
}

@Composable
private fun FoodTodayCard(
    day: FoodDay, dishes: List<Dish>, weightKg: Double?, goals: FoodGoals,
    breakdown: @Composable (NutrientGroup) -> Unit,
    onGoals: (FoodGoals) -> Unit, onRemove: (FoodEntry) -> Unit, onRetime: (FoodEntry, Int) -> Unit,
) {
    var editGoals by remember { mutableStateOf(false) }
    // Which part of the ring is opened up underneath it; tapping the same part again closes it.
    var open by remember { mutableStateOf<NutrientGroup?>(null) }
    val toggle: (NutrientGroup) -> Unit = { open = if (open == it) null else it }
    // The logged item whose own nutrients are opened under it.
    var openEntry by remember { mutableStateOf<FoodEntry?>(null) }
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("Food today")
            if (day.entries.isEmpty()) {
                Text("Nothing logged yet today. Tap a dish below when you eat.", style = NoopType.subhead, color = Palette.textSecondary)
            } else {
                val t = day.total
                val split = day.split
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
                    EnergyRing(t, split, onTap = toggle)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                        MacroLine("Protein", t.protein, split?.first, FoodColours.protein(), open == NutrientGroup.PROTEIN) { toggle(NutrientGroup.PROTEIN) }
                        MacroLine("Carbs", t.carbs, split?.second, FoodColours.carbs(), open == NutrientGroup.CARBS) { toggle(NutrientGroup.CARBS) }
                        MacroLine("Fat", t.fat, split?.third, FoodColours.fat(), open == NutrientGroup.FAT) { toggle(NutrientGroup.FAT) }
                        MacroLine("Vitamins", null, null, null, open == NutrientGroup.VITAMINS) { toggle(NutrientGroup.VITAMINS) }
                        MacroLine("Minerals", null, null, null, open == NutrientGroup.MINERALS) { toggle(NutrientGroup.MINERALS) }
                    }
                }
                Text("Tap a part of the ring, or a line beside it, to see what is inside. Fibre today: ${FoodLogic.whole(t.fibre)} g.", style = NoopType.caption, color = Palette.textTertiary)
                open?.let { breakdown(it) }
                for (g in FoodLogic.progress(t, goals)) GoalBar(g)
                FoodLogic.proteinPerKg(t, weightKg)?.let { perKg ->
                    Text("Protein so far is %.1f g per kg of your body weight.".format(perKg), style = NoopType.caption, color = Palette.textSecondary)
                }
                FoodLogic.snackSuggestion(dishes, t, goals.protein)?.let { (dish, short) ->
                    Text(
                        "About ${FoodLogic.whole(short)} g of protein short of your goal. From your snacks, ${dish.name} adds ${FoodLogic.whole(dish.macros.protein)} g for ${FoodLogic.whole(dish.macros.kcal)} kcal.",
                        style = NoopType.caption, color = Palette.textSecondary,
                    )
                }
                for (e in day.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                        Column(Modifier.weight(1f).clickable(onClickLabel = "Show the nutrients in ${e.name}") { openEntry = if (openEntry == e) null else e }) {
                            Text(e.name + if (openEntry == e) "  ▾" else "  ▸", style = NoopType.body, color = Palette.textPrimary)
                            Text(
                                clockText(LocalContext.current, e.at) + " · " + e.slot.label + (if (e.amount != 1.0) " · ${FoodLogic.amountPhrase(e.amount)}" else "") +
                                    " · ${FoodLogic.whole(e.macros.kcal)} kcal",
                                style = NoopType.caption, color = Palette.textSecondary,
                            )
                        }
                        Text(
                            "Change time", style = NoopType.caption, color = Palette.accent,
                            modifier = Modifier.clickable(onClickLabel = "Change the time of ${e.name}") {
                                pickTime(context, FoodLogic.minuteOf(e.at, zone)) { minute ->
                                    onRetime(e, FoodLogic.notAfterNow(minute, LocalTime.now().toSecondOfDay() / 60))
                                }
                            }.padding(horizontal = 8.dp, vertical = 12.dp),
                        )
                        Text(
                            "Remove", style = NoopType.caption, color = Palette.accent,
                            modifier = Modifier.clickable(onClickLabel = "Remove ${e.name}") { onRemove(e) }.padding(horizontal = 8.dp, vertical = 12.dp),
                        )
                    }
                    if (openEntry == e) EntryNutrients(e, dishes, weightKg)
                }
                Text("Tap a meal to see everything in it.", style = NoopType.caption, color = Palette.textTertiary)
                Text("Figures are estimates for your usual portions, good for trends and comparisons, not exact counts.", style = NoopType.caption, color = Palette.textTertiary)
            }
            Text(
                if (editGoals) "Close goals" else if (goals.any) "Change your daily goals" else "Set daily goals (optional)",
                style = NoopType.caption, color = Palette.accent,
                modifier = Modifier.clickable(onClickLabel = "Daily food goals") { editGoals = !editGoals }.padding(vertical = 10.dp),
            )
            if (editGoals) GoalsEditor(goals) { onGoals(it); editGoals = false }
        }
    }
}

/**
 * The three colours of the energy ring. They are the heart-rate zone tokens, borrowed because they stay
 * coloured when the fork's calm look turns the per-metric tints grey; here they carry no zone meaning.
 */
private object FoodColours {
    @Composable fun protein() = Palette.zone2
    @Composable fun carbs() = Palette.zone3
    @Composable fun fat() = Palette.zone5
}

/** A ring split by where the day's energy came from, with the day's kcal in the middle. */
@Composable
private fun EnergyRing(total: Macros, split: Triple<Int, Int, Int>?, onTap: (NutrientGroup) -> Unit) {
    val colours = listOf(FoodColours.protein(), FoodColours.carbs(), FoodColours.fat())
    val empty = Palette.surfaceInset
    val shares = split?.let { listOf(it.first, it.second, it.third) }
    val described = shares?.let { "Energy today: protein ${it[0]} percent, carbohydrate ${it[1]} percent, fat ${it[2]} percent." } ?: "No energy logged."
    val tap = Modifier.pointerInput(shares) {
        detectTapGestures { at ->
            val group = FoodLogic.ringSector(at.x - size.width / 2f, at.y - size.height / 2f, shares)
            if (group != null) onTap(group)
        }
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(132.dp).semantics { contentDescription = described }.then(tap)) {
        Canvas(Modifier.size(132.dp)) {
            val width = 16.dp.toPx()
            val inset = width / 2
            val box = Size(size.width - width, size.height - width)
            val at = Offset(inset, inset)
            if (shares == null) {
                drawArc(empty, 0f, 360f, useCenter = false, topLeft = at, size = box, style = Stroke(width))
            } else {
                // Starts at the top and runs clockwise: protein, carbohydrate, fat. A small gap separates the parts.
                var start = -90f
                val gap = if (shares.count { it > 0 } > 1) 3f else 0f
                shares.forEachIndexed { i, share ->
                    val sweep = share / 100f * 360f
                    if (sweep > gap) drawArc(colours[i], start + gap / 2, sweep - gap, useCenter = false, topLeft = at, size = box, style = Stroke(width, cap = StrokeCap.Butt))
                    start += sweep
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(FoodLogic.whole(total.kcal), style = NoopType.number(28f), color = Palette.textPrimary)
            Text("kcal", style = NoopType.caption, color = Palette.textSecondary)
        }
    }
}

@Composable
private fun MacroLine(label: String, grams: Double?, percent: Int?, colour: Color?, open: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp).clickable(onClickLabel = "Show what is in $label", onClick = onClick),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(colour ?: Palette.surfaceInset))
        Text(label, style = NoopType.subhead.copy(fontWeight = if (open) FontWeight.SemiBold else FontWeight.Normal), color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Text((grams?.let { "${FoodLogic.whole(it)} g" } ?: "") + (percent?.let { " · $it%" } ?: "") + if (open) "  ▾" else "  ▸", style = NoopType.subhead, color = Palette.textSecondary)
    }
}

/** One group's figures, each with its amount, its share of the published daily reference where there is one, and a bar. */
@Composable
private fun NutrientRows(group: NutrientGroup, totals: Map<String, Double>, fromSupplements: Map<String, Double>, weightKg: Double?, colour: Color, track: Color) {
    for (n in FoodNutrients.of(group)) {
        val value = totals[n.key] ?: 0.0
        val supplements = fromSupplements[n.key] ?: 0.0
        val reference = FoodNutrients.reference(n, weightKg)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth()) {
                Text(n.label, style = NoopType.caption, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    FoodNutrients.format(value, n.unit) + (reference?.let { " · ${Math.round(value / it * 100)}% of ${FoodNutrients.format(it, n.unit)}" } ?: ""),
                    style = NoopType.caption, color = Palette.textSecondary,
                )
            }
            if (reference != null) {
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(track)) {
                    Box(Modifier.fillMaxWidth((value / reference).coerceIn(0.0, 1.0).toFloat()).height(5.dp).clip(RoundedCornerShape(3.dp)).background(colour))
                }
            }
            if (supplements > 0) Text("${FoodNutrients.format(supplements, n.unit)} of that from supplements.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

/** Everything about one logged item: its calories and grams, the energy split, and its full breakdown, for the amount eaten. */
@Composable
private fun EntryNutrients(entry: FoodEntry, dishes: List<Dish>, weightKg: Double?) {
    val detail = remember(entry, dishes) { FoodNutrients.forEntry(entry, dishes) }
    val m = entry.macros
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surfaceInset).padding(12.dp)) {
        Text("${entry.name}: ${FoodLogic.amountPhrase(entry.amount)}", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
        Text(FoodLogic.line(m) + " · fibre ${FoodLogic.whole(m.fibre)} g", style = NoopType.caption, color = Palette.textSecondary)
        FoodLogic.split(m)?.let { (p, c, f) ->
            Text("Its energy is $p% protein, $c% carbohydrate and $f% fat.", style = NoopType.caption, color = Palette.textSecondary)
        }
        if (detail.isEmpty()) {
            Text("This one has no finer breakdown yet. Open Vitamins or Minerals above and tap \"Work out what is missing\".", style = NoopType.caption, color = Palette.textSecondary)
        } else {
            for (group in NutrientGroup.entries) {
                val colour = when (group) {
                    NutrientGroup.PROTEIN -> FoodColours.protein()
                    NutrientGroup.CARBS -> FoodColours.carbs()
                    NutrientGroup.FAT -> FoodColours.fat()
                    else -> Palette.accent
                }
                Text(group.title, style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary, modifier = Modifier.padding(top = 6.dp))
                NutrientRows(group, detail, emptyMap(), weightKg, colour, Palette.surfaceBase)
            }
            Text("Each bar is this one item against a whole day's published reference. Supplements are not part of a meal and are counted in the day's totals only.", style = NoopType.caption, color = Palette.textTertiary)
        }
    }
}

/** What is inside one part of the ring: each nutrient's total for the day, the part from supplements, and a bar against a published reference where there is one. */
@Composable
private fun NutrientPanel(
    group: NutrientGroup, total: Macros, detail: DayDetail, weightKg: Double?, store: FoodStore, stack: List<Supplement>,
    known: Map<String, SupplementContent>, missingDishes: List<Dish>, onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val ai = remember { FoodEstimator.provider(context) }
    val colour = when (group) {
        NutrientGroup.PROTEIN -> FoodColours.protein()
        NutrientGroup.CARBS -> FoodColours.carbs()
        NutrientGroup.FAT -> FoodColours.fat()
        else -> Palette.accent
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surfaceInset).padding(12.dp)) {
        Text(group.title, style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
        when (group) {
            NutrientGroup.PROTEIN -> Text("Total protein today: ${FoodLogic.whole(total.protein)} g.", style = NoopType.caption, color = Palette.textSecondary)
            NutrientGroup.FAT -> Text("Total fat today: ${FoodLogic.whole(total.fat)} g.", style = NoopType.caption, color = Palette.textSecondary)
            NutrientGroup.CARBS -> Text("Total carbohydrate today: ${FoodLogic.whole(total.carbs)} g, with ${FoodLogic.whole(total.fibre)} g of fibre.", style = NoopType.caption, color = Palette.textSecondary)
            else -> {}
        }
        NutrientRows(group, detail.totals, detail.fromSupplements, weightKg, colour, Palette.surfaceBase)
        Text(FoodNutrients.referenceSource(group), style = NoopType.caption, color = Palette.textTertiary)
        Text("These finer figures are estimates from typical food composition and are rougher than the calories and grams above.", style = NoopType.caption, color = Palette.textTertiary)

        if (detail.foodsWithout.isNotEmpty() || detail.foodsOutdated.isNotEmpty()) {
            if (detail.foodsWithout.isNotEmpty()) {
                Text("Not counted yet: ${detail.foodsWithout.joinToString(", ")}. ${if (detail.foodsWithout.size == 1) "It has" else "They have"} no breakdown.", style = NoopType.caption, color = Palette.textSecondary)
            }
            if (detail.foodsOutdated.isNotEmpty()) {
                Text("Worked out before glycine and arginine were added, so those two are missing for: ${detail.foodsOutdated.joinToString(", ")}.", style = NoopType.caption, color = Palette.textSecondary)
            }
            if (missingDishes.isNotEmpty()) {
                NoopButton(text = if (busy) "Working it out…" else "Work out what is missing", kind = NoopButtonKind.Secondary, fullWidth = true, enabled = !busy) {
                    busy = true; message = null
                    scope.launch {
                        var failed: String? = null
                        for (dish in missingDishes) {
                            FoodEstimator.estimate(context, dish.name, dish.description.ifBlank { "One portion with ${FoodLogic.line(dish.macros)}." }, dish.store, dish.photos)
                                // The dish keeps its own calories and grams; only the finer figures are taken, and only those that fit them.
                                .onSuccess { e -> store.save(dish.copy(detail = FoodNutrients.sane(e.detail, dish.macros, FoodNutrients.FOOD_MAX_TIMES), detailVersion = FoodNutrients.VERSION)) }
                                .onFailure { failed = it.message }
                        }
                        busy = false
                        message = failed
                        onChanged()
                    }
                }
            }
        }

        if (stack.isNotEmpty()) {
            val unknown = stack.filter { FoodNutrients.contentFor(it, known) == null }
            if (detail.supplementsWithout.isNotEmpty()) {
                Text("Ticked today but not counted: ${detail.supplementsWithout.joinToString(", ")}.", style = NoopType.caption, color = Palette.textSecondary)
            }
            if (unknown.isNotEmpty()) {
                NoopButton(text = if (busy) "Working it out…" else "Work out what my supplements contain", kind = NoopButtonKind.Secondary, fullWidth = true, enabled = !busy) {
                    busy = true; message = null
                    scope.launch {
                        FoodEstimator.supplements(context, stack)
                            .onSuccess { store.saveSupplementContents(it) }
                            .onFailure { message = it.message }
                        busy = false
                        onChanged()
                    }
                }
            } else {
                Text("Supplements are counted on the days you tick them on My Day. What one dose of each was taken to contain:", style = NoopType.caption, color = Palette.textSecondary)
                for (s in stack) known[s.id]?.let { c ->
                    Text("${s.name}: ${c.basis.ifBlank { "nothing from this list" }}", style = NoopType.caption, color = Palette.textTertiary)
                }
            }
        }
        if (detail.foodsWithout.isNotEmpty() || detail.foodsOutdated.isNotEmpty() || (stack.isNotEmpty() && stack.any { FoodNutrients.contentFor(it, known) == null })) {
            Text(
                (ai?.let { "Working these out sends the dish's name, description and photos, or your supplements' names and doses, to ${it.displayName}, the service your AI Coach uses. " }
                    ?: "Working these out needs the AI Coach to have a key saved. ") + "Only when you tap the button.",
                style = NoopType.caption, color = Palette.textTertiary,
            )
        }
        message?.let { Text(it, style = NoopType.caption, color = Palette.textSecondary) }
    }
}

@Composable
private fun GoalBar(g: GoalProgress) {
    val colour = when (g.label) {
        "Protein" -> FoodColours.protein()
        "Carbs" -> FoodColours.carbs()
        "Fat" -> FoodColours.fat()
        else -> Palette.accent
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(g.label, style = NoopType.caption, color = Palette.textPrimary, modifier = Modifier.weight(1f))
            Text(g.text, style = NoopType.caption, color = Palette.textSecondary)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.surfaceInset)) {
            Box(Modifier.fillMaxWidth(g.fraction).height(6.dp).clip(RoundedCornerShape(3.dp)).background(colour))
        }
    }
}

/** The wearer's own daily goals. Every field is optional; leaving one blank means no goal for it. */
@Composable
private fun GoalsEditor(goals: FoodGoals, onSave: (FoodGoals) -> Unit) {
    fun text(v: Double?) = v?.let { FoodLogic.whole(it) }.orEmpty()
    var kcal by remember { mutableStateOf(text(goals.kcal)) }
    var protein by remember { mutableStateOf(text(goals.protein)) }
    var carbs by remember { mutableStateOf(text(goals.carbs)) }
    var fat by remember { mutableStateOf(text(goals.fat)) }
    var fibre by remember { mutableStateOf(text(goals.fibre)) }
    var message by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text("Your daily goals. Fill in only the ones you want; a blank one is not tracked.", style = NoopType.caption, color = Palette.textSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(kcal, { kcal = it }, label = { Text("kcal") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            OutlinedTextField(protein, { protein = it }, label = { Text("Protein g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            OutlinedTextField(carbs, { carbs = it }, label = { Text("Carbs g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(fat, { fat = it }, label = { Text("Fat g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            OutlinedTextField(fibre, { fibre = it }, label = { Text("Fibre g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            Box(Modifier.weight(1f))
        }
        message?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }
        NoopButton(text = "Save goals", fullWidth = true) {
            val parsed = listOf(FoodLogic.parseGoal(kcal, 10000.0), FoodLogic.parseGoal(protein, 500.0), FoodLogic.parseGoal(carbs, 1000.0), FoodLogic.parseGoal(fat, 500.0), FoodLogic.parseGoal(fibre, 200.0))
            if (parsed.all { it.second }) onSave(FoodGoals(parsed[0].first, parsed[1].first, parsed[2].first, parsed[3].first, parsed[4].first))
            else message = "One of those is not a daily amount. Use plain numbers, or leave a box blank."
        }
    }
}

@Composable
private fun FoodLogCard(dishes: List<Dish>, onLog: (Dish, FoodSlot, Double, Int) -> Unit, onEdit: (Dish) -> Unit, onAdd: () -> Unit) {
    val context = LocalContext.current
    val use24Hour = remember { com.noop.ui.ClockPrefs.uses24Hour(context) }
    // Null means now; a chosen time stays until something is logged with it.
    var minute by remember { mutableStateOf<Int?>(null) }
    var slot by remember { mutableStateOf(FoodLogic.slotAt(LocalTime.now().toSecondOfDay() / 60)) }
    var amount by remember { mutableStateOf(1.0) }
    var message by remember { mutableStateOf<String?>(null) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel("What did you eat?")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (s in FoodSlot.entries) PersonalChip(s.label, selected = s == slot, modifier = Modifier.weight(1f)) { slot = s; message = null }
            }
            PortionsRow(amount) { amount = it }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                Text("Eaten at", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    minute?.let { MyDayLogic.formatMinute(it, use24Hour) } ?: "Now",
                    style = NoopType.body, color = Palette.accent,
                    modifier = Modifier.clickable(onClickLabel = "Choose the time you ate") {
                        val now = LocalTime.now().toSecondOfDay() / 60
                        pickTime(context, minute ?: now) { picked ->
                            val held = FoodLogic.notAfterNow(picked, LocalTime.now().toSecondOfDay() / 60)
                            minute = held
                            // Choosing 08:00 at midday means breakfast, so the meal follows the time.
                            if (slot != FoodSlot.SNACK) slot = FoodLogic.slotAt(held)
                        }
                    }.padding(horizontal = 8.dp, vertical = 12.dp),
                )
                if (minute != null) {
                    Text(
                        "Now", style = NoopType.caption, color = Palette.accent,
                        modifier = Modifier.clickable(onClickLabel = "Set the time back to now") { minute = null }.padding(horizontal = 8.dp, vertical = 12.dp),
                    )
                }
            }
            val list = FoodLogic.dishesFor(dishes, slot)
            if (list.isEmpty()) {
                Text("No ${slot.label.lowercase()} dishes yet. Add one below.", style = NoopType.subhead, color = Palette.textSecondary)
            }
            for (dish in list) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        NoopButton(text = dish.name, kind = NoopButtonKind.Secondary, fullWidth = true) {
                            val at = minute ?: (LocalTime.now().toSecondOfDay() / 60)
                            onLog(dish, slot, amount, at)
                            message = "Logged ${dish.name} at ${MyDayLogic.formatMinute(at, use24Hour)}, ${FoodLogic.whole((dish.macros * amount).kcal)} kcal." +
                                (slot.meal?.let { " ${it.label} time saved too." } ?: "")
                            amount = 1.0
                            minute = null
                        }
                        Text(FoodLogic.line(dish.macros * amount), style = NoopType.caption, color = Palette.textSecondary)
                    }
                    Text(
                        "Edit", style = NoopType.caption, color = Palette.accent,
                        modifier = Modifier.clickable(onClickLabel = "Edit ${dish.name}") { onEdit(dish) }.padding(horizontal = 8.dp, vertical = 12.dp),
                    )
                }
            }
            message?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }
            NoopButton(text = "Add a dish, recipe or product", fullWidth = true, onClick = onAdd)
        }
    }
}

/**
 * "Take photo" and "Choose photo". [onPhoto] gets the path of the imported copy, or null when the
 * picture could not be read. Shared by the dish editor and the supplement stack.
 */
@Composable
internal fun PhotoButtons(store: FoodStore, onPhoto: (String?) -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) onPhoto(store.importPhoto(uri)) }
    val captureUri = remember { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", store.captureFile()) }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) onPhoto(store.importPhoto(captureUri)) }
    // The app holds the camera permission for the face scan, and Android then refuses to open the
    // camera app for a photo unless that permission has been granted, so it is asked for first.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) runCatching { take.launch(captureUri) }.onFailure { onMessage("No camera app answered.") }
        else onMessage("Camera permission was not given. Choose a photo from the gallery instead.")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        NoopButton(text = "Take photo", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                runCatching { take.launch(captureUri) }.onFailure { onMessage("No camera app answered.") }
            } else {
                permission.launch(Manifest.permission.CAMERA)
            }
        }
        NoopButton(text = "Choose photo", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
            runCatching { pick.launch("image/*") }.onFailure { onMessage("No gallery app answered.") }
        }
    }
}

/** How many of the dish's portions were eaten, in quarter steps. */
@Composable
private fun PortionsRow(amount: Double, onChange: (Double) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("Portions", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        com.noop.ui.StepperField(
            value = FoodLogic.amountText(amount),
            accessibility = "Portions eaten",
            onMinus = { onChange(FoodLogic.stepAmount(amount, up = false)) },
            onPlus = { onChange(FoodLogic.stepAmount(amount, up = true)) },
        )
    }
}

/** The phone's own clock dialog, opened at [minute] of the day; [onPicked] gets the chosen minute of the day. */
internal fun pickTime(context: Context, minute: Int, onPicked: (Int) -> Unit) {
    android.app.TimePickerDialog(
        context,
        { _, hour, min -> onPicked(hour * 60 + min) },
        minute / 60, minute % 60, com.noop.ui.ClockPrefs.uses24Hour(context),
    ).show()
}

/** Adds or changes a dish: typed figures, or an estimate from a description and photos. */
@Composable
private fun DishEditor(store: FoodStore, original: Dish?, onLog: (Dish, FoodSlot, Double, Int) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val key = original?.id ?: "new"
    var name by remember(key) { mutableStateOf(original?.name.orEmpty()) }
    var description by remember(key) { mutableStateOf(original?.description.orEmpty()) }
    var shop by remember(key) { mutableStateOf(original?.store.orEmpty()) }
    var slots by remember(key) { mutableStateOf(original?.slots ?: setOf(FoodSlot.SNACK)) }
    var photos by remember(key) { mutableStateOf(original?.photos.orEmpty()) }
    var basis by remember(key) { mutableStateOf(original?.basis.orEmpty()) }
    var detail by remember(key) { mutableStateOf(original?.detail.orEmpty()) }
    fun text(v: Double?) = v?.let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(it) }.orEmpty()
    var kcal by remember(key) { mutableStateOf(text(original?.macros?.kcal)) }
    var protein by remember(key) { mutableStateOf(text(original?.macros?.protein)) }
    var carbs by remember(key) { mutableStateOf(text(original?.macros?.carbs)) }
    var fat by remember(key) { mutableStateOf(text(original?.macros?.fat)) }
    var fibre by remember(key) { mutableStateOf(text(original?.macros?.fibre)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(key) { mutableStateOf<String?>(null) }
    // The recipe: ingredients added line by line, and how many portions its quantities make.
    var ingredients by remember(key) { mutableStateOf(original?.ingredients.orEmpty()) }
    var makes by remember(key) { mutableStateOf(original?.makes ?: 1.0) }
    var makesText by remember(key) { mutableStateOf(text(original?.makes ?: 1.0)) }
    var newLines by remember(key) { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var recipeNote by remember(key) { mutableStateOf<String?>(null) }
    // For "Save and log it": how much was eaten and when. Null time means now.
    var amount by remember(key) { mutableStateOf(1.0) }
    var minute by remember(key) { mutableStateOf<Int?>(null) }
    val use24Hour = remember { com.noop.ui.ClockPrefs.uses24Hour(context) }

    fun number(t: String): Double? = t.trim().replace(',', '.').toDoubleOrNull()
    fun addPhoto(path: String?) {
        if (path == null) message = "That photo could not be read." else photos = (photos + path).takeLast(FoodEstimator.MAX_PHOTOS)
    }
    /** One portion's figures as the fields stand; blank fields count as nothing. */
    fun figures() = RecipeFigures(Macros(number(kcal) ?: 0.0, number(protein) ?: 0.0, number(carbs) ?: 0.0, number(fat) ?: 0.0, number(fibre) ?: 0.0), detail)
    fun show(f: RecipeFigures) {
        kcal = text(f.macros.kcal); protein = text(f.macros.protein); carbs = text(f.macros.carbs); fat = text(f.macros.fat); fibre = text(f.macros.fibre)
        detail = f.detail
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel(if (original == null) "New dish, recipe or product" else "Edit ${original.name}")
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                description, { description = it }, label = { Text("What is in it, and how much you have") }, minLines = 2,
                colors = personalFieldColors(), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(shop, { shop = it }, label = { Text("Where you buy it (optional)") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.fillMaxWidth())
            Text("Offer it at", style = NoopType.caption, color = Palette.textSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (s in FoodSlot.entries) PersonalChip(s.label, selected = s in slots, modifier = Modifier.weight(1f)) { slots = if (s in slots) slots - s else slots + s }
            }

            Text("Photos (the product, its nutrition label, or the plate)", style = NoopType.caption, color = Palette.textSecondary)
            if (photos.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (path in photos) {
                        val bitmap = remember(path) { runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap() }.getOrNull() }
                        Box(Modifier.size(84.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Remove this photo") { photos = photos - path }) {
                            if (bitmap != null) Image(bitmap, contentDescription = "Photo for $name. Tap to remove.", contentScale = ContentScale.Crop, modifier = Modifier.size(84.dp))
                        }
                    }
                }
                Text("Tap a photo to remove it.", style = NoopType.caption, color = Palette.textTertiary)
            }
            PhotoButtons(store, onPhoto = { addPhoto(it) }, onMessage = { message = it })

            val ai = remember { FoodEstimator.provider(context) }
            NoopButton(text = if (busy) "Estimating…" else "Estimate with AI", fullWidth = true, enabled = !busy) {
                busy = true
                message = null
                scope.launch {
                    FoodEstimator.estimate(context, name, description, shop, photos)
                        .onSuccess { e ->
                            if (name.isBlank()) name = e.name
                            kcal = text(e.macros.kcal); protein = text(e.macros.protein); carbs = text(e.macros.carbs); fat = text(e.macros.fat); fibre = text(e.macros.fibre)
                            basis = "${ai?.displayName ?: "AI"}'s estimate. ${e.basis}"
                            detail = e.detail
                            // A fresh estimate of the whole dish replaces its figures, so lines added earlier are no longer a part of them.
                            ingredients = emptyList()
                            message = "Figures filled in. Check them, then save."
                        }
                        .onFailure { message = it.message ?: "The estimate did not come back." }
                    busy = false
                }
            }
            Text(
                (ai?.let { "This sends the name, the description, where you buy it and these photos to ${it.displayName}, the service your AI Coach is set up with. " }
                    ?: "This uses the service your AI Coach is set up with, and it has no key saved yet. ") +
                    "Nothing else is sent, and only when you tap the button.",
                style = NoopType.caption, color = Palette.textTertiary,
            )

            Text("Recipe ingredients", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
            Text(
                if (original != null && ingredients.isEmpty()) "Add to this recipe here. Each ingredient's figures are added to the dish's, and it can be taken out again."
                else "Build a recipe from its ingredients, or add to one. Each ingredient's figures are added to the dish's, and it can be taken out again.",
                style = NoopType.caption, color = Palette.textSecondary,
            )
            for (i in ingredients) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(i.text, style = NoopType.body, color = Palette.textPrimary)
                        Text(FoodLogic.line(i.macros), style = NoopType.caption, color = Palette.textSecondary)
                    }
                    Text(
                        "Remove", style = NoopType.caption, color = Palette.accent,
                        modifier = Modifier.clickable(onClickLabel = "Take ${i.text} out of the recipe") {
                            show(FoodRecipe.removed(figures(), i, makes))
                            ingredients = ingredients - i
                            basis = "Recipe figures, changed by taking out ${i.text}."
                            recipeNote = "${i.text} taken out. Save to keep the change."
                        }.padding(horizontal = 8.dp, vertical = 12.dp),
                    )
                }
            }
            OutlinedTextField(
                newLines, { newLines = it }, label = { Text("Ingredients to add, one per line, with amounts") }, minLines = 2,
                placeholder = { Text("5 strawberries\n1 tbsp chia seeds") }, colors = personalFieldColors(), modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text("These amounts make this many portions", style = NoopType.caption, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                OutlinedTextField(
                    makesText,
                    {
                        makesText = it
                        val to = FoodRecipe.makes(it)
                        if (to != makes) {
                            if (ingredients.isNotEmpty()) show(FoodRecipe.remade(figures(), ingredients, makes, to))
                            makes = to
                        }
                    },
                    singleLine = true, colors = personalFieldColors(), modifier = Modifier.width(84.dp),
                )
            }
            NoopButton(text = if (adding) "Working it out…" else "Add to the recipe", kind = NoopButtonKind.Secondary, fullWidth = true, enabled = !adding) {
                val lines = FoodRecipe.lines(newLines)
                if (lines.isEmpty()) recipeNote = "Write the ingredients first, one per line, with amounts."
                else {
                    adding = true
                    recipeNote = null
                    scope.launch {
                        FoodEstimator.ingredients(context, lines)
                            .onSuccess { found ->
                                // A dish with no figures and no ingredients yet is built from these alone, so their breakdown is the whole of it.
                                val fromNothing = ingredients.isEmpty() && listOf(kcal, protein, carbs, fat).all { (number(it) ?: 0.0) == 0.0 }
                                show(FoodRecipe.added(figures(), found, makes, fromNothing))
                                ingredients = ingredients + found
                                basis = "${ai?.displayName ?: "AI"}'s estimate for the added ingredients, on top of the figures the dish had."
                                newLines = ""
                                recipeNote = "${found.size} added: ${FoodLogic.whole(found.sumOf { it.macros.kcal } / makes)} kcal more a portion. Check the figures, then save."
                            }
                            .onFailure { recipeNote = it.message ?: "The figures did not come back." }
                        adding = false
                    }
                }
            }
            Text(
                (ai?.let { "This sends only the ingredient lines to ${it.displayName}, and only when you tap the button. " } ?: "This uses the service your AI Coach is set up with, and it has no key saved yet. ") +
                    "Amounts are taken as raw unless the line says cooked, tinned or dried.",
                style = NoopType.caption, color = Palette.textTertiary,
            )
            recipeNote?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }

            Text("One normal portion", style = NoopType.caption, color = Palette.textSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(kcal, { kcal = it; basis = "" }, label = { Text("kcal") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                OutlinedTextField(protein, { protein = it; basis = "" }, label = { Text("Protein g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                OutlinedTextField(carbs, { carbs = it; basis = "" }, label = { Text("Carbs g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(fat, { fat = it; basis = "" }, label = { Text("Fat g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                OutlinedTextField(fibre, { fibre = it; basis = "" }, label = { Text("Fibre g") }, singleLine = true, colors = personalFieldColors(), modifier = Modifier.weight(1f))
                Box(Modifier.weight(1f))
            }
            if (basis.isNotBlank()) Text(basis, style = NoopType.caption, color = Palette.textSecondary)
            Text(
                if (detail.isEmpty()) "No finer breakdown yet (amino acids, fats, vitamins, minerals). Estimate with AI adds one."
                else "Finer breakdown held: ${detail.size} figures for amino acids, fats, sugars, vitamins and minerals.",
                style = NoopType.caption, color = Palette.textTertiary,
            )
            message?.let { Text(it, style = NoopType.subhead, color = Palette.textSecondary) }

            /** The dish as the fields stand, or null with the reason shown. */
            fun dishOrNull(): Dish? {
                val k = number(kcal); val p = number(protein); val c = number(carbs); val f = number(fat)
                val macros = if (k != null && p != null && c != null && f != null) Macros(k, p, c, f, number(fibre) ?: 0.0) else null
                return when {
                    name.isBlank() -> { message = "Give it a name."; null }
                    slots.isEmpty() -> { message = "Choose when to offer it."; null }
                    macros == null || !macros.plausible -> { message = "Fill in kcal, protein, carbs and fat for one portion, or tap Estimate."; null }
                    else -> Dish(
                        original?.id ?: UUID.randomUUID().toString(), name.trim(), slots, macros, description.trim(), shop.trim(),
                        basis.ifBlank { "Figures typed in by hand." }, photos,
                        // Figures typed over an estimate keep its finer breakdown only where it still fits them.
                        FoodNutrients.sane(detail, macros, FoodNutrients.FOOD_MAX_TIMES),
                        // A fresh estimate is under the current list; an untouched older breakdown keeps its own mark.
                        if (detail.isEmpty()) 0 else if (detail == original?.detail) original.detailVersion else FoodNutrients.VERSION,
                        ingredients, makes,
                    )
                }
            }

            Text("Eating it now? Say how much, and it goes into today's total.", style = NoopType.caption, color = Palette.textSecondary)
            PortionsRow(amount) { amount = it }
            number(kcal)?.let { k ->
                if (amount != 1.0) Text("${FoodLogic.amountPhrase(amount).replaceFirstChar { it.uppercase() }} is about ${FoodLogic.whole(k * amount)} kcal.", style = NoopType.caption, color = Palette.textSecondary)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                Text("Eaten at", style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    minute?.let { MyDayLogic.formatMinute(it, use24Hour) } ?: "Now",
                    style = NoopType.body, color = Palette.accent,
                    modifier = Modifier.clickable(onClickLabel = "Choose the time you ate") {
                        pickTime(context, minute ?: (LocalTime.now().toSecondOfDay() / 60)) { minute = FoodLogic.notAfterNow(it, LocalTime.now().toSecondOfDay() / 60) }
                    }.padding(horizontal = 8.dp, vertical = 12.dp),
                )
            }
            NoopButton(text = "Save and log it", fullWidth = true) {
                dishOrNull()?.let { dish ->
                    store.save(dish)
                    val at = minute ?: (LocalTime.now().toSecondOfDay() / 60)
                    onLog(dish, FoodLogic.slotFor(dish, at), amount, at)
                    onDone()
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NoopButton(text = "Save only", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    dishOrNull()?.let { store.save(it); onDone() }
                }
                NoopButton(text = "Cancel", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f), onClick = onDone)
            }
            if (original != null) {
                Text(
                    "Delete this dish", style = NoopType.caption, color = Palette.accent,
                    modifier = Modifier.clickable(onClickLabel = "Delete ${original.name}") { store.delete(original); onDone() }.padding(vertical = 10.dp),
                )
                Text("Deleting a dish keeps what you already logged.", style = NoopType.caption, color = Palette.textTertiary)
            }
        }
    }
}

/**
 * On Today, straight after "Just eaten": the dishes for that meal, so one more tap says what it was.
 * The meal's time has already been saved by the button, so this only adds the food.
 */
@Composable
fun FoodQuickPick(slot: FoodSlot, onLogged: (String) -> Unit) {
    val context = LocalContext.current
    val store = remember { FoodStore(context) }
    val dishes = remember(slot) { FoodLogic.dishesFor(store.dishes(), slot) }
    if (dishes.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Text(if (slot == FoodSlot.SNACK) "Which snack?" else "What was it?", style = NoopType.caption, color = Palette.textSecondary)
        for (dish in dishes) {
            NoopButton(text = dish.name, kind = NoopButtonKind.Secondary, fullWidth = true) {
                store.add(FoodLogic.entry(dish, slot, 1.0, System.currentTimeMillis() / 1000))
                onLogged("Logged ${dish.name}, ${FoodLogic.whole(dish.macros.kcal)} kcal. Totals, and changing the time, are on the Meals screen.")
            }
        }
    }
}
