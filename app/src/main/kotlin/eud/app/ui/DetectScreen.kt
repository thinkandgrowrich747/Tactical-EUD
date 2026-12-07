package eud.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository
import eud.app.data.EudSettings
import eud.core.detect.ActivityEvent
import eud.core.detect.Drone
import eud.core.detect.EmitterKind
import eud.core.geo.Format
import eud.core.model.GeoPoint

private val DroneOrange = Color(0xFFFF6D00)

fun droneDetail(d: Drone, me: GeoPoint?, s: EudSettings): String = listOfNotNull(
    rangeBearing(me, d.point, s)?.let { "Drone: $it from you" },
    d.heightM?.let { "Height ${Format.altitude(it, s.units)} above takeoff" },
    d.speedMps?.let { "Speed ${Format.distance(it * 3600, s.units)}/h" + (d.directionDeg?.let { dir -> " heading ${Format.bearing(dir)}" } ?: "") },
    d.operator?.let { op -> "Pilot: " + (rangeBearing(me, op, s)?.let { "$it from you" } ?: formatPoint(op, s)) },
    d.operatorId.takeIf { it.isNotBlank() }?.let { "Operator ID $it" },
    d.description.takeIf { it.isNotBlank() },
    d.reportedBy?.let { "Reported by $it over the radio" } ?: d.rssi?.let { "Signal $it dBm" },
    "Last update ${timeAgo(d.lastSeenMs)}",
).joinToString("\n")

fun aircraftDetail(a: eud.core.detect.Aircraft, me: GeoPoint?, s: EudSettings): String {
    val t = a.traffic
    return listOfNotNull(
        rangeBearing(me, t.point, s)?.let { "$it from you" },
        t.altitudeFt?.let { "Altitude $it ft" + (a.aboveMeFt?.let { ab -> " ($ab ft above you)" } ?: "") },
        t.speedKt?.let { "Speed $it knots, heading ${Format.bearing(t.trackDeg)}" },
        t.verticalFpm?.takeIf { it != 0 }?.let { if (it > 0) "Climbing $it ft/min" else "Descending ${-it} ft/min" },
        "ICAO ${t.icaoHex}" + if (t.emergency != 0) " · EMERGENCY code ${t.emergency}" else "",
        "Last update ${timeAgo(a.lastSeenMs)}",
    ).joinToString("\n")
}

