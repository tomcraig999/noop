package com.noop.personal

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.noop.ui.NoopButton
import com.noop.ui.NoopButtonKind
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Palette
import com.noop.ui.rememberRequestScan
import java.io.File

/** Weigh-ins read straight from the scale, and which scale it was. */
class ScaleStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("personal_scale", Context.MODE_PRIVATE)

    var address: String?
        get() = prefs.getString("address", null)
        set(value) = prefs.edit().putString("address", value).apply()

    var protocolByte: Int?
        get() = prefs.getInt("protocolByte", -1).takeIf { it >= 0 }
        set(value) = prefs.edit().putInt("protocolByte", value ?: -1).apply()

    /** The tuning last worked out against the Renpho app, in percentage points of body fat. */
    var tuning: Double?
        get() = if (prefs.contains("tuning")) prefs.getFloat("tuning", 0f).toDouble() else null
        set(value) = prefs.edit().apply { if (value == null) remove("tuning") else putFloat("tuning", value.toFloat()) }.apply()

    /** Renpho body-fat figures typed in by hand, keyed by the time of the weigh-in they belong to. */
    fun typed(): Map<Long, Double> = try {
        org.json.JSONObject(prefs.getString("typed", "{}") ?: "{}").let { o -> o.keys().asSequence().associate { it.toLong() to o.getDouble(it) } }
    } catch (_: Exception) {
        emptyMap()
    }

    fun type(atMs: Long, bodyFatPct: Double) {
        val o = org.json.JSONObject()
        for ((t, v) in typed()) o.put(t.toString(), v)
        o.put(atMs.toString(), bodyFatPct)
        prefs.edit().putString("typed", o.toString()).apply()
    }

    fun weighIns(): List<ScaleProtocol.WeighIn> = ScaleProtocol.decode(prefs.getString("weighIns", null))

    fun add(w: ScaleProtocol.WeighIn) = save(weighIns() + w)

    fun removeLast() = save(weighIns().dropLast(1))

    private fun save(list: List<ScaleProtocol.WeighIn>) = prefs.edit().putString("weighIns", ScaleProtocol.encode(list.takeLast(2000))).apply()
}

private enum class WeighStage { IDLE, LISTENING, CONNECTED, SAVED, NOTHING_HEARD, NO_READING }

/**
 * Weighing in straight from the scale: listen, connect when it wakes, wait for the number to settle,
 * save it, let go of the scale. [onSaved] is called once a weigh-in is stored.
 */
