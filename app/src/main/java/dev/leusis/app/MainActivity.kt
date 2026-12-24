package dev.leusis.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.core.content.ContextCompat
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
    val ttsEnabled by LeusisState.ttsEnabled.collectAsState()
    val subtitlesEnabled by LeusisState.subtitlesEnabled.collectAsState()
    val logs by LeusisState.logs.collectAsState()

    var token by remember { mutableStateOf(LeusisState.authToken) }
    var webhookUrl by remember { mutableStateOf(LeusisState.voiceWebhookUrl) }
    var webhookAuth by remember { mutableStateOf(LeusisState.voiceWebhookAuth) }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        LeusisState.log(if (granted) "Mic permission granted" else "Mic permission denied")
    }

    val ips = remember(running) { LeusisState.getDeviceIps() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Leusis MCP v0.3", style = MaterialTheme.typography.headlineSmall)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A11y: ${if (a11y) "ON" else "OFF"} | Orb: $orbState | Mic: ${if (micGranted) "ON" else "OFF"}")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Orb")
                    Switch(checked = orbVisible, onCheckedChange = { LeusisState.setOrbVisible(it) })
                    if (!a11y) {
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) { Text("A11y") }
                    }
                    if (!micGranted) {
                        Button(onClick = {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }) { Text("Mic") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("MCP Server: ${if (running) "RUNNING" else "STOPPED"}")
                ips.forEach { (label, ip) ->
                    Text(
                        "$label: http://$ip:${LeusisState.port}/mcp",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val intent = Intent(context, LeusisForegroundService::class.java)
                        if (running) context.stopService(intent)
                        else context.startForegroundService(intent)
                    }) {
                        Text(if (running) "Stop" else "Start")
                    }
                    OutlinedButton(onClick = {
                        val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                        val text = "URL: http://$primaryIp:${LeusisState.port}/mcp\nBearer: $token"
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Leusis MCP", text))
                        LeusisState.log("Copied endpoint & token")
                    }) { Text("Copy") }
                    OutlinedButton(onClick = {
                        token = LeusisState.regenerateToken(context)
                    }) { Text("New Token") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Voice Webhook (Tap Orb to Speak)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = webhookUrl,
                    onValueChange = { webhookUrl = it },
                    label = { Text("Webhook URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = webhookAuth,
                    onValueChange = { webhookAuth = it },
                    label = { Text("Authorization Header (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("TTS")
                    Switch(
                        checked = ttsEnabled,
                        onCheckedChange = {
                            LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, it, subtitlesEnabled)
                        }
                    )
                    Text("Subtitles")
                    Switch(
                        checked = subtitlesEnabled,
                        onCheckedChange = {
                            LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, ttsEnabled, it)
                        }
                    )
                    Button(onClick = {
                        LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, ttsEnabled, subtitlesEnabled)
                    }) { Text("Save") }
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
