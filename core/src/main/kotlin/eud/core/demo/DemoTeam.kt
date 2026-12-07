package eud.core.demo

import eud.core.geo.Geo
import eud.core.mesh.MeshCodec
import eud.core.mesh.Meshtastic
import eud.core.mesh.PortNum
import eud.core.mesh.RadioEvent
import eud.core.model.GeoPoint
import eud.core.model.WaypointType
import eud.core.proto.ProtoWriter
import eud.core.wire.EudCodec
import eud.core.wire.EudMessage
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A pretend team for trying the app with no radios (e.g. in the Android emulator).
 *
 * It produces the exact same FromRadio bytes a real Meshtastic radio would, and runs them
 * through the real decoder, so demo mode exercises the same code paths as the field.
 *
 *  - Bravo: EUD user walking a loop about 600 m around you, answers chat.
 *  - Charlie: EUD user sitting in a stand ~900 m north-east; can be made to send an SOS.
 *  - Delta: a plain Meshtastic node (not running our app) on a ridge ~2 km west.
 */
class DemoTeam(private val center: GeoPoint, private val rnd: Random = Random.Default) {

    companion object {
        const val MY_NODE = 0x0000E0D1L
        const val BRAVO = 0x0000B4A0L
        const val CHARLIE = 0x0000C4A1L
        const val DELTA = 0x0000D3A2L
    }

    private val stand = Geo.destination(center, 900.0, 45.0)
    private val ridge = Geo.destination(center, 2_000.0, 270.0).copy(altM = (center.altM ?: 1500.0) + 180)
    private var packetId = 1000
    private val replies = listOf("Copy.", "Roger that.", "On my way.", "Seeing lots of sign up here.", "10-4, holding position.", "Heard you loud and clear.")

    private fun fromRadio(from: Long, port: Int, payload: ByteArray, requestId: Long? = null): RadioEvent {
        val bytes = ProtoWriter().message(2) {
            fixed32(1, from.toInt())
            fixed32(2, Meshtastic.BROADCAST.toInt())
            message(4) {
                uint32(1, port)
                bytes(2, payload)
                requestId?.let { fixed32(6, it.toInt()) }
            }
            fixed32(6, packetId++)
            float(8, 5f + rnd.nextFloat() * 5)
        }.toByteArray()
        return MeshCodec.decodeFromRadio(bytes)!!
    }

    private fun eud(from: Long, m: EudMessage) = fromRadio(from, PortNum.PRIVATE_APP, EudCodec.encode(m))

    /** Bravo walks a 600 m circle, one lap every 30 minutes. */
    fun bravoPosition(nowMs: Long): GeoPoint {
        val angle = (nowMs % 1_800_000L) / 1_800_000.0 * 2 * Math.PI
        return GeoPoint(center.lat + 600.0 / 111_320 * cos(angle),
            center.lon + 600.0 / (111_320 * cos(Math.toRadians(center.lat))) * sin(angle), center.altM)
    }

    /** What the radio says right after connecting: my node, the node DB, then config complete. */
    fun connect(nowMs: Long): List<RadioEvent> = listOf(
        RadioEvent.MyInfo(MY_NODE),
        RadioEvent.Node(DELTA, eud.core.mesh.NodeUser("!0000d3a2", "Delta (Meshtastic)", "DLT"), ridge, nowMs / 1000 - 300, nowMs / 1000 - 300, 64),
        RadioEvent.ConfigComplete(1),
    ) + tick(nowMs) + listOf(
        eud(BRAVO, EudMessage.WaypointAdd("demo-trk", "Truck", WaypointType.VEHICLE, Geo.destination(center, 450.0, 200.0), nowMs / 1000)),
        eud(CHARLIE, EudMessage.WaypointAdd("demo-std", "Charlie's stand", WaypointType.STAND, stand, nowMs / 1000)),
        eud(BRAVO, EudMessage.WaypointAdd("demo-h2o", "Spring", WaypointType.WATER, Geo.destination(center, 700.0, 120.0), nowMs / 1000)),
        fromRadio(BRAVO, PortNum.TEXT_MESSAGE_APP, "Bravo here, radio check.".toByteArray()),
    )

    /** Periodic position reports (call every ~15 s). */
    fun tick(nowMs: Long): List<RadioEvent> {
        val t = nowMs / 1000
        val out = mutableListOf(
            eud(BRAVO, EudMessage.Pli("Bravo", bravoPosition(nowMs), t, speedMps = 1.3, courseDeg = null, batteryPct = 82)),
            eud(CHARLIE, EudMessage.Pli("Charlie", stand, t, speedMps = 0.0, batteryPct = 57)),
        )
        if (rnd.nextInt(4) == 0) out += fromRadio(DELTA, PortNum.POSITION_APP, MeshCodec.encodePosition(ridge, t))
        return out
    }

    /** Delivery ACK for a packet we "sent", like the mesh's routing reply. */
    fun ackFor(sentPacketId: Long): RadioEvent =
        fromRadio(BRAVO, PortNum.ROUTING_APP, ProtoWriter().uint32(3, 0).toByteArray(), requestId = sentPacketId)

    fun chatReply(): RadioEvent = fromRadio(BRAVO, PortNum.TEXT_MESSAGE_APP, replies[rnd.nextInt(replies.size)].toByteArray())

    fun charlieSos(nowMs: Long): RadioEvent = eud(CHARLIE, EudMessage.Sos("Charlie", stand, "Twisted knee, can't walk out", nowMs / 1000))

    fun charlieSosCancel(nowMs: Long): RadioEvent = eud(CHARLIE, EudMessage.SosCancel("Charlie", nowMs / 1000))
}
