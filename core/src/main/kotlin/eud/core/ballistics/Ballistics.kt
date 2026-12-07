package eud.core.ballistics

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class DragModel { G1, G7 }

/** A rifle + load. Imperial units, as printed on ammo boxes and in reloading manuals. */
data class RifleProfile(
    val id: String,
    val name: String,
    val bulletWeightGr: Double,
    val bc: Double,
    val dragModel: DragModel,
    val muzzleVelocityFps: Double,
    val zeroRangeYd: Double = 100.0,
    /** Center of scope above center of bore, inches. */
    val sightHeightIn: Double = 1.5,
    /** Optional, for spin drift: barrel twist (inches per turn, right-hand), bullet diameter and length (inches). */
    val twistIn: Double? = null,
    val bulletDiameterIn: Double? = null,
    val bulletLengthIn: Double? = null,
) {
    companion object {
        /** Example loads so the calculator works out of the box. Check against your own rifle! */
        val EXAMPLES = listOf(
            RifleProfile("ex-308", ".308 Win 175 gr SMK", 175.0, 0.243, DragModel.G7, 2600.0, 100.0, 1.5, 10.0, 0.308, 1.24),
            RifleProfile("ex-65cm", "6.5 Creedmoor 143 gr ELD-X", 143.0, 0.315, DragModel.G7, 2700.0, 100.0, 1.5, 8.0, 0.264, 1.40),
            RifleProfile("ex-3006", ".30-06 180 gr soft point", 180.0, 0.383, DragModel.G1, 2700.0, 100.0, 1.5),
            RifleProfile("ex-223", ".223 Rem 55 gr FMJ", 55.0, 0.243, DragModel.G1, 3240.0, 100.0, 2.5),
            RifleProfile("ex-300wm", ".300 Win Mag 190 gr", 190.0, 0.284, DragModel.G7, 2900.0, 100.0, 1.5, 10.0, 0.308, 1.37),
        )
    }
}

/** Air and shot conditions. */
data class Conditions(
    val temperatureF: Double = 59.0,
    /** Station (absolute, not sea-level-corrected) pressure. Phones with a barometer give this directly. */
    val stationPressureInHg: Double = 29.92,
    val humidityPct: Double = 50.0,
    val windMph: Double = 0.0,
    /** Clock direction the wind comes FROM: 12 = headwind, 3 = from the right (full value), 6 = tailwind, 9 = from the left. */
    val windClock: Double = 3.0,
    /** Uphill positive, downhill negative, degrees. */
    val shotAngleDeg: Double = 0.0,
) {
    companion object {
        fun hPaToInHg(hpa: Double) = hpa * 0.0295299830714
        /** Standard-atmosphere station pressure at an altitude, when there's no barometer. */
        fun pressureAtAltitudeInHg(altFt: Double) = 29.92 * (1 - 6.8756e-6 * altFt).pow(5.2559)
    }
}

data class Solution(
    val rangeYd: Double,
    /** Bullet position relative to the line of sight, inches (negative = below). */
    val dropIn: Double,
    /** Holdover / come-up to dial: positive = aim/dial UP. */
    val elevationMoa: Double,
    val elevationMil: Double,
    /** Horizontal offset, inches (positive = right of aim). */
    val driftIn: Double,
    /** Windage correction: positive = hold/dial RIGHT. */
    val windageMoa: Double,
    val windageMil: Double,
    val velocityFps: Double,
    val energyFtLb: Double,
    val timeS: Double,
    val mach: Double,
) {
    val subsonic get() = mach < 1.0
}

/**
 * Point-mass trajectory solver (the same model as JBM, Hornady 4DOF-lite tools, Strelok "basic").
 * Integrates gravity + drag from the standard G1/G7 tables, scaled by the bullet's BC and the
 * actual air density, with wind and shot angle. Adds Litz's spin-drift estimate when twist and
 * bullet size are known. Results are a starting point: always confirm at the range.
 */
object Ballistics {
    private const val G = 32.174 // ft/s²
    private const val DT = 0.0005 // s
    private const val DRAG_K = 2.08551e-4 // (π/8)·ρstd/144, imperial

    data class Air(val densityRatio: Double, val speedOfSoundFps: Double)

    fun air(c: Conditions): Air {
        val tR = c.temperatureF + 459.67
        val tC = (c.temperatureF - 32) * 5 / 9
        // Water vapour lowers density (Buck equation for saturation pressure).
        val pSatHpa = 6.1121 * exp((18.678 - tC / 234.5) * (tC / (257.14 + tC)))
        val pv = c.humidityPct / 100 * pSatHpa * 0.0295299830714 // inHg
        val pd = c.stationPressureInHg - pv
        // ρ/ρstd with ρstd at 59 °F, 29.92 inHg, dry
        val ratio = (pd + 0.622 * pv) / 29.92 * (518.67 / tR)
        val speed = 49.0223 * sqrt(tR)
        return Air(ratio, speed)
    }

    private data class State(var x: Double, var y: Double, var z: Double, var vx: Double, var vy: Double, var vz: Double, var t: Double)

