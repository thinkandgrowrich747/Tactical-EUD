package eud.core.io

import eud.core.model.GeoPoint
import eud.core.model.Track
import eud.core.model.Waypoint
import eud.core.model.WaypointType
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.time.Instant
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

data class ImportResult(val waypoints: List<Waypoint>, val tracks: List<Track>)

/** Import GPX (Garmin, onX, Gaia, CalTopo exports) and KML (Google Earth, property lines). */
object GpxKml {

    fun import(input: InputStream, createdBy: String, nowMs: Long = System.currentTimeMillis()): ImportResult {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // Harden the parser: no DTDs / external entities.
            // (Android's parser does not support this feature and never resolves external entities anyway.)
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            isExpandEntityReferences = false
        }
        val doc = f.newDocumentBuilder().parse(input)
        val root = doc.documentElement
        return when (root.localName ?: root.nodeName) {
            "gpx" -> parseGpx(root, createdBy, nowMs)
            "kml" -> parseKml(root, createdBy, nowMs)
            else -> throw IllegalArgumentException("Not a GPX or KML file")
        }
    }

    private fun Element.children(name: String): List<Element> {
        val out = ArrayList<Element>()
        val nl = getElementsByTagNameNS("*", name)
        for (i in 0 until nl.length) out += nl.item(i) as Element
        return out
    }

    private fun Element.directChildText(name: String): String? {
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element && (n.localName ?: n.nodeName) == name) return n.textContent.trim()
            n = n.nextSibling
        }
        return null
    }

    private fun parseGpx(root: Element, by: String, now: Long): ImportResult {
        val wpts = root.children("wpt").mapNotNull { e ->
            val lat = e.getAttribute("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lon = e.getAttribute("lon").toDoubleOrNull() ?: return@mapNotNull null
            val name = e.directChildText("name") ?: "Waypoint"
            val time = e.directChildText("time")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            Waypoint(
                id = UUID.randomUUID().toString().take(8),
                name = name,
                type = guessType(name + " " + (e.directChildText("sym") ?: "")),
                point = GeoPoint(lat, lon, e.directChildText("ele")?.toDoubleOrNull()),
                createdBy = by,
                timeMs = time ?: now,
                note = e.directChildText("desc") ?: e.directChildText("cmt") ?: "",
            )
        }
        val tracks = root.children("trk").map { trk ->
            val pts = trk.children("trkpt").mapNotNull { it.gpxPoint() }
            Track(trk.directChildText("name") ?: "Track", pts)
        } + root.children("rte").map { rte ->
            Track(rte.directChildText("name") ?: "Route", rte.children("rtept").mapNotNull { it.gpxPoint() })
        }
        return ImportResult(wpts, tracks.filter { it.points.size >= 2 })
    }

    private fun Element.gpxPoint(): GeoPoint? {
        val lat = getAttribute("lat").toDoubleOrNull() ?: return null
        val lon = getAttribute("lon").toDoubleOrNull() ?: return null
        return GeoPoint(lat, lon, directChildText("ele")?.toDoubleOrNull())
    }

    private fun parseKml(root: Element, by: String, now: Long): ImportResult {
        val wpts = ArrayList<Waypoint>()
        val tracks = ArrayList<Track>()
        for (pm in root.children("Placemark")) {
            val name = pm.directChildText("name") ?: "Placemark"
            for (pt in pm.children("Point")) {
                val c = pt.children("coordinates").firstOrNull()?.textContent?.let(::kmlCoords)?.firstOrNull() ?: continue
                wpts += Waypoint(UUID.randomUUID().toString().take(8), name, guessType(name), c, by, now,
                    pm.directChildText("description") ?: "")
            }
            for (ls in pm.children("LineString") + pm.children("LinearRing")) {
                val c = ls.children("coordinates").firstOrNull()?.textContent?.let(::kmlCoords) ?: continue
                if (c.size >= 2) tracks += Track(name, c)
            }
        }
        return ImportResult(wpts, tracks)
    }

    /** KML coordinates are "lon,lat[,alt]" tuples separated by whitespace. */
    fun kmlCoords(text: String): List<GeoPoint> = text.trim().split(Regex("\\s+")).mapNotNull { t ->
        val p = t.split(',')
        if (p.size < 2) return@mapNotNull null
        val lon = p[0].toDoubleOrNull() ?: return@mapNotNull null
        val lat = p[1].toDoubleOrNull() ?: return@mapNotNull null
        GeoPoint(lat, lon, p.getOrNull(2)?.toDoubleOrNull())
    }

    fun guessType(text: String): WaypointType {
        val t = text.lowercase()
        return when {
            listOf("camp", "tent").any { it in t } -> WaypointType.CAMP
            listOf("truck", "car", "vehicle", "parking", "atv").any { it in t } -> WaypointType.VEHICLE
            listOf("water", "spring", "creek", "stream").any { it in t } -> WaypointType.WATER
            listOf("stand", "blind", "tree stand").any { it in t } -> WaypointType.STAND
            listOf("blood").any { it in t } -> WaypointType.BLOOD_TRAIL
            listOf("deer", "elk", "buck", "doe", "hog", "turkey", "bear", "game", "rub", "scrape").any { it in t } -> WaypointType.GAME
            listOf("danger", "hazard", "cliff").any { it in t } -> WaypointType.HAZARD
            listOf("rally").any { it in t } -> WaypointType.RALLY
            listOf("cache", "supply", "supplies").any { it in t } -> WaypointType.CACHE
            listOf("trailhead").any { it in t } -> WaypointType.TRAILHEAD
            else -> WaypointType.GENERIC
        }
    }

    fun exportGpx(waypoints: List<Waypoint>, tracks: List<Track> = emptyList()): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<gpx version="1.1" creator="Tactical EUD" xmlns="http://www.topografix.com/GPX/1/1">""")
        for (w in waypoints) {
            append("""  <wpt lat="${w.point.lat}" lon="${w.point.lon}">""")
            w.point.altM?.let { append("<ele>$it</ele>") }
            append("<time>${Instant.ofEpochMilli(w.timeMs)}</time>")
            append("<name>${esc(w.name)}</name>")
            if (w.note.isNotEmpty()) append("<desc>${esc(w.note)}</desc>")
            append("<type>${esc(w.type.label)}</type>")
            appendLine("</wpt>")
        }
        for (t in tracks) {
            appendLine("  <trk><name>${esc(t.name)}</name><trkseg>")
            for (p in t.points) appendLine("""    <trkpt lat="${p.lat}" lon="${p.lon}"/>""")
            appendLine("  </trkseg></trk>")
        }
        appendLine("</gpx>")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
