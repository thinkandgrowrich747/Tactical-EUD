package eud.app.data

import eud.core.model.ChatMessage
import eud.core.model.GeoPoint
import eud.core.model.TeamMember
import eud.core.model.Track
import eud.core.model.Waypoint
import eud.core.model.WaypointType
import eud.core.team.TeamState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves waypoints, chat, tracks and last-known team positions to a JSON file in app storage. */
class Persistence(private val dir: File) {
    private val stateFile = File(dir, "team_state.json")
    private val tracksFile = File(dir, "tracks.json")

    fun saveState(s: TeamState) = atomicWrite(stateFile, JSONObject().apply {
        put("myNodeNum", s.myNodeNum ?: JSONObject.NULL)
        put("waypoints", JSONArray(s.waypoints.values.map { it.toJson() }))
        put("deleted", JSONArray(s.deletedWaypointIds.toList()))
        put("chat", JSONArray(s.chat.map { it.toJson() }))
        put("members", JSONArray(s.members.values.map { it.toJson() }))
    }.toString())

    fun loadState(): TeamState = runCatching {
        val o = JSONObject(stateFile.readText())
        TeamState(
            myNodeNum = if (o.isNull("myNodeNum")) null else o.getLong("myNodeNum"),
            waypoints = o.getJSONArray("waypoints").objects().map { it.toWaypoint() }.associateBy { it.id },
            deletedWaypointIds = o.getJSONArray("deleted").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() },
            chat = o.getJSONArray("chat").objects().map { it.toChat() },
            // Members come back without SOS state; an SOS is re-broadcast while active.
            members = o.optJSONArray("members")?.objects()?.map { it.toMember() }?.associateBy { it.nodeNum } ?: emptyMap(),
        )
    }.getOrDefault(TeamState())

    fun saveTracks(tracks: List<Track>) = atomicWrite(tracksFile, JSONArray(tracks.map { t ->
        JSONObject().put("name", t.name).put("pts", JSONArray(t.points.map { JSONArray(listOf(it.lat, it.lon)) }))
    }).toString())

    fun loadTracks(): List<Track> = runCatching {
        JSONArray(tracksFile.readText()).objects().map { o ->
            val pts = o.getJSONArray("pts")
            Track(o.getString("name"), (0 until pts.length()).map { val p = pts.getJSONArray(it); GeoPoint(p.getDouble(0), p.getDouble(1)) })
        }
    }.getOrDefault(emptyList())

    private fun atomicWrite(f: File, text: String) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun GeoPoint.toJson() = JSONObject().put("lat", lat).put("lon", lon).put("alt", altM ?: JSONObject.NULL)
    private fun JSONObject.toPoint() = GeoPoint(getDouble("lat"), getDouble("lon"), if (isNull("alt")) null else getDouble("alt"))

    private fun Waypoint.toJson() = JSONObject().put("id", id).put("name", name).put("type", type.code)
        .put("p", point.toJson()).put("by", createdBy).put("t", timeMs).put("note", note)
    private fun JSONObject.toWaypoint() = Waypoint(getString("id"), getString("name"), WaypointType.fromCode(getInt("type")),
        getJSONObject("p").toPoint(), getString("by"), getLong("t"), optString("note"))

    private fun ChatMessage.toJson() = JSONObject().put("id", id).put("from", fromNode).put("name", fromName)
        .put("text", text).put("t", timeMs).put("out", outgoing).put("ok", delivered ?: JSONObject.NULL)
    private fun JSONObject.toChat() = ChatMessage(getLong("id"), getLong("from"), getString("name"), getString("text"),
        getLong("t"), getBoolean("out"), if (isNull("ok")) null else getBoolean("ok"))

    private fun TeamMember.toJson() = JSONObject().put("n", nodeNum).put("cs", callsign).put("sn", shortName)
        .put("p", position?.toJson() ?: JSONObject.NULL).put("pt", positionTimeMs ?: JSONObject.NULL)
        .put("bat", batteryPct ?: JSONObject.NULL).put("heard", lastHeardMs).put("eud", isEud)
    private fun JSONObject.toMember() = TeamMember(
        nodeNum = getLong("n"), callsign = getString("cs"), shortName = optString("sn"),
        position = if (isNull("p")) null else getJSONObject("p").toPoint(),
        positionTimeMs = if (isNull("pt")) null else getLong("pt"),
        batteryPct = if (isNull("bat")) null else getInt("bat"),
        lastHeardMs = getLong("heard"), isEud = getBoolean("eud"),
    )
}
