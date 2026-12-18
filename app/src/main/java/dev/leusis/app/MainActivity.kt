package dev.leusis.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.leusis.app.core.LeusisState
import dev.leusis.app.service.LeusisForegroundService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LeusisState.init(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LeusisScreen()
                }
            }
        }
    }
}

@Composable
fun LeusisScreen() {
    val context = LocalContext.current
    val running by LeusisState.serverRunning.collectAsState()
    val a11y by LeusisState.accessibilityConnected.collectAsState()
    val orbState by LeusisState.orbState.collectAsState()
    val orbVisible by LeusisState.orbVisible.collectAsState()
    val logs by LeusisState.logs.collectAsState()
    var token by remember { mutableStateOf(LeusisState.authToken) }
    val ips = remember(running) { LeusisState.getDeviceIps() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Leusis MCP v0.2", style = MaterialTheme.typography.headlineMedium)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Accessibility: ${if (a11y) "CONNECTED" else "DISABLED"}  |  Orb: $orbState")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Floating Orb")
                    Switch(
                        checked = orbVisible,
                        onCheckedChange = { LeusisState.setOrbVisible(it) }
                    )
                    if (!a11y) {
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) {
                            Text("Enable A11y")
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("MCP Server: ${if (running) "RUNNING" else "STOPPED"}")
                ips.forEach { (label, ip) ->
                    Text(
                        "$label: http://$ip:${LeusisState.port}/mcp",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    "Token: ${token.take(12)}...",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val intent = Intent(context, LeusisForegroundService::class.java)
                        if (running) context.stopService(intent)
                        else context.startForegroundService(intent)
                    }) {
                        Text(if (running) "Stop Server" else "Start Server")
                    }
                    OutlinedButton(onClick = {
                        val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                        val text = "URL: http://$primaryIp:${LeusisState.port}/mcp\nBearer: $token"
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Leusis MCP", text))
                        LeusisState.log("Copied endpoint & token")
                    }) {
                        Text("Copy Info")
                    }
                    OutlinedButton(onClick = {
                        token = LeusisState.regenerateToken(context)
                    }) {
                        Text("New Token")
                    }
                }
            }
        }

        Text("Live Logs", style = MaterialTheme.typography.titleSmall)
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(logs) { line ->
                Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
