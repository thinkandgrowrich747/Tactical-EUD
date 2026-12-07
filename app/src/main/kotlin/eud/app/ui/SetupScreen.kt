package eud.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.data.Basemap
import eud.app.data.CoordFormat
import eud.app.data.EudRepository
import eud.app.map.OfflineMaps
import eud.app.map.SavedArea
import eud.app.radio.FoundRadio
import eud.app.radio.LinkState
import eud.app.service.EudService
import eud.core.geo.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
fun SetupScreen(repo: EudRepository) {
    val context = LocalContext.current
    val settings by repo.settings.flow.collectAsStateWithLifecycle()
    val link by repo.linkState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val toast = { msg: String -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }

    // ---- file pickers ----
    var shareImported by remember { mutableStateOf(false) }
    val importGpx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                context.contentResolver.openInputStream(uri)!!.use { repo.importGpxKml(it, shareImported) }
            }.onSuccess { toast("Imported ${it.waypoints.size} waypoints and ${it.tracks.size} tracks/boundaries") }
                .onFailure { toast("Import failed: ${it.message}") }
        }
    }
    val exportGpx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(repo.exportGpx().toByteArray()) } }
            withContext(Dispatchers.Main) { toast("Exported waypoints") }
        }
    }
    val importMap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null
            } ?: "map.mbtiles"
            if (!name.endsWith(".mbtiles", true) && !name.endsWith(".pmtiles", true)) { toast("Choose a .mbtiles or .pmtiles file"); return@launch }
            toast("Copying map file…")
            val dest = withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "maps").apply { mkdirs() }
                val f = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                context.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                f
            }
            repo.settings.update { it.copy(mapFile = dest.absolutePath, basemap = Basemap.FILE) }
            toast("Map file ready: ${dest.name}")
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Setup", style = MaterialTheme.typography.headlineSmall)

        val demo by repo.demoMode.collectAsStateWithLifecycle()
        Section("Demo mode")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Simulated team (no radio needed)", Modifier.weight(1f))
            Switch(demo, { repo.setDemoMode(it) })
        }
        Text("Adds pretend teammates Bravo (walking), Charlie (in a stand) and Delta (a plain Meshtastic radio) around you, " +
            "so you can try the map, chat and SOS on a PC emulator or a phone without radios. Turning it off removes them.",
            style = MaterialTheme.typography.bodySmall)
        if (demo) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { repo.demoCharlieSos(true) }) { Text("Charlie sends SOS") }
            OutlinedButton(onClick = { repo.demoCharlieSos(false) }) { Text("Charlie cancels") }
        }

        Section("Callsign")
        var cs by remember(settings.callsign) { mutableStateOf(settings.callsign) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cs, { cs = it.take(16) }, Modifier.weight(1f), singleLine = true, placeholder = { Text("e.g. Napoleon") })
            TextButton(onClick = { repo.settings.update { it.copy(callsign = cs.trim()) } }) { Text("Save") }
        }

        Section("Radio")
        Text(when (link) {
            is LinkState.Connected -> "Connected to ${settings.radioName ?: settings.radioAddress}"
            is LinkState.Connecting -> "Connecting to ${settings.radioName ?: settings.radioAddress} (try ${(link as LinkState.Connecting).attempt})…"
            LinkState.Configuring -> "Syncing with radio…"
            is LinkState.Failed -> (link as LinkState.Failed).reason
            LinkState.Idle -> "No radio selected"
        })
        RadioPicker(repo, onPicked = { r ->
            repo.settings.update { it.copy(radioAddress = r.address, radioName = r.name) }
            EudService.start(context)
        })
        if (settings.radioAddress != null) TextButton(onClick = { repo.settings.update { it.copy(radioAddress = null, radioName = null) } }) { Text("Forget radio") }
        Text("First connection asks to pair: enter the PIN shown on the radio's screen (radios without a screen use 123456). " +
            "Both radios must use the same region (US) and the same channel name and key. Set those once with the official Meshtastic app.",
            style = MaterialTheme.typography.bodySmall)

        Section("Position reports")
        Text("Send my position every:")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(30, 60, 120, 300, 600).forEach { s ->
                FilterChip(selected = settings.pliIntervalSec == s, onClick = { repo.settings.update { it.copy(pliIntervalSec = s) } },
                    label = { Text(if (s < 60) "${s}s" else "${s / 60}m") })
            }
        }
        Text("Shorter = fresher positions but more radio traffic and battery. 1 minute is a good default for 2 to 6 people.", style = MaterialTheme.typography.bodySmall)

        Section("Display")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Units.entries.forEach { u -> FilterChip(settings.units == u, { repo.settings.update { it.copy(units = u) } }, { Text(u.name.lowercase().replaceFirstChar { c -> c.uppercase() }) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CoordFormat.entries.forEach { f -> FilterChip(settings.coordFormat == f, { repo.settings.update { it.copy(coordFormat = f) } }, { Text(f.name) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Night mode (red)", Modifier.weight(1f))
            Switch(settings.nightRed, { v -> repo.settings.update { it.copy(nightRed = v) } })
        }

        Section("Drone detection")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Share drones I detect with my team", Modifier.weight(1f))
            Switch(settings.shareDrones, { v -> repo.settings.update { it.copy(shareDrones = v) } })
        }
        Text("Sends one short radio message per drone per minute, so teammates out of Bluetooth range see it too.", style = MaterialTheme.typography.bodySmall)

        Section("Legal shooting light")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Before sunrise:")
            listOf(0, 15, 30, 60).forEach { m -> FilterChip(settings.legalBeforeSunriseMin == m, { repo.settings.update { it.copy(legalBeforeSunriseMin = m) } }, { Text("$m") }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("After sunset:")
            listOf(0, 15, 30, 60).forEach { m -> FilterChip(settings.legalAfterSunsetMin == m, { repo.settings.update { it.copy(legalAfterSunsetMin = m) } }, { Text("$m") }) }
        }

        Section("Offline maps")
        Text("Option 1: on the Map tab, tap the layers button and \"Save this area offline\" while on Wi-Fi.\n" +
            "Option 2: import a .mbtiles or .pmtiles raster map file (e.g. made with QGIS or MOBAC).", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { importMap.launch(arrayOf("*/*")) }) { Text("Import map file") }
        settings.mapFile?.let { Text("Current file: ${File(it).name}", style = MaterialTheme.typography.bodySmall) }
        SavedAreas()

        Section("Waypoints and boundaries")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Share imported waypoints with team", Modifier.weight(1f))
            Switch(shareImported, { shareImported = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { importGpx.launch(arrayOf("*/*")) }) { Text("Import GPX/KML") }
            OutlinedButton(onClick = { exportGpx.launch("eud-waypoints.gpx") }) { Text("Export GPX") }
        }
        Text("Import property lines, hunting units or routes from onX, Gaia, CalTopo or Google Earth (export as GPX or KML). Lines stay on this phone; waypoints can be shared over the radio.",
            style = MaterialTheme.typography.bodySmall)

        Section("Data")
        TextButton(onClick = { repo.clearChat() }) { Text("Clear chat history") }
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun RadioPicker(repo: EudRepository, onPicked: (FoundRadio) -> Unit) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<FoundRadio>() }
    var scanning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    val hasScan = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    if (!repo.radio.isBluetoothOn) { Text("Turn on Bluetooth to find your radio.", color = MaterialTheme.colorScheme.error); return }
    if (!hasScan) { Text("Bluetooth permission is needed. Reopen the app and allow it.", color = MaterialTheme.colorScheme.error); return }

    Button(onClick = {
        if (scanning) { job?.cancel(); scanning = false; return@Button }
        found.clear(); scanning = true
        job = scope.launch {
            repo.radio.scan().collect { r -> if (found.none { it.address == r.address }) found += r }
        }
        scope.launch { kotlinx.coroutines.delay(15_000); job?.cancel(); scanning = false }
    }) { Text(if (scanning) "Stop scan" else "Find radios") }
    found.forEach { r ->
        Column(Modifier.fillMaxWidth().clickable { job?.cancel(); scanning = false; onPicked(r) }.padding(vertical = 8.dp)) {
            Text(r.name, fontWeight = FontWeight.Bold)
            Text("${r.address}${if (r.bonded) " · paired" else ""}${if (r.rssi != 0) " · ${r.rssi} dBm" else ""}", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (scanning && found.isEmpty()) Text("Searching… make sure the radio is on and Bluetooth is enabled on it.")
}

@Composable
private fun SavedAreas() {
    val context = LocalContext.current
    val offline = remember { OfflineMaps(context.applicationContext) }
    val areas = remember { mutableStateListOf<SavedArea>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { areas.clear(); areas += offline.list() }
    if (areas.isEmpty()) return
    Text("Saved areas:", fontWeight = FontWeight.Bold)
    areas.toList().forEach { a ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { scope.launch { if (offline.delete(a)) areas.remove(a) } }) { Text("Delete") }
        }
    }
}
