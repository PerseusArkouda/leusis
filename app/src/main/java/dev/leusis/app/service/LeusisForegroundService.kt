package dev.leusis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import dev.leusis.app.core.LeusisState
import dev.leusis.app.mcp.McpServer

class LeusisForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "leusis_mcp_channel"
        const val NOTIF_ID = 1001
    }

    private var mcpServer: McpServer? = null

    override fun onCreate() {
        super.onCreate()
        LeusisState.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        if (mcpServer == null) {
            mcpServer = McpServer(LeusisState.port).apply { start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        mcpServer?.stop()
        mcpServer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Leusis MCP Server",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Leusis MCP Server")
            .setContentText("Listening on port ${LeusisState.port}")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }
}
