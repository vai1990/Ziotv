package com.example.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ServerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping the embedded PlusTV HTTP playlist & stream proxy server alive
 * so VLC Player on a PC on the same Wi-Fi / Mobile Hotspot can stream reliably even when
 * the phone screen locks.
 */
class LocalPlaylistServerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var httpServer: PlaylistHttpServer? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopLocalServer()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                httpServer?.refreshIpAndChannels()
                if (LocalServerState.state.value.isRunning) {
                    updateNotification()
                }
                return START_STICKY
            }
            else -> {
                val port = intent?.getIntExtra(EXTRA_PORT, ServerUiState.DEFAULT_PORT)
                    ?: ServerUiState.DEFAULT_PORT
                startAsForeground(buildNotification("Starting playlist server…"))
                startLocalServer(port)
                return START_STICKY
            }
        }
    }

    private fun startLocalServer(preferredPort: Int) {
        if (httpServer != null && LocalServerState.state.value.isRunning) {
            httpServer?.refreshIpAndChannels()
            updateNotification()
            return
        }

        LocalServerState.update { it.copy(isStarting = true, errorMessage = null) }
        acquireWifiLock()

        serviceScope.launch {
            try {
                val server = PlaylistHttpServer(applicationContext)
                httpServer = server
                server.start(preferredPort)
                updateNotification()
            } catch (e: Exception) {
                LocalServerState.update {
                    it.copy(
                        isRunning = false,
                        isStarting = false,
                        errorMessage = e.localizedMessage ?: "Failed to start local server",
                    )
                }
                releaseWifiLock()
                stopSelf()
            }
        }
    }

    private fun stopLocalServer() {
        httpServer?.destroy()
        httpServer = null
        releaseWifiLock()
        LocalServerState.update {
            it.copy(isRunning = false, isStarting = false)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        runCatching {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager?.createWifiLock(lockMode, "PlusTV:PlaylistServerLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
        wifiLock = null
    }

    private fun startAsForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun updateNotification() {
        val s = LocalServerState.state.value
        val contentText = if (s.isRunning) {
            "VLC URL: ${s.vlcPlaylistUrl}"
        } else {
            getString(R.string.server_stopped)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

        val openIntent = Intent(this, ServerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            pendingFlags,
        )

        val stopIntent = Intent(this, LocalPlaylistServerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            101,
            stopIntent,
            pendingFlags,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.server_notif_title))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.server_notif_stop), stopPending)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.server_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.server_subtitle)
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopLocalServer()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "plustv_playlist_server"
        private const val NOTIFICATION_ID = 4080
        const val ACTION_START = "com.example.server.ACTION_START"
        const val ACTION_STOP = "com.example.server.ACTION_STOP"
        const val ACTION_REFRESH = "com.example.server.ACTION_REFRESH"
        const val EXTRA_PORT = "extra_port"

        fun startServer(context: Context, port: Int = ServerUiState.DEFAULT_PORT) {
            val intent = Intent(context, LocalPlaylistServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, LocalPlaylistServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun refreshServer(context: Context) {
            val intent = Intent(context, LocalPlaylistServerService::class.java).apply {
                action = ACTION_REFRESH
            }
            context.startService(intent)
        }
    }
}
