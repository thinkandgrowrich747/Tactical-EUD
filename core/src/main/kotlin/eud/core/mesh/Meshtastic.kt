package eud.core.mesh

import eud.core.model.GeoPoint
import eud.core.proto.ProtoReader
import eud.core.proto.ProtoWriter
import kotlin.math.roundToInt

/**
 * Just enough of the Meshtastic phone<->radio API (mesh.proto) to run a team EUD.
 * Field numbers come from https://github.com/meshtastic/protobufs/blob/master/meshtastic/mesh.proto
 */
object Meshtastic {
    // BLE GATT service and characteristics (docs: meshtastic.org/docs/development/device/client-api)
    const val SERVICE_UUID = "6ba1b218-15a8-461f-9fa8-5dcae273eafd"
    const val FROMRADIO_UUID = "2c55e69e-4993-11ed-b878-0242ac120002"
    const val TORADIO_UUID = "f75c76d2-129e-4dad-a1dd-7866124401e7"
    const val FROMNUM_UUID = "ed9da18c-a800-4f66-a670-aa7547e34453"

    const val BROADCAST: Long = 0xFFFFFFFFL

    /** Max payload in Data.payload that reliably fits in a LoRa frame. */
    const val MAX_PAYLOAD = 200
}

/** Port numbers from portnums.proto. */
object PortNum {
    const val TEXT_MESSAGE_APP = 1
    const val POSITION_APP = 3
    const val NODEINFO_APP = 4
    const val ROUTING_APP = 5
    const val ATAK_PLUGIN = 72
    /** Our own app's messages (positions w/ extras, waypoints, SOS). */
    const val PRIVATE_APP = 256
}

data class MeshPacket(
    val from: Long,
    val to: Long,
    val channel: Int,
    val id: Long,
    val portnum: Int,
    val payload: ByteArray,
    val rxTimeSec: Long?,
    val rxSnr: Float?,
    val rxRssi: Int?,
    val hopLimit: Int?,
    val hopStart: Int?,
    val requestId: Long?,
    /** true if the radio could not decrypt it (other channel/key). */
    val encrypted: Boolean,
) {
    val isBroadcast get() = to == Meshtastic.BROADCAST
}

data class NodeUser(val id: String, val longName: String, val shortName: String)

sealed interface RadioEvent {
    data class MyInfo(val myNodeNum: Long) : RadioEvent
    data class Node(
        val num: Long,
        val user: NodeUser?,
        val position: GeoPoint?,
        val positionTimeSec: Long?,
        val lastHeardSec: Long?,
        val batteryLevel: Int?,
    ) : RadioEvent
    data class ConfigComplete(val id: Long) : RadioEvent
    data class Packet(val packet: MeshPacket) : RadioEvent
    data object Rebooted : RadioEvent
    data class Other(val field: Int) : RadioEvent
}

object MeshCodec {

    // ---------- Phone -> radio (ToRadio) ----------

    /** ToRadio.want_config_id: asks the radio to dump MyNodeInfo, NodeDB, config, then ConfigComplete. */
    fun wantConfig(nonce: Int): ByteArray = ProtoWriter().uint32(3, nonce).toByteArray()

    /** ToRadio.packet with a decoded Data payload. */
    fun sendPacket(
        id: Int,
        portnum: Int,
        payload: ByteArray,
        to: Long = Meshtastic.BROADCAST,
        channel: Int = 0,
        wantAck: Boolean = true,
        hopLimit: Int = 3,
    ): ByteArray {
        require(payload.size <= 233) { "payload too large for LoRa: ${payload.size} bytes" }
        return ProtoWriter().message(1) {
            fixed32(2, to.toInt())
            if (channel != 0) uint32(3, channel)
            message(4) {
                uint32(1, portnum)
                bytes(2, payload)
            }
            fixed32(6, id)
            uint32(9, hopLimit)
            if (wantAck) bool(10, true)
        }.toByteArray()
    }

    fun sendText(id: Int, text: String, to: Long = Meshtastic.BROADCAST, channel: Int = 0): ByteArray =
        sendPacket(id, PortNum.TEXT_MESSAGE_APP, text.toByteArray(Charsets.UTF_8), to, channel, wantAck = true)

    /** Meshtastic-native Position payload, so stock Meshtastic apps and ATAK's Meshtastic plugin see us too. */
    fun encodePosition(p: GeoPoint, timeSec: Long, speedMps: Double? = null, courseDeg: Double? = null): ByteArray =
        ProtoWriter().apply {
            fixed32(1, (p.lat * 1e7).roundToInt())
            fixed32(2, (p.lon * 1e7).roundToInt())
            p.altM?.let { int32(3, it.roundToInt()) }
            fixed32(4, timeSec.toInt())
            speedMps?.let { uint32(15, it.roundToInt()) }
            courseDeg?.let { uint32(16, (it * 1e5).roundToInt()) }
        }.toByteArray()

