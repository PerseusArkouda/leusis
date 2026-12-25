package dev.leusis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.mcp.McpServer
import dev.leusis.app.voice.GeminiLiveCallManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class LeusisForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "leusis_mcp_channel"
        const val NOTIF_ID = 1001
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mcpServer: McpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        LeusisState.init(this)
        MemoryStore.init(this)
        SessionStore.init(this)
        VoiceTaskStore.init(this)
        ScheduledTaskStore.init(this)
        GeminiLiveCallManager.ensureInitialized(this)
        createChannel()
        serviceScope.launch {
            LeusisState.keepAwake.collect { enabled ->
                if (enabled) acquireLocks() else releaseLocks()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bindHost = if (LeusisState.tailscaleOnly.value) {
            val tsIp = LeusisState.getTailscaleIp()
            if (tsIp == null) {
                LeusisState.log("Tailscale-only bind enabled, but no Tailscale IP found. Server not started.")
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    buildNotification("no Tailscale IP"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
                LeusisState.setServerRunning(false)
                stopSelf()
                return START_NOT_STICKY
            }
            tsIp
        } else {
            "0.0.0.0"
        }

        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification("$bindHost:${LeusisState.port}"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )

        if (mcpServer == null) {
            try {
                mcpServer = McpServer(
                    port = LeusisState.port,
                    host = bindHost,
                    appContext = applicationContext
                ).apply { start() }
            } catch (e: Exception) {
                LeusisState.log("Failed to bind MCP server on $bindHost:${LeusisState.port}: ${e.message}")
                mcpServer = null
                LeusisState.setServerRunning(false)
                releaseLocks()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        val server = mcpServer
        mcpServer = null
        if (server != null) {
            Thread({ server.stop() }, "leusis-mcp-stop").start()
        }
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Synchronized
    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Leusis::McpWakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Leusis::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            LeusisState.log("Lock warning: ${e.message}")
        }
    }

    @Synchronized
    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Leusis MCP Server",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(endpointText: String): Notification {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = openIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Leusis MCP Server")
            .setContentText("Listening on $endpointText")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
        if (pi != null) {
            builder.setContentIntent(pi)
        }
        return builder.build()
    }
}
