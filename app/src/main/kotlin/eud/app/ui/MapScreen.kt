package eud.app.ui

import android.graphics.PointF
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.Basemap
import eud.app.data.EudRepository
import eud.app.map.DownloadProgress
import eud.app.map.MapStyle
import eud.app.map.MarkerArt
import eud.app.map.OfflineMaps
import eud.core.model.GeoPoint
import eud.core.model.WaypointType
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

private sealed interface Selection {
    data class Wpt(val id: String) : Selection
    data class Member(val node: Long) : Selection
    data class DroneSel(val key: String) : Selection
    data class Plane(val icao: Int) : Selection
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MapScreen(repo: EudRepository) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val team by repo.team.collectAsStateWithLifecycle()
    val tracks by repo.tracks.collectAsStateWithLifecycle()
    val myLoc by repo.myLocation.collectAsStateWithLifecycle()
    val sosActive by repo.sosActive.collectAsStateWithLifecycle()
    val navTarget by repo.navTarget.collectAsStateWithLifecycle()
    val detection by repo.detection.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var center by remember { mutableStateOf<GeoPoint?>(null) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var showLayers by remember { mutableStateOf(false) }
    var showSos by remember { mutableStateOf(false) }
    var centeredOnce by remember { mutableStateOf(false) }
    var download by remember { mutableStateOf<DownloadProgress?>(null) }
    val density = context.resources.displayMetrics.density
    val offline = remember { OfflineMaps(context.applicationContext) }

    val mapView = remember {
        MapView(context).apply { onCreate(null) }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); mapView.onPause(); mapView.onStop(); mapView.onDestroy() }
    }
    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isRotateGesturesEnabled = true
            m.uiSettings.isCompassEnabled = true
            m.uiSettings.isAttributionEnabled = true
            // Keep the map credits clear of the SOS button: tuck them bottom-right above the basemap tag.
            val dp = mapView.resources.displayMetrics.density
            m.uiSettings.logoGravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
            m.uiSettings.setLogoMargins(0, 0, (36 * dp).toInt(), (34 * dp).toInt())
            m.uiSettings.attributionGravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
            m.uiSettings.setAttributionMargins(0, 0, (10 * dp).toInt(), (34 * dp).toInt())
            m.cameraPosition = CameraPosition.Builder().target(LatLng(39.5, -98.35)).zoom(3.5).build()
            m.addOnCameraIdleListener { m.cameraPosition.target?.let { center = GeoPoint(it.latitude, it.longitude) } }
            m.addOnCameraMoveListener { m.cameraPosition.target?.let { center = GeoPoint(it.latitude, it.longitude) } }
            m.addOnMapClickListener { ll ->
                val pt: PointF = m.projection.toScreenLocation(ll)
                val box = android.graphics.RectF(pt.x - 24, pt.y - 24, pt.x + 24, pt.y + 24)
                val f = m.queryRenderedFeatures(box, MapStyle.LAYER_AIRCRAFT, MapStyle.LAYER_DRONES, MapStyle.LAYER_WPT, MapStyle.LAYER_TEAM).firstOrNull()
                selection = when (f?.getStringProperty("kind")) {
                    "drone" -> Selection.DroneSel(f.getStringProperty("id"))
                    "aircraft" -> Selection.Plane(f.getNumberProperty("id").toInt())
                    "wpt" -> Selection.Wpt(f.getStringProperty("id"))
                    "team" -> Selection.Member(f.getNumberProperty("node").toLong())
                    else -> null
                }
                selection != null
            }
        }
    }
    // (Re)load the style when the basemap changes.
    LaunchedEffect(map, settings.basemap, settings.mapFile) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromJson(MapStyle.styleJson(settings))) { style = it }
    }
    // Center on me the first time we get a fix.
    LaunchedEffect(map, myLoc) {
        val m = map ?: return@LaunchedEffect
        val l = myLoc ?: return@LaunchedEffect
        if (!centeredOnce) {
            centeredOnce = true
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 14.0))
        }
    }
    // Jump to a navigation target picked elsewhere (e.g. from an SOS banner).
    LaunchedEffect(map, navTarget) {
        val m = map ?: return@LaunchedEffect
        val t = navTarget ?: return@LaunchedEffect
        m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(t.second.lat, t.second.lon), 15.0))
    }
    // Push data into the map layers.
    LaunchedEffect(style, detection) {
        val s = style ?: return@LaunchedEffect
        val (pts, lines, icons) = MapStyle.droneFeatures(detection.drones)
        for (i in icons) if (s.getImage(i.id) == null) s.addImage(i.id, MarkerArt.bitmap(i.label, i.color, i.shape, density))
        s.getSourceAs<GeoJsonSource>(MapStyle.SRC_DRONES)?.setGeoJson(pts)
        s.getSourceAs<GeoJsonSource>(MapStyle.SRC_DRONE_LINES)?.setGeoJson(lines)
        val (ac, acIcons) = MapStyle.aircraftFeatures(detection.aircraft)
        for (i in acIcons) if (s.getImage(i.id) == null) s.addImage(i.id, MarkerArt.bitmap(i.label, i.color, i.shape, density))
        s.getSourceAs<GeoJsonSource>(MapStyle.SRC_AIRCRAFT)?.setGeoJson(ac)
    }
    LaunchedEffect(style, team, tracks, myLoc, sosActive) {
        val s = style ?: return@LaunchedEffect
        fun push(src: String, data: Pair<String, List<MapStyle.Icon>>) {
            for (i in data.second) if (s.getImage(i.id) == null) s.addImage(i.id, MarkerArt.bitmap(i.label, i.color, i.shape, density))
            s.getSourceAs<GeoJsonSource>(src)?.setGeoJson(data.first)
        }
        push(MapStyle.SRC_TEAM, MapStyle.teamFeatures(team, System.currentTimeMillis()))
        push(MapStyle.SRC_WPT, MapStyle.waypointFeatures(team.waypoints.values))
        push(MapStyle.SRC_ME, MapStyle.meFeature(myLoc?.latitude, myLoc?.longitude, sosActive))
        s.getSourceAs<GeoJsonSource>(MapStyle.SRC_TRACKS)?.setGeoJson(MapStyle.trackFeatures(tracks))
    }

    val me = myLoc?.let { GeoPoint(it.latitude, it.longitude) }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // Reticle marks where "add waypoint" drops a point.
        Reticle(Modifier.align(Alignment.Center))

        // Reticle readout
        HudPanel(Modifier.align(Alignment.TopStart).padding(8.dp), translucent = true) {
            Text("RETICLE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            center?.let { Text(formatPoint(it, settings), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
            rangeBearing(me, center, settings)?.let {
                Text("RNG/BRG  $it", color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp, style = MaterialTheme.typography.bodySmall)
            }
            if (me == null) Text("AWAITING GPS FIX", color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp, style = MaterialTheme.typography.bodySmall)
        }

        download?.let { d ->
            HudPanel(Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp, start = 16.dp, end = 16.dp), accent = MaterialTheme.colorScheme.secondary) {
                Column(Modifier.padding(10.dp).fillMaxWidth()) {
                    when (d) {
                        is DownloadProgress.Running -> {
                            Text("SAVING MAP  ${d.done}/${d.total} TILES", color = MaterialTheme.colorScheme.secondary)
                            LinearProgressIndicator(progress = { if (d.total > 0) d.done.toFloat() / d.total else 0f }, modifier = Modifier.fillMaxWidth())
                        }
                        DownloadProgress.Complete -> Text("MAP AREA SAVED FOR OFFLINE USE", color = MaterialTheme.colorScheme.primary)
                        is DownloadProgress.Failed -> Text("Download problem: ${d.reason}", color = Color(0xFFFF8A80))
                    }
                    TextButton(onClick = { download = null }) { Text("Hide") }
                }
            }
        }

        // Right-side buttons: square, glove-size.
        Column(Modifier.align(Alignment.CenterEnd).padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HudButton(Icons.Filled.Layers, "Map layers", { showLayers = true })
            HudButton(Icons.Filled.AddLocationAlt, "Add waypoint at reticle", { showAdd = true })
            HudButton(Icons.Filled.MyLocation, "Center on me", {
                myLoc?.let { map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(it.latitude, it.longitude))) }
            })
        }

        // SOS button: long-press to avoid pocket triggers.
        Box(
            Modifier.align(Alignment.BottomStart).padding(12.dp).size(76.dp)
                .background(if (sosActive) SosRed else Color(0xE63A0000), RoundedCornerShape(2.dp))
                .border(2.dp, if (sosActive) Color.White else SosRed, RoundedCornerShape(2.dp))
                .brackets(if (sosActive) Color.White else Color(0xFFFF5252), 12.dp, 3.dp)
                .combinedClickable(onClick = { showSos = true }, onLongClick = { if (!sosActive) repo.startSos() else showSos = true }),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("SOS", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, style = MaterialTheme.typography.titleLarge)
                Text(if (sosActive) "ACTIVE" else "HOLD", color = Color.White.copy(alpha = 0.8f), fontSize = 9.sp, style = MaterialTheme.typography.labelSmall)
            }
        }

        // Scale / mode tag bottom-right
        Text(settings.basemap.label.uppercase(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).background(Color(0xB3070A07)).padding(horizontal = 6.dp, vertical = 2.dp))
    }

    if (showSos) {
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSos = false },
            title = { Text(if (sosActive) "SOS is active" else "Send SOS?") },
            text = {
                Column {
                    if (sosActive) Text("Your team is being alerted every minute with your position.")
                    else {
                        Text("Alerts everyone on your mesh with your location, repeating every minute until you cancel. Tip: long-press the SOS button to send instantly.")
                        OutlinedTextField(note, { note = it.take(80) }, label = { Text("Short note (optional)") })
                    }
                }
            },
            confirmButton = {
                if (sosActive) TextButton(onClick = { repo.cancelSos(); showSos = false }) { Text("Cancel SOS") }
                else TextButton(onClick = { repo.startSos(note); showSos = false }) { Text("SEND SOS", color = SosRed) }
            },
            dismissButton = { TextButton(onClick = { showSos = false }) { Text("Close") } },
        )
    }

    if (showAdd) {
        val at = center
        var name by remember { mutableStateOf("") }
        var type by remember { mutableStateOf(WaypointType.GENERIC) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Share waypoint") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (at != null) Text(formatPoint(at, settings), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(name, { name = it.take(30) }, label = { Text("Name") }, singleLine = true)
                    Spacer(Modifier.height(8.dp))
                    WaypointType.entries.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { t -> FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.label) }) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = at != null, onClick = { repo.addWaypoint(name, type, at!!); showAdd = false }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel") } },
        )
    }

    if (showLayers) {
        AlertDialog(
            onDismissRequest = { showLayers = false },
            title = { Text("Map") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Basemap.entries.forEach { b ->
                        if (b == Basemap.FILE && settings.mapFile == null) return@forEach
                        FilterChip(selected = settings.basemap == b, onClick = { repo.settings.update { it.copy(basemap = b) } }, label = { Text(b.label) })
                    }
                    Spacer(Modifier.height(12.dp))
                    val m = map
                    if (settings.basemap.canDownload && m != null) {
                        val bounds = m.projection.visibleRegion.latLngBounds
                        val z = m.cameraPosition.zoom.toInt().coerceIn(8, 15)
                        val maxZ = settings.basemap.maxZoom
                        val tiles = offline.estimateTiles(bounds, z - 2, maxZ)
                        Text("Save what's on screen for offline use (zoom ${z - 2} to $maxZ, about $tiles tiles, roughly ${tiles * 20 / 1024} MB). Do this at home on Wi-Fi.")
                        TextButton(enabled = tiles < 250_000, onClick = {
                            showLayers = false
                            scope.launch {
                                offline.download("${settings.basemap.label} ${formatPoint(GeoPoint(bounds.center.latitude, bounds.center.longitude), settings)}",
                                    settings.basemap, bounds, z - 2, maxZ, density).collect { download = it }
                            }
                        }) { Text("Save this area offline") }
                        if (tiles >= 250_000) Text("Area too big: zoom in first.", color = MaterialTheme.colorScheme.error)
                    } else if (settings.basemap == Basemap.OSM) {
                        Text("OpenStreetMap can't be bulk-downloaded (their rules). Areas you view are cached, but use a USGS map or an imported file for real offline use.")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLayers = false }) { Text("Done") } },
        )
    }

    selection?.let { sel ->
        val (title, point, detail) = when (sel) {
            is Selection.Wpt -> team.waypoints[sel.id]?.let { w -> Triple(w.name, w.point, "${w.type.label} · by ${w.createdBy} · ${clockMs(w.timeMs)}" + if (w.note.isNotBlank()) "\n${w.note}" else "") }
            is Selection.DroneSel -> detection.drones.firstOrNull { it.key == sel.key }?.let { d ->
                Triple("${d.uaType.label} ${d.uasId}", d.point, droneDetail(d, me, settings))
            }
            is Selection.Plane -> detection.aircraft.firstOrNull { it.traffic.icao == sel.icao }?.let { a ->
                Triple("${a.traffic.category.label} ${a.traffic.callsign.ifBlank { a.traffic.icaoHex }}", a.traffic.point, aircraftDetail(a, me, settings))
            }
            is Selection.Member -> team.members[sel.node]?.let { m -> Triple(m.callsign, m.position, "Position ${timeAgo(m.positionTimeMs)}" + (m.batteryPct?.let { " · battery $it%" } ?: "")) }
        } ?: Triple("Gone", null, "")
        AlertDialog(
            onDismissRequest = { selection = null },
            title = { Text(title) },
            text = {
                Column {
                    point?.let { Text(formatPoint(it, settings)) }
                    rangeBearing(me, point, settings)?.let { Text("From me: $it", fontWeight = FontWeight.Bold) }
                    Text(detail)
                }
            },
            confirmButton = {
                Row {
                    if (sel is Selection.Wpt) TextButton(onClick = { repo.deleteWaypoint(sel.id); selection = null }) { Text("Delete for all") }
                    if (point != null) TextButton(onClick = { repo.navTarget.value = title to point; selection = null }) { Text("Navigate") }
                }
            },
            dismissButton = { TextButton(onClick = { selection = null }) { Text("Close") } },
        )
    }
}
