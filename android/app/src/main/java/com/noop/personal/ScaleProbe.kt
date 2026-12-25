package com.noop.personal

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import java.util.UUID

/** A nearby device seen while listening. */
data class SeenDevice(val address: String, val name: String?, val rssi: Int, val likelyScale: Boolean, val connectable: Boolean?, val adverts: Int)

/**
 * Listens for a body scale and, when asked, tries a connection, writing down everything it sees.
 * It is an instrument for finding out how one particular scale talks: it stores no weigh-in and
 * feeds nothing else in the app. The log is the product.
 *
 * Listening sends nothing. A connection attempt writes at most two settings the scale already
 * holds (kilograms, and the clock), and only when the user asks for the attempt.
 *
 * Every Bluetooth callback is passed to the main thread before it touches state.
 */
@SuppressLint("MissingPermission") // The screen asks for the Bluetooth permissions before any call here.
class ScaleProbe(private val context: Context) {
    val log = mutableStateListOf<String>()
    val devices = mutableStateListOf<SeenDevice>()
    val listening = mutableStateOf(false)
    val connected = mutableStateOf<String?>(null)
    val broadcast = mutableStateOf<ScaleProtocol.Broadcast?>(null)
    val live = mutableStateOf<ScaleProtocol.Live?>(null)
    val othersSeen = mutableStateOf(0)

    /** The scale's own address if the user typed it; adverts from it are always logged. */
    var wanted: String? = null

    /** When set, the first scale heard (or only [wanted], if that is set) is connected to without a tap. */
    var connectWhenHeard = false

    /** The protocol byte this scale accepted before, tried first. */
    var rememberedByte: Int? = null

