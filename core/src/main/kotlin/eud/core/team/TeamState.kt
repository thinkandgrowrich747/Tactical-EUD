package eud.core.team

import eud.core.mesh.MeshCodec
import eud.core.mesh.MeshPacket
import eud.core.mesh.PortNum
import eud.core.mesh.RadioEvent
import eud.core.mesh.nodeIdString
import eud.core.model.ChatMessage
import eud.core.model.SosAlert
import eud.core.model.TeamMember
import eud.core.model.Waypoint
import eud.core.wire.EudCodec
import eud.core.wire.EudMessage

/**
 * Immutable snapshot of everything the EUD knows about the team. All radio input goes
 * through [reduce], which makes the logic easy to unit test and reusable outside Android.
 */
data class TeamState(
    val myNodeNum: Long? = null,
    val members: Map<Long, TeamMember> = emptyMap(),
    val waypoints: Map<String, Waypoint> = emptyMap(),
    val deletedWaypointIds: Set<String> = emptySet(),
    val chat: List<ChatMessage> = emptyList(),
    val configComplete: Boolean = false,
) {
    /** Everyone except my own radio. */
    val team: List<TeamMember> get() = members.values.filter { it.nodeNum != myNodeNum }.sortedBy { it.callsign.lowercase() }
    val activeSos: List<SosAlert> get() = members.values.mapNotNull { it.sos }

    fun nameFor(node: Long): String = members[node]?.callsign?.takeIf { it.isNotBlank() } ?: nodeIdString(node)

    /** Side effects the app should perform as a result of a reduce step. */
    sealed interface Effect {
        data class SosReceived(val alert: SosAlert) : Effect
        data class ChatReceived(val msg: ChatMessage) : Effect
        data object SyncRequested : Effect
        data class DroneReported(val by: String, val sighting: EudMessage.DroneSighting) : Effect
    }

    data class Result(val state: TeamState, val effects: List<Effect> = emptyList())

    fun reduce(event: RadioEvent, nowMs: Long): Result = when (event) {
        is RadioEvent.MyInfo -> Result(copy(myNodeNum = event.myNodeNum))
        is RadioEvent.ConfigComplete -> Result(copy(configComplete = true))
        is RadioEvent.Rebooted -> Result(copy(configComplete = false))
        is RadioEvent.Node -> {
            val old = members[event.num] ?: TeamMember(event.num, nodeIdString(event.num))
            val updated = old.copy(
                callsign = if (old.isEud) old.callsign else event.user?.longName?.takeIf { it.isNotBlank() } ?: old.callsign,
                shortName = event.user?.shortName ?: old.shortName,
                position = if (old.isEud && old.position != null) old.position else event.position ?: old.position,
                positionTimeMs = if (old.isEud && old.position != null) old.positionTimeMs
                    else event.positionTimeSec?.times(1000) ?: old.positionTimeMs,
                lastHeardMs = maxOf(old.lastHeardMs, (event.lastHeardSec ?: 0) * 1000),
                batteryPct = old.batteryPct ?: event.batteryLevel?.takeIf { it in 0..100 },
            )
            Result(copy(members = members + (event.num to updated)))
        }
        is RadioEvent.Packet -> onPacket(event.packet, nowMs)
        is RadioEvent.Other -> Result(this)
    }

    private fun touch(node: Long, nowMs: Long, f: (TeamMember) -> TeamMember = { it }): Map<Long, TeamMember> {
        val m = members[node] ?: TeamMember(node, nodeIdString(node))
        return members + (node to f(m.copy(lastHeardMs = nowMs)))
    }

    private fun onPacket(p: MeshPacket, nowMs: Long): Result {
        if (p.encrypted) return Result(this)
        return when (p.portnum) {
            PortNum.TEXT_MESSAGE_APP -> {
                if (p.from == myNodeNum) return Result(this)
                val msg = ChatMessage(p.id, p.from, nameFor(p.from), p.payload.toString(Charsets.UTF_8), nowMs, outgoing = false)
                if (chat.any { it.id == msg.id && it.fromNode == msg.fromNode }) return Result(this)
                Result(copy(members = touch(p.from, nowMs), chat = (chat + msg).takeLast(MAX_CHAT)), listOf(Effect.ChatReceived(msg)))
            }
            PortNum.POSITION_APP -> {
                val pos = MeshCodec.decodePosition(p.payload) ?: return Result(copy(members = touch(p.from, nowMs)))
                Result(copy(members = touch(p.from, nowMs) { m ->
                    // Our own PLI carries more detail; only take native positions if newer.
                    val t = pos.second?.times(1000) ?: nowMs
                    if (m.positionTimeMs != null && m.positionTimeMs > t) m else m.copy(position = pos.first, positionTimeMs = t)
                }))
            }
            PortNum.NODEINFO_APP -> {
                val u = MeshCodec.decodeUser(eud.core.proto.ProtoReader(p.payload))
                Result(copy(members = touch(p.from, nowMs) { m ->
                    m.copy(callsign = if (m.isEud) m.callsign else u.longName.ifBlank { m.callsign }, shortName = u.shortName)
                }))
            }
            PortNum.ROUTING_APP -> {
                // ACK/NAK for one of our packets: request_id is the id we sent.
                val req = p.requestId ?: return Result(this)
                val ok = (MeshCodec.routingErrorReason(p.payload) ?: 0) == 0 // proto3: absent = NONE
                Result(copy(chat = chat.map { if (it.outgoing && it.id == req && it.delivered != true) it.copy(delivered = ok) else it }))
            }
            PortNum.PRIVATE_APP -> {
                val m = EudCodec.decode(p.payload) ?: return Result(this)
                onEud(p.from, m, nowMs)
            }
            else -> Result(copy(members = touch(p.from, nowMs)))
        }
    }

    /** Applies an EUD message from [from]. Also used for our own outgoing messages (from = myNodeNum). */
    fun onEud(from: Long, m: EudMessage, nowMs: Long): Result = when (m) {
        is EudMessage.Pli -> Result(copy(members = touch(from, nowMs) {
            it.copy(
                callsign = m.callsign.ifBlank { it.callsign }, isEud = true,
                position = m.point, positionTimeMs = if (m.timeSec > 0) m.timeSec * 1000 else nowMs,
                speedMps = m.speedMps, courseDeg = m.courseDeg, batteryPct = m.batteryPct ?: it.batteryPct,
            )
        }))
        is EudMessage.WaypointAdd -> {
            if (m.id in deletedWaypointIds) Result(this)
            else Result(copy(members = touch(from, nowMs), waypoints = waypoints + (m.id to Waypoint(
                m.id, m.name, m.type, m.point, nameFor(from), if (m.timeSec > 0) m.timeSec * 1000 else nowMs, m.note,
            ))))
        }
        is EudMessage.WaypointDelete -> Result(copy(waypoints = waypoints - m.id, deletedWaypointIds = deletedWaypointIds + m.id))
        is EudMessage.Sos -> {
            val alert = SosAlert(from, m.callsign.ifBlank { nameFor(from) }, m.point, m.note, if (m.timeSec > 0) m.timeSec * 1000 else nowMs)
            val s = copy(members = touch(from, nowMs) { it.copy(sos = alert, position = m.point ?: it.position) })
            Result(s, if (from != myNodeNum) listOf(Effect.SosReceived(alert)) else emptyList())
        }
        is EudMessage.SosCancel -> Result(copy(members = touch(from, nowMs) { it.copy(sos = null) }))
        EudMessage.SyncRequest -> Result(this, if (from != myNodeNum) listOf(Effect.SyncRequested) else emptyList())
        is EudMessage.DroneSighting -> Result(copy(members = touch(from, nowMs)),
            if (from != myNodeNum) listOf(Effect.DroneReported(nameFor(from), m)) else emptyList())
    }

    fun addOutgoingChat(msg: ChatMessage) = copy(chat = (chat + msg).takeLast(MAX_CHAT))

    companion object {
        const val MAX_CHAT = 500
        /** A member is "stale" after this long without a position update. */
        const val STALE_MS = 10 * 60 * 1000L
    }
}
