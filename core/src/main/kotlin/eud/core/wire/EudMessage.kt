package eud.core.wire

import eud.core.model.GeoPoint
import eud.core.model.WaypointType
import eud.core.proto.ProtoReader
import eud.core.proto.ProtoWriter
import kotlin.math.roundToInt

/**
 * Messages our EUD app exchanges over Meshtastic PRIVATE_APP (port 256).
 *
 * Wire format: 2-byte header [MAGIC, VERSION] followed by a protobuf-encoded envelope
 * whose single populated field says which message it is. Protobuf keeps it compact
 * (a full position report is ~30 bytes) and lets us add fields later without breaking
 * older app versions. This module has no Android dependencies so a future ATAK plugin
 * can reuse it unchanged.
 */
sealed interface EudMessage {

    /** Position Location Information: periodic "here I am" from each team member. */
    data class Pli(
        val callsign: String,
        val point: GeoPoint,
        val timeSec: Long,
        val speedMps: Double? = null,
        val courseDeg: Double? = null,
        val batteryPct: Int? = null,
        val accuracyM: Int? = null,
    ) : EudMessage

    data class WaypointAdd(
        val id: String,
        val name: String,
        val type: WaypointType,
        val point: GeoPoint,
        val timeSec: Long,
        val note: String = "",
    ) : EudMessage

    data class WaypointDelete(val id: String) : EudMessage

    data class Sos(val callsign: String, val point: GeoPoint?, val note: String, val timeSec: Long) : EudMessage

    data class SosCancel(val callsign: String, val timeSec: Long) : EudMessage

    /** Ask other EUDs to re-broadcast their PLI and waypoints (e.g. after joining). */
    data object SyncRequest : EudMessage

    /** A drone this EUD picked up via Remote ID, shared so the whole team sees it. */
    data class DroneSighting(
        val uasId: String,
        val uaType: Int,
        val point: GeoPoint?,
        val heightM: Double?,
        val speedMps: Double?,
        val directionDeg: Double?,
        val operator: GeoPoint?,
        val timeSec: Long,
    ) : EudMessage
}

object EudCodec {
    const val MAGIC: Byte = 0xE7.toByte()
    const val VERSION: Byte = 1

    private const val F_PLI = 1
    private const val F_WPT_ADD = 2
    private const val F_WPT_DEL = 3
    private const val F_SOS = 4
    private const val F_SOS_CANCEL = 5
    private const val F_SYNC = 6
    private const val F_DRONE = 7

    fun encode(msg: EudMessage): ByteArray {
        val body = ProtoWriter().apply {
            when (msg) {
                is EudMessage.Pli -> message(F_PLI) {
                    string(1, msg.callsign)
                    point(2, msg.point)
                    fixed32(3, msg.timeSec.toInt())
                    msg.speedMps?.let { uint32(4, (it * 10).roundToInt().coerceAtLeast(0)) }
                    msg.courseDeg?.let { uint32(5, it.roundToInt().mod(360)) }
                    msg.batteryPct?.let { uint32(6, it.coerceIn(0, 100)) }
                    msg.accuracyM?.let { uint32(7, it.coerceAtLeast(0)) }
                }
                is EudMessage.WaypointAdd -> message(F_WPT_ADD) {
                    string(1, msg.id)
                    string(2, msg.name)
                    uint32(3, msg.type.code)
                    point(4, msg.point)
                    fixed32(5, msg.timeSec.toInt())
                    if (msg.note.isNotEmpty()) string(6, msg.note)
                }
                is EudMessage.WaypointDelete -> message(F_WPT_DEL) { string(1, msg.id) }
                is EudMessage.Sos -> message(F_SOS) {
                    string(1, msg.callsign)
                    msg.point?.let { point(2, it) }
                    if (msg.note.isNotEmpty()) string(3, msg.note)
                    fixed32(4, msg.timeSec.toInt())
                }
                is EudMessage.SosCancel -> message(F_SOS_CANCEL) {
                    string(1, msg.callsign)
                    fixed32(2, msg.timeSec.toInt())
                }
                EudMessage.SyncRequest -> message(F_SYNC) { }
                is EudMessage.DroneSighting -> message(F_DRONE) {
                    string(1, msg.uasId.take(20))
                    uint32(2, msg.uaType)
                    msg.point?.let { point(3, it) }
                    msg.heightM?.let { sint32(4, it.roundToInt()) }
                    msg.speedMps?.let { uint32(5, (it * 10).roundToInt().coerceAtLeast(0)) }
                    msg.directionDeg?.let { uint32(6, it.roundToInt().mod(360)) }
                    msg.operator?.let { point(7, it) }
                    fixed32(8, msg.timeSec.toInt())
                }
            }
        }.toByteArray()
        return byteArrayOf(MAGIC, VERSION) + body
    }