    /**
     * Flies the bullet launched at [boreAngle] (radians above horizontal) and samples it at each
     * slant range in [rangesFt] along a line of sight tilted by [losAngle].
     * Coordinates: x downrange (horizontal), y up, z right. Bore starts sightHeight below the scope.
     */
    private fun fly(p: RifleProfile, c: Conditions, air: Air, boreAngle: Double, losAngle: Double, rangesFt: List<Double>): List<DoubleArray> {
        val sh = p.sightHeightIn / 12
        // Scope at origin; bore is sightHeight below it, perpendicular to the line of sight.
        val s = State(sh * sin(losAngle), -sh * cos(losAngle), 0.0,
            p.muzzleVelocityFps * cos(boreAngle), p.muzzleVelocityFps * sin(boreAngle), 0.0, 0.0)
        val windFps = c.windMph * 1.46667
        val windAngle = c.windClock / 12 * 2 * PI
        val wx = -windFps * cos(windAngle) // from 12 o'clock -> blows toward shooter
        val wz = -windFps * sin(windAngle) // from 3 o'clock -> blows to the left
        val out = ArrayList<DoubleArray>()
        var idx = 0
        val ux = cos(losAngle); val uy = sin(losAngle)
        while (idx < rangesFt.size && s.t < 15.0) {
            val rx = s.vx - wx; val ry = s.vy; val rz = s.vz - wz
            val v = sqrt(rx * rx + ry * ry + rz * rz)
            val mach = v / air.speedOfSoundFps
            val k = air.densityRatio * DragTables.cd(p.dragModel, mach) * DRAG_K / p.bc * v
            s.vx -= k * rx * DT
            s.vy -= (k * ry + G) * DT
            s.vz -= k * rz * DT
            s.x += s.vx * DT; s.y += s.vy * DT; s.z += s.vz * DT; s.t += DT
            // Distance along the line of sight
            val along = s.x * ux + s.y * uy
            while (idx < rangesFt.size && along >= rangesFt[idx]) {
                val perp = -s.x * uy + s.y * ux // + above line of sight
                val speed = sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz)
                out += doubleArrayOf(rangesFt[idx], perp, s.z, speed, s.t, speed / air.speedOfSoundFps)
                idx++
            }
            if (speed2(s) < 100.0) break
        }
        return out
    }

    private fun speed2(s: State) = sqrt(s.vx * s.vx + s.vy * s.vy)

    /** Bore angle (relative to line of sight) that puts the bullet on the line of sight at the zero range, in standard conditions. */
    fun zeroAngle(p: RifleProfile, zeroConditions: Conditions = Conditions()): Double {
        val air = air(zeroConditions.copy(windMph = 0.0, shotAngleDeg = 0.0))
        val zeroFt = p.zeroRangeYd * 3
        var angle = atan(p.sightHeightIn / 12 / zeroFt)
        repeat(30) {
            val r = fly(p, zeroConditions, air, angle, 0.0, listOf(zeroFt)).firstOrNull() ?: return angle
            val errFt = r[1]
            if (kotlin.math.abs(errFt) < 1e-5) return angle
            angle -= errFt / zeroFt
        }
        return angle
    }

    fun solve(p: RifleProfile, c: Conditions, rangesYd: List<Double>): List<Solution> {
        if (rangesYd.isEmpty()) return emptyList()
        val zero = zeroAngle(p)
        val los = Math.toRadians(c.shotAngleDeg)
        val air = air(c)
        val sorted = rangesYd.sorted()
        val raw = fly(p, c, air, zero + los, los, sorted.map { it * 3 })
        val sg = stability(p, c)
        return raw.map { r ->
            val rangeYd = r[0] / 3
            val dropIn = r[1] * 12
            var driftIn = r[2] * 12
            if (sg != null) driftIn += 1.25 * (sg + 1.2) * r[4].pow(1.83) // Litz spin drift, right-hand twist
            val moaPerIn = if (rangeYd > 0) 1 / (rangeYd * 1.047 / 100) else 0.0
            val milPerIn = if (rangeYd > 0) 1 / (rangeYd * 3.6 / 100) else 0.0
            val v = r[3]
            Solution(
                rangeYd = rangeYd, dropIn = dropIn,
                elevationMoa = -dropIn * moaPerIn, elevationMil = -dropIn * milPerIn,
                driftIn = driftIn, windageMoa = -driftIn * moaPerIn, windageMil = -driftIn * milPerIn,
                velocityFps = v, energyFtLb = p.bulletWeightGr * v * v / 450_436.0, timeS = r[4], mach = r[5],
            )
        }
    }

    /** Miller twist rule gyroscopic stability, corrected for velocity and air; null if not enough data. */
    fun stability(p: RifleProfile, c: Conditions): Double? {
        val twist = p.twistIn ?: return null
        val d = p.bulletDiameterIn ?: return null
        val len = p.bulletLengthIn ?: return null
        val t = twist / d; val l = len / d
        val sg = 30 * p.bulletWeightGr / (t * t * d.pow(3) * l * (1 + l * l))
        val vCorr = (p.muzzleVelocityFps / 2800).pow(1.0 / 3)
        val atmos = ((c.temperatureF + 460) / 519) * (29.92 / c.stationPressureInHg)
        return sg * vCorr * atmos
    }

    /** Uphill/downhill angle from the height difference and horizontal distance. */
    fun shotAngleDeg(heightDiffM: Double, horizontalM: Double): Double = Math.toDegrees(atan2(heightDiffM, horizontalM))
}
