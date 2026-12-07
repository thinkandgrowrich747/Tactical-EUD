package eud.core.model

/** WGS84 point. Altitude in meters above mean sea level, if known. */
data class GeoPoint(val lat: Double, val lon: Double, val altM: Double? = null)

/** Kinds of shared map points. Codes are sent over the radio, so never renumber them. */
enum class WaypointType(val code: Int, val label: String) {
    GENERIC(0, "Waypoint"),
    CAMP(1, "Camp"),
    VEHICLE(2, "Vehicle"),
    WATER(3, "Water"),
    STAND(4, "Stand / blind"),
    GAME(5, "Game sighting"),
    BLOOD_TRAIL(6, "Blood trail"),
    HAZARD(7, "Hazard"),
    RALLY(8, "Rally point"),
    CACHE(9, "Cache / supplies"),
    TRAILHEAD(10, "Trailhead");

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: GENERIC
    }
}

data class Waypoint(
    val id: String,
    val name: String,
    val type: WaypointType,
    val point: GeoPoint,
    val createdBy: String,
    val timeMs: Long,
    val note: String = "",
)

/** A track/route imported from GPX or KML. Kept locally, not sent over LoRa (too big). */
data class Track(val name: String, val points: List<GeoPoint>)

data class TeamMember(
    /** Meshtastic node number of the member's radio. */
    val nodeNum: Long,
    val callsign: String,
    val shortName: String = "",
    val position: GeoPoint? = null,
    val positionTimeMs: Long? = null,
    val speedMps: Double? = null,
    val courseDeg: Double? = null,
    val batteryPct: Int? = null,
    val lastHeardMs: Long = 0,
    val sos: SosAlert? = null,
    /** True when this member runs our EUD app (vs. a plain Meshtastic node). */
    val isEud: Boolean = false,
)

data class ChatMessage(
    val id: Long,
    val fromNode: Long,
    val fromName: String,
    val text: String,
    val timeMs: Long,
    val outgoing: Boolean,
    /** null = not tracked, false = pending, true = acknowledged by mesh */
    val delivered: Boolean? = null,
)

data class SosAlert(
    val fromNode: Long,
    val callsign: String,
    val point: GeoPoint?,
    val note: String,
    val timeMs: Long,
)
