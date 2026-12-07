package eud.app.detect

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import eud.core.detect.RawObservation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/**
 * Passive, receive-only scanning: listens to Bluetooth LE advertisements and Wi-Fi beacons
 * around you. Nothing is transmitted except the phone's normal Wi-Fi scan probe.
 */
@SuppressLint("MissingPermission") // caller checks BLUETOOTH_SCAN + location
class RfScanner(private val context: Context) {

    private fun wallTime(elapsedNanos: Long): Long =
        System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - elapsedNanos) / 1_000_000

    fun ble(): Flow<RawObservation> = callbackFlow {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) { close(); return@callbackFlow }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) { trySend(toObs(r)) }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { trySend(toObs(it)) } }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .apply {
                // Include Bluetooth 5 long-range (Coded PHY) adverts: drones use it for longer range.
                if (adapter.isLeExtendedAdvertisingSupported) { setLegacy(false); setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED) }
            }
            .build()
        scanner.startScan(null, settings, cb)
        awaitClose { runCatching { scanner.stopScan(cb) } }
    }

    private fun toObs(r: ScanResult): RawObservation {
        val rec = r.scanRecord
        val sd = rec?.serviceData?.mapKeys { it.key.uuid.toString().lowercase() } ?: emptyMap()
        val md = HashMap<Int, ByteArray>()
        rec?.manufacturerSpecificData?.let { a -> for (i in 0 until a.size()) md[a.keyAt(i)] = a.valueAt(i) }
        return RawObservation(
            source = RawObservation.Source.BLE,
            address = r.device.address,
            rssi = r.rssi,
            timeMs = wallTime(r.timestampNanos),
            name = rec?.deviceName ?: runCatching { r.device.name }.getOrNull(),
            serviceData = sd,
            manufacturerData = md,
            serviceUuids = rec?.serviceUuids?.map { it.uuid.toString().lowercase() } ?: emptyList(),
        )
    }

    /** Wi-Fi beacons. Android limits apps to about 4 scans per 2 minutes, so this samples every 30 s. */
    @Suppress("DEPRECATION")
    fun wifi(): Flow<RawObservation> = callbackFlow {
        val wm = context.applicationContext.getSystemService(WifiManager::class.java)
        if (wm == null) { close(); return@callbackFlow }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val results = runCatching { wm.scanResults }.getOrDefault(emptyList())
                val now = System.currentTimeMillis()
                for (s in results) {
                    val ies = if (Build.VERSION.SDK_INT >= 30) {
                        s.informationElements.filter { it.id == 221 }.map { ie ->
                            val buf = ie.bytes.duplicate(); ByteArray(buf.remaining()).also { buf.get(it) }
                        }
                    } else emptyList()
                    val ssid = if (Build.VERSION.SDK_INT >= 33) s.wifiSsid?.toString()?.trim('"') else s.SSID
                    trySend(RawObservation(RawObservation.Source.WIFI, s.BSSID ?: "?", s.level,
                        now - (SystemClock.elapsedRealtime() - s.timestamp / 1000).coerceAtLeast(0), name = ssid, vendorIes = ies))
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        val job = launch { while (true) { runCatching { wm.startScan() }; delay(30_000) } }
        awaitClose { job.cancel(); runCatching { context.unregisterReceiver(receiver) } }
    }

    val bluetoothOn: Boolean get() = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

}
