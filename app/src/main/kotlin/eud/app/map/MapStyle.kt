package eud.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import eud.app.data.Basemap
import eud.app.data.EudSettings
import eud.core.model.Track
import eud.core.model.Waypoint
import eud.core.model.WaypointType
import eud.core.team.TeamState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Builds the MapLibre style at runtime. It uses no glyph/font server: every label is drawn
 * into a marker bitmap instead, so the map renders with zero internet.
 */
object MapStyle {
    const val SRC_TEAM = "team"
    const val SRC_WPT = "wpts"
    const val SRC_TRACKS = "tracks"
    const val SRC_ME = "me"
    const val SRC_DRONES = "drones"
    const val SRC_DRONE_LINES = "drone-lines"
    const val LAYER_DRONES = "drone-layer"
    const val SRC_AIRCRAFT = "aircraft"
    const val LAYER_AIRCRAFT = "aircraft-layer"
    const val LAYER_TEAM = "team-layer"
    const val LAYER_WPT = "wpt-layer"
    const val LAYER_ME = "me-layer"

    /** Tile source description for the chosen basemap; null if nothing to show. */
    fun basemapSource(s: EudSettings): JSONObject? {
        val b = s.basemap
        return when {
            b == Basemap.FILE -> {
                val f = s.mapFile?.let(::File)?.takeIf { it.exists() } ?: return null
                val url = if (f.name.endsWith(".pmtiles", true)) "pmtiles://file://${f.absolutePath}" else "mbtiles://${f.absolutePath}"
                JSONObject().put("type", "raster").put("url", url).put("tileSize", 256)
            }
            b.url != null -> JSONObject().put("type", "raster").put("tiles", JSONArray(listOf(b.url)))
                .put("tileSize", 256).put("maxzoom", b.maxZoom).put("attribution", b.attribution)
            else -> null
        }
    }

    fun styleJson(s: EudSettings): String {
        val empty = """{"type":"FeatureCollection","features":[]}"""
        val sources = JSONObject()
        val layers = JSONArray()
        layers.put(JSONObject().put("id", "bg").put("type", "background").put("paint", JSONObject().put("background-color", "#070a07")))
        basemapSource(s)?.let {
            sources.put("basemap", it)
            // Slightly darkened and desaturated so markers and the HUD stand out (and it's easier on the eyes at night).
            layers.put(JSONObject().put("id", "basemap").put("type", "raster").put("source", "basemap")
                .put("paint", JSONObject().put("raster-brightness-max", 0.82).put("raster-saturation", -0.35).put("raster-contrast", 0.1)))
        }
        for (id in listOf(SRC_TRACKS, SRC_WPT, SRC_TEAM, SRC_ME, SRC_DRONES, SRC_DRONE_LINES, SRC_AIRCRAFT)) sources.put(id, JSONObject().put("type", "geojson").put("data", JSONObject(empty)))
        layers.put(JSONObject().put("id", "tracks-layer").put("type", "line").put("source", SRC_TRACKS)
            .put("paint", JSONObject().put("line-color", "#ffca28").put("line-width", 3).put("line-opacity", 0.85)))
        // Dashed line from each drone to its operator.
        layers.put(JSONObject().put("id", "drone-line-layer").put("type", "line").put("source", SRC_DRONE_LINES)
            .put("paint", JSONObject().put("line-color", "#ff6d00").put("line-width", 2).put("line-dasharray", JSONArray(listOf(2, 2)))))
        for ((layer, src) in listOf(LAYER_WPT to SRC_WPT, LAYER_AIRCRAFT to SRC_AIRCRAFT, LAYER_DRONES to SRC_DRONES, LAYER_TEAM to SRC_TEAM, LAYER_ME to SRC_ME)) {
            layers.put(JSONObject().put("id", layer).put("type", "symbol").put("source", src).put("layout", JSONObject()
                .put("icon-image", JSONArray(listOf("get", "icon")))
                .put("icon-allow-overlap", true)
                .put("icon-ignore-placement", true)
                .put("icon-anchor", "left")
                .put("icon-offset", JSONArray(listOf(-MarkerArt.DOT_CENTER, 0)))
            ))
        }
        return JSONObject().put("version", 8).put("name", "EUD").put("sources", sources).put("layers", layers).toString()
    }

    // ---------- GeoJSON for dynamic layers ----------

