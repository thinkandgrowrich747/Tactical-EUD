package eud.core.geo

import eud.core.model.GeoPoint
import kotlin.math.*

object Geo {
    const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance in meters (haversine). */
    fun distanceM(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /** Initial true bearing from a to b, 0..360 degrees. */
    fun bearingDeg(a: GeoPoint, b: GeoPoint): Double {
        val φ1 = Math.toRadians(a.lat); val φ2 = Math.toRadians(b.lat)
        val Δλ = Math.toRadians(b.lon - a.lon)
        val y = sin(Δλ) * cos(φ2)
        val x = cos(φ1) * sin(φ2) - sin(φ1) * cos(φ2) * cos(Δλ)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** Point at distance/bearing from start. */
    fun destination(start: GeoPoint, distanceM: Double, bearingDeg: Double): GeoPoint {
        val δ = distanceM / EARTH_RADIUS_M
        val θ = Math.toRadians(bearingDeg)
        val φ1 = Math.toRadians(start.lat); val λ1 = Math.toRadians(start.lon)
        val φ2 = asin(sin(φ1) * cos(δ) + cos(φ1) * sin(δ) * cos(θ))
        val λ2 = λ1 + atan2(sin(θ) * sin(δ) * cos(φ1), cos(δ) - sin(φ1) * sin(φ2))
        return GeoPoint(Math.toDegrees(φ2), (Math.toDegrees(λ2) + 540) % 360 - 180)
    }

    fun cardinal(bearingDeg: Double): String {
        val names = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        return names[((bearingDeg.mod(360.0) / 22.5) + 0.5).toInt() % 16]
    }
}

enum class Units { IMPERIAL, METRIC }

object Format {
    fun distance(m: Double, units: Units): String = when (units) {
        Units.IMPERIAL -> {
            val yd = m * 1.0936133
            if (yd < 1000) "${yd.roundToInt()} yd" else "%.2f mi".format(m / 1609.344)
        }
        Units.METRIC -> if (m < 1000) "${m.roundToInt()} m" else "%.2f km".format(m / 1000)
    }

    fun bearing(deg: Double): String = "%03d° %s".format(deg.roundToInt() % 360, Geo.cardinal(deg))

    fun latLon(p: GeoPoint): String = "%.5f, %.5f".format(p.lat, p.lon)

    fun dms(p: GeoPoint): String {
        fun part(v: Double, pos: Char, neg: Char): String {
            val a = abs(v)
            val d = a.toInt()
            val mFull = (a - d) * 60
            val m = mFull.toInt()
            val s = (mFull - m) * 60
            return "%d°%02d'%04.1f\"%c".format(d, m, s, if (v >= 0) pos else neg)
        }
        return part(p.lat, 'N', 'S') + " " + part(p.lon, 'E', 'W')
    }

    fun altitude(m: Double?, units: Units): String = when {
        m == null -> "--"
        units == Units.IMPERIAL -> "${(m * 3.28084).roundToInt()} ft"
        else -> "${m.roundToInt()} m"
    }
}
