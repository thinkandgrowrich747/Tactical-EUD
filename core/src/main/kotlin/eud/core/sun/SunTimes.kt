package eud.core.sun

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.*

data class SunDay(
    val civilDawn: Instant?,
    val sunrise: Instant?,
    val solarNoon: Instant,
    val sunset: Instant?,
    val civilDusk: Instant?,
    /** Legal shooting light window, using the offsets passed in (commonly 30 min before/after). */
    val legalLightStart: Instant?,
    val legalLightEnd: Instant?,
)

/**
 * NOAA solar position algorithm (accurate to about a minute between ±72° latitude).
 * Shooting hours vary by state and species: the offsets are user settings, and hunters
 * must still check their own state's regulations.
 */
object SunTimes {

    fun forDate(
        date: LocalDate,
        lat: Double,
        lon: Double,
        legalBeforeSunriseMin: Int = 30,
        legalAfterSunsetMin: Int = 30,
    ): SunDay {
        val noon = solarNoon(date, lon)
        val rise = event(date, lat, lon, -0.833, rising = true)
        val set = event(date, lat, lon, -0.833, rising = false)
        return SunDay(
            civilDawn = event(date, lat, lon, -6.0, rising = true),
            sunrise = rise,
            solarNoon = noon,
            sunset = set,
            civilDusk = event(date, lat, lon, -6.0, rising = false),
            legalLightStart = rise?.minusSeconds(legalBeforeSunriseMin * 60L),
            legalLightEnd = set?.plusSeconds(legalAfterSunsetMin * 60L),
        )
    }

    private fun julianCentury(jd: Double) = (jd - 2451545.0) / 36525.0

    private fun julianDay(date: LocalDate): Double =
        date.atStartOfDay(ZoneOffset.UTC).toEpochSecond() / 86400.0 + 2440587.5

    private data class Solar(val declRad: Double, val eqTimeMin: Double)

    private fun solar(t: Double): Solar {
        val l0 = (280.46646 + t * (36000.76983 + t * 0.0003032)).mod(360.0)
        val m = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val mr = Math.toRadians(m)
        val c = sin(mr) * (1.914602 - t * (0.004817 + 0.000014 * t)) + sin(2 * mr) * (0.019993 - 0.000101 * t) + sin(3 * mr) * 0.000289
        val trueLong = l0 + c
        val omega = 125.04 - 1934.136 * t
        val appLong = trueLong - 0.00569 - 0.00478 * sin(Math.toRadians(omega))
        val meanObliq = 23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60
        val obliq = meanObliq + 0.00256 * cos(Math.toRadians(omega))
        val decl = asin(sin(Math.toRadians(obliq)) * sin(Math.toRadians(appLong)))
        val y = tan(Math.toRadians(obliq / 2)).pow(2)
        val l0r = Math.toRadians(l0)
        val eq = 4 * Math.toDegrees(
            y * sin(2 * l0r) - 2 * e * sin(mr) + 4 * e * y * sin(mr) * cos(2 * l0r) -
                0.5 * y * y * sin(4 * l0r) - 1.25 * e * e * sin(2 * mr)
        )
        return Solar(decl, eq)
    }

    private fun minutesToInstant(date: LocalDate, minutesUtc: Double): Instant =
        date.atStartOfDay(ZoneOffset.UTC).toInstant().plusMillis((minutesUtc * 60_000).roundToLong())

    fun solarNoon(date: LocalDate, lon: Double): Instant {
        val jd = julianDay(date)
        // iterate once for better accuracy
        var noonMin = 720 - 4 * lon - solar(julianCentury(jd + 0.5 - lon / 360)).eqTimeMin
        noonMin = 720 - 4 * lon - solar(julianCentury(jd + noonMin / 1440)).eqTimeMin
        return minutesToInstant(date, noonMin)
    }

    /** Time the sun's center crosses [elevationDeg]; null during polar day/night. */
    private fun event(date: LocalDate, lat: Double, lon: Double, elevationDeg: Double, rising: Boolean): Instant? {
        val jd = julianDay(date)
        var minutes = 720.0 - 4 * lon
        repeat(3) {
            val s = solar(julianCentury(jd + minutes / 1440))
            val latR = Math.toRadians(lat)
            val cosH = (sin(Math.toRadians(elevationDeg)) - sin(latR) * sin(s.declRad)) / (cos(latR) * cos(s.declRad))
            if (cosH < -1 || cosH > 1) return null
            val ha = Math.toDegrees(acos(cosH))
            val delta = if (rising) -ha else ha
            minutes = 720 - 4 * (lon - delta) - s.eqTimeMin
        }
        return minutesToInstant(date, minutes)
    }
}
