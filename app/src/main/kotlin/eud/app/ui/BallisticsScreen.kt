package eud.app.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository
import eud.core.ballistics.Ballistics
import eud.core.ballistics.Conditions
import eud.core.ballistics.DragModel
import eud.core.ballistics.RifleProfile
import eud.core.geo.Geo
import eud.core.geo.Units
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** Calculator inputs live for the whole app session, so switching tabs (e.g. to pick a target) keeps them. */
private object Inputs {
    val range = mutableStateOf("300")
    val angle = mutableStateOf("0")
    val wind = mutableStateOf("5")
    val windClock = mutableStateOf(3f)
    val temp = mutableStateOf("59")
    val humid = mutableStateOf("50")
}

/** Live station pressure from the phone's barometer (hPa), or null if it has none. */
@Composable
private fun rememberBarometerHpa(): Float? {
    val context = LocalContext.current
    var hpa by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { hpa = e.values[0] }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        if (s != null) sm.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { sm.unregisterListener(l) }
    }
    return hpa
}

private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
private fun num(s: String) = s.replace(',', '.').toDoubleOrNull()

@Composable
fun BallisticsScreen(repo: EudRepository) {
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val myLoc by repo.myLocation.collectAsStateWithLifecycle()
    val target by repo.navTarget.collectAsStateWithLifecycle()
    val mine by repo.rifles.mine.collectAsStateWithLifecycle()
    val selectedId by repo.rifles.selectedId.collectAsStateWithLifecycle()
    val rifle = (mine + RifleProfile.EXAMPLES).firstOrNull { it.id == selectedId } ?: RifleProfile.EXAMPLES.first()
    val metric = settings.units == Units.METRIC
    val baro = rememberBarometerHpa()

    var rangeText by Inputs.range
    var angleText by Inputs.angle
    var windText by Inputs.wind
    var windClock by Inputs.windClock
    var tempText by Inputs.temp
    var humidText by Inputs.humid
    var editing by remember { mutableStateOf<RifleProfile?>(null) }
    var picking by remember { mutableStateOf(false) }

    // Pressure: barometer > GPS altitude > standard
    val altFt = myLoc?.takeIf { it.hasAltitude() }?.altitude?.times(3.28084)
    val pressureInHg = baro?.let { Conditions.hPaToInHg(it.toDouble()) } ?: altFt?.let { Conditions.pressureAtAltitudeInHg(it) } ?: 29.92
    val pressureSource = when { baro != null -> "phone barometer"; altFt != null -> "GPS altitude"; else -> "standard sea level" }

    val rangeYd = num(rangeText)?.let { if (metric) it * 1.09361 else it }
    val cond = Conditions(
        temperatureF = num(tempText)?.let { if (metric) it * 9 / 5 + 32 else it } ?: 59.0,
        stationPressureInHg = pressureInHg,
        humidityPct = num(humidText) ?: 50.0,
        windMph = num(windText)?.let { if (metric) it * 2.23694 else it } ?: 0.0,
        windClock = windClock.toDouble(),
        shotAngleDeg = num(angleText) ?: 0.0,
    )
    val solution = remember(rifle, cond, rangeYd) {
        rangeYd?.takeIf { it in 1.0..3000.0 }?.let { runCatching { Ballistics.solve(rifle, cond, listOf(it)).firstOrNull() }.getOrNull() }
    }
    val card = remember(rifle, cond, metric) {
        val step = if (metric) 100 * 1.09361 else 100.0
        runCatching { Ballistics.solve(rifle, cond, (1..10).map { it * step }) }.getOrDefault(emptyList())
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        // ---- Rifle ----
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rifle / load", style = MaterialTheme.typography.labelMedium)
                Text(rifle.name, fontWeight = FontWeight.Bold)
                Text("${rifle.bulletWeightGr.roundToInt()} gr · ${rifle.dragModel} ${rifle.bc} · ${rifle.muzzleVelocityFps.roundToInt()} fps · zero ${rifle.zeroRangeYd.roundToInt()} yd",
                    style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { picking = true }) { Text("Change") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { editing = rifle.copy(id = "my-" + UUID.randomUUID().toString().take(6), name = rifle.name + " (mine)") }) { Text("New from this") }
            if (rifle in mine) OutlinedButton(onClick = { editing = rifle }) { Text("Edit") }
        }

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        // ---- Shot ----
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(rangeText, { rangeText = it }, Modifier.weight(1f), label = { Text(if (metric) "Range (m)" else "Range (yd)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(angleText, { angleText = it }, Modifier.weight(1f), label = { Text("Angle (° up +)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        val me = repo.myPoint()
        val t = target
        if (t != null && me != null) {
            TextButton(onClick = {
                val horiz = Geo.distanceM(me, t.second)
                val ang = if (me.altM != null && t.second.altM != null) Ballistics.shotAngleDeg(t.second.altM!! - me.altM!!, horiz) else 0.0
                val slant = horiz / kotlin.math.cos(Math.toRadians(ang))
                rangeText = if (metric) slant.roundToInt().toString() else (slant * 1.09361).roundToInt().toString()
                angleText = f1(ang)
            }) { Text("Use distance to ${t.first}") }
        } else Text("Tip: pick a waypoint or teammate as your target (Map or Team tab) to fill in the range.", style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(windText, { windText = it }, Modifier.width(120.dp), label = { Text(if (metric) "Wind (m/s)" else "Wind (mph)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Column(Modifier.weight(1f)) {
                Text("From ${windClock.roundToInt().let { if (it == 0) 12 else it }} o'clock " + windHint(windClock), style = MaterialTheme.typography.bodySmall)
                Slider(windClock, { windClock = it }, valueRange = 0f..12f, steps = 11)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(tempText, { tempText = it }, Modifier.weight(1f), label = { Text(if (metric) "Temp (°C)" else "Temp (°F)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(humidText, { humidText = it }, Modifier.weight(1f), label = { Text("Humidity %") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        Text("Air pressure ${f1(pressureInHg)} inHg from $pressureSource", style = MaterialTheme.typography.bodySmall)

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        // ---- Answer ----
        if (solution == null) Text("Enter a range to get a solution.")
        else {
            val s = solution
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)) {
                Text("ELEVATION", style = MaterialTheme.typography.labelMedium)
                Text("${if (s.elevationMoa >= 0) "UP" else "DOWN"} ${f1(abs(s.elevationMoa))} MOA  ·  ${f1(abs(s.elevationMil))} MIL",
                    fontSize = 24.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("Bullet ${if (metric) "${f1(abs(s.dropIn) * 2.54)} cm" else "${f1(abs(s.dropIn))} in"} ${if (s.dropIn < 0) "below" else "above"} the crosshair")
                Spacer(Modifier.height(8.dp))
                Text("WIND", style = MaterialTheme.typography.labelMedium)
                Text(if (abs(s.windageMoa) < 0.05) "No wind hold" else
                    "${if (s.windageMoa > 0) "RIGHT" else "LEFT"} ${f1(abs(s.windageMoa))} MOA  ·  ${f1(abs(s.windageMil))} MIL",
                    fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
                Text("Drift ${if (metric) "${f1(abs(s.driftIn) * 2.54)} cm" else "${f1(abs(s.driftIn))} in"}")
                Spacer(Modifier.height(8.dp))
                Text(if (metric) "Velocity ${(s.velocityFps * 0.3048).roundToInt()} m/s · Energy ${(s.energyFtLb * 1.35582).roundToInt()} J · Time ${String.format(Locale.US, "%.2f", s.timeS)} s"
                    else "Velocity ${s.velocityFps.roundToInt()} fps · Energy ${s.energyFtLb.roundToInt()} ft-lb · Time ${String.format(Locale.US, "%.2f", s.timeS)} s")
                if (s.subsonic) Text("Bullet is subsonic here: accuracy drops off.", color = MaterialTheme.colorScheme.error)
            }
        }

        // ---- Range card ----
        Text("Range card (current conditions)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            val hdr = if (metric) listOf("m", "MOA", "MIL", "Wind MIL", "m/s", "J") else listOf("yd", "MOA", "MIL", "Wind MOA", "fps", "ft-lb")
            CardRow(hdr, bold = true)
            for (s in card) {
                val r = if (metric) (s.rangeYd / 1.09361).roundToInt() else s.rangeYd.roundToInt()
                CardRow(listOf("$r", f1(s.elevationMoa), f1(s.elevationMil), f1(if (metric) s.windageMil else s.windageMoa),
                    "${(if (metric) s.velocityFps * 0.3048 else s.velocityFps).roundToInt()}",
                    "${(if (metric) s.energyFtLb * 1.35582 else s.energyFtLb).roundToInt()}"), dim = s.subsonic)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("These are calculated starting points. Confirm your zero and muzzle velocity at the range and adjust the profile (\"true it\") before relying on it for long shots.",
            style = MaterialTheme.typography.bodySmall)
        Ballistics.stability(rifle, cond)?.let { Text("Stability (Sg) ${String.format(Locale.US, "%.2f", it)}" + if (it < 1.4) " (marginal: may not be accurate)" else "", style = MaterialTheme.typography.labelSmall) }
        Spacer(Modifier.height(30.dp))
    }

    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text("Choose rifle / load") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (mine.isNotEmpty()) Text("Mine", style = MaterialTheme.typography.labelMedium)
                mine.forEach { p -> TextButton(onClick = { repo.rifles.select(p.id); picking = false }) { Text(p.name) } }
                Text("Examples", style = MaterialTheme.typography.labelMedium)
                RifleProfile.EXAMPLES.forEach { p -> TextButton(onClick = { repo.rifles.select(p.id); picking = false }) { Text(p.name) } }
            }
        },
        confirmButton = { TextButton(onClick = { picking = false }) { Text("Close") } },
    )

    editing?.let { p -> RifleEditor(p, onSave = { repo.rifles.save(it); editing = null }, onDelete = if (p in mine) ({ repo.rifles.delete(p.id); editing = null }) else null,
        onCancel = { editing = null }) }
}

private fun windHint(clock: Float): String = when (clock.roundToInt() % 12) {
    0 -> "(headwind)"; 6 -> "(tailwind)"; 3 -> "(full value, from right)"; 9 -> "(full value, from left)"
    1, 2, 4, 5 -> "(from right)"; else -> "(from left)"
}

@Composable
private fun CardRow(cells: List<String>, bold: Boolean = false, dim: Boolean = false) {
    Row {
        cells.forEachIndexed { i, c ->
            Text(c, Modifier.width(if (i == 0) 52.dp else 70.dp), fontFamily = FontFamily.Monospace,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                color = if (dim) Color.Gray else MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
        }
    }
}

@Composable
private fun RifleEditor(p: RifleProfile, onSave: (RifleProfile) -> Unit, onDelete: (() -> Unit)?, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var gr by remember { mutableStateOf(p.bulletWeightGr.toString()) }
    var bc by remember { mutableStateOf(p.bc.toString()) }
    var model by remember { mutableStateOf(p.dragModel) }
    var mv by remember { mutableStateOf(p.muzzleVelocityFps.roundToInt().toString()) }
    var zero by remember { mutableStateOf(p.zeroRangeYd.roundToInt().toString()) }
    var sh by remember { mutableStateOf(p.sightHeightIn.toString()) }
    var twist by remember { mutableStateOf(p.twistIn?.toString() ?: "") }
    var dia by remember { mutableStateOf(p.bulletDiameterIn?.toString() ?: "") }
    var len by remember { mutableStateOf(p.bulletLengthIn?.toString() ?: "") }
    val valid = name.isNotBlank() && num(gr) != null && num(bc)?.let { it > 0 } == true && num(mv) != null && num(zero) != null && num(sh) != null

    @Composable
    fun field(label: String, v: String, set: (String) -> Unit, numeric: Boolean = true) =
        OutlinedTextField(v, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
            keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default)

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Rifle / load") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                field("Name", name, { name = it }, numeric = false)
                field("Bullet weight (grains)", gr, { gr = it })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Drag model ")
                    DragModel.entries.forEach { m -> FilterChip(model == m, { model = m }, { Text(m.name) }, Modifier.padding(end = 6.dp)) }
                }
                field("Ballistic coefficient (from the box or maker)", bc, { bc = it })
                field("Muzzle velocity (fps, ideally chronographed)", mv, { mv = it })
                field("Zero range (yd)", zero, { zero = it })
                field("Scope height above bore (in)", sh, { sh = it })
                Text("Optional, for spin drift:", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                field("Barrel twist (in per turn, e.g. 10)", twist, { twist = it })
                field("Bullet diameter (in, e.g. 0.308)", dia, { dia = it })
                field("Bullet length (in)", len, { len = it })
                Text("Use G7 if the maker lists it (long-range boat-tails); otherwise G1.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete") }
                TextButton(enabled = valid, onClick = {
                    onSave(p.copy(name = name.trim(), bulletWeightGr = num(gr)!!, bc = num(bc)!!, dragModel = model,
                        muzzleVelocityFps = num(mv)!!, zeroRangeYd = num(zero)!!, sightHeightIn = num(sh)!!,
                        twistIn = num(twist), bulletDiameterIn = num(dia), bulletLengthIn = num(len)))
                }) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
