package eud.app.radio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import eud.core.mesh.MeshCodec
import eud.core.mesh.Meshtastic
import eud.core.mesh.RadioEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.random.Random

sealed interface LinkState {
    data object Idle : LinkState
    data class Connecting(val address: String, val attempt: Int) : LinkState
    data object Configuring : LinkState
    data class Connected(val address: String) : LinkState
    data class Failed(val reason: String) : LinkState
}

data class FoundRadio(val name: String, val address: String, val rssi: Int, val bonded: Boolean)

/**
 * Talks to a Meshtastic radio over Bluetooth LE, using the official phone API:
 *   write ToRadio protobufs to TORADIO, read FromRadio protobufs from FROMRADIO until empty,
 *   and re-read whenever FROMNUM notifies.
 * Android's GATT stack only allows one operation at a time, so every operation goes
 * through [gattOp], which serialises them and waits for the matching callback.
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT / BLUETOOTH_SCAN first
class MeshtasticBle(private val context: Context, private val scope: CoroutineScope) {

    private val tag = "MeshtasticBle"
    private val btManager = context.getSystemService(BluetoothManager::class.java)
    private val serviceUuid = UUID.fromString(Meshtastic.SERVICE_UUID)
    private val fromRadioUuid = UUID.fromString(Meshtastic.FROMRADIO_UUID)
    private val toRadioUuid = UUID.fromString(Meshtastic.TORADIO_UUID)
    private val fromNumUuid = UUID.fromString(Meshtastic.FROMNUM_UUID)
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RadioEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<RadioEvent> = _events

    private var gatt: BluetoothGatt? = null
    private var fromRadio: BluetoothGattCharacteristic? = null
    private var toRadio: BluetoothGattCharacteristic? = null
    private var wantedAddress: String? = null
    private var linkJob: Job? = null
    private val opMutex = Mutex()
    private val drainMutex = Mutex()

    // Pending GATT operation results
    @Volatile private var pendingOp: CompletableDeferred<Pair<Int, ByteArray?>>? = null
    @Volatile private var connectionSignal = CompletableDeferred<Boolean>()

    val isBluetoothOn: Boolean get() = btManager?.adapter?.isEnabled == true

    // ---------------- Scanning ----------------

    /** Emits Meshtastic radios in range (and already-paired ones). Collect only while the picker is open. */
    fun scan(): Flow<FoundRadio> = callbackFlow {
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) { close(); return@callbackFlow }
        adapter.bondedDevices?.forEach { d ->
            if (d.type == BluetoothDevice.DEVICE_TYPE_LE || d.type == BluetoothDevice.DEVICE_TYPE_DUAL) {
                trySend(FoundRadio(d.name ?: d.address, d.address, 0, bonded = true))
            }
        }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                trySend(FoundRadio(d.name ?: result.scanRecord?.deviceName ?: d.address, d.address, result.rssi,
                    d.bondState == BluetoothDevice.BOND_BONDED))
            }
        }
        val scanner = adapter.bluetoothLeScanner
        scanner?.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceUuid)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            cb,
        )
        awaitClose { runCatching { scanner?.stopScan(cb) } }
    }

    // ---------------- Connection lifecycle ----------------

    /** Connects and keeps reconnecting (with backoff) until [disconnect] is called. */
    fun connect(address: String) {
        if (wantedAddress == address && linkJob?.isActive == true) return
        disconnect()
        wantedAddress = address
        linkJob = scope.launch {
            var attempt = 0
            while (wantedAddress == address) {
                attempt++
                _state.value = LinkState.Connecting(address, attempt)
                val ok = runCatching { runSession(address) }.onFailure { Log.w(tag, "session failed", it) }.isSuccess
                closeGatt()
                if (wantedAddress != address) break
                if (!ok) _state.value = LinkState.Failed("Radio link lost, retrying")
                // Backoff: 2s, 4s, 8s ... capped at 30s
                delay((2000L shl minOf(attempt - 1, 4)).coerceAtMost(30_000))
                if (ok) attempt = 0
            }
        }
    }

    fun disconnect() {
        wantedAddress = null
        linkJob?.cancel()
        linkJob = null
        closeGatt()
        _state.value = LinkState.Idle
    }

    private fun closeGatt() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        fromRadio = null
        toRadio = null
        pendingOp?.complete(BluetoothGatt.GATT_FAILURE to null)
    }

    /** One connected session. Returns normally when the link drops, throws on setup failure. */
    private suspend fun runSession(address: String) {
        val adapter = btManager?.adapter ?: error("No Bluetooth adapter")
        val device = adapter.getRemoteDevice(address)
        // Meshtastic radios require pairing (PIN shown on the radio's screen, or 123456 by default).
        if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond()

        connectionSignal = CompletableDeferred()
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) ?: error("connectGatt failed")
        gatt = g
        val connected = withTimeoutOrNull(20_000) { connectionSignal.await() } ?: false
        if (!connected) error("Could not connect to radio")
        connectionSignal = CompletableDeferred() // now waits for disconnect

        _state.value = LinkState.Configuring
        gattOp { g.requestMtu(512) } // larger packets; failure is not fatal
        val disc = gattOp(timeoutMs = 15_000) { g.discoverServices() }
        if (disc?.first != BluetoothGatt.GATT_SUCCESS) error("Service discovery failed")
        val svc = g.getService(serviceUuid) ?: error("Not a Meshtastic radio")
        fromRadio = svc.getCharacteristic(fromRadioUuid) ?: error("FROMRADIO missing")
        toRadio = svc.getCharacteristic(toRadioUuid) ?: error("TORADIO missing")
        val fromNum = svc.getCharacteristic(fromNumUuid) ?: error("FROMNUM missing")

        g.setCharacteristicNotification(fromNum, true)
        fromNum.getDescriptor(cccdUuid)?.let { d ->
            gattOp { writeDescriptorCompat(g, d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
        }

        // Ask for the full config dump (my node, node DB, channels...) then read it all.
        if (!send(MeshCodec.wantConfig(Random.nextInt(1, Int.MAX_VALUE)))) error("Radio rejected config request")
        drain()
        _state.value = LinkState.Connected(address)

        // Stay here until the link drops. Also poll every 30 s in case a notification was missed.
        while (true) {
            val dropped = withTimeoutOrNull(30_000) { connectionSignal.await() }
            if (dropped != null) return
            drain()
        }
    }

    /** Write one ToRadio protobuf. */
    suspend fun send(toRadioBytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = toRadio ?: return false
        val r = gattOp { writeCharCompat(g, c, toRadioBytes) }
        val ok = r?.first == BluetoothGatt.GATT_SUCCESS
        if (ok) scope.launch { drain() } // the radio often has a response queued
        return ok
    }

    /** Read FROMRADIO until it returns empty. */
    private suspend fun drain() = drainMutex.withLock {
        val g = gatt ?: return@withLock
        val c = fromRadio ?: return@withLock
        var guard = 0
        while (guard++ < 1000) {
            val r = gattOp { g.readCharacteristic(c) } ?: return@withLock
            if (r.first != BluetoothGatt.GATT_SUCCESS) {
                Log.w(tag, "FROMRADIO read failed: ${r.first}")
                return@withLock
            }
            val bytes = r.second ?: return@withLock
            if (bytes.isEmpty()) return@withLock
            val ev = runCatching { MeshCodec.decodeFromRadio(bytes) }.getOrNull() ?: continue
            _events.emit(ev)
        }
    }

    /**
     * Runs one GATT operation and waits for its callback. [start] must return true if the
     * operation was queued by Android. Returns (status, value) or null on timeout/failure.
     */
    private suspend fun gattOp(timeoutMs: Long = 5_000, start: () -> Boolean): Pair<Int, ByteArray?>? = opMutex.withLock {
        val d = CompletableDeferred<Pair<Int, ByteArray?>>()
        pendingOp = d
        val started = runCatching(start).getOrDefault(false)
        if (!started) { pendingOp = null; return@withLock null }
        val r = withTimeoutOrNull(timeoutMs) { d.await() }
        pendingOp = null
        r
    }

    private fun complete(status: Int, value: ByteArray?) {
        pendingOp?.complete(status to value)
    }

    @Suppress("DEPRECATION")
    private fun writeCharCompat(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = v
            g.writeCharacteristic(c)
        }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, v) == BluetoothGatt.GATT_SUCCESS
        } else {
            d.value = v
            g.writeDescriptor(d)
        }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Log.i(tag, "connection state $newState status $status")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> connectionSignal.complete(true)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectionSignal.complete(false)
                    complete(BluetoothGatt.GATT_FAILURE, null)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = complete(status, null)
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = complete(status, null)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = complete(status, null)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = complete(status, null)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            complete(status, value)

        @Deprecated("Used on Android 12 and below")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) complete(status, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == fromNumUuid) scope.launch { drain() }
        }

        @Deprecated("Used on Android 12 and below")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && c.uuid == fromNumUuid) scope.launch { drain() }
        }
    }
}
