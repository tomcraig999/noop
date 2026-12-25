package com.noop.personal

/**
 * What is publicly documented about the Bluetooth protocol of "QN" body scales (Qingniu / Yolanda
 * modules, sold as Renpho, FitIndex and others), written as pure functions so every byte rule is
 * unit tested without a scale.
 *
 * Nothing here is taken from any vendor app or from another project's code. The layouts are facts
 * published in protocol write-ups (the maker's own developer pages, and community notes checked on
 * real scales), re-implemented from their descriptions. Two different ways of talking exist in this
 * family, and which one a given scale uses has to be seen on the scale itself:
 *  - BROADCAST: the scale never accepts a connection and puts the weight in its advertisement,
 *    under company id 0xFFFF with an AA BB header.
 *  - CONNECTED: the scale accepts one connection and sends framed messages after a short handshake.
 *
 * Every decode below is a CANDIDATE until it has been held against the number on the scale's own
 * display. The probe screen says so beside each figure.
 */
object ScaleProtocol {
    const val COMPANY_ID = 0xFFFF

    /** Seconds between the Unix epoch and the scale's own epoch, as the write-ups give it. */
    const val SCALE_EPOCH_OFFSET = 946_702_800L

    const val OP_LIVE = 0x10
    const val OP_INFO = 0x12
    const val OP_CONFIG = 0x13
    const val OP_ACCEPTED = 0x14
    const val OP_TIME = 0x02
    const val OP_TIME_SYNC = 0x20
    const val OP_HISTORY = 0x23

    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

