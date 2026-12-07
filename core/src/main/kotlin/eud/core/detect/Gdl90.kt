package eud.core.detect

import eud.core.model.GeoPoint
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * GDL 90: the standard format portable ADS-B receivers (Stratux, Sentry, Stratus, pingStation...)
 * use to send aircraft traffic to tablets/phones over Wi-Fi, as UDP datagrams to port 4000.
 *
 * Phones can't hear aircraft ADS-B (1090 MHz / 978 MHz) themselves; the receiver box does,
 * and this decodes what it forwards. Spec: FAA GDL 90 Data Interface Specification (560-1058-00).
 */
object Gdl90 {
    const val UDP_PORT = 4000
    const val ID_HEARTBEAT = 0
    const val ID_OWNSHIP = 10
    const val ID_TRAFFIC = 20

    enum class Category(val code: Int, val label: String) {
        UNKNOWN(0, "Aircraft"), LIGHT(1, "Light plane"), SMALL(2, "Small plane"), LARGE(3, "Airliner"),
        HIGH_VORTEX(4, "Large jet"), HEAVY(5, "Heavy jet"), AEROBATIC(6, "Aerobatic/military"), ROTORCRAFT(7, "Helicopter"),
        GLIDER(9, "Glider"), BALLOON(10, "Balloon"), PARACHUTIST(11, "Parachutist"), ULTRALIGHT(12, "Ultralight"),
        UAV(14, "Drone (ADS-B)"), SPACE(15, "Space vehicle"), SURFACE_EMERGENCY(17, "Emergency vehicle"),
        SURFACE_SERVICE(18, "Ground vehicle"), OBSTACLE(19, "Obstacle");
        companion object { fun of(c: Int) = entries.firstOrNull { it.code == c } ?: UNKNOWN }
    }

    data class Traffic(
        val icao: Int,
        val callsign: String,
        val point: GeoPoint,
        /** Pressure altitude in feet, or null if unknown. */
        val altitudeFt: Int?,
        val airborne: Boolean,
        val speedKt: Int?,
        val verticalFpm: Int?,
        val trackDeg: Double,
        val category: Category,
        val emergency: Int,
    ) {
        val icaoHex: String get() = "%06X".format(icao)
    }

    data class Heartbeat(val gpsValid: Boolean)

    // ---------- CRC (CRC-16-CCITT, as in the spec) ----------
    private val table = IntArray(256) { i ->
        var crc = i shl 8
        repeat(8) { crc = ((crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0)) and 0xFFFF }
        crc
    }

    fun crc(data: ByteArray, len: Int = data.size): Int {
        var crc = 0
        for (i in 0 until len) crc = (table[crc ushr 8] xor (crc shl 8) xor (data[i].toInt() and 0xFF)) and 0xFFFF
        return crc
    }

    /** Splits a UDP datagram into messages (ID + payload), dropping any with a bad CRC. */
    fun unframe(datagram: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var cur: ByteArrayOutputStream? = null
        var escape = false
        for (raw in datagram) {
            val b = raw.toInt() and 0xFF
            if (b == 0x7E) {
                cur?.toByteArray()?.let { m ->
                    if (m.size >= 3) {
                        val body = m.copyOfRange(0, m.size - 2)
                        val got = (m[m.size - 2].toInt() and 0xFF) or ((m[m.size - 1].toInt() and 0xFF) shl 8)
                        if (crc(body) == got) out += body
                    }
                }
                cur = ByteArrayOutputStream(); escape = false
                continue
            }
            val c = cur ?: continue
            if (b == 0x7D) { escape = true; continue }
            c.write(if (escape) b xor 0x20 else b)
            escape = false
        }
        return out
    }

    fun frame(msg: ByteArray): ByteArray {
        val crc = crc(msg)
        val withCrc = msg + byteArrayOf((crc and 0xFF).toByte(), (crc ushr 8).toByte())
        val o = ByteArrayOutputStream()
        o.write(0x7E)
        for (x in withCrc) {
            val b = x.toInt() and 0xFF
            if (b == 0x7E || b == 0x7D) { o.write(0x7D); o.write(b xor 0x20) } else o.write(b)
        }
        o.write(0x7E)
        return o.toByteArray()
    }

