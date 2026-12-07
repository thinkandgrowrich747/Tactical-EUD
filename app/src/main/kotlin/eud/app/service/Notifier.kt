package eud.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import eud.app.R
import eud.app.ui.MainActivity
import eud.core.model.ChatMessage
import eud.core.model.SosAlert

class Notifier(private val context: Context) {
    companion object {
        const val CH_STATUS = "status"
        const val CH_SOS = "sos"
        const val CH_CHAT = "chat"
        const val CH_DETECT = "detect"
        const val ID_SERVICE = 1
    }

    init {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Radio link", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_CHAT, "Team chat", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_DETECT, "Drone, aircraft and tracker alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true); vibrationPattern = longArrayOf(0, 300, 200, 300)
        })
        nm.createNotificationChannel(NotificationChannel(CH_SOS, "SOS alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 300, 800, 300, 800)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            setBypassDnd(true)
        })
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun serviceNotification(text: String): Notification =
        NotificationCompat.Builder(context, CH_STATUS)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Tactical EUD")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp())
            .build()

    private fun canPost() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    fun sos(a: SosAlert) {
        if (!canPost()) return
        NotificationManagerCompat.from(context).notify(1000 + (a.fromNode % 1000).toInt(),
            NotificationCompat.Builder(context, CH_SOS)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("SOS from ${a.callsign}")
                .setContentText(a.note.ifBlank { "Open the map to see their location" })
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build())
    }

    private var detectId = 3000

    @android.annotation.SuppressLint("MissingPermission")
    fun detection(e: eud.core.detect.ActivityEvent) {
        if (!canPost()) return
        val title = when (e.kind) {
            eud.core.detect.ActivityEvent.Kind.TRACKER_FOLLOWING -> "Possible tracker following you"
            eud.core.detect.ActivityEvent.Kind.DRONE_TEAM -> "Teammate spotted a drone"
            eud.core.detect.ActivityEvent.Kind.AIRCRAFT_LOW -> "Low aircraft nearby"
            else -> "Drone detected"
        }
        NotificationManagerCompat.from(context).notify(detectId++,
            NotificationCompat.Builder(context, CH_DETECT)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(e.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(e.text))
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build())
    }

    @android.annotation.SuppressLint("MissingPermission")
    fun chat(m: ChatMessage) {
        if (!canPost()) return
        NotificationManagerCompat.from(context).notify(2000,
            NotificationCompat.Builder(context, CH_CHAT)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(m.fromName)
                .setContentText(m.text)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build())
    }
}