    fun unhex(text: String): ByteArray {
        val clean = text.filter { it.isLetterOrDigit() }
        return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun u(bytes: ByteArray, i: Int) = bytes[i].toInt() and 0xFF

    /** The sum of every byte before the last, kept to one byte: the family's checksum. */
    fun checksum(body: ByteArray, count: Int = body.size): Int {
        var sum = 0
        for (i in 0 until count) sum += u(body, i)
        return sum and 0xFF
    }

    /** True when the last byte is the checksum of the rest. */
    fun checksumOk(frame: ByteArray): Boolean = frame.size >= 2 && checksum(frame, frame.size - 1) == u(frame, frame.size - 1)

    private fun closed(vararg body: Int): ByteArray {
        val out = ByteArray(body.size + 1) { if (it < body.size) body[it].toByte() else 0 }
        out[body.size] = checksum(out, body.size).toByte()
        return out
    }

    // ── What the app sends on a connection. Both are settings the scale already holds: kilograms and the clock. ──

    /** "Use kilograms": 13 09 [protocol byte] 01 10 00 00 00 [sum]. */
    fun config(protocolByte: Int): ByteArray = closed(OP_CONFIG, 0x09, protocolByte and 0xFF, 0x01, 0x10, 0x00, 0x00, 0x00)

    fun scaleSeconds(nowMs: Long): Long = nowMs / 1000L - SCALE_EPOCH_OFFSET

    private fun le32(v: Long) = intArrayOf((v and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), ((v shr 16) and 0xFF).toInt(), ((v shr 24) and 0xFF).toInt())

    /** The current time, with no checksum: 02 [four bytes, low byte first]. */
    fun time(nowMs: Long): ByteArray {
        val t = le32(scaleSeconds(nowMs))
        return byteArrayOf(OP_TIME.toByte(), t[0].toByte(), t[1].toByte(), t[2].toByte(), t[3].toByte())
    }

    /** The clock again, framed: 20 08 [protocol byte] [four bytes] [sum]. Sent once the scale accepts the settings. */
    fun timeSync(protocolByte: Int, nowMs: Long): ByteArray {
        val t = le32(scaleSeconds(nowMs))
        return closed(OP_TIME_SYNC, 0x08, protocolByte and 0xFF, t[0], t[1], t[2], t[3])
    }

    /**
     * The protocol bytes worth trying, in order. The scale stays silent on a wrong one, so there is
     * no error to read. [remembered] is the byte this scale accepted before. After it comes 00, the
     * byte the ES-26M-W was seen to accept (2026-12-25: it ignored the settings sent with its own
     * hello's byte, ff, and accepted them with 00 a fifth of a second later), then the hello's byte,
     * which is what the write-ups say to echo, then the other values seen in this family.
     */
    fun protocolCandidates(info: ByteArray?, remembered: Int? = null): List<Int> {
        val out = ArrayList<Int>()
        fun add(c: Int) { if (c !in out) out.add(c) }
        remembered?.let { add(it and 0xFF) }
        add(0x00)
        if (info != null && info.size > 2) add(u(info, 2))
        add(0xFF)
        add(0x15)
        return out
    }

    // ── What the scale sends ──

    /** Hundredths of a kilogram on every scale checked; tenths on a few. Chosen by which gives a human weight. */
    fun weightKg(raw: Int): Double {
        val hundredths = raw / 100.0
        return if (hundredths in 15.0..250.0) hundredths else raw / 10.0
    }

    /** A live weight message on a connection. */
    data class Live(val weightKg: Double, val rawWeight: Int, val state: Int, val resistanceA: Int?, val resistanceB: Int?, val protocolByte: Int, val checksumOk: Boolean) {
        /**
         * State 1 is the documented "locked" value and the only one seen to carry resistance figures.
         * On the ES-26M-W, 0x00 and 0x11 also appear with the same weight and no resistance.
         */
        val settled: Boolean get() = state == 1
    }

    fun live(frame: ByteArray): Live? {
        if (frame.size < 6 || u(frame, 0) != OP_LIVE) return null
        val raw = (u(frame, 3) shl 8) or u(frame, 4)
        val a = if (frame.size >= 8) (u(frame, 6) shl 8) or u(frame, 7) else null
        val b = if (frame.size >= 10) (u(frame, 8) shl 8) or u(frame, 9) else null
        return Live(weightKg(raw), raw, u(frame, 5), a, b, u(frame, 2), checksumOk(frame))
    }

    /** The advertisement of a scale that only broadcasts. [payload] is the manufacturer data after the company id. */
    data class Broadcast(val weightKg: Double, val rawWeight: Int, val status: Int, val addressEcho: String, val tail: Int?, val trailer: String) {
        /** Bit 0 or bit 5 of the status byte: the two "settled" markers reported for this family. */
        val settled: Boolean get() = status and 0x21 != 0
    }

    fun isBroadcast(payload: ByteArray): Boolean = payload.size >= 19 && u(payload, 0) == 0xAA && u(payload, 1) == 0xBB

    fun broadcast(payload: ByteArray): Broadcast? {
        if (!isBroadcast(payload)) return null
        val raw = u(payload, 17) or (u(payload, 18) shl 8)
        val tail = if (payload.size >= 21) u(payload, 19) or (u(payload, 20) shl 8) else null
        val address = (2..7).joinToString(":") { "%02X".format(u(payload, it)) }
        return Broadcast(weightKg(raw), raw, u(payload, 15), address, tail, hex(payload.copyOfRange(minOf(19, payload.size), payload.size)))
    }

    /** True when either order of [echo]'s six bytes is [address]: scales echo it both ways round. */
    fun sameAddress(echo: String, address: String): Boolean {
        val a = echo.uppercase().split(":")
        val b = address.trim().uppercase().split(":")
        return a.size == 6 && b.size == 6 && (a == b || a == b.reversed())
    }

    /** A tidy AA:BB:CC:DD:EE:FF from whatever was typed, or null when it is not six bytes. */
    fun cleanAddress(typed: String): String? {
        val digits = typed.uppercase().filter { it in "0123456789ABCDEF" }
        return if (digits.length == 12) digits.chunked(2).joinToString(":") else null
    }

    /** Whether an advertisement is worth watching as a possible scale. */
    fun looksLikeScale(name: String?, manufacturer: Map<Int, ByteArray>, services: List<String>): Boolean {
        val n = name?.lowercase().orEmpty()
        if (n.contains("qn-") || n.contains("renpho") || n.contains("scale") || n.contains("yolanda")) return true
        if (manufacturer[COMPANY_ID]?.let { isBroadcast(it) } == true) return true
        return services.any { s -> listOf("ffe0", "fff0", "181d", "181b").any { s.lowercase().startsWith("0000$it-") } }
    }

    /** One line for the log on what a message from the scale appears to be. Worded as a reading of the bytes, not a fact. */
    fun describe(frame: ByteArray): String {
        if (frame.isEmpty()) return "empty"
        val sum = if (checksumOk(frame)) "checksum ok" else "checksum does not match"
        return when (u(frame, 0)) {
            OP_LIVE -> live(frame)?.let {
                "weight message: reads as %.2f kg (raw %d), state byte %d%s, resistance fields %s / %s, protocol byte %02x, %s".format(
                    it.weightKg, it.rawWeight, it.state, if (it.settled) " = settled" else "", it.resistanceA ?: "-", it.resistanceB ?: "-", it.protocolByte, sum,
                )
            } ?: "weight message, too short to read"
            OP_INFO -> "scale's hello (${frame.size} bytes), $sum"
            OP_ACCEPTED -> "settings accepted, $sum"
            0x21 -> "service message after the clock, $sum"
            OP_HISTORY -> "stored weigh-in, $sum"
            else -> "message type %02x (%d bytes), %s".format(u(frame, 0), frame.size, sum)
        }
    }

    fun describe(b: Broadcast): String =
        "broadcast: reads as %.2f kg (raw %d), status byte %02x%s, bytes 19-20 = %s, after the weight: %s".format(
            b.weightKg, b.rawWeight, b.status, if (b.settled) " = settled" else " = moving", b.tail ?: "-", b.trailer,
        )

    /** One weigh-in read straight from the scale. The resistance figures are the scale's raw fields, not yet shown to mean anything. */
    data class WeighIn(val atMs: Long, val weightKg: Double, val resistanceA: Int, val resistanceB: Int, val frames: Int, val spreadA: Int, val spreadB: Int)

    /**
     * Turns the scale's stream of weight messages into one weigh-in.
     *
     * The scale was seen to go through three states at one weight: 0x00 while it weighs, 0x11 while
     * it measures the body, then 0x01 with the two resistance figures. So this waits for [NEEDED]
     * messages in state 1 at the same weight, each with a good checksum, and takes the middle value
     * of each resistance field, since those flutter from message to message. With shoes or socks on
     * the body is never measured; after [WEIGHT_ONLY] messages at one weight (about nine seconds,
     * well past the longest run seen before state 1) the weight is taken alone, with resistance 0.
     */
    class Capture {
        private val a = ArrayList<Int>()
        private val b = ArrayList<Int>()
        private var raw = -1
        private var sameWeight = 0

        /** How many settled messages have been gathered so far. */
        val gathered: Int get() = a.size

        fun feed(frame: ByteArray, nowMs: Long): WeighIn? {
            val live = live(frame) ?: return null
            if (!live.checksumOk || live.rawWeight == 0) return null
            if (live.rawWeight != raw) { a.clear(); b.clear(); raw = live.rawWeight; sameWeight = 0 }
            sameWeight += 1
            val measured = live.settled && (live.resistanceA ?: 0) > 0 && (live.resistanceB ?: 0) > 0
            if (!measured) {
                a.clear(); b.clear()
                return if (sameWeight >= WEIGHT_ONLY) WeighIn(nowMs, live.weightKg, 0, 0, sameWeight, 0, 0) else null
            }
            a.add(live.resistanceA!!); b.add(live.resistanceB!!)
            if (a.size < NEEDED) return null
            return WeighIn(nowMs, live.weightKg, median(a), median(b), a.size, a.max() - a.min(), b.max() - b.min())
        }

        private fun median(v: List<Int>): Int = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2] + 1) / 2 }

        companion object {
            const val NEEDED = 8
            const val WEIGHT_ONLY = 45
        }
    }

    fun encode(list: List<WeighIn>): String {
        val array = org.json.JSONArray()
        for (w in list) array.put(org.json.JSONObject().put("t", w.atMs).put("kg", w.weightKg).put("a", w.resistanceA).put("b", w.resistanceB).put("n", w.frames).put("sa", w.spreadA).put("sb", w.spreadB))
        return array.toString()
    }

    fun decode(raw: String?): List<WeighIn> = try {
        if (raw == null) emptyList() else org.json.JSONArray(raw).let { array ->
            (0 until array.length()).map { array.getJSONObject(it).let { o -> WeighIn(o.getLong("t"), o.getDouble("kg"), o.getInt("a"), o.getInt("b"), o.getInt("n"), o.optInt("sa", 0), o.optInt("sb", 0)) } }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** The name the Body screen shows as the source of a weigh-in read straight from the scale. */
    const val DIRECT_SOURCE = "scale-bluetooth"

    /**
     * The readings with the scale's own weigh-ins added. A direct weigh-in is left out when another
     * app already reported the same one (within [SAME_MINUTES] minutes and [SAME_KG] kg), so one
     * step on the scale is never counted twice.
     */
    fun withDirect(readings: List<BodyReading>, direct: List<WeighIn>): List<BodyReading> {
        val weights = readings.filter { it.kind == BodyKind.WEIGHT }
        val added = direct.filter { w -> weights.none { kotlin.math.abs(it.atMs - w.atMs) <= SAME_MINUTES * 60_000L && kotlin.math.abs(it.value - w.weightKg) <= SAME_KG } }
        return readings + added.map { BodyReading(BodyKind.WEIGHT, it.atMs, it.weightKg, DIRECT_SOURCE) }
    }

    const val SAME_MINUTES = 10L
    const val SAME_KG = 0.15
}