    // ---------- Radio -> phone (FromRadio) ----------

    fun decodeFromRadio(bytes: ByteArray): RadioEvent? {
        if (bytes.isEmpty()) return null
        for (f in ProtoReader(bytes)) {
            when (f.number) {
                1 -> Unit // FromRadio.id
                2 -> return decodeMeshPacket(f.asMessage())
                3 -> return decodeMyInfo(f.asMessage())
                4 -> return decodeNodeInfo(f.asMessage())
                7 -> return RadioEvent.ConfigComplete(f.asUInt)
                8 -> return RadioEvent.Rebooted
                else -> return RadioEvent.Other(f.number)
            }
        }
        return null
    }

    private fun decodeMyInfo(r: ProtoReader): RadioEvent.MyInfo {
        var num = 0L
        for (f in r) if (f.number == 1) num = f.asUInt
        return RadioEvent.MyInfo(num)
    }

    private fun decodeNodeInfo(r: ProtoReader): RadioEvent.Node {
        var num = 0L
        var user: NodeUser? = null
        var pos: Pair<GeoPoint, Long?>? = null
        var lastHeard: Long? = null
        var battery: Int? = null
        for (f in r) when (f.number) {
            1 -> num = f.asUInt
            2 -> user = decodeUser(f.asMessage())
            3 -> pos = decodePosition(f.asBytes)
            5 -> lastHeard = f.asUInt
            6 -> for (m in f.asMessage()) if (m.number == 1) battery = m.asInt // DeviceMetrics.battery_level
        }
        return RadioEvent.Node(num, user, pos?.first, pos?.second, lastHeard, battery)
    }

    fun decodeUser(r: ProtoReader): NodeUser {
        var id = ""; var long = ""; var short = ""
        for (f in r) when (f.number) {
            1 -> id = f.asString
            2 -> long = f.asString
            3 -> short = f.asString
        }
        return NodeUser(id, long, short)
    }

    /** Returns the point and its fix time (seconds), or null if the position has no lat/lon. */
    fun decodePosition(bytes: ByteArray): Pair<GeoPoint, Long?>? {
        var lat: Int? = null; var lon: Int? = null; var alt: Int? = null; var time: Long? = null
        for (f in ProtoReader(bytes)) when (f.number) {
            1 -> lat = f.asInt
            2 -> lon = f.asInt
            3 -> alt = f.asInt
            4 -> time = f.asUInt.takeIf { it != 0L }
        }
        if (lat == null || lon == null || (lat == 0 && lon == 0)) return null
        return GeoPoint(lat!! / 1e7, lon!! / 1e7, alt?.toDouble()) to time
    }

    private fun decodeMeshPacket(r: ProtoReader): RadioEvent.Packet {
        var from = 0L; var to = 0L; var channel = 0; var id = 0L
        var port = 0; var payload = ByteArray(0); var requestId: Long? = null
        var rxTime: Long? = null; var snr: Float? = null; var rssi: Int? = null
        var hopLimit: Int? = null; var hopStart: Int? = null; var encrypted = false
        for (f in r) when (f.number) {
            1 -> from = f.asUInt
            2 -> to = f.asUInt
            3 -> channel = f.asInt
            4 -> for (d in f.asMessage()) when (d.number) {
                1 -> port = d.asInt
                2 -> payload = d.asBytes
                6 -> requestId = d.asUInt
            }
            5 -> encrypted = true
            6 -> id = f.asUInt
            7 -> rxTime = f.asUInt
            8 -> snr = f.asFloat
            9 -> hopLimit = f.asInt
            12 -> rssi = f.asInt
            15 -> hopStart = f.asInt
        }
        return RadioEvent.Packet(
            MeshPacket(from, to, channel, id, port, payload, rxTime, snr, rssi, hopLimit, hopStart, requestId, encrypted)
        )
    }

    /** Routing payload: error_reason (field 3). 0 = NONE means our packet was acked. */
    fun routingErrorReason(payload: ByteArray): Int? {
        for (f in ProtoReader(payload)) if (f.number == 3) return f.asInt
        return null
    }
}

/** Meshtastic shows node ids as "!" + 8 hex digits. */
fun nodeIdString(num: Long): String = "!" + "%08x".format(num and 0xFFFFFFFFL)
