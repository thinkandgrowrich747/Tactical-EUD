package eud.core.detect

import eud.core.model.GeoPoint
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decoder for drone Remote ID (ASTM F3411 / FAA Part 89 "Open Drone ID").
 *
 * Since 2024 most drones flying in the US must broadcast their ID, position, altitude,
 * speed and the operator's location over Bluetooth and/or Wi-Fi. Phones can receive this
 * passively. Layout follows opendroneid-core-c (opendroneid.h): 25-byte messages, the
 * first byte holds the message type (high nibble) and protocol version (low nibble).
 */
object RemoteId {
    /** BLE: 16-bit service data UUID 0xFFFA, followed by app code 0x0D and a message counter. */
    const val BLE_SERVICE_UUID = "0000fffa-0000-1000-8000-00805f9b34fb"
    const val BLE_APP_CODE = 0x0D
    /** Wi-Fi beacon: vendor-specific information element with this OUI and OUI type. */
    val WIFI_OUI = byteArrayOf(0xFA.toByte(), 0x0B, 0xBC.toByte())
    const val WIFI_OUI_TYPE = 0x0D
    const val MSG_SIZE = 25

    enum class UaType(val label: String) {
        NONE("Unknown aircraft"), AEROPLANE("Airplane"), MULTIROTOR("Multirotor drone"), GYROPLANE("Gyroplane"),
        HYBRID_VTOL("VTOL drone"), ORNITHOPTER("Ornithopter"), GLIDER("Glider"), KITE("Kite"), FREE_BALLOON("Balloon"),
        CAPTIVE_BALLOON("Tethered balloon"), AIRSHIP("Airship"), PARACHUTE("Parachute"), ROCKET("Rocket"),
        TETHERED("Tethered aircraft"), GROUND_OBSTACLE("Ground obstacle"), OTHER("Other aircraft");
        companion object { fun of(v: Int) = entries.getOrElse(v) { NONE } }
    }

    sealed interface Message
    data class BasicId(val idType: Int, val uaType: UaType, val uasId: String) : Message
    data class Location(
        val status: Int,
        val point: GeoPoint?,
        /** Geodetic (GPS) altitude in m, or barometric if geodetic is missing. */
        val altitudeM: Double?,
        /** Height above takeoff/ground in m. */
        val heightM: Double?,
        val directionDeg: Double?,
        val speedMps: Double?,
        val verticalSpeedMps: Double?,
    ) : Message
    data class SelfId(val text: String) : Message
    data class SystemMsg(val operator: GeoPoint?, val operatorAltM: Double?) : Message
    data class OperatorId(val id: String) : Message

    /** Decodes a BLE service-data payload (bytes after the UUID). */
    fun decodeBle(serviceData: ByteArray): List<Message> {
        if (serviceData.size < 2 + MSG_SIZE || (serviceData[0].toInt() and 0xFF) != BLE_APP_CODE) return emptyList()
        return decodeMessage(serviceData.copyOfRange(2, serviceData.size))
    }

    /** Decodes a Wi-Fi vendor IE body (bytes after the element ID and length). */
    fun decodeWifiVendorIe(ie: ByteArray): List<Message> {
        if (ie.size < 5 || !ie.copyOfRange(0, 3).contentEquals(WIFI_OUI) || (ie[3].toInt() and 0xFF) != WIFI_OUI_TYPE) return emptyList()
        return decodeMessage(ie.copyOfRange(5, ie.size)) // skip OUI(3) + type(1) + counter(1)
    }

    /** Decodes one 25-byte message, or a message pack (type 0xF) of several. */
    fun decodeMessage(b: ByteArray): List<Message> {
        if (b.isEmpty()) return emptyList()
        val type = (b[0].toInt() and 0xF0) ushr 4
        if (type == 0xF) {
            if (b.size < 3) return emptyList()
            val size = b[1].toInt() and 0xFF
            val count = b[2].toInt() and 0xFF
            if (size != MSG_SIZE || count > 9 || b.size < 3 + size * count) return emptyList()
            return (0 until count).flatMap { i -> decodeMessage(b.copyOfRange(3 + i * size, 3 + (i + 1) * size)) }
        }
        if (b.size < MSG_SIZE) return emptyList()
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return listOfNotNull(
            when (type) {
                0 -> BasicId((b[1].toInt() and 0xF0) ushr 4, UaType.of(b[1].toInt() and 0x0F), ascii(b, 2, 20))
                1 -> decodeLocation(b, buf)
                3 -> SelfId(ascii(b, 2, 23))
                4 -> {
                    val lat = buf.getInt(2); val lon = buf.getInt(6)
                    SystemMsg(latLon(lat, lon), alt(buf.getShort(18).toInt() and 0xFFFF))
                }
                5 -> OperatorId(ascii(b, 2, 20))
                else -> null // auth messages: not needed
            }
        )
    }