    private fun fc(features: List<JSONObject>) = JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features)).toString()

    private fun point(lat: Double, lon: Double, props: JSONObject) = JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray(listOf(lon, lat))))
        .put("properties", props)

    data class Icon(val id: String, val label: String, val color: Int, val shape: MarkerArt.Shape)

    fun teamFeatures(t: TeamState, nowMs: Long): Pair<String, List<Icon>> {
        val icons = ArrayList<Icon>()
        val feats = t.team.mapNotNull { m ->
            val p = m.position ?: return@mapNotNull null
            val stale = nowMs - (m.positionTimeMs ?: m.lastHeardMs) > TeamState.STALE_MS
            val color = when { m.sos != null -> Color.RED; stale -> Color.GRAY; m.isEud -> Color.rgb(41, 182, 246); else -> Color.rgb(171, 71, 188) }
            val icon = Icon("team-${m.nodeNum}-${m.callsign}-$color-${m.sos != null}", if (m.sos != null) "SOS ${m.callsign}" else m.callsign, color,
                MarkerArt.Shape.CIRCLE)
            icons += icon
            point(p.lat, p.lon, JSONObject().put("icon", icon.id).put("kind", "team").put("node", m.nodeNum))
        }
        return fc(feats) to icons
    }

    fun waypointFeatures(w: Collection<Waypoint>): Pair<String, List<Icon>> {
        val icons = ArrayList<Icon>()
        val feats = w.map { wp ->
            val icon = Icon("wpt-${wp.type.code}-${wp.name}", wp.name, colorFor(wp.type), MarkerArt.Shape.DIAMOND)
            icons += icon
            point(wp.point.lat, wp.point.lon, JSONObject().put("icon", icon.id).put("kind", "wpt").put("id", wp.id))
        }
        return fc(feats) to icons
    }

    fun meFeature(lat: Double?, lon: Double?, sos: Boolean): Pair<String, List<Icon>> {
        if (lat == null || lon == null) return fc(emptyList()) to emptyList()
        val icon = Icon("me-$sos", if (sos) "ME (SOS)" else "ME", if (sos) Color.RED else Color.rgb(102, 187, 106), MarkerArt.Shape.CIRCLE)
        return fc(listOf(point(lat, lon, JSONObject().put("icon", icon.id).put("kind", "me")))) to listOf(icon)
    }

    /** Drones (orange triangles) and their operators (orange X), from Remote ID. */
    fun droneFeatures(drones: List<eud.core.detect.Drone>): Triple<String, String, List<Icon>> {
        val icons = ArrayList<Icon>()
        val feats = ArrayList<JSONObject>()
        val lines = ArrayList<JSONObject>()
        val orange = Color.rgb(255, 109, 0)
        for (d in drones) {
            val p = d.point
            if (p != null) {
                val label = "DRONE" + (d.heightM?.let { " ${it.toInt()}m" } ?: "") + (d.reportedBy?.let { " (via $it)" } ?: "")
                val icon = Icon("drone-$label", label, orange, MarkerArt.Shape.TRIANGLE)
                icons += icon
                feats += point(p.lat, p.lon, JSONObject().put("icon", icon.id).put("kind", "drone").put("id", d.key))
            }
            val op = d.operator
            if (op != null) {
                val icon = Icon("drone-op", "PILOT", orange, MarkerArt.Shape.CROSS)
                icons += icon
                feats += point(op.lat, op.lon, JSONObject().put("icon", icon.id).put("kind", "drone").put("id", d.key))
                if (p != null) lines += JSONObject().put("type", "Feature").put("properties", JSONObject())
                    .put("geometry", JSONObject().put("type", "LineString").put("coordinates", JSONArray(listOf(JSONArray(listOf(p.lon, p.lat)), JSONArray(listOf(op.lon, op.lat))))))
            }
        }
        return Triple(fc(feats), fc(lines), icons)
    }

    /** ADS-B aircraft: cyan, or red when low and close. Label = callsign + height above you. */
    fun aircraftFeatures(list: List<eud.core.detect.Aircraft>): Pair<String, List<Icon>> {
        val icons = ArrayList<Icon>()
        val feats = list.map { a ->
            val t = a.traffic
            val name = t.callsign.ifBlank { t.icaoHex }
            val label = name + (a.aboveMeFt?.let { " +${it}ft" } ?: "") + if (t.category == eud.core.detect.Gdl90.Category.ROTORCRAFT) " HELO" else ""
            val color = if (a.low) Color.rgb(255, 23, 68) else Color.rgb(0, 229, 255)
            val icon = Icon("ac-$label-$color", label, color, MarkerArt.Shape.TRIANGLE)
            icons += icon
            point(t.point.lat, t.point.lon, JSONObject().put("icon", icon.id).put("kind", "aircraft").put("id", t.icao))
        }
        return fc(feats) to icons
    }

    fun trackFeatures(tracks: List<Track>): String = fc(tracks.map { t ->
        JSONObject().put("type", "Feature").put("properties", JSONObject().put("name", t.name))
            .put("geometry", JSONObject().put("type", "LineString").put("coordinates", JSONArray(t.points.map { JSONArray(listOf(it.lon, it.lat)) })))
    })

    fun colorFor(t: WaypointType): Int = when (t) {
        WaypointType.CAMP -> Color.rgb(255, 167, 38)
        WaypointType.VEHICLE -> Color.rgb(120, 144, 156)
        WaypointType.WATER -> Color.rgb(33, 150, 243)
        WaypointType.STAND -> Color.rgb(141, 110, 99)
        WaypointType.GAME -> Color.rgb(139, 195, 74)
        WaypointType.BLOOD_TRAIL -> Color.rgb(198, 40, 40)
        WaypointType.HAZARD -> Color.rgb(255, 235, 59)
        WaypointType.RALLY -> Color.rgb(0, 230, 118)
        WaypointType.CACHE -> Color.rgb(171, 71, 188)
        WaypointType.TRAILHEAD -> Color.rgb(255, 255, 255)
        WaypointType.GENERIC -> Color.rgb(255, 112, 67)
    }
}

