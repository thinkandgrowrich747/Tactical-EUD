package eud.app.ui

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import kotlin.math.roundToInt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository
import eud.core.geo.Format
import eud.core.geo.Geo
import eud.core.geo.Mgrs
import eud.core.model.GeoPoint
import eud.core.sun.SunTimes
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Magnetic heading of the top of the phone, degrees. Smoothed. */
@Composable
private fun rememberHeading(): Float {
    val context = LocalContext.current
    var heading by remember { mutableFloatStateOf(0f) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val rot = FloatArray(9); val orient = FloatArray(3)
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                SensorManager.getOrientation(rot, orient)
                val deg = ((Math.toDegrees(orient[0].toDouble()) + 360) % 360).toFloat()
                // low-pass filter on the circle
                var diff = deg - heading
                if (diff > 180) diff -= 360
                if (diff < -180) diff += 360
                heading = (heading + diff * 0.15f + 360) % 360
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        if (sensor != null) sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(l) }
    }
    return heading
}

@Composable
fun ToolsScreen(repo: EudRepository) {
    var page by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        androidx.compose.material3.TabRow(selectedTabIndex = page, containerColor = MaterialTheme.colorScheme.background) {
            listOf("NAV / SUN", "BALLISTICS").forEachIndexed { i, t ->
                androidx.compose.material3.Tab(selected = page == i, onClick = { page = i }, text = { Text(t) })
            }
        }
        if (page == 0) CompassAndSun(repo) else BallisticsScreen(repo)
    }
}

@Composable
private fun CompassAndSun(repo: EudRepository) {
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val myLoc by repo.myLocation.collectAsStateWithLifecycle()
    val target by repo.navTarget.collectAsStateWithLifecycle()
    val me = myLoc?.let { GeoPoint(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude else null) }
    val magnetic = rememberHeading()
    val declination = me?.let { GeomagneticField(it.lat.toFloat(), it.lon.toFloat(), (it.altM ?: 0.0).toFloat(), System.currentTimeMillis()).declination } ?: 0f
    val trueHeading = (magnetic + declination + 360) % 360
    val targetBearing = if (me != null && target != null) Geo.bearingDeg(me, target!!.second).toFloat() else null
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        HudHeader("Compass")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            HudReadout("Heading (true)", "%03d°".format(trueHeading.roundToInt() % 360), color = primary, big = true)
            HudReadout("Declination", "%+.1f°".format(declination))
        }
        target?.let { (name, p) ->
            Text("TGT // ${name.uppercase()}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
            rangeBearing(me, p, settings)?.let { Text(it, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            TextButton(onClick = { repo.navTarget.value = null }) { Text("Clear target") }
        } ?: Text("Pick a teammate or waypoint (Team tab, or tap it on the map) to get a pointer here.", style = MaterialTheme.typography.bodySmall)

        Canvas(Modifier.fillMaxWidth(0.85f).aspectRatio(1f).padding(8.dp)) {
            val r = min(size.width, size.height) / 2 * 0.9f
            val c = Offset(size.width / 2, size.height / 2)
            drawCircle(primary.copy(alpha = 0.6f), r, c, style = Stroke(3f))
            drawCircle(primary.copy(alpha = 0.25f), r * 0.5f, c, style = Stroke(1.5f))
            // Rose rotates so North points to real north.
            rotate(-trueHeading, c) {
                for (i in 0 until 360 step 15) {
                    val a = Math.toRadians(i.toDouble())
                    val inner = if (i % 90 == 0) r * 0.78f else r * 0.88f
                    drawLine(if (i == 0) Color.Red else if (i % 90 == 0) onSurface else primary.copy(alpha = 0.6f),
                        Offset(c.x + inner * sin(a).toFloat(), c.y - inner * cos(a).toFloat()),
                        Offset(c.x + r * sin(a).toFloat(), c.y - r * cos(a).toFloat()), strokeWidth = if (i % 90 == 0) 6f else 2f)
                }
                val n = Path().apply { moveTo(c.x, c.y - r * 0.75f); lineTo(c.x - 14f, c.y - r * 0.55f); lineTo(c.x + 14f, c.y - r * 0.55f); close() }
                drawPath(n, Color.Red)
            }
            // Target pointer
            targetBearing?.let { b ->
                rotate(b - trueHeading, c) {
                    val p = Path().apply { moveTo(c.x, c.y - r * 0.65f); lineTo(c.x - 26f, c.y); lineTo(c.x + 26f, c.y); close() }
                    drawPath(p, primary)
                }
            }
            // Lubber line (phone's top)
            drawLine(primary, Offset(c.x, c.y - r - 12f), Offset(c.x, c.y - r + 22f), strokeWidth = 8f)
        }
        Text("Hold the phone flat, away from metal. Calibrate by moving it in a figure 8.", style = MaterialTheme.typography.bodySmall)

        HudHeader("My position")
        if (me == null) Text("Waiting for GPS…") else {
            Text("Lat/Lon: ${Format.latLon(me)}")
            Text("DMS: ${Format.dms(me)}")
            Text("MGRS: ${runCatching { Mgrs.toMgrs(me) }.getOrDefault("n/a")}")
            Text("Altitude: ${Format.altitude(me.altM, settings.units)}")
            myLoc?.takeIf { it.hasAccuracy() }?.let { Text("Accuracy: ±${Format.distance(it.accuracy.toDouble(), settings.units)}") }
        }

        HudHeader("Sun / legal light")
        if (me == null) Text("Needs a GPS fix.") else {
            for ((label, date) in listOf("Today" to LocalDate.now(), "Tomorrow" to LocalDate.now().plusDays(1))) {
                val d = SunTimes.forDate(date, me.lat, me.lon, settings.legalBeforeSunriseMin, settings.legalAfterSunsetMin)
                Text(label, fontWeight = FontWeight.Bold)
                Text("Legal light ${clock(d.legalLightStart)} to ${clock(d.legalLightEnd)}")
                Text("Sunrise ${clock(d.sunrise)} · Sunset ${clock(d.sunset)}")
                Text("First light ${clock(d.civilDawn)} · Last light ${clock(d.civilDusk)}", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
            }
            Text("Shooting hours use ${settings.legalBeforeSunriseMin} min before sunrise / ${settings.legalAfterSunsetMin} min after sunset (change in Setup). Always confirm your state's regulations.",
                style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(4.dp))
        Text("Times are approximate to about a minute.", style = MaterialTheme.typography.labelSmall)
    }
}