@Composable
internal fun WeighInCard(readings: List<BodyReading>, profile: ScaleBody.Profile, onSaved: () -> Unit, onOpenTest: () -> Unit) {
    val context = LocalContext.current
    val store = remember { ScaleStore(context) }
    val probe = remember { ScaleProbe(context.applicationContext) }
    var stage by remember { mutableStateOf(WeighStage.IDLE) }
    var saved by remember { mutableStateOf<ScaleProtocol.WeighIn?>(null) }
    var history by remember { mutableStateOf(store.weighIns()) }
    DisposableEffect(Unit) { onDispose { probe.close() } }

    val start = rememberRequestScan {
        val capture = ScaleProtocol.Capture()
        saved = null
        probe.close()
        probe.log.clear()
        probe.wanted = store.address
        probe.rememberedByte = store.protocolByte
        probe.connectWhenHeard = true
        probe.onWeight = { frame, address, byte ->
            if (stage != WeighStage.SAVED) {
                stage = WeighStage.CONNECTED
                capture.feed(frame, System.currentTimeMillis())?.let { w ->
                    store.add(w)
                    store.address = address
                    store.protocolByte = byte
                    saved = w
                    history = store.weighIns()
                    stage = WeighStage.SAVED
                    probe.close()
                    onSaved()
                }
            }
        }
        stage = WeighStage.LISTENING
        probe.listen()
    }
    // The listener and the connection end by themselves; this card has to notice, or it would wait for ever.
    val listening = probe.listening.value
    val linked = probe.connected.value
    val lines = probe.log.size
    LaunchedEffect(listening, linked, lines) {
        if (stage == WeighStage.LISTENING && !listening && linked == null &&
            probe.log.any { l -> ENDINGS.any { l.contains(it) } }
        ) stage = WeighStage.NOTHING_HEARD
        if (stage == WeighStage.CONNECTED && linked == null) stage = WeighStage.NO_READING
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Weigh in from the scale", style = NoopType.headline, color = Palette.textPrimary)
            val text = when (stage) {
                WeighStage.IDLE -> "Reads the weight straight from the scale over Bluetooth. Close the Renpho app first: the scale talks to one app at a time."
                WeighStage.LISTENING -> "Listening. Step on the scale with bare feet and stay on."
                WeighStage.CONNECTED -> "Connected. Stay on until the number settles."
                WeighStage.SAVED -> saved?.let {
                    "Saved: %.2f kg.".format(it.weightKg) + if (ScaleBody.usable(it)) "" else " The scale did not measure the body this time, which needs bare feet, so there is weight only."
                } ?: "Saved."
                WeighStage.NOTHING_HEARD -> "The scale was not heard, or would not connect. Step on to wake it, make sure the Renpho app is closed, and try again."
                WeighStage.NO_READING -> "The scale connected but let go before the number settled. Try again and stay on a little longer."
            }
            Text(text, style = NoopType.subhead, color = if (stage == WeighStage.SAVED) Palette.statusPositive else Palette.textSecondary)
            when (stage) {
                WeighStage.LISTENING, WeighStage.CONNECTED -> NoopButton("Cancel", kind = NoopButtonKind.Secondary, fullWidth = true) { probe.close(); stage = WeighStage.IDLE }
                else -> NoopButton(if (stage == WeighStage.SAVED) "Weigh in again" else "Weigh in", fullWidth = true, onClick = start)
            }
            var typed by remember { mutableStateOf(store.typed()) }
            var entry by remember { mutableStateOf("") }
            val pairs = ScaleBody.pairs(history, readings, typed)
            val fresh = ScaleBody.offset(pairs, profile)
            if (fresh != null && fresh.toFloat() != store.tuning?.toFloat()) store.tuning = fresh
            val tuning = fresh ?: store.tuning
            val recent = history.takeLast(5).reversed()
            if (recent.isNotEmpty()) {
                HorizontalDivider(color = Palette.hairlineStrong)
                Text("Read from the scale", style = NoopType.caption, color = Palette.textTertiary)
                for (w in recent) {
                    val e = ScaleBody.estimate(w, profile, tuning)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(w.atMs)), style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                        Text("%.2f kg".format(w.weightKg), style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                        Text(if (e != null) "%.1f%% fat".format(e.bodyFatPct) else "weight only", style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    if (e != null) {
                        Text(
                            "Fat-free %.2f kg, muscle %.2f kg, bone %.2f kg, skeletal muscle %.1f%%, water %.1f%%, protein %.1f%%, fat under the skin %.1f%%, resting %.0f kcal, BMI %.1f. Resistance %d / %d.".format(
                                e.fatFreeKg, e.muscleKg, e.boneKg, e.skeletalMusclePct, e.waterPct, e.proteinPct, e.subcutaneousFatPct, e.restingKcal, e.bmi, w.resistanceA, w.resistanceB,
                            ),
                            style = NoopType.caption,
                            color = Palette.textTertiary,
                        )
                    }
                }
                val who = when (profile.sex) { "male" -> "male"; "female" -> "female"; else -> "the mean of the male and female formulas" }
                Text(
                    "Body fat is an estimate from the scale's resistance by a published formula, using height %.0f cm and %s from your profile. ".format(profile.heightCm, who) +
                        if (tuning != null) "It is tuned to weigh-ins also taken in the Renpho app (%+.1f points%s).".format(tuning, if (pairs.isEmpty()) "" else ", from ${pairs.size}")
                        else "It is not tuned yet: weigh in with the Renpho app, then straight away here, and it will be brought into line with Renpho's figure.",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
                val last = history.lastOrNull()
                if (last != null && ScaleBody.usable(last) && pairs.none { it.weighIn.atMs == last.atMs }) {
                    OutlinedTextField(
                        value = entry,
                        onValueChange = { entry = it },
                        label = { Text("Renpho's body fat % for the last weigh-in") },
                        singleLine = true,
                        colors = personalFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val pct = entry.replace(',', '.').toDoubleOrNull()?.takeIf { it in 3.0..60.0 }
                    NoopButton("Tune to this figure", kind = NoopButtonKind.Secondary, fullWidth = true, enabled = pct != null) {
                        pct?.let { store.type(last.atMs, it); typed = store.typed(); entry = ""; onSaved() }
                    }
                }
                Text(
                    "Remove the last one",
                    style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Palette.accent,
                    modifier = Modifier.clickable { store.removeLast(); history = store.weighIns(); onSaved() }.padding(vertical = 6.dp),
                )
            }
            Text(
                "Scale test and log",
                style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Palette.accent,
                modifier = Modifier.clickable { probe.close(); onOpenTest() }.padding(vertical = 6.dp),
            )
        }
    }
}

/**
 * The scale test: listen, optionally try a connection, read the log, share it. Everything on it is
 * worded as what the bytes read as, because none of it has yet been held against the scale's display.
 */
@Composable
internal fun ScaleProbeView(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("personal_ui", Context.MODE_PRIVATE) }
    val probe = remember { ScaleProbe(context.applicationContext) }
    var typed by remember { mutableStateOf(prefs.getString("scaleAddress", "") ?: "") }
    val address = ScaleProtocol.cleanAddress(typed)
    probe.wanted = address
    DisposableEffect(Unit) { onDispose { probe.close() } }
    val listen = rememberRequestScan { probe.listen() }
    var connectTo by remember { mutableStateOf<String?>(null) }
    val connect = rememberRequestScan { connectTo?.let { probe.connect(it) } }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Scale test", style = NoopType.headline, color = Palette.textPrimary)
            for (step in listOf(
                "1. Close the Renpho app fully (swipe it away), so it is not holding the scale.",
                "2. Tap Listen, then step on the scale with bare feet and stay on until its number stops changing.",
                "3. If a scale appears below, step on again and tap Try a connection while its display is still lit.",
                "4. Tap Share the log and send it on.",
            )) Text(step, style = NoopType.subhead, color = Palette.textSecondary)
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it; prefs.edit().putString("scaleAddress", it).apply() },
                label = { Text("Scale's MAC address, from the Renpho app (optional)") },
                singleLine = true,
                colors = personalFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (typed.isNotBlank() && address == null) Text("An address is six pairs, like AA:BB:CC:11:22:33.", style = NoopType.caption, color = Palette.statusWarning)
            if (probe.listening.value) NoopButton("Stop listening", kind = NoopButtonKind.Secondary, fullWidth = true) { probe.stopListening() }
            else NoopButton("Listen", fullWidth = true, onClick = listen)
            NoopButton("Back", kind = NoopButtonKind.Tertiary, fullWidth = true) { probe.close(); onBack() }
        }
    }

    val b = probe.broadcast.value
    val l = probe.live.value
    if (b != null || l != null) {
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("What the bytes read as", style = NoopType.headline, color = Palette.textPrimary)
                if (b != null) {
                    Reading("From the broadcast", "%.2f kg".format(b.weightKg), if (b.settled) "settled" else "still moving")
                    Text("Bytes after the weight: ${b.trailer}. Whether any of them is a body measurement is what this test is for.", style = NoopType.caption, color = Palette.textTertiary)
                }
                if (l != null) {
                    Reading("From the connection", "%.2f kg".format(l.weightKg), if (l.settled) "settled" else "still moving")
                    Text("State byte ${l.state}. Resistance fields: ${l.resistanceA ?: "none"} and ${l.resistanceB ?: "none"}.", style = NoopType.caption, color = Palette.textTertiary)
                }
                Text("Check the weight against the scale's own display. Until it matches, treat it as unproven.", style = NoopType.caption, color = Palette.statusWarning)
            }
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Devices heard", style = NoopType.headline, color = Palette.textPrimary)
            val scales = probe.devices.filter { it.likelyScale }
            if (scales.isEmpty()) {
                Text(
                    if (probe.listening.value) "Nothing that looks like a scale yet. ${probe.othersSeen.value} other devices heard." else "Not listening.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
            }
            for (d in scales) {
                HorizontalDivider(color = Palette.hairlineStrong)
                Text("${d.name ?: "No name"} · ${d.address}", style = NoopType.subhead.copy(fontWeight = FontWeight.SemiBold), color = Palette.textPrimary)
                Text(
                    "Signal ${d.rssi}, heard ${d.adverts} times, " + when (d.connectable) { true -> "says it accepts connections"; false -> "says it does not accept connections"; null -> "connectable: unknown" },
                    style = NoopType.caption,
                    color = Palette.textSecondary,
                )
                if (probe.connected.value == d.address) NoopButton("Disconnect", kind = NoopButtonKind.Secondary, fullWidth = true) { probe.disconnect() }
                else NoopButton("Try a connection", kind = NoopButtonKind.Secondary, fullWidth = true) { connectTo = d.address; connect() }
            }
            if (address != null && scales.none { it.address.equals(address, ignoreCase = true) }) {
                HorizontalDivider(color = Palette.hairlineStrong)
                Text("The address typed above has not been heard by that name. A connection can still be tried to it.", style = NoopType.caption, color = Palette.textSecondary)
                NoopButton("Try a connection to $address", kind = NoopButtonKind.Tertiary, fullWidth = true) { connectTo = address; connect() }
            }
            Text(
                "Listening sends nothing. A connection attempt sends the scale two settings it already holds, kilograms and the time, which is what makes this kind of scale start reporting.",
                style = NoopType.caption,
                color = Palette.textTertiary,
            )
        }
    }

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Log", style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text("${probe.log.size} lines", style = NoopType.caption, color = Palette.textTertiary)
            }
            NoopButton("Share the log", fullWidth = true, enabled = probe.log.isNotEmpty()) { shareLog(context, probe.report(PERSONAL_BUILD)) }
            Text("The log holds Bluetooth addresses and bytes from the scale, nothing else. It goes only where you send it.", style = NoopType.caption, color = Palette.textTertiary)
            for (line in probe.log.takeLast(SHOWN_LINES)) {
                Text(line, style = NoopType.caption.copy(fontFamily = FontFamily.Monospace), color = Palette.textSecondary)
            }
            if (probe.log.isNotEmpty()) {
                Text(
                    "Clear the log",
                    style = NoopType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Palette.accent,
                    modifier = Modifier.clickable { probe.log.clear() }.padding(vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Reading(label: String, value: String, state: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(label, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
        Text(value, style = NoopType.headline, color = Palette.textPrimary)
        Text(state, style = NoopType.caption, color = Palette.textTertiary)
    }
}

private fun shareLog(context: Context, text: String) {
    runCatching {
        val dir = File(context.cacheDir, "recaps").apply { mkdirs() }
        val file = File(dir, "scale-test-log.txt")
        file.writeText(text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share the scale log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private const val SHOWN_LINES = 60

/** Log lines that mean an attempt is over without a weight. */
private val ENDINGS = listOf("Stopped listening", "No connection", "Bluetooth is off", "did not allow", "DISCONNECTED", "refused to scan")
