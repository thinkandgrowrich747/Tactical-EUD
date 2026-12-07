package eud.core.tak

import eud.core.model.TeamMember
import eud.core.model.Waypoint
import eud.core.model.WaypointType
import eud.core.mesh.nodeIdString
import java.time.Instant

/**
 * Maps our model to Cursor-on-Target (CoT) XML, the event format used by ATAK/iTAK/WinTAK.
 *
 * Not used by the app yet. It exists so the planned ATAK plugin (option B) can push our
 * team members and waypoints straight into ATAK's map, and so we can export a CoT feed.
 */
object CotMapper {

    fun pli(m: TeamMember, staleSec: Long = 300): String? {
        val p = m.position ?: return null
        val t = Instant.ofEpochMilli(m.positionTimeMs ?: m.lastHeardMs)
        return event(
            uid = "EUD-" + nodeIdString(m.nodeNum),
            type = "a-f-G-U-C",
            time = t,
            staleSec = staleSec,
            lat = p.lat, lon = p.lon, hae = p.altM,
            detail = buildString {
                append("""<contact callsign="${esc(m.callsign)}"/>""")
                append("""<__group name="Cyan" role="Team Member"/>""")
                m.batteryPct?.let { append("""<status battery="$it"/>""") }
                if (m.speedMps != null || m.courseDeg != null)
                    append("""<track speed="${m.speedMps ?: 0.0}" course="${m.courseDeg ?: 0.0}"/>""")
                if (m.sos != null) append("""<emergency type="911 Alert">${esc(m.callsign)}</emergency>""")
            },
        )
    }

    fun waypoint(w: Waypoint, staleSec: Long = 86_400): String = event(
        uid = "EUD-WPT-" + w.id,
        type = when (w.type) {
            WaypointType.HAZARD -> "a-h-G"
            WaypointType.RALLY -> "b-m-p-w-GOTO"
            else -> "b-m-p-s-m"
        },
        time = Instant.ofEpochMilli(w.timeMs),
        staleSec = staleSec,
        lat = w.point.lat, lon = w.point.lon, hae = w.point.altM,
        detail = """<contact callsign="${esc(w.name)}"/><remarks>${esc(w.type.label + if (w.note.isNotEmpty()) ": " + w.note else "")}</remarks>""",
    )

    private fun event(uid: String, type: String, time: Instant, staleSec: Long, lat: Double, lon: Double, hae: Double?, detail: String) =
        """<?xml version="1.0" encoding="UTF-8"?><event version="2.0" uid="${esc(uid)}" type="$type" how="m-g" """ +
            """time="$time" start="$time" stale="${time.plusSeconds(staleSec)}">""" +
            """<point lat="$lat" lon="$lon" hae="${hae ?: 9999999.0}" ce="9999999.0" le="9999999.0"/>""" +
            "<detail>$detail</detail></event>"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
