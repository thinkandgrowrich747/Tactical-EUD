package eud.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository
import eud.app.radio.LinkState
import eud.core.geo.Format
import eud.core.model.GeoPoint
import eud.core.team.TeamState
import kotlinx.coroutines.delay

@Composable
fun TeamScreen(repo: EudRepository, onNavigate: () -> Unit) {
    val team by repo.team.collectAsStateWithLifecycle()
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val myLoc by repo.myLocation.collectAsStateWithLifecycle()
    val link by repo.linkState.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
    val me = myLoc?.let { GeoPoint(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude else null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            HudPanel(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text("SELF // ${repo.callsign.uppercase()}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(me?.let { formatPoint(it, settings) + " · alt " + Format.altitude(it.altM, settings.units) } ?: "No GPS fix yet")
                Text(when (link) {
                    is LinkState.Connected -> "Radio connected"
                    is LinkState.Connecting -> "Connecting to radio…"
                    LinkState.Configuring -> "Syncing with radio…"
                    is LinkState.Failed -> (link as LinkState.Failed).reason
                    LinkState.Idle -> "No radio. Pick one in Setup."
                }, color = if (link is LinkState.Connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            HudHeader("Team", trailing = "${team.team.size} NODES")
        }
        if (team.team.isEmpty()) item { Text("Nobody heard yet. Teammates appear here once their radio is in range.", Modifier.padding(vertical = 16.dp)) }
        items(team.team, key = { it.nodeNum }) { m ->
            val age = now - (m.positionTimeMs ?: m.lastHeardMs)
            val stale = age > TeamState.STALE_MS
            Column(
                Modifier.fillMaxWidth().clickable(enabled = m.position != null) {
                    repo.navTarget.value = m.callsign to m.position!!
                    onNavigate()
                }.padding(vertical = 10.dp)
            ) {
                Row {
                    Text(m.callsign.uppercase(), fontWeight = FontWeight.Bold, color = when {
                        m.sos != null -> SosRed
                        stale -> Color.Gray
                        else -> MaterialTheme.colorScheme.onSurface
                    })
                    if (m.sos != null) Text("  SOS", color = SosRed, fontWeight = FontWeight.Bold)
                    if (!m.isEud) Text("  (Meshtastic)", color = Color.Gray)
                }
                rangeBearing(me, m.position, settings)?.let { Text(it) }
                Text(
                    listOfNotNull(
                        "heard ${timeAgo(m.lastHeardMs, now)}",
                        m.position?.let { "fix ${timeAgo(m.positionTimeMs, now)}" },
                        m.batteryPct?.let { "battery $it%" },
                        m.speedMps?.takeIf { it > 0.3 }?.let { "moving " + Format.distance(it * 3600, settings.units) + "/h" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (m.position != null) Text("[ TAP TO NAVIGATE ]", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }
    }
}
