package eud.app.data

import android.content.Context
import android.location.Location
import android.os.BatteryManager
import eud.app.radio.LinkState
import eud.app.radio.MeshtasticBle
import eud.app.service.Notifier
import eud.core.io.GpxKml
import eud.core.io.ImportResult
import eud.core.mesh.MeshCodec
import eud.core.mesh.PortNum
import eud.core.mesh.RadioEvent
import eud.core.model.ChatMessage
import eud.core.model.GeoPoint
import eud.core.model.Track
import eud.core.model.Waypoint
import eud.core.model.WaypointType
import eud.core.team.TeamState
import eud.core.wire.EudCodec
import eud.core.wire.EudMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID
import kotlin.random.Random

/**
 * Single source of truth for the app: team state, my location, settings, radio link.
 * Lives as long as the process (owned by EudApp); the foreground service keeps the
 * process alive while the screen is off.
 */
@OptIn(FlowPreview::class)
class EudRepository(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(context)
    val radio = MeshtasticBle(context, scope)
    private val persistence = Persistence(context.filesDir)
    private val notifier = Notifier(context)
    private val stateLock = Mutex()

    private val _team = MutableStateFlow(persistence.loadState())
    val team: StateFlow<TeamState> = _team.asStateFlow()

    private val _tracks = MutableStateFlow(persistence.loadTracks())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    private val _myLocation = MutableStateFlow<Location?>(null)
    val myLocation: StateFlow<Location?> = _myLocation.asStateFlow()

    private val _sosActive = MutableStateFlow(false)
    val sosActive: StateFlow<Boolean> = _sosActive.asStateFlow()
    private var sosJob: Job? = null

    /** Navigation target picked on the Team/Map screens, shown on the compass. */
    val navTarget = MutableStateFlow<Pair<String, GeoPoint>?>(null)

    val linkState: StateFlow<LinkState> get() = radio.state

    init {
        scope.launch { radio.events.collect { onRadioEvent(it) } }
        scope.launch { _team.debounce(2_000).collect { withContext(Dispatchers.IO) { persistence.saveState(it) } } }
        scope.launch { _tracks.collect { withContext(Dispatchers.IO) { persistence.saveTracks(it) } } }
    }

    private val myNode: Long get() = _team.value.myNodeNum ?: 0L
    val callsign: String get() = settings.value.callsign.ifBlank { "EUD-" + (myNode and 0xFFFF).toString(16).uppercase() }

    // ---------------- Inbound ----------------

    private suspend fun onRadioEvent(ev: RadioEvent) {
        val result = stateLock.withLock {
            val r = _team.value.reduce(ev, System.currentTimeMillis())
            _team.value = r.state
            r
        }
        if (ev is RadioEvent.ConfigComplete) {
            // Freshly connected: announce ourselves and ask teammates for their state.
            sendPli()
            sendEud(EudMessage.SyncRequest, wantAck = false)
        }
        for (e in result.effects) when (e) {
            is TeamState.Effect.SosReceived -> notifier.sos(e.alert)
            is TeamState.Effect.ChatReceived -> notifier.chat(e.msg)
            TeamState.Effect.SyncRequested -> scope.launch {
                delay(Random.nextLong(1_000, 8_000)) // spread replies out to avoid collisions on air
                sendPli()
                // Re-share waypoints I created (only mine, so they're not echoed N times).
                _team.value.waypoints.values.filter { it.createdBy == callsign }.forEach {
                    sendEud(it.toMessage(), wantAck = false); delay(2_000)
                }
            }
        }
    }

    // ---------------- Outbound ----------------

    private fun newPacketId() = Random.nextInt(1, Int.MAX_VALUE)

    /** Sends an EUD message over the mesh and applies it to our own state. */
    private suspend fun sendEud(m: EudMessage, wantAck: Boolean = false): Boolean {
        stateLock.withLock { _team.value = _team.value.onEud(myNode, m, System.currentTimeMillis()).state }
        return radio.send(MeshCodec.sendPacket(newPacketId(), PortNum.PRIVATE_APP, EudCodec.encode(m), wantAck = wantAck))
    }

    fun updateLocation(loc: Location) { _myLocation.value = loc }

    fun myPoint(): GeoPoint? = _myLocation.value?.let { GeoPoint(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude else null) }

    suspend fun sendPli(): Boolean {
        val loc = _myLocation.value ?: return false
        val p = myPoint()!!
        val now = System.currentTimeMillis() / 1000
        val sentEud = sendEud(EudMessage.Pli(
            callsign = callsign,
            point = p,
            timeSec = now,
            speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
            courseDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null,
            batteryPct = batteryPct(),
            accuracyM = if (loc.hasAccuracy()) loc.accuracy.toInt() else null,
        ))
        return sentEud
    }

    fun sendChat(text: String) = scope.launch {
        val t = text.trim().take(200)
        if (t.isEmpty()) return@launch
        val id = newPacketId()
        stateLock.withLock {
            _team.value = _team.value.addOutgoingChat(ChatMessage(id.toLong() and 0xFFFFFFFFL, myNode, callsign, t, System.currentTimeMillis(), true, false))
        }
        val ok = radio.send(MeshCodec.sendText(id, t))
        if (!ok) stateLock.withLock {
            _team.update { s -> s.copy(chat = s.chat.map { if (it.outgoing && it.id == (id.toLong() and 0xFFFFFFFFL)) it.copy(delivered = false) else it }) }
        }
    }

    fun addWaypoint(name: String, type: WaypointType, point: GeoPoint, note: String = "") = scope.launch {
        val w = EudMessage.WaypointAdd(UUID.randomUUID().toString().take(8), name.ifBlank { type.label }, type, point,
            System.currentTimeMillis() / 1000, note)
        sendEud(w, wantAck = true)
    }

    fun deleteWaypoint(id: String) = scope.launch { sendEud(EudMessage.WaypointDelete(id), wantAck = true) }

    /** Starts SOS: broadcasts immediately, then every 60 s with fresh position until cancelled. */
    fun startSos(note: String = "") {
        if (_sosActive.value) return
        _sosActive.value = true
        sosJob = scope.launch {
            while (isActive && _sosActive.value) {
                sendEud(EudMessage.Sos(callsign, myPoint(), note, System.currentTimeMillis() / 1000), wantAck = true)
                delay(60_000)
            }
        }
    }

    fun cancelSos() = scope.launch {
        _sosActive.value = false
        sosJob?.cancel()
        // Send twice: an un-received cancel would leave teammates thinking you're still in trouble.
        repeat(2) { sendEud(EudMessage.SosCancel(callsign, System.currentTimeMillis() / 1000), wantAck = true); delay(3_000) }
    }

    // ---------------- Import / export ----------------

    /** Imports GPX/KML. Waypoints are local unless [share] is set (each one is a radio packet). */
    suspend fun importGpxKml(input: InputStream, share: Boolean): ImportResult = withContext(Dispatchers.IO) {
        val r = GpxKml.import(input, callsign)
        _tracks.update { it + r.tracks }
        for (w in r.waypoints) {
            if (share) { sendEud(w.toMessage(), wantAck = false); delay(2_500) }
            else stateLock.withLock { _team.update { it.copy(waypoints = it.waypoints + (w.id to w)) } }
        }
        r
    }

    fun exportGpx(): String = GpxKml.exportGpx(_team.value.waypoints.values.sortedBy { it.timeMs }, _tracks.value)

    fun removeTrack(t: Track) = _tracks.update { it - t }

    fun clearChat() = scope.launch { stateLock.withLock { _team.update { it.copy(chat = emptyList()) } } }

    private fun Waypoint.toMessage() = EudMessage.WaypointAdd(id, name, type, point, timeMs / 1000, note)

    private fun batteryPct(): Int? = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
}