/** Draws a marker (dot or diamond) with its label to the right, on a dark halo for readability. */
object MarkerArt {
    enum class Shape { CIRCLE, DIAMOND, TRIANGLE, CROSS }
    const val DOT_CENTER = 14f // px from the left edge to the dot's center, before density scaling

    fun bitmap(label: String, color: Int, shape: Shape, density: Float): Bitmap {
        val d = density
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE; textSize = 12 * d; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val r = 9 * d
        val pad = 4 * d
        val textW = if (label.isEmpty()) 0f else text.measureText(label) + pad * 2
        val w = (DOT_CENTER * d + r + textW + pad).toInt().coerceAtLeast(1)
        val h = (2 * r + 2 * pad).toInt().coerceAtLeast((text.textSize + 2 * pad).toInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = DOT_CENTER * d; val cy = h / 2f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2 * d }
        when (shape) {
            Shape.CIRCLE -> { c.drawCircle(cx, cy, r, fill); c.drawCircle(cx, cy, r, stroke) }
            Shape.DIAMOND -> {
                val p = Path().apply { moveTo(cx, cy - r); lineTo(cx + r, cy); lineTo(cx, cy + r); lineTo(cx - r, cy); close() }
                c.drawPath(p, fill); c.drawPath(p, stroke)
            }
            Shape.TRIANGLE -> {
                val p = Path().apply { moveTo(cx, cy - r); lineTo(cx + r, cy + r * 0.8f); lineTo(cx - r, cy + r * 0.8f); close() }
                c.drawPath(p, fill); c.drawPath(p, stroke)
            }
            Shape.CROSS -> {
                val w = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND }
                val k = r * 0.8f
                c.drawLine(cx - k, cy - k, cx + k, cy + k, w); c.drawLine(cx - k, cy + k, cx + k, cy - k, w)
            }
        }
        if (label.isNotEmpty()) {
            val x = cx + r + pad
            val y = cy - (text.descent() + text.ascent()) / 2
            // Dark label plate with a colored edge in the marker's color.
            val plate = Paint().apply { this.color = Color.argb(215, 7, 10, 7) }
            val edge = Paint().apply { this.color = color }
            val top = cy - text.textSize / 2 - pad / 2; val bottom = cy + text.textSize / 2 + pad / 2
            c.drawRect(x - pad / 2, top, w.toFloat() - 1, bottom, plate)
            c.drawRect(x - pad / 2, top, x - pad / 2 + 2 * d, bottom, edge)
            text.color = Color.WHITE
            c.drawText(label, x + pad / 2, y, text)
        }
        return bmp
    }
}
