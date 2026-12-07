package eud.app.data

import android.content.Context
import android.location.Location
import android.os.BatteryManager
import eud.app.radio.LinkState
import eud.app.radio.MeshtasticBle
import eud.app.service.Notifier
import eud.app.detect.RfScanner
import eud.core.demo.DemoSky
import eud.core.demo.DemoTeam
import eud.core.detect.ActivityEvent
import eud.core.detect.DetectionMonitor
import eud.core.detect.DetectionSnapshot
import eud.core.detect.RawObservation
import eud.core.detect.RemoteId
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.merge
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
    val rifles = RifleStore(context)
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

    // ---------------- Drone / emitter detection ----------------
    private val monitor = DetectionMonitor()
    private val monitorLock = Mutex()
    private val _detect = MutableStateFlow(DetectionSnapshot())
    val detection: StateFlow<DetectionSnapshot> = _detect.asStateFlow()
    private var scanJob: Job? = null
    private val lastShared = HashMap<String, Long>()

    /** Starts passive scanning (called by the service once permissions are granted). */
    fun startDetection(scanner: RfScanner) {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            // ADS-B receiver box (Stratux etc.) on the phone's Wi-Fi. Retries if the port is busy.
            launch {
                while (isActive) {
                    runCatching {
                        eud.app.detect.AdsbReceiver().datagrams().collect { d ->
                            if (settings.value.detectEnabled) observeAdsb(d)
                        }
                    }
                    delay(10_000)
                }
            }
            launch {
                merge(scanner.ble(), scanner.wifi()).collect { if (settings.value.detectEnabled) observe(it) }
            }
            while (isActive) {
                delay(5_000)
                val ev = monitorLock.withLock { monitor.expire(System.currentTimeMillis()) }
                handleDetectEvents(ev)
                publishDetection()
            }
        }
    }

    private suspend fun observe(o: RawObservation) {
        val ev = monitorLock.withLock { monitor.observe(o, myPoint()) }
        handleDetectEvents(ev)
        if (o.serviceData.containsKey(RemoteId.BLE_SERVICE_UUID) || o.vendorIes.isNotEmpty()) maybeShareDrones()
    }

    private suspend fun observeAdsb(d: ByteArray) {
        val ev = monitorLock.withLock { monitor.observeAdsb(d, myPoint(), System.currentTimeMillis()) }
        handleDetectEvents(ev)
    }

    private suspend fun publishDetection() {
        _detect.value = monitorLock.withLock { monitor.snapshot(System.currentTimeMillis()) }
    }

    private suspend fun handleDetectEvents(ev: List<ActivityEvent>) {
        for (e in ev) when (e.kind) {
            ActivityEvent.Kind.DRONE_NEW, ActivityEvent.Kind.DRONE_TEAM, ActivityEvent.Kind.TRACKER_FOLLOWING,
            ActivityEvent.Kind.AIRCRAFT_LOW -> notifier.detection(e)
            else -> Unit
        }
        if (ev.isNotEmpty()) publishDetection()
    }

    /** Shares each drone this phone hears with the team, at most once a minute per drone. */
    private suspend fun maybeShareDrones() {
        if (!settings.value.shareDrones) return
        val now = System.currentTimeMillis()
        val mine = monitorLock.withLock { monitor.snapshot(now).drones.filter { it.reportedBy == null && it.point != null && it.uasId != "Unknown ID" } }
        for (d in mine) {
            if (now - (lastShared[d.key] ?: 0) < 60_000) continue
            lastShared[d.key] = now
            sendEud(EudMessage.DroneSighting(d.uasId, d.uaType.ordinal, d.point, d.heightM, d.speedMps, d.directionDeg, d.operator, now / 1000))
        }
    }

    /** Navigation target picked on the Team/Map screens, shown on the compass. */
    val navTarget = MutableStateFlow<Pair<String, GeoPoint>?>(null)

    // ---------------- Demo mode (no radio needed) ----------------
    private val _demo = MutableStateFlow(false)
    val demoMode: StateFlow<Boolean> = _demo.asStateFlow()
    private var demoTeam: DemoTeam? = null
    private var demoJob: Job? = null

    /** Real radio state, or "connected" while the simulated team is running. */
    val linkState: StateFlow<LinkState> = combine(radio.state, _demo) { s, d -> if (d) LinkState.Connected("Demo team") else s }
        .stateIn(scope, SharingStarted.Eagerly, LinkState.Idle)

    init {
        scope.launch { radio.events.collect { onRadioEvent(it) } }
        scope.launch { _team.debounce(2_000).collect { withContext(Dispatchers.IO) { persistence.saveState(it) } } }
        scope.launch { _tracks.collect { withContext(Dispatchers.IO) { persistence.saveTracks(it) } } }
    }

    private val myNode: Long get() = _team.value.myNodeNum ?: 0L
    val callsign: String get() = settings.value.callsign.ifBlank { "EUD-" + (myNode and 0xFFFF).toString(16).uppercase() }

    // ---------------- Inbound ----------------

    fun setDemoMode(on: Boolean) {
        if (on == _demo.value) return
        if (on) {
            radio.disconnect()
            _demo.value = true
            demoJob = scope.launch {
                // Use real GPS if there is a fix within a few seconds, otherwise a spot in the Rockies.
                repeat(10) { if (_myLocation.value == null) delay(500) }
                val here = myPoint() ?: GeoPoint(40.3428, -105.6836, 2900.0).also { fakeLocation(it) }
                val d = DemoTeam(here)
                demoTeam = d
                for (e in d.connect(System.currentTimeMillis())) { onRadioEvent(e); delay(150) }
                val sky = DemoSky(here)
                for ((o, pos) in sky.history(System.currentTimeMillis())) handleDetectEvents(monitorLock.withLock { monitor.observe(o, pos) })
                launch {
                    delay(4_000)
                    while (isActive) {
                        for (o in sky.tick(System.currentTimeMillis())) observe(o)
                        observeAdsb(sky.adsb(System.currentTimeMillis()))
                        publishDetection()
                        delay(5_000)
                    }
                }
                while (isActive) {
                    delay(15_000)
                    if (fakeLocationActive) fakeLocation(myPoint()!!)
                    for (e in d.tick(System.currentTimeMillis())) onRadioEvent(e)
                }
            }
        } else {
            demoJob?.cancel(); demoJob = null; demoTeam = null
            _demo.value = false
            fakeLocationActive = false
            // Remove the pretend teammates, their waypoints and chat so they don't mix with real data.
            val fake = setOf(DemoTeam.MY_NODE, DemoTeam.BRAVO, DemoTeam.CHARLIE, DemoTeam.DELTA)
            scope.launch {
                stateLock.withLock {
                    _team.update { st ->
                        st.copy(
                            myNodeNum = st.myNodeNum.takeUnless { it == DemoTeam.MY_NODE },
                            members = st.members - fake,
                            waypoints = st.waypoints.filterValues { !it.id.startsWith("demo-") && it.createdBy !in setOf("Bravo", "Charlie") },
                            chat = st.chat.filter { it.fromNode !in fake },
                        )
                    }
                }
            }
            scope.launch { monitorLock.withLock { monitor.reset() }; publishDetection() }
            settings.value.radioAddress?.let { radio.connect(it) }
        }
    }

    /** Demo: make Charlie send (or cancel) an SOS. */
    fun demoCharlieSos(active: Boolean) = scope.launch {
        val d = demoTeam ?: return@launch
        onRadioEvent(if (active) d.charlieSos(System.currentTimeMillis()) else d.charlieSosCancel(System.currentTimeMillis()))
    }

    @Volatile private var fakeLocationActive = false
    private fun fakeLocation(p: GeoPoint) {
        fakeLocationActive = true
        _myLocation.value = Location("demo").apply {
            latitude = p.lat; longitude = p.lon; altitude = p.altM ?: 0.0; accuracy = 5f; time = System.currentTimeMillis()
        }
    }

    /** Sends one ToRadio frame: to the radio, or to the simulated team in demo mode. */
    private suspend fun transmit(toRadio: ByteArray, packetId: Int, isChat: Boolean): Boolean {
        val d = demoTeam
        if (_demo.value) {
            if (d != null) scope.launch {
                delay(1_500)
                onRadioEvent(d.ackFor(packetId.toLong() and 0xFFFFFFFFL))
                if (isChat) { delay(Random.nextLong(3_000, 8_000)); onRadioEvent(d.chatReply()) }
            }
            return true
        }
        return radio.send(toRadio)
    }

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
            is TeamState.Effect.DroneReported -> {
                val m = e.sighting
                val ev = monitorLock.withLock {
                    monitor.teamReport(m.uasId, RemoteId.UaType.of(m.uaType), m.point, m.heightM, m.speedMps, m.directionDeg, m.operator,
                        System.currentTimeMillis(), e.by)
                }
                handleDetectEvents(ev)
            }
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
        val id = newPacketId()
        return transmit(MeshCodec.sendPacket(id, PortNum.PRIVATE_APP, EudCodec.encode(m), wantAck = wantAck), id, isChat = false)
    }

    fun updateLocation(loc: Location) {
        if (fakeLocationActive && loc.provider != "demo") fakeLocationActive = false // real GPS wins
        _myLocation.value = loc
    }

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
        val ok = transmit(MeshCodec.sendText(id, t), id, isChat = true)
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
