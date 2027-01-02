package dev.leusis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.TailscaleAlertEvent
import dev.leusis.app.core.TailscaleMonitor
import dev.leusis.app.core.TailscaleStatus
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.core.WatcherAlertEvent
import dev.leusis.app.core.WatcherStatus
import dev.leusis.app.mcp.McpServer
import dev.leusis.app.voice.GeminiLiveCallManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class LeusisForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "leusis_mcp_channel"
        const val CHANNEL_ALERTS_ID = "leusis_watcher_alerts"
        const val CHANNEL_TAILSCALE_ALERTS_ID = "leusis_tailscale_alerts"
        const val NOTIF_ID = 1001
        const val ALERT_NOTIF_ID = 1002
        const val TAILSCALE_ALERT_NOTIF_ID = 1003
        private const val TAILSCALE_PACKAGE = "com.tailscale.ipn"
        private const val TAILSCALE_POLL_INTERVAL_MS = 15_000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mcpServer: McpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var vpnNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var tailscalePollJob: Job? = null
    @Volatile
    private var currentEndpointText: String = ""
    @Volatile
    private var stoppedDueToMissingTailscale: Boolean = false

    override fun onCreate() {
        super.onCreate()
        LeusisState.init(this)
        MemoryStore.init(this)
        SessionStore.init(this)
        VoiceTaskStore.init(this)
        ScheduledTaskStore.init(this)
        GeminiLiveCallManager.ensureInitialized(this)
        ActiveCallGuard.startMonitoring(this, "foreground_service")
        createChannels()
        serviceScope.launch {
            LeusisState.keepAwake.collect { enabled ->
                if (enabled) acquireLocks() else releaseLocks()
            }
        }
        serviceScope.launch {
            LeusisState.offlineAlertsEnabled.collect { enabled ->
                if (!enabled) cancelOfflineAlert()
            }
        }
        serviceScope.launch {
            var seenInitial = false
            LeusisState.tailscaleOfflineAlertsEnabled.collect { enabled ->
                if (!enabled) {
                    cancelTailscaleOfflineAlert()
                } else if (TailscaleMonitor.state.value.status == TailscaleStatus.OFFLINE) {
                    postTailscaleOfflineAlert()
                } else if (seenInitial) {
                    checkTailscaleStatus(alertIfInitiallyOfflineOverride = true)
                }
                seenInitial = true
            }
        }
        serviceScope.launch {
            VoiceTaskStore.watcherState.collect { state ->
                updateForegroundNotification(state.status, TailscaleMonitor.state.value.status)
            }
        }
        serviceScope.launch {
            TailscaleMonitor.state.collect { tsState ->
                updateForegroundNotification(VoiceTaskStore.watcherState.value.status, tsState.status)
            }
        }
        serviceScope.launch {
            VoiceTaskStore.watcherEvents.collect { event ->
                when (event) {
                    is WatcherAlertEvent.WentOffline -> {
                        if (LeusisState.offlineAlertsEnabled.value) {
                            postOfflineAlert(event.profileLabel)
                        }
                    }
                    is WatcherAlertEvent.BackOnline -> {
                        cancelOfflineAlert()
                    }
                }
            }
        }
        serviceScope.launch {
            TailscaleMonitor.events.collect { event ->
                when (event) {
                    is TailscaleAlertEvent.WentOffline -> {
                        if (LeusisState.tailscaleOfflineAlertsEnabled.value) {
                            postTailscaleOfflineAlert()
                        }
                    }
                    is TailscaleAlertEvent.BackOnline -> {
                        cancelTailscaleOfflineAlert()
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bindHost = if (LeusisState.tailscaleOnly.value) {
            val tsIp = LeusisState.getTailscaleIp()
            if (tsIp == null) {
                LeusisState.log("Tailscale-only bind enabled, but no Tailscale IP found. Server not started.")
                stoppedDueToMissingTailscale = true
                TailscaleMonitor.markOfflineNow(emitEvent = false)
                if (LeusisState.tailscaleOfflineAlertsEnabled.value) {
                    postTailscaleOfflineAlert()
                }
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
            stoppedDueToMissingTailscale = false
            LeusisState.markTailscaleSeen(this)
            tsIp
        } else {
            stoppedDueToMissingTailscale = false
            "0.0.0.0"
        }

        currentEndpointText = "$bindHost:${LeusisState.port}"
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(
                currentEndpointText,
                VoiceTaskStore.watcherState.value.status,
                TailscaleMonitor.state.value.status
            ),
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
        startTailscaleMonitoring()
        return START_STICKY
    }

    override fun onDestroy() {
        ActiveCallGuard.stopMonitoring("foreground_service")
        stopTailscaleMonitoring()
        TailscaleMonitor.cancelPendingChecks()
        serviceScope.cancel()
        currentEndpointText = ""
        cancelOfflineAlert()
        if (!stoppedDueToMissingTailscale) {
            cancelTailscaleOfflineAlert()
        }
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

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        val serverChannel = NotificationChannel(
            CHANNEL_ID,
            "Leusis MCP Server",
            NotificationManager.IMPORTANCE_LOW
        )
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS_ID,
            "Leusis Watcher Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when the PC or Antigravity watcher disconnects"
            enableVibration(true)
        }
        val tailscaleChannel = NotificationChannel(
            CHANNEL_TAILSCALE_ALERTS_ID,
            "Leusis Tailscale Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when Tailscale VPN disconnects"
            enableVibration(true)
        }
        nm.createNotificationChannel(serverChannel)
        nm.createNotificationChannel(alertsChannel)
        nm.createNotificationChannel(tailscaleChannel)
    }

    private fun startTailscaleMonitoring() {
        if (vpnNetworkCallback == null) {
            val cm = getSystemService(ConnectivityManager::class.java)
            if (cm != null) {
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        serviceScope.launch { checkTailscaleStatus() }
                    }

                    override fun onLost(network: Network) {
                        serviceScope.launch { checkTailscaleStatus() }
                    }

                    override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                        serviceScope.launch { checkTailscaleStatus() }
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        serviceScope.launch { checkTailscaleStatus() }
                    }
                }
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                runCatching {
                    cm.registerNetworkCallback(request, callback)
                    vpnNetworkCallback = callback
                }.onFailure { e ->
                    LeusisState.log("Tailscale network callback warning: ${e.message}")
                }
            }
        }
        if (tailscalePollJob?.isActive != true) {
            tailscalePollJob = serviceScope.launch {
                while (true) {
                    checkTailscaleStatus()
                    delay(TAILSCALE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun stopTailscaleMonitoring() {
        tailscalePollJob?.cancel()
        tailscalePollJob = null
        val cb = vpnNetworkCallback
        vpnNetworkCallback = null
        if (cb != null) {
            runCatching {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            }
        }
    }

    private fun isTailscaleAppInstalled(): Boolean {
        return runCatching {
            packageManager.getLaunchIntentForPackage(TAILSCALE_PACKAGE) != null
        }.getOrDefault(false)
    }

    private fun checkTailscaleStatus(alertIfInitiallyOfflineOverride: Boolean? = null) {
        val tsIp = LeusisState.getTailscaleIp()
        if (tsIp != null) {
            LeusisState.markTailscaleSeen(this)
        }
        val shouldAlertInitially = alertIfInitiallyOfflineOverride
            ?: (LeusisState.tailscaleOnly.value || LeusisState.tailscaleEverSeen || isTailscaleAppInstalled())
        TailscaleMonitor.onSample(tsIp, alertIfInitiallyOffline = shouldAlertInitially)
    }

    private fun updateForegroundNotification(
        watcherStatus: WatcherStatus,
        tailscaleStatus: TailscaleStatus
    ) {
        val endpoint = currentEndpointText
        if (endpoint.isNotEmpty() && mcpServer != null) {
            runCatching {
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIF_ID, buildNotification(endpoint, watcherStatus, tailscaleStatus))
            }
        }
    }

    private fun launchTailscalePendingIntent(requestCode: Int): PendingIntent? {
        val openIntent = runCatching {
            packageManager.getLaunchIntentForPackage(TAILSCALE_PACKAGE)
        }.getOrNull()?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return openIntent?.let {
            PendingIntent.getActivity(
                this,
                requestCode,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun launchAppPendingIntent(requestCode: Int): PendingIntent? {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return openIntent?.let {
            PendingIntent.getActivity(
                this,
                requestCode,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun isGreekUi(): Boolean {
        return Locale.getDefault().language.equals("el", ignoreCase = true) ||
            LeusisState.resolveGeminiLanguageTag().startsWith("el", ignoreCase = true)
    }

    private fun postOfflineAlert(profileLabel: String) {
        val label = profileLabel.ifBlank { "PC Watcher" }
        val greek = isGreekUi()
        val title = if (greek) "$label είναι offline" else "$label is offline"
        val body = if (greek) {
            "Η σύνδεση με τον watcher διακόπηκε. Έλεγξε τον υπολογιστή ή το Antigravity."
        } else {
            "PC watcher disconnected. Check your computer or agent watcher."
        }
        val builder = Notification.Builder(this, CHANNEL_ALERTS_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setAutoCancel(true)
        launchAppPendingIntent(2)?.let { builder.setContentIntent(it) }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(ALERT_NOTIF_ID, builder.build())
        }
        LeusisState.showStatusPill(if (greek) "⚠️ $label offline" else "⚠️ $label offline")
    }

    private fun cancelOfflineAlert() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(ALERT_NOTIF_ID)
        }
    }

    private fun postTailscaleOfflineAlert() {
        val greek = isGreekUi()
        val title = if (greek) "Το Tailscale είναι offline" else "Tailscale is offline"
        val body = if (greek) {
            "Η σύνδεση Tailscale VPN διακόπηκε. Άνοιξε το Tailscale για να επανασυνδεθείς."
        } else {
            "Tailscale VPN disconnected. Open Tailscale to reconnect."
        }
        val builder = Notification.Builder(this, CHANNEL_TAILSCALE_ALERTS_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setAutoCancel(true)
        val tailscaleIntent = launchTailscalePendingIntent(3)
        val tapIntent = tailscaleIntent ?: launchAppPendingIntent(4)
        tapIntent?.let { builder.setContentIntent(it) }
        tailscaleIntent?.let { tsPi ->
            val actionLabel = if (greek) "Άνοιγμα Tailscale" else "Open Tailscale"
            builder.addAction(
                Notification.Action.Builder(null, actionLabel, tsPi).build()
            )
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(TAILSCALE_ALERT_NOTIF_ID, builder.build())
        }
        LeusisState.showStatusPill("⚠️ Tailscale offline")
    }

    private fun cancelTailscaleOfflineAlert() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancel(TAILSCALE_ALERT_NOTIF_ID)
        }
    }

    private fun buildNotification(
        endpointText: String,
        watcherStatus: WatcherStatus = WatcherStatus.NEVER_CONNECTED,
        tailscaleStatus: TailscaleStatus = TailscaleStatus.UNKNOWN
    ): Notification {
        val parts = mutableListOf("Listening on $endpointText")
        when (watcherStatus) {
            WatcherStatus.ONLINE -> parts.add("Watcher online")
            WatcherStatus.OFFLINE -> parts.add("Watcher offline")
            WatcherStatus.NEVER_CONNECTED -> Unit
        }
        if (tailscaleStatus == TailscaleStatus.OFFLINE) {
            parts.add("Tailscale offline")
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Leusis MCP Server")
            .setContentText(parts.joinToString(" · "))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
        launchAppPendingIntent(0)?.let { builder.setContentIntent(it) }
        return builder.build()
    }
}
