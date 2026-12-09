package com.syncit.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class TorForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "syncit_proxy_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "com.syncit.proxy.START"
        const val ACTION_ROTATE = "com.syncit.proxy.ROTATE"
        const val ACTION_STOP_ALL = "com.syncit.proxy.STOP_ALL"

        @Volatile var isServiceRunning: Boolean = false
        @Volatile var activeWebPort: Int = 8080
    }

    private lateinit var manager: IPChangerManager
    private lateinit var telnetApi: TelnetApiServer
    private lateinit var webServer: LocalWebServer
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        manager = IPChangerManager(applicationContext)
        telnetApi = TelnetApiServer(manager)
        webServer = LocalWebServer(applicationContext, manager)
        activeWebPort = manager.settings.getWebPort()

        manager.onStatusChanged = { updateNotification() }

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SyncITProxy::DaemonLock").apply {
            setReferenceCounted(false)
            acquire()
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        telnetApi.start()
        webServer.start()
        isServiceRunning = true

        if (manager.settings.isAutoStart()) {
            val (ok, _) = manager.startTor()
            if (ok) manager.startChanger()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ROTATE -> {
                Thread { manager.rotateAllNow(null) }.start()
            }
            ACTION_STOP_ALL -> {
                manager.stopTor()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        isServiceRunning = false
        manager.stopTor()
        telnetApi.stop()
        webServer.stop()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "SyncIT Proxy Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps local Tor SOCKS5 proxy instances and IP rotation active"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val rotateIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TorForegroundService::class.java).setAction(ACTION_ROTATE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, TorForegroundService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("SyncIT Proxy")
            .setContentText(manager.getNotificationSummary())
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "New IP", rotateIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
    }
}
