package eud.app.ui

import android.content.Context
import android.content.res.Configuration
import android.os.BatteryManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.EudRepository
import eud.app.radio.LinkState
import eud.core.geo.Mgrs
import eud.core.model.GeoPoint
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Draws L-shaped corner brackets around the content, like a targeting frame. */
fun Modifier.brackets(color: Color, len: Dp = 10.dp, width: Dp = 2.dp) = drawBehind {
    val l = len.toPx(); val w = width.toPx()
    fun corner(x: Float, y: Float, dx: Float, dy: Float) {
        drawLine(color, Offset(x, y), Offset(x + dx * l, y), w)
        drawLine(color, Offset(x, y), Offset(x, y + dy * l), w)
    }
    corner(0f, 0f, 1f, 1f); corner(size.width, 0f, -1f, 1f)
    corner(0f, size.height, 1f, -1f); corner(size.width, size.height, -1f, -1f)
}

/** Dark panel with a thin phosphor border and corner brackets. */
@Composable
fun HudPanel(modifier: Modifier = Modifier, accent: Color = MaterialTheme.colorScheme.primary, translucent: Boolean = false,
             content: @Composable ColumnScope.() -> Unit) {
    val bg = if (translucent) Color(0xD9070A07) else MaterialTheme.colorScheme.surface
    Column(
        modifier
            .background(bg, RoundedCornerShape(2.dp))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(2.dp))
            .brackets(accent)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        content = content,
    )
}

/** Section header: "// TITLE ────────" */
@Composable
fun HudHeader(title: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, trailing: String? = null) {
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("// " + title.uppercase(), style = MaterialTheme.typography.titleSmall, color = color)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(1.dp).background(color.copy(alpha = 0.35f)))
        trailing?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Small uppercase label above a value, instrument-style. */
@Composable
fun HudReadout(label: String, value: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface, big: Boolean = false) {
    Column(modifier) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, color = color, fontWeight = FontWeight.Bold, fontSize = if (big) 22.sp else 15.sp, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Square, glove-size map button with a bracketed frame. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HudButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
              color: Color = MaterialTheme.colorScheme.primary, size: Dp = 56.dp, onLongClick: (() -> Unit)? = null) {
    Box(
        modifier.size(size)
            .background(Color(0xD9070A07), RoundedCornerShape(2.dp))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(2.dp))
            .brackets(color, 8.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = color) }
}

@Composable
private fun Dot(on: Boolean, color: Color) {
    Box(Modifier.size(7.dp).background(if (on) color else Color(0xFF444444), RoundedCornerShape(1.dp)))
}

@Composable
private fun StatusItem(label: String, value: String, ok: Boolean, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Dot(ok, color)
        Spacer(Modifier.width(4.dp))
        Text("$label ", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        Text(value, fontSize = 11.sp, color = if (ok) color else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
    }
}

/** Always-on status strip: who/where I am and the health of every link. */
@Composable
fun StatusBar(repo: EudRepository) {
    val context = LocalContext.current
    val link by repo.linkState.collectAsStateWithLifecycle()
    val team by repo.team.collectAsStateWithLifecycle()
    val loc by repo.myLocation.collectAsStateWithLifecycle()
    val det by repo.detection.collectAsStateWithLifecycle()
    val demo by repo.demoMode.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val battery = remember(now / 30_000) {
        (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }
    val green = MaterialTheme.colorScheme.primary
    val amber = MaterialTheme.colorScheme.secondary
    val red = MaterialTheme.colorScheme.error
    // Updates arrive every ~5 s while GPS works, even standing still; 2 min of silence means the fix is lost.
    val gpsOk = loc != null && now - (loc?.time ?: 0) < 120_000
    val threats = det.drones.size + det.aircraft.count { it.low } + det.followers.size
    val me = loc?.let { GeoPoint(it.latitude, it.longitude) }

    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val gps = if (gpsOk) (loc?.takeIf { it.hasAccuracy() }?.let { "±${it.accuracy.toInt()}m" } ?: "FIX") else "NO FIX"
    val mesh = when (link) { is LinkState.Connected -> "UP"; is LinkState.Connecting, LinkState.Configuring -> "SYNC"; else -> "DOWN" }
    val meshOk = link is LinkState.Connected
    val grid = me?.let { runCatching { Mgrs.toMgrs(me) }.getOrNull() }
    val clockText = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))

    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
        .drawBehind { drawLine(green.copy(alpha = 0.4f), Offset(0f, size.height - 1), Offset(size.width, size.height - 1), 1.dp.toPx()) }
        .padding(horizontal = 10.dp, vertical = if (wide) 3.dp else 5.dp)) {
        if (wide) {
            // Landscape: everything on one line to save map space.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(repo.callsign.uppercase() + if (demo) " ·DEMO" else "", color = green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                StatusItem("GPS", gps, gpsOk, green)
                StatusItem("MESH", mesh, meshOk, if (meshOk) green else amber)
                StatusItem("TEAM", "${team.team.size}", team.team.isNotEmpty(), green)
                StatusItem("THREAT", "$threats", threats > 0, if (threats > 0) red else green)
                grid?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
                Spacer(Modifier.weight(1f))
                Text("BAT $battery%", fontSize = 11.sp, color = if (battery in 0..20) red else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                Text(clockText, color = green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
        } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(repo.callsign.uppercase(), color = green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            if (demo) Text("  DEMO", color = amber, fontSize = 10.sp, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text("BAT $battery%", fontSize = 11.sp, color = if (battery in 0..20) red else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(10.dp))
            Text(clockText, color = green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.height(3.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            StatusItem("GPS", gps, gpsOk, green)
            StatusItem("MESH", mesh, meshOk, if (meshOk) green else amber)
            StatusItem("TEAM", "${team.team.size}", team.team.isNotEmpty(), green)
            StatusItem("THREAT", "$threats", threats > 0, if (threats > 0) red else green)
        }
        grid?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
        }
        }
    }
}

/** Reticle drawn at the map center. */
@Composable
fun Reticle(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Box(modifier.size(64.dp).drawBehind {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2 * 0.55f
        val w = 1.5.dp.toPx()
        drawCircle(color, r, c, style = Stroke(w))
        val gap = r * 0.35f
        val outer = size.minDimension / 2
        drawLine(color, Offset(c.x - outer, c.y), Offset(c.x - gap, c.y), w)
        drawLine(color, Offset(c.x + gap, c.y), Offset(c.x + outer, c.y), w)
        drawLine(color, Offset(c.x, c.y - outer), Offset(c.x, c.y - gap), w)
        drawLine(color, Offset(c.x, c.y + gap), Offset(c.x, c.y + outer), w)
        drawCircle(color, 1.5.dp.toPx(), c)
    })
}

