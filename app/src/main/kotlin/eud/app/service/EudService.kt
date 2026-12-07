package eud.app.service

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eud.app.EudApp
import eud.app.location.LocationTracker
import eud.app.radio.LinkState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service: keeps GPS, the radio link and position reporting running while the
 * phone is in a pocket with the screen off.
 */
class EudService : LifecycleService() {

    companion object {
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, EudService::class.java))
        fun stop(context: Context) = context.stopService(Intent(context, EudService::class.java))
    }

    private val repo by lazy { (application as EudApp).repo }
    private var started = false
    private var radioJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val notifier = Notifier(this)
        var type = 0
        if (Build.VERSION.SDK_INT >= 29) {
            if (has(Manifest.permission.ACCESS_FINE_LOCATION)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT))
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notifier.serviceNotification("Starting…"), type)
        if (!started) {
            started = true
            startWork(notifier)
        }
        return START_STICKY
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun startWork(notifier: Notifier) {
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            lifecycleScope.launch { LocationTracker(this@EudService).updates().collect { repo.updateLocation(it) } }
        }
        // Passive drone / emitter detection (Bluetooth + Wi-Fi listening).
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_SCAN))) {
            repo.startDetection(eud.app.detect.RfScanner(this))
        }
        // (Re)connect whenever the chosen radio changes.
        lifecycleScope.launch {
            repo.settings.flow.map { it.radioAddress }.distinctUntilChanged().collect { addr ->
                if (addr != null && (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT))) repo.radio.connect(addr)
                else repo.radio.disconnect()
            }
        }
        // Periodic position report.
        lifecycleScope.launch {
            while (true) {
                if (repo.linkState.value is LinkState.Connected) repo.sendPli()
                delay(repo.settings.value.pliIntervalSec.coerceAtLeast(15) * 1000L)
            }
        }
        // Keep the notification text current.
        lifecycleScope.launch {
            combine(repo.linkState, repo.team) { link, team ->
                val radio = when (link) {
                    is LinkState.Connected -> "Radio connected"
                    is LinkState.Connecting -> "Connecting to radio…"
                    LinkState.Configuring -> "Syncing with radio…"
                    is LinkState.Failed -> link.reason
                    LinkState.Idle -> "No radio selected"
                }
                "$radio · ${team.team.size} on team"
            }.distinctUntilChanged().collect {
                getSystemService(NotificationManager::class.java).notify(Notifier.ID_SERVICE, notifier.serviceNotification(it))
            }
        }
    }

    override fun onDestroy() {
        repo.radio.disconnect()
        super.onDestroy()
    }
}
