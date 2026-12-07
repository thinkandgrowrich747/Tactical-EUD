package eud.core.geo

import eud.core.model.GeoPoint
import kotlin.math.*

data class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double)

/**
 * WGS84 lat/lon -> UTM -> MGRS (the grid used on USGS topo maps and by SAR teams).
 * Valid for latitudes 80°S..84°N (UPS polar zones not supported).
 */
object Mgrs {
    private const val A = 6378137.0
    private const val F = 1 / 298.257223563
    private const val K0 = 0.9996
    private val E2 = F * (2 - F)
    private val EP2 = E2 / (1 - E2)
    private const val BANDS = "CDEFGHJKLMNPQRSTUVWXX"
    private const val SET_COLS = "ABCDEFGH" + "JKLMNPQR" + "STUVWXYZ"
    private const val ROWS = "ABCDEFGHJKLMNPQRSTUV"

    fun toUtm(p: GeoPoint): Utm {
        require(p.lat in -80.0..84.0) { "MGRS/UTM not defined at latitude ${p.lat}" }
        val lon = (p.lon + 540) % 360 - 180
        var zone = ((lon + 180) / 6).toInt() + 1
        if (zone > 60) zone = 60
        // Norway / Svalbard exceptions
        if (p.lat >= 56 && p.lat < 64 && lon >= 3 && lon < 12) zone = 32
        if (p.lat >= 72) {
            if (lon >= 0 && lon < 9) zone = 31
            else if (lon >= 9 && lon < 21) zone = 33
            else if (lon >= 21 && lon < 33) zone = 35
            else if (lon >= 33 && lon < 42) zone = 37
        }
        val lon0 = Math.toRadians((zone - 1) * 6 - 180 + 3.0)
        val φ = Math.toRadians(p.lat)
        val λ = Math.toRadians(lon)
        val n = A / sqrt(1 - E2 * sin(φ).pow(2))
        val t = tan(φ).pow(2)
        val c = EP2 * cos(φ).pow(2)
        val a = cos(φ) * (λ - lon0)
        val m = A * ((1 - E2 / 4 - 3 * E2 * E2 / 64 - 5 * E2.pow(3) / 256) * φ -
            (3 * E2 / 8 + 3 * E2 * E2 / 32 + 45 * E2.pow(3) / 1024) * sin(2 * φ) +
            (15 * E2 * E2 / 256 + 45 * E2.pow(3) / 1024) * sin(4 * φ) -
            (35 * E2.pow(3) / 3072) * sin(6 * φ))
        val easting = K0 * n * (a + (1 - t + c) * a.pow(3) / 6 + (5 - 18 * t + t * t + 72 * c - 58 * EP2) * a.pow(5) / 120) + 500000.0
        var northing = K0 * (m + n * tan(φ) * (a * a / 2 + (5 - t + 9 * c + 4 * c * c) * a.pow(4) / 24 +
            (61 - 58 * t + t * t + 600 * c - 330 * EP2) * a.pow(6) / 720))
        if (p.lat < 0) northing += 10_000_000.0
        val band = BANDS[min(((p.lat + 80) / 8).toInt(), 20)]
        return Utm(zone, band, easting, northing)
    }

    /** MGRS string, e.g. "18S UJ 23487 06483". precision = digits per axis (5 = 1 m, 4 = 10 m). */
    fun toMgrs(p: GeoPoint, precision: Int = 5): String {
        val u = toUtm(p)
        val set = (u.zone - 1) % 6 // 6 lettering sets
        val col100k = floor(u.easting / 100000).toInt()
        val colLetter = SET_COLS[((set % 3) * 8 + col100k - 1)]
        val row100k = floor(u.northing / 100000).toInt() % 20
        val rowOffset = if (set % 2 == 1) 5 else 0
        val rowLetter = ROWS[(row100k + rowOffset) % 20]
        val div = 10.0.pow(5 - precision)
        val e = floor((u.easting % 100000) / div).toInt()
        val nn = floor((u.northing % 100000) / div).toInt()
        val fmt = "%0${precision}d"
        return "${u.zone}${u.band} $colLetter$rowLetter ${fmt.format(e)} ${fmt.format(nn)}"
    }
}