    private fun s24(b: ByteArray, i: Int): Int {
        val v = ((b[i].toInt() and 0xFF) shl 16) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() and 0xFF)
        return if (v and 0x800000 != 0) v or -0x1000000 else v
    }

    private const val LATLON_RES = 180.0 / (1 shl 23)

    /** Traffic Report (ID 20) or Ownship (ID 10): same 28-byte layout. */
    fun decodeTraffic(m: ByteArray): Traffic? {
        if (m.size < 28 || (m[0].toInt() != ID_TRAFFIC && m[0].toInt() != ID_OWNSHIP)) return null
        val u = { i: Int -> m[i].toInt() and 0xFF }
        val icao = (u(2) shl 16) or (u(3) shl 8) or u(4)
        val lat = s24(m, 5) * LATLON_RES
        val lon = s24(m, 8) * LATLON_RES
        if (lat == 0.0 && lon == 0.0) return null
        val altRaw = (u(11) shl 4) or (u(12) ushr 4)
        val misc = u(12) and 0x0F
        val hvel = (u(14) shl 4) or (u(15) ushr 4)
        var vvel = ((u(15) and 0x0F) shl 8) or u(16)
        val vUnknown = vvel == 0x800
        if (vvel and 0x800 != 0) vvel -= 0x1000
        val callsign = String(m, 19, 8, Charsets.US_ASCII).trim().filter { it.code in 33..126 }
        val alt = if (altRaw == 0xFFF) null else altRaw * 25 - 1000
        return Traffic(
            icao = icao, callsign = callsign, point = GeoPoint(lat, lon, alt?.let { it * 0.3048 }),
            altitudeFt = alt, airborne = misc and 0x08 != 0,
            speedKt = if (hvel == 0xFFF) null else hvel, verticalFpm = if (vUnknown) null else vvel * 64,
            trackDeg = u(17) * 360.0 / 256, category = Category.of(u(18)), emergency = u(27) ushr 4,
        )
    }

    fun decodeHeartbeat(m: ByteArray): Heartbeat? =
        if (m.size >= 7 && m[0].toInt() == ID_HEARTBEAT) Heartbeat(gpsValid = (m[1].toInt() and 0x80) != 0) else null

    // ---------- Encoder (demo mode and tests) ----------

    fun encodeTraffic(t: Traffic): ByteArray {
        val m = ByteArray(28)
        m[0] = ID_TRAFFIC.toByte()
        m[1] = 0 // no alert, ADS-B with ICAO address
        m[2] = (t.icao ushr 16).toByte(); m[3] = (t.icao ushr 8).toByte(); m[4] = t.icao.toByte()
        fun put24(i: Int, v: Int) { m[i] = (v ushr 16).toByte(); m[i + 1] = (v ushr 8).toByte(); m[i + 2] = v.toByte() }
        put24(5, (t.point.lat / LATLON_RES).roundToInt())
        put24(8, (t.point.lon / LATLON_RES).roundToInt())
        val alt = t.altitudeFt?.let { ((it + 1000) / 25).coerceIn(0, 0xFFE) } ?: 0xFFF
        m[11] = (alt ushr 4).toByte()
        m[12] = (((alt and 0x0F) shl 4) or (if (t.airborne) 0x09 else 0x01)).toByte() // airborne + true track
        m[13] = 0x8A.toByte()
        val h = t.speedKt?.coerceIn(0, 0xFFE) ?: 0xFFF
        val v = t.verticalFpm?.let { (it / 64).coerceIn(-510, 510) and 0xFFF } ?: 0x800
        m[14] = (h ushr 4).toByte()
        m[15] = (((h and 0x0F) shl 4) or (v ushr 8)).toByte()
        m[16] = v.toByte()
        m[17] = (t.trackDeg / 360 * 256).roundToInt().mod(256).toByte()
        m[18] = t.category.code.toByte()
        t.callsign.padEnd(8).take(8).toByteArray(Charsets.US_ASCII).copyInto(m, 19)
        m[27] = (t.emergency shl 4).toByte()
        return frame(m)
    }

    fun encodeHeartbeat(gpsValid: Boolean = true): ByteArray =
        frame(byteArrayOf(ID_HEARTBEAT.toByte(), if (gpsValid) 0x81.toByte() else 0x01, 0, 0, 0, 0, 0))
}