    /** Called with every weight message, the scale's address and the protocol byte it accepted. */
    var onWeight: ((frame: ByteArray, address: String, protocolByte: Int) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val started = System.currentTimeMillis()
    private val lastPayload = HashMap<String, String>()
    private val counts = HashMap<String, Int>()
    private var gatt: BluetoothGatt? = null
    private val queue = ArrayDeque<() -> Boolean>()
    private var busy = false
    private var writeTo: BluetoothGattCharacteristic? = null
    private var timeTo: BluetoothGattCharacteristic? = null
    private var info: ByteArray? = null
    private var candidates: List<Int> = emptyList()
    private var tried = 0
    private var answered = false
    private var protocolByte = 0xFF

    private fun note(text: String) {
        val t = (System.currentTimeMillis() - started) / 1000.0
        val line = "%7.2f  %s".format(t, text)
        if (Looper.myLooper() == Looper.getMainLooper()) add(line) else main.post { add(line) }
    }

    private fun add(line: String) {
        log.add(line)
        if (log.size > MAX_LINES) log.removeRange(0, log.size - MAX_LINES)
    }

    private fun adapter() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // ── Listening ──

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) { main.post { seen(result) } }
        override fun onScanFailed(errorCode: Int) { main.post { listening.value = false; note("The phone refused to scan (error $errorCode).") } }
    }

    fun listen() {
        val scanner = adapter()?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) { note("Bluetooth is off, so nothing can be heard."); return }
        if (listening.value) return
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        } catch (e: SecurityException) {
            note("The phone did not allow a scan: the Bluetooth permission is missing."); return
        }
        listening.value = true
        note("Listening. Step on the scale now and stay on until its number stops changing.")
        main.postDelayed(stopLater, LISTEN_MS)
    }

    private val stopLater = Runnable { if (listening.value) { stopListening(); note("Stopped listening after ${LISTEN_MS / 1000} seconds.") } }

    fun stopListening() {
        main.removeCallbacks(stopLater)
        if (!listening.value) return
        try { adapter()?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        listening.value = false
    }

    private fun seen(result: ScanResult) {
        val record = result.scanRecord
        val address = result.device.address
        val name = record?.deviceName
        val manufacturer = HashMap<Int, ByteArray>()
        record?.manufacturerSpecificData?.let { data -> for (i in 0 until data.size()) manufacturer[data.keyAt(i)] = data.valueAt(i) }
        val services = record?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        val isWanted = wanted?.let { it.equals(address, ignoreCase = true) } == true ||
            manufacturer[ScaleProtocol.COMPANY_ID]?.let { p -> ScaleProtocol.broadcast(p)?.let { b -> wanted?.let { w -> ScaleProtocol.sameAddress(b.addressEcho, w) } } } == true
        val likely = isWanted || ScaleProtocol.looksLikeScale(name, manufacturer, services)
        val count = (counts[address] ?: 0) + 1
        counts[address] = count
        val connectable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) result.isConnectable else null
        val entry = SeenDevice(address, name, result.rssi, likely, connectable, count)
        val at = devices.indexOfFirst { it.address == address }
        if (at >= 0) devices[at] = entry else devices.add(entry)
        othersSeen.value = devices.count { !it.likelyScale }
        if (!likely) return
        if (connectWhenHeard && gatt == null && connectable != false && (wanted == null || isWanted)) {
            stopListening()
            connect(address)
        }
        val raw = record?.bytes?.let { ScaleProtocol.hex(trim(it)) }.orEmpty()
        if (lastPayload[address] == raw) return
        lastPayload[address] = raw
        note("ADVERT $address name=${name ?: "(none)"} rssi=${result.rssi} connectable=${connectable ?: "?"} raw=[$raw]")
        for ((company, payload) in manufacturer) {
            val decoded = if (company == ScaleProtocol.COMPANY_ID) ScaleProtocol.broadcast(payload) else null
            note("   maker %04x data=[%s]".format(company, ScaleProtocol.hex(payload)))
            if (decoded != null) {
                broadcast.value = decoded
                note("   " + ScaleProtocol.describe(decoded) + ", address inside: ${decoded.addressEcho}")
            }
        }
        if (services.isNotEmpty()) note("   services advertised: ${services.joinToString(", ") { it.substring(4, 8) }}")
        record?.serviceData?.forEach { (uuid, data) -> note("   service data ${uuid.uuid.toString().substring(4, 8)}=[${ScaleProtocol.hex(data)}]") }
    }

    /** The advertisement without the zero padding Android leaves after its last field. */
    private fun trim(bytes: ByteArray): ByteArray {
        var i = 0
        while (i < bytes.size) {
            val len = bytes[i].toInt() and 0xFF
            if (len == 0) break
            i += len + 1
        }
        return bytes.copyOfRange(0, minOf(i, bytes.size))
    }

    // ── A connection attempt ──

    fun connect(address: String) {
        if (gatt != null) { note("Already trying a connection."); return }
        val device: BluetoothDevice = try { adapter()?.getRemoteDevice(address) } catch (_: Exception) { null } ?: run { note("That is not an address the phone accepts."); return }
        info = null; tried = 0; answered = false; writeTo = null; timeTo = null; queue.clear(); busy = false
        note("CONNECT trying $address. If the Renpho app is open it holds the scale and this will fail.")
        gatt = try { device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE) } catch (e: SecurityException) {
            note("The phone did not allow a connection: the Bluetooth permission is missing."); null
        }
        main.postDelayed(connectTimeout, CONNECT_MS)
    }

    private val connectTimeout = Runnable {
        if (gatt != null && connected.value == null) {
            note("No connection after ${CONNECT_MS / 1000} seconds. The scale was asleep, held by another app, or does not accept connections at all.")
            disconnect()
        }
    }

    fun disconnect() {
        main.removeCallbacks(connectTimeout); main.removeCallbacks(nextCandidate)
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
        connected.value = null
    }

    fun close() { stopListening(); disconnect() }

    private fun enqueue(op: () -> Boolean) { queue.addLast(op); pump() }

    private fun pump() {
        if (busy) return
        while (queue.isNotEmpty()) {
            val op = queue.removeFirst()
            val startedOk = try { op() } catch (e: Exception) { note("   a Bluetooth call failed on the phone: ${e.javaClass.simpleName}"); false }
            if (startedOk) { busy = true; return }
        }
    }

    private fun done() { busy = false; pump() }

    @Suppress("DEPRECATION") // The older write calls behave the same on every Android version this app supports.
    private fun write(ch: BluetoothGattCharacteristic, bytes: ByteArray, why: String) = enqueue {
        val g = gatt ?: return@enqueue false
        val withResponse = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        ch.writeType = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        ch.value = bytes
        val ok = g.writeCharacteristic(ch)
        note("SEND ${short(ch.uuid)} [${ScaleProtocol.hex(bytes)}] $why${if (ok) "" else " (the phone did not start the write)"}")
        ok
    }

    private fun short(uuid: UUID) = uuid.toString().let { if (it.endsWith("-0000-1000-8000-00805f9b34fb")) it.substring(4, 8) else it }

    private fun props(p: Int): String = buildList {
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("write-no-reply")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
    }.joinToString("+")

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) { main.post {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.removeCallbacks(connectTimeout)
                connected.value = g.device.address
                note("CONNECTED (status $status). Asking what the scale offers.")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                note("DISCONNECTED (status $status).")
                disconnect()
            }
        } }

        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { main.post {
            note("SERVICES (status $status):")
            for (service in g.services) {
                note("   service ${short(service.uuid)}")
                for (ch in service.characteristics) {
                    note("      ${short(ch.uuid)} ${props(ch.properties)}")
                    val id = short(ch.uuid)
                    val writable = ch.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    if (writable && (id == "ffe3" || id == "fff2")) writeTo = ch
                    if (writable && id == "ffe4") timeTo = ch
                    val notifies = ch.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    if (notifies) enqueue {
                        g.setCharacteristicNotification(ch, true)
                        val d = ch.getDescriptor(CCCD) ?: return@enqueue false
                        d.value = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        g.writeDescriptor(d)
                    }
                    if (id == "2a19" || id == "2a29" || id == "2a24" || id == "2a26" || id == "2a28") enqueue { g.readCharacteristic(ch) }
                }
            }
            if (writeTo == null) note("No write channel of the kind this scale family uses was found, so nothing will be sent. Whatever the scale sends by itself is still logged.")
            else main.postDelayed(nextCandidate, FIRST_WORD_MS)
        } }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { main.post {
            note("   listening on ${short(d.characteristic.uuid)} (status $status)")
            done()
        } }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) { main.post {
            if (status != BluetoothGatt.GATT_SUCCESS) note("   the write to ${short(ch.uuid)} came back with status $status")
            done()
        } }

        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            val value = ch.value?.copyOf() ?: ByteArray(0)
            main.post {
                val text = value.toString(Charsets.UTF_8).takeIf { s -> s.isNotEmpty() && s.all { it.code in 32..126 } }
                note("READ ${short(ch.uuid)} [${ScaleProtocol.hex(value)}]${text?.let { " \"$it\"" } ?: ""}${if (short(ch.uuid) == "2a19" && value.isNotEmpty()) " battery ${value[0].toInt() and 0xFF}%" else ""}")
                done()
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val value = ch.value?.copyOf() ?: return
            main.post { received(ch, value) }
        }
    }

    private fun received(ch: BluetoothGattCharacteristic, value: ByteArray) {
        note("RECV ${short(ch.uuid)} [${ScaleProtocol.hex(value)}] ${ScaleProtocol.describe(value)}")
        if (value.isEmpty()) return
        when (value[0].toInt() and 0xFF) {
            ScaleProtocol.OP_INFO -> if (info == null) {
                info = value
                main.removeCallbacks(nextCandidate)
                main.post(nextCandidate)
            }
            ScaleProtocol.OP_ACCEPTED -> {
                answered = true
                main.removeCallbacks(nextCandidate)
                writeTo?.let { write(it, ScaleProtocol.timeSync(protocolByte, System.currentTimeMillis()), "clock, after the scale accepted protocol byte %02x".format(protocolByte)) }
            }
            ScaleProtocol.OP_LIVE -> {
                answered = true
                main.removeCallbacks(nextCandidate)
                ScaleProtocol.live(value)?.let { live.value = it }
                connected.value?.let { onWeight?.invoke(value, it, protocolByte) }
            }
        }
    }

    /** Sends the two settings with the next protocol byte worth trying; a wrong byte gets silence, so this moves on by the clock. */
    private val nextCandidate = object : Runnable {
        override fun run() {
            val to = writeTo ?: return
            if (answered || gatt == null) return
            if (tried == 0) {
                candidates = ScaleProtocol.protocolCandidates(info, rememberedByte)
                if (info == null) note("The scale has not spoken first, so the settings are sent without its hello.")
            }
            if (tried >= candidates.size) {
                note("The scale answered none of the protocol bytes tried (${candidates.joinToString(", ") { "%02x".format(it) }}).")
                return
            }
            protocolByte = candidates[tried]
            tried += 1
            val now = System.currentTimeMillis()
            write(to, ScaleProtocol.config(protocolByte), "settings: kilograms, protocol byte %02x (try %d of %d)".format(protocolByte, tried, candidates.size))
            write(timeTo ?: to, ScaleProtocol.time(now), "clock")
            main.postDelayed(this, CANDIDATE_MS)
        }
    }

    /** The whole log with a header saying what produced it. */
    fun report(build: Int): String = buildString {
        appendLine("NOOP personal build $build, scale probe log")
        appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Scale address given: ${wanted ?: "(none)"}")
        appendLine("Devices heard: ${devices.size}, of which possible scales: ${devices.count { it.likelyScale }}")
        for (d in devices.filter { it.likelyScale }) appendLine("  ${d.address} name=${d.name ?: "(none)"} rssi=${d.rssi} connectable=${d.connectable ?: "?"} adverts=${d.adverts}")
        appendLine("Times are seconds since the screen was opened.")
        appendLine()
        for (line in log) appendLine(line)
    }

    private companion object {
        const val MAX_LINES = 3000
        const val LISTEN_MS = 120_000L
        const val CONNECT_MS = 15_000L
        const val FIRST_WORD_MS = 1_500L
        const val CANDIDATE_MS = 1_500L
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
