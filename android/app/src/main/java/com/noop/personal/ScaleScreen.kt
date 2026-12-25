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

/** The way in from the Body screen. */
@Composable
internal fun ScaleLinkCard(onOpen: () -> Unit) {
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Read the scale directly", style = NoopType.headline, color = Palette.textPrimary)
            Text(
                "A test of reading the Renpho scale over Bluetooth, without the Renpho app or Health Connect. It finds out what the scale sends; it does not save weigh-ins yet.",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            NoopButton("Open the scale test", kind = NoopButtonKind.Secondary, fullWidth = true, onClick = onOpen)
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
            if (typed.isNotBlank() && address == null) Text("An address is six pairs, like FF:03:00:2A:8E:89.", style = NoopType.caption, color = Palette.statusWarning)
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
                    Text("Resistance fields: ${l.resistanceA ?: "none"} and ${l.resistanceB ?: "none"}.", style = NoopType.caption, color = Palette.textTertiary)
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
