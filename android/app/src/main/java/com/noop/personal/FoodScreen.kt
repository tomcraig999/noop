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
    FoodTodayCard(
        FoodLogic.day(entries, LocalDate.now().toString(), zone), dishes, weight, goals,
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
    onGoals: (FoodGoals) -> Unit, onRemove: (FoodEntry) -> Unit, onRetime: (FoodEntry, Int) -> Unit,
) {
    var editGoals by remember { mutableStateOf(false) }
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
                    EnergyRing(t, split)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        MacroLine("Protein", t.protein, split?.first, FoodColours.protein())
                        MacroLine("Carbs", t.carbs, split?.second, FoodColours.carbs())
                        MacroLine("Fat", t.fat, split?.third, FoodColours.fat())
                        MacroLine("Fibre", t.fibre, null, null)
                    }
                }
                if (split != null) Text("The ring and the percentages show each one's share of the day's energy.", style = NoopType.caption, color = Palette.textTertiary)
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
                        Column(Modifier.weight(1f)) {
                            Text(e.name, style = NoopType.body, color = Palette.textPrimary)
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
                }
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
private fun EnergyRing(total: Macros, split: Triple<Int, Int, Int>?) {
    val colours = listOf(FoodColours.protein(), FoodColours.carbs(), FoodColours.fat())
    val empty = Palette.surfaceInset
    val shares = split?.let { listOf(it.first, it.second, it.third) }
    val described = shares?.let { "Energy today: protein ${it[0]} percent, carbohydrate ${it[1]} percent, fat ${it[2]} percent." } ?: "No energy logged."
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(132.dp).semantics { contentDescription = described }) {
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
private fun MacroLine(label: String, grams: Double, percent: Int?, colour: Color?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(colour ?: Palette.surfaceInset))
        Text(label, style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Text("${FoodLogic.whole(grams)} g" + (percent?.let { " · $it%" } ?: ""), style = NoopType.subhead, color = Palette.textSecondary)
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
            NoopButton(text = "Add a dish or product", fullWidth = true, onClick = onAdd)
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
    fun text(v: Double?) = v?.let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(it) }.orEmpty()
    var kcal by remember(key) { mutableStateOf(text(original?.macros?.kcal)) }
    var protein by remember(key) { mutableStateOf(text(original?.macros?.protein)) }
    var carbs by remember(key) { mutableStateOf(text(original?.macros?.carbs)) }
    var fat by remember(key) { mutableStateOf(text(original?.macros?.fat)) }
    var fibre by remember(key) { mutableStateOf(text(original?.macros?.fibre)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(key) { mutableStateOf<String?>(null) }
    // For "Save and log it": how much was eaten and when. Null time means now.
    var amount by remember(key) { mutableStateOf(1.0) }
    var minute by remember(key) { mutableStateOf<Int?>(null) }
    val use24Hour = remember { com.noop.ui.ClockPrefs.uses24Hour(context) }

    fun number(t: String): Double? = t.trim().replace(',', '.').toDoubleOrNull()
    fun addPhoto(path: String?) {
        if (path == null) message = "That photo could not be read." else photos = (photos + path).takeLast(FoodEstimator.MAX_PHOTOS)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) addPhoto(store.importPhoto(uri)) }
    val captureUri = remember { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", store.captureFile()) }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) addPhoto(store.importPhoto(captureUri)) }
    // The app holds the camera permission for the face scan, and Android then refuses to open the
    // camera app for a photo unless that permission has been granted, so it is asked for first.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) runCatching { take.launch(captureUri) }.onFailure { message = "No camera app answered." }
        else message = "Camera permission was not given. Choose a photo from the gallery instead."
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PersonalCardLabel(if (original == null) "New dish or product" else "Edit ${original.name}")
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NoopButton(text = "Take photo", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        runCatching { take.launch(captureUri) }.onFailure { message = "No camera app answered." }
                    } else {
                        permission.launch(Manifest.permission.CAMERA)
                    }
                }
                NoopButton(text = "Choose photo", kind = NoopButtonKind.Secondary, modifier = Modifier.weight(1f)) {
                    runCatching { pick.launch("image/*") }.onFailure { message = "No gallery app answered." }
                }
            }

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