    /** Returns null for anything that is not a well-formed EUD message (other apps share port 256). */
    fun decode(bytes: ByteArray): EudMessage? {
        if (bytes.size < 2 || bytes[0] != MAGIC) return null
        // Newer versions must stay backward compatible at the field level, so we accept any version >= 1.
        if (bytes[1] < 1) return null
        return try {
            for (f in ProtoReader(bytes.copyOfRange(2, bytes.size))) {
                val r = f.asMessage()
                return when (f.number) {
                    F_PLI -> decodePli(r)
                    F_WPT_ADD -> decodeWaypoint(r)
                    F_WPT_DEL -> EudMessage.WaypointDelete(r.firstOrNull { it.number == 1 }?.asString ?: return null)
                    F_SOS -> decodeSos(r)
                    F_SOS_CANCEL -> {
                        var cs = ""; var t = 0L
                        for (x in r) when (x.number) { 1 -> cs = x.asString; 2 -> t = x.asUInt }
                        EudMessage.SosCancel(cs, t)
                    }
                    F_SYNC -> EudMessage.SyncRequest
                    F_DRONE -> decodeDrone(r)
                    else -> continue
                }
            }
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun decodePli(r: ProtoReader): EudMessage.Pli? {
        var cs = ""; var p: GeoPoint? = null; var t = 0L
        var spd: Double? = null; var crs: Double? = null; var bat: Int? = null; var acc: Int? = null
        for (x in r) when (x.number) {
            1 -> cs = x.asString
            2 -> p = readPoint(x.asMessage())
            3 -> t = x.asUInt
            4 -> spd = x.asInt / 10.0
            5 -> crs = x.asInt.toDouble()
            6 -> bat = x.asInt
            7 -> acc = x.asInt
        }
        return EudMessage.Pli(cs, p ?: return null, t, spd, crs, bat, acc)
    }

    private fun decodeWaypoint(r: ProtoReader): EudMessage.WaypointAdd? {
        var id = ""; var name = ""; var type = 0; var p: GeoPoint? = null; var t = 0L; var note = ""
        for (x in r) when (x.number) {
            1 -> id = x.asString
            2 -> name = x.asString
            3 -> type = x.asInt
            4 -> p = readPoint(x.asMessage())
            5 -> t = x.asUInt
            6 -> note = x.asString
        }
        if (id.isEmpty()) return null
        return EudMessage.WaypointAdd(id, name, WaypointType.fromCode(type), p ?: return null, t, note)
    }

    private fun decodeDrone(r: ProtoReader): EudMessage.DroneSighting {
        var id = ""; var type = 0; var p: GeoPoint? = null; var h: Double? = null; var spd: Double? = null
        var dir: Double? = null; var op: GeoPoint? = null; var t = 0L
        for (x in r) when (x.number) {
            1 -> id = x.asString
            2 -> type = x.asInt
            3 -> p = readPoint(x.asMessage())
            4 -> h = x.asSInt.toDouble()
            5 -> spd = x.asInt / 10.0
            6 -> dir = x.asInt.toDouble()
            7 -> op = readPoint(x.asMessage())
            8 -> t = x.asUInt
        }
        return EudMessage.DroneSighting(id, type, p, h, spd, dir, op, t)
    }

    private fun decodeSos(r: ProtoReader): EudMessage.Sos {
        var cs = ""; var p: GeoPoint? = null; var note = ""; var t = 0L
        for (x in r) when (x.number) {
            1 -> cs = x.asString
            2 -> p = readPoint(x.asMessage())
            3 -> note = x.asString
            4 -> t = x.asUInt
        }
        return EudMessage.Sos(cs, p, note, t)
    }

    // Points: lat/lon as sfixed32 * 1e7 (~1 cm), altitude as sint32 meters.
    private fun ProtoWriter.point(field: Int, p: GeoPoint) = message(field) {
        fixed32(1, (p.lat * 1e7).roundToInt())
        fixed32(2, (p.lon * 1e7).roundToInt())
        p.altM?.let { sint32(3, it.roundToInt()) }
    }

    private fun readPoint(r: ProtoReader): GeoPoint? {
        var lat: Int? = null; var lon: Int? = null; var alt: Int? = null
        for (x in r) when (x.number) {
            1 -> lat = x.asInt
            2 -> lon = x.asInt
            3 -> alt = x.asSInt
        }
        return if (lat != null && lon != null) GeoPoint(lat!! / 1e7, lon!! / 1e7, alt?.toDouble()) else null
    }
}