@Composable
fun DetectScreen(repo: EudRepository, onShowMap: () -> Unit) {
    val snap by repo.detection.collectAsStateWithLifecycle()
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val myLoc by repo.myLocation.collectAsStateWithLifecycle()
    val me = myLoc?.let { GeoPoint(it.latitude, it.longitude) }
    val now = System.currentTimeMillis()
    val followers = snap.followers

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Drone, aircraft and signal monitor", style = MaterialTheme.typography.titleMedium)
                    Text("Listen-only. Nothing is transmitted.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(settings.detectEnabled, { v -> repo.settings.update { it.copy(detectEnabled = v) } })
            }
            Spacer(Modifier.height(8.dp))
            // Summary
            Row(Modifier.fillMaxWidth()) {
                Stat("Drones", snap.drones.size, if (snap.drones.isNotEmpty()) DroneOrange else null, Modifier.weight(1f))
                Stat("Aircraft", snap.aircraft.size, if (snap.aircraft.any { it.low }) SosRed else null, Modifier.weight(1f))
                Stat("Trackers", snap.emitters.count { it.kind == EmitterKind.TRACKER && it.lastSeenMs > now - 120_000 },
                    if (followers.isNotEmpty()) SosRed else null, Modifier.weight(1f))
                Stat("Bluetooth", snap.count(EmitterKind.BLE, now - 120_000), null, Modifier.weight(1f))
                Stat("Wi-Fi", snap.count(EmitterKind.WIFI, now - 300_000), null, Modifier.weight(1f))
            }
            Text("Signal activity, last 30 min (devices heard per minute)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
            ActivityBars(snap.perMinute)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }

        if (followers.isNotEmpty()) item {
            Column(Modifier.fillMaxWidth().background(SosRed.copy(alpha = 0.2f)).padding(8.dp)) {
                Text("Possible tracker following you", color = SosRed, fontWeight = FontWeight.Bold)
                followers.forEach { f ->
                    Text("${f.label}: with you ${(f.lastSeenMs - f.firstSeenMs) / 60_000} min while you moved ${Format.distance(f.maxMovedM, settings.units)}. Signal ${f.lastRssi} dBm (stronger = closer).")
                }
                Text("Could be your own or your partner's tag. If not, check your pack, clothing and vehicle.", style = MaterialTheme.typography.bodySmall)
            }
        }

        item { Text("Drones", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
        if (snap.drones.isEmpty()) item {
            Text("No drones broadcasting Remote ID nearby. Phones hear them out to roughly 0.5 to 1 mile; drones without Remote ID (homemade or modified) can't be seen this way.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(snap.drones, key = { "d-" + it.key }) { d ->
            Column(Modifier.fillMaxWidth().clickable {
                d.point?.let { repo.navTarget.value = "Drone ${d.uasId.takeLast(6)}" to it }
                onShowMap()
            }.padding(vertical = 8.dp)) {
                Text("${d.uaType.label}  ${d.uasId}", color = DroneOrange, fontWeight = FontWeight.Bold)
                Text(droneDetail(d, me, settings), style = MaterialTheme.typography.bodySmall)
                Text("Tap to show on map", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }

        item {
            Text("Aircraft", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
            Text(if (snap.adsbConnected) "ADS-B receiver connected" else
                "No ADS-B receiver. Phones can't hear aircraft on their own: connect the phone's Wi-Fi to a receiver box such as a Stratux and planes and helicopters show up here and on the map.",
                style = MaterialTheme.typography.bodySmall,
                color = if (snap.adsbConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        items(snap.aircraft, key = { "a-" + it.traffic.icao }) { a ->
            Column(Modifier.fillMaxWidth().clickable {
                repo.navTarget.value = a.traffic.callsign.ifBlank { a.traffic.icaoHex } to a.traffic.point
                onShowMap()
            }.padding(vertical = 8.dp)) {
                Text((if (a.low) "LOW  " else "") + "${a.traffic.category.label}  ${a.traffic.callsign.ifBlank { a.traffic.icaoHex }}",
                    color = if (a.low) SosRed else Color(0xFF00E5FF), fontWeight = FontWeight.Bold)
                Text(aircraftDetail(a, me, settings), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }

        item { Text("Activity log", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
        if (snap.log.isEmpty()) item { Text("Nothing yet.", style = MaterialTheme.typography.bodySmall) }
        items(snap.log.take(50), key = { "l-${it.timeMs}-${it.text.hashCode()}" }) { e ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(clockMs(e.timeMs) + "  ", style = MaterialTheme.typography.labelSmall)
                Text(e.text, style = MaterialTheme.typography.bodySmall, color = when (e.kind) {
                    ActivityEvent.Kind.TRACKER_FOLLOWING, ActivityEvent.Kind.AIRCRAFT_LOW -> SosRed
                    ActivityEvent.Kind.AIRCRAFT_NEW -> Color(0xFF00E5FF)
                    ActivityEvent.Kind.DRONE_NEW, ActivityEvent.Kind.DRONE_TEAM -> DroneOrange
                    else -> MaterialTheme.colorScheme.onSurface
                })
            }
        }

        item { Text("Nearby devices", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
        items(snap.emitters.filter { it.lastSeenMs > now - 300_000 }.take(40), key = { "e-" + it.key }) { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(e.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (e.kind == EmitterKind.TRACKER) SosRed else MaterialTheme.colorScheme.onSurface)
                Text("${e.kind.label} · ${e.lastRssi} dBm", style = MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Text("Phones rotate their Bluetooth addresses, so one device can show up more than once. A stronger signal (closer to 0 dBm) means closer.",
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun Stat(label: String, value: Int, highlight: Color?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = highlight ?: MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ActivityBars(counts: List<Int>) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(48.dp)) {
        if (counts.isEmpty()) return@Canvas
        val max = (counts.maxOrNull() ?: 1).coerceAtLeast(1)
        val w = size.width / counts.size
        counts.forEachIndexed { i, c ->
            val h = size.height * c / max
            drawRect(color, Offset(i * w + 1, size.height - h), Size(w - 2, h))
        }
    }
}
