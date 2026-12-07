package eud.app.ui

import eud.app.data.CoordFormat
import eud.app.data.EudSettings
import eud.core.geo.Format
import eud.core.geo.Geo
import eud.core.geo.Mgrs
import eud.core.model.GeoPoint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun formatPoint(p: GeoPoint, s: EudSettings): String = when (s.coordFormat) {
    CoordFormat.LATLON -> Format.latLon(p)
    CoordFormat.DMS -> Format.dms(p)
    CoordFormat.MGRS -> runCatching { Mgrs.toMgrs(p) }.getOrElse { Format.latLon(p) }
}

fun rangeBearing(from: GeoPoint?, to: GeoPoint?, s: EudSettings): String? {
    if (from == null || to == null) return null
    return Format.distance(Geo.distanceM(from, to), s.units) + " · " + Format.bearing(Geo.bearingDeg(from, to))
}

fun timeAgo(ms: Long?, now: Long = System.currentTimeMillis()): String {
    if (ms == null || ms <= 0) return "never"
    val s = (now - ms) / 1000
    return when {
        s < 0 -> "just now"
        s < 60 -> "${s}s ago"
        s < 3600 -> "${s / 60}m ago"
        s < 86400 -> "${s / 3600}h ${(s % 3600) / 60}m ago"
        else -> "${s / 86400}d ago"
    }
}

private val hm = DateTimeFormatter.ofPattern("h:mm a")
fun clock(i: Instant?): String = i?.atZone(ZoneId.systemDefault())?.format(hm) ?: "--"
fun clockMs(ms: Long): String = clock(Instant.ofEpochMilli(ms))