    private fun decodeLocation(b: ByteArray, buf: ByteBuffer): Location {
        val flags = b[1].toInt() and 0xFF
        val speedMult = flags and 1
        val ew = (flags ushr 1) and 1
        val dirEnc = b[2].toInt() and 0xFF
        val spdEnc = b[3].toInt() and 0xFF
        val vs = b[4].toInt() // signed
        val direction = (dirEnc + if (ew == 1) 180 else 0).toDouble().takeIf { it <= 360 }
        val speed = if (spdEnc == 255) null else if (speedMult == 1) spdEnc * 0.75 + 255 * 0.25 else spdEnc * 0.25
        val baro = alt(buf.getShort(13).toInt() and 0xFFFF)
        val geo = alt(buf.getShort(15).toInt() and 0xFFFF)
        val height = alt(buf.getShort(17).toInt() and 0xFFFF)
        val altitude = geo ?: baro
        val p = latLon(buf.getInt(5), buf.getInt(9))
        return Location((flags ushr 4) and 0x0F, p?.copy(altM = altitude), altitude, height, direction, speed,
            if (vs == 63) null else vs * 0.5)
    }

    /** -1000 m means "unknown" in the spec. */
    private fun alt(enc: Int): Double? = (enc * 0.5 - 1000).takeIf { enc != 0 }

    private fun latLon(lat: Int, lon: Int): GeoPoint? {
        if (lat == 0 && lon == 0) return null
        val la = lat / 1e7; val lo = lon / 1e7
        return if (la in -90.0..90.0 && lo in -180.0..180.0) GeoPoint(la, lo) else null
    }

    private fun ascii(b: ByteArray, off: Int, len: Int) =
        String(b, off, minOf(len, b.size - off), Charsets.US_ASCII).trimEnd('\u0000', ' ').filter { it.code in 32..126 }

    // ---------- Encoder (used by demo mode and tests) ----------

    private fun header(type: Int) = ((type shl 4) or 2).toByte() // protocol version 2

    fun encodeBasicId(id: String, uaType: UaType, idType: Int = 1): ByteArray = ByteArray(MSG_SIZE).also { b ->
        b[0] = header(0)
        b[1] = ((idType shl 4) or uaType.ordinal).toByte()
        id.toByteArray(Charsets.US_ASCII).copyInto(b, 2, 0, minOf(20, id.length))
    }

    fun encodeLocation(p: GeoPoint, altM: Double, heightM: Double, directionDeg: Double, speedMps: Double, vSpeedMps: Double = 0.0): ByteArray {
        val b = ByteBuffer.allocate(MSG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val dir = directionDeg.mod(360.0).toInt()
        val ew = if (dir >= 180) 1 else 0
        val mult = if (speedMps > 255 * 0.25) 1 else 0
        val spd = if (mult == 1) ((speedMps - 255 * 0.25) / 0.75).toInt().coerceIn(0, 254) else (speedMps / 0.25).toInt().coerceIn(0, 254)
        b.put(header(1))
        b.put(((2 shl 4) or (ew shl 1) or mult).toByte()) // status 2 = airborne
        b.put((dir - ew * 180).toByte())
        b.put(spd.toByte())
        b.put((vSpeedMps / 0.5).toInt().coerceIn(-62, 62).toByte())
        b.putInt((p.lat * 1e7).toInt())
        b.putInt((p.lon * 1e7).toInt())
        fun encAlt(m: Double) = ((m + 1000) / 0.5).toInt().coerceIn(0, 0xFFFF).toShort()
        b.putShort(encAlt(altM)) // baro
        b.putShort(encAlt(altM)) // geodetic
        b.putShort(encAlt(heightM))
        return b.array()
    }

    fun encodeSystem(operator: GeoPoint): ByteArray {
        val b = ByteBuffer.allocate(MSG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put(header(4)); b.put(1) // operator location type: live GNSS
        b.putInt((operator.lat * 1e7).toInt()); b.putInt((operator.lon * 1e7).toInt())
        b.putShort(1); b.put(0); b.putShort(0); b.putShort(0); b.put(0)
        b.putShort((((operator.altM ?: 0.0) + 1000) / 0.5).toInt().toShort())
        return b.array()
    }

    fun encodeOperatorId(id: String): ByteArray = ByteArray(MSG_SIZE).also { b ->
        b[0] = header(5)
        id.toByteArray(Charsets.US_ASCII).copyInto(b, 2, 0, minOf(20, id.length))
    }

    fun pack(vararg msgs: ByteArray): ByteArray =
        byteArrayOf(header(0xF), MSG_SIZE.toByte(), msgs.size.toByte()) + msgs.fold(ByteArray(0)) { a, m -> a + m }

    fun bleServiceData(counter: Int, msg: ByteArray) = byteArrayOf(BLE_APP_CODE.toByte(), counter.toByte()) + msg
    fun wifiVendorIe(counter: Int, pack: ByteArray) = WIFI_OUI + byteArrayOf(WIFI_OUI_TYPE.toByte(), counter.toByte()) + pack
}
