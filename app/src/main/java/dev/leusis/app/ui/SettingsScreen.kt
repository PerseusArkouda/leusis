package dev.leusis.app.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BlurCircular
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.BuildConfig
import dev.leusis.app.core.AppUpdater
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import dev.leusis.app.core.UpdatePhase

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    a11y: Boolean,
    orbVisible: Boolean,
    orbState: OrbState,
    isPaused: Boolean,
    micGranted: Boolean,
    contactsGranted: Boolean,
    phoneStateGranted: Boolean,
    notifGranted: Boolean,
    tailscaleOnly: Boolean,
    keepAwake: Boolean,
    keepScreenOn: Boolean,
    yoloMode: Boolean,
    onRequestMic: () -> Unit,
    onRequestContacts: () -> Unit,
    onRequestPhoneState: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenGuides: () -> Unit,
    onRerunOnboarding: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val geminiKeyConfigured by LeusisState.geminiKeyConfigured.collectAsState()
    val geminiVoice by LeusisState.geminiVoice.collectAsState()
    val geminiLanguage by LeusisState.geminiLanguage.collectAsState()
    val autoUpdateCheck by LeusisState.autoUpdateCheck.collectAsState()
    val offlineAlertsEnabled by LeusisState.offlineAlertsEnabled.collectAsState()
    val tailscaleOfflineAlertsEnabled by LeusisState.tailscaleOfflineAlertsEnabled.collectAsState()
    val updateState by AppUpdater.state.collectAsState()
    var geminiKeyDraft by remember { mutableStateOf(LeusisState.geminiApiKey) }
    var showGeminiKey by remember { mutableStateOf(false) }
    var showYoloConfirm by remember { mutableStateOf(false) }
    var showUpdateNotes by remember { mutableStateOf(false) }

    val settingsUpdate = updateState.available
    if (showUpdateNotes && settingsUpdate != null) {
        AlertDialog(
            onDismissRequest = { showUpdateNotes = false },
            containerColor = LeusisColors.SurfaceCard,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = settingsUpdate.title,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary
                    )
                    Text(
                        text = "${settingsUpdate.tagName} · ${AppUpdater.formatBytes(settingsUpdate.apkSizeBytes)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = LeusisColors.AccentCyan
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = settingsUpdate.releaseNotes.ifBlank { "No release notes provided." },
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = LeusisColors.TextSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUpdateNotes = false
                        if (updateState.phase == UpdatePhase.READY_TO_INSTALL) {
                            AppUpdater.installDownloadedApk(context)
                        } else {
                            AppUpdater.downloadAndInstall(context)
                        }
                    },
                    enabled = updateState.phase != UpdatePhase.DOWNLOADING,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentCyan,
                        contentColor = Color(0xFF042029)
                    )
                ) {
                    Text(
                        text = if (updateState.phase == UpdatePhase.READY_TO_INSTALL) "Install APK" else "Download & Install",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateNotes = false }) {
                    Text("Close", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    if (showYoloConfirm) {
        AlertDialog(
            onDismissRequest = { showYoloConfirm = false },
            containerColor = LeusisColors.SurfaceCard,
            title = {
                Text(
                    text = "Enable YOLO Mode?",
                    fontWeight = FontWeight.SemiBold,
                    color = LeusisColors.AccentRed
                )
            },
            text = {
                Text(
                    text = "This disables Leusis's built-in safety guardrails:\n" +
                        "• Agents can inspect, tap, and launch banking, financial, wallet, crypto, and 2FA/password apps.\n" +
                        "• Password fields are no longer redacted in UI trees.\n" +
                        "• Approve/Deny confirmations on Send, Pay, Call, Delete, and Checkout buttons are skipped.\n\n" +
                        "Only enable this if you fully trust your connected agents.",
                    fontSize = 12.sp,
                    color = LeusisColors.TextSecondary,
                    lineHeight = 17.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        LeusisState.setYoloMode(context, true)
                        showYoloConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentRed,
                        contentColor = Color.White
                    )
                ) {
                    Text("Enable YOLO", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showYoloConfirm = false }) {
                    Text("Cancel", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = LeusisColors.TextPrimary
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = LeusisColors.TextPrimary
            )
        }
        HorizontalDivider(color = LeusisColors.BorderSubtle)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SectionLabel("GEMINI LIVE VOICE (BYOK)")
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = LeusisColors.SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (geminiKeyConfigured) LeusisColors.AccentEmerald.copy(alpha = 0.4f) else LeusisColors.BorderSubtle
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "In-App Voice Calling",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.TextPrimary
                            )
                            Surface(
                                color = (if (geminiKeyConfigured) LeusisColors.AccentEmerald else LeusisColors.TextMuted).copy(alpha = 0.14f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = if (geminiKeyConfigured) "Configured ✓" else "Not set",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (geminiKeyConfigured) LeusisColors.AccentEmerald else LeusisColors.TextMuted
                                )
                            }
                        }

                        OutlinedTextField(
                            value = geminiKeyDraft,
                            onValueChange = { geminiKeyDraft = it },
                            label = { Text("Gemini API Key (AI Studio)", fontSize = 11.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            visualTransformation = if (showGeminiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showGeminiKey = !showGeminiKey }) {
                                    Icon(
                                        imageVector = if (showGeminiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = if (showGeminiKey) "Hide key" else "Show key",
                                        tint = LeusisColors.TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = LeusisColors.AccentCyan,
                                unfocusedBorderColor = LeusisColors.BorderSubtle,
                                focusedContainerColor = LeusisColors.SurfaceInner,
                                unfocusedContainerColor = LeusisColors.SurfaceInner
                            ),
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = LeusisColors.TextPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { LeusisState.setGeminiApiKey(context, geminiKeyDraft) },
                                shape = RoundedCornerShape(9.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.height(34.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LeusisColors.AccentCyan,
                                    contentColor = Color(0xFF042029)
                                )
                            ) {
                                Text("Save Key", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            if (geminiKeyConfigured || geminiKeyDraft.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        geminiKeyDraft = ""
                                        LeusisState.setGeminiApiKey(context, "")
                                    },
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text("Clear", fontSize = 12.sp, color = LeusisColors.LogError)
                                }
                            }
                        }

                        Text(
                            text = "Voice",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = LeusisColors.TextSecondary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LeusisState.GEMINI_PRESET_VOICES.forEach { voice ->
                                val selected = geminiVoice == voice
                                FilterChip(
                                    selected = selected,
                                    onClick = { LeusisState.setGeminiVoice(context, voice) },
                                    label = { Text(voice, fontSize = 11.5.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LeusisColors.AccentCyan.copy(alpha = 0.2f),
                                        selectedLabelColor = LeusisColors.AccentCyan
                                    )
                                )
                            }
                        }

                        Text(
                            text = "Language",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = LeusisColors.TextSecondary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LeusisState.GEMINI_LANGUAGE_OPTIONS.forEach { (tag, label) ->
                                val selected = geminiLanguage == tag
                                FilterChip(
                                    selected = selected,
                                    onClick = { LeusisState.setGeminiLanguage(context, tag) },
                                    label = { Text(label, fontSize = 11.5.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LeusisColors.AccentCyan.copy(alpha = 0.2f),
                                        selectedLabelColor = LeusisColors.AccentCyan
                                    )
                                )
                            }
                        }

                        Text(
                            text = "One shared BYOK key for all profiles — powers in-app Live Calls without Linphone. Free tier supported at aistudio.google.com.",
                            fontSize = 10.5.sp,
                            color = LeusisColors.TextMuted,
                            lineHeight = 14.sp
                        )
                    }
                }
            }

            item {
                SectionLabel("NETWORK & POWER")
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = LeusisColors.SurfaceCard,
                    border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingToggleRow(
                            title = "Tailscale only",
                            subtitle = "Expose MCP only on 100.x Tailscale VPN (invisible on Wi-Fi/LAN; restart to apply)",
                            checked = tailscaleOnly,
                            onCheckedChange = { LeusisState.setTailscaleOnly(context, it) }
                        )
                        HorizontalDivider(color = LeusisColors.BorderSubtle)
                        SettingToggleRow(
                            title = "Keep awake",
                            subtitle = "Hold CPU & low-latency Wi-Fi lock",
                            checked = keepAwake,
                            onCheckedChange = { LeusisState.setKeepAwake(context, it) }
                        )
                        HorizontalDivider(color = LeusisColors.BorderSubtle)
                        SettingToggleRow(
                            title = "Keep screen on",
                            subtitle = "Prevent display from sleeping while active",
                            checked = keepScreenOn,
                            onCheckedChange = { LeusisState.setKeepScreenOn(context, it) }
                        )
                        HorizontalDivider(color = LeusisColors.BorderSubtle)
                        SettingToggleRow(
                            title = "Offline watcher alerts",
                            subtitle = "Notify when PC / Antigravity watcher disconnects",
                            checked = offlineAlertsEnabled,
                            onCheckedChange = { LeusisState.setOfflineAlertsEnabled(context, it) }
                        )
                        HorizontalDivider(color = LeusisColors.BorderSubtle)
                        SettingToggleRow(
                            title = "Tailscale offline alerts",
                            subtitle = "Notify when Tailscale VPN disconnects",
                            checked = tailscaleOfflineAlertsEnabled,
                            onCheckedChange = { LeusisState.setTailscaleOfflineAlertsEnabled(context, it) }
                        )
                    }
                }
            }

            item {
                SectionLabel("SAFETY & GUARDRAILS")
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = LeusisColors.SurfaceCard,
                    border = BorderStroke(1.dp, LeusisColors.AccentEmerald.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "Active phone call lock",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.TextPrimary
                            )
                            Text(
                                text = "Always blocks all MCP actions, voice commands, scheduled triggers, and calls while a phone or VoIP call is active (not bypassed by YOLO Mode).",
                                fontSize = 11.5.sp,
                                lineHeight = 15.5.sp,
                                color = LeusisColors.TextSecondary
                            )
                        }
                        Surface(
                            color = LeusisColors.AccentEmerald.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Always ON",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.AccentEmerald
                            )
                        }
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = if (yoloMode) LeusisColors.AccentRed.copy(alpha = 0.08f) else LeusisColors.SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (yoloMode) LeusisColors.AccentRed.copy(alpha = 0.45f) else LeusisColors.BorderSubtle
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        SettingToggleRow(
                            title = "YOLO Mode (Disable Guardrails)",
                            subtitle = if (yoloMode) {
                                "Guardrails OFF — banking/2FA blocks, password redaction & Send/Pay/Call confirmations are disabled"
                            } else {
                                "Guardrails ON — blocks banking/2FA apps, redacts passwords & confirms Send/Pay/Call/Delete taps"
                            },
                            checked = yoloMode,
                            onCheckedChange = { wantEnable ->
                                if (wantEnable) {
                                    showYoloConfirm = true
                                } else {
                                    LeusisState.setYoloMode(context, false)
                                }
                            }
                        )
                    }
                }
            }

            item {
                SectionLabel("SYSTEM & PERMISSIONS")
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatusTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.AccessibilityNew,
                            title = "Accessibility",
                            statusText = if (a11y) "Active" else "Enable",
                            isPositive = a11y,
                            onClick = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        )
                        StatusTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.BlurCircular,
                            title = "Floating Orb",
                            statusText = if (orbVisible) orbState.name else "Hidden",
                            isPositive = orbVisible && !isPaused,
                            accentOverride = if (isPaused) LeusisColors.AccentRed else if (orbVisible) LeusisColors.AccentCyan else LeusisColors.TextMuted,
                            onClick = { LeusisState.setOrbVisible(!orbVisible) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatusTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.Mic,
                            title = "Microphone",
                            statusText = if (micGranted) "Granted" else "Grant",
                            isPositive = micGranted,
                            onClick = { if (!micGranted) onRequestMic() }
                        )
                        StatusTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.Contacts,
                            title = "Contacts",
                            statusText = if (contactsGranted) "Granted" else "Grant",
                            isPositive = contactsGranted,
                            onClick = { if (!contactsGranted) onRequestContacts() }
                        )
                    }
                    StatusTile(
                        modifier = Modifier.fillMaxWidth(),
                        icon = Icons.Rounded.PhoneInTalk,
                        title = "Phone Call Guard",
                        statusText = if (phoneStateGranted) "Enhanced (Telecom + Audio)" else "Auto (Tap for Telecom)",
                        isPositive = true,
                        accentOverride = if (phoneStateGranted) LeusisColors.AccentEmerald else LeusisColors.AccentCyan,
                        onClick = { if (!phoneStateGranted) onRequestPhoneState() }
                    )

                    if (!notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onRequestNotifications),
                            shape = RoundedCornerShape(14.dp),
                            color = LeusisColors.AccentAmber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, LeusisColors.AccentAmber.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = LeusisColors.AccentAmber,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Enable Notifications to show foreground server status",
                                    fontSize = 12.5.sp,
                                    color = LeusisColors.AccentAmber,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            item {
                SectionLabel("SETUP & GUIDES")
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenGuides,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = null,
                            tint = LeusisColors.AccentCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Quick Guides", fontSize = 12.sp, color = LeusisColors.TextPrimary)
                    }
                    Button(
                        onClick = onRerunOnboarding,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LeusisColors.AccentCyan.copy(alpha = 0.16f),
                            contentColor = LeusisColors.AccentCyan
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RocketLaunch,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Setup Wizard", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            item {
                SectionLabel("APP UPDATES")
            }

            item {
                val info = updateState.available
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = LeusisColors.SurfaceInner,
                    border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    tint = if (info != null) LeusisColors.AccentCyan else LeusisColors.TextSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = "Leusis MCP v${BuildConfig.VERSION_NAME}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = LeusisColors.TextPrimary
                                )
                            }
                            Text(
                                text = "Streamable HTTP (2025-03-26 / 2024-11-05) · 24 tools",
                                fontSize = 11.sp,
                                color = LeusisColors.TextMuted
                            )
                        }

                        val statusText = when (updateState.phase) {
                            UpdatePhase.CHECKING -> "Checking GitHub Releases…"
                            UpdatePhase.UP_TO_DATE -> "You're on the latest version ✓"
                            UpdatePhase.AVAILABLE -> if (info != null) {
                                "New version ${info.tagName} available (${AppUpdater.formatBytes(info.apkSizeBytes)})"
                            } else {
                                "Update available"
                            }
                            UpdatePhase.DOWNLOADING -> if (info != null) {
                                "Downloading ${info.tagName}… ${updateState.downloadProgress}%"
                            } else {
                                "Downloading update… ${updateState.downloadProgress}%"
                            }
                            UpdatePhase.READY_TO_INSTALL -> if (updateState.needsInstallPermission) {
                                "${info?.tagName ?: "Update"} ready — allow installs from Leusis"
                            } else {
                                "${info?.tagName ?: "Update"} ready to install"
                            }
                            UpdatePhase.ERROR -> updateState.errorMessage ?: "Update failed"
                            UpdatePhase.IDLE -> "Checks GitHub Releases automatically"
                        }
                        val statusColor = when (updateState.phase) {
                            UpdatePhase.AVAILABLE, UpdatePhase.READY_TO_INSTALL, UpdatePhase.DOWNLOADING -> LeusisColors.AccentCyan
                            UpdatePhase.UP_TO_DATE -> LeusisColors.AccentEmerald
                            UpdatePhase.ERROR -> LeusisColors.AccentAmber
                            else -> LeusisColors.TextSecondary
                        }
                        Text(
                            text = statusText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = statusColor
                        )

                        if (updateState.phase == UpdatePhase.DOWNLOADING) {
                            LinearProgressIndicator(
                                progress = { (updateState.downloadProgress / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = LeusisColors.AccentCyan,
                                trackColor = LeusisColors.SurfaceCard
                            )
                        }

                        HorizontalDivider(color = LeusisColors.BorderSubtle)

                        SettingToggleRow(
                            title = "Auto-check updates on launch",
                            subtitle = "Checks GitHub Releases every 6 hours",
                            checked = autoUpdateCheck,
                            onCheckedChange = { LeusisState.setAutoUpdateCheck(context, it) }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { AppUpdater.checkForUpdates(context, manual = true) },
                                enabled = updateState.phase != UpdatePhase.CHECKING &&
                                    updateState.phase != UpdatePhase.DOWNLOADING,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, LeusisColors.BorderSubtle),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Check Now", fontSize = 12.sp, color = LeusisColors.TextPrimary)
                            }
                            if (updateState.phase == UpdatePhase.AVAILABLE && info != null) {
                                Button(
                                    onClick = { AppUpdater.downloadAndInstall(context) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = LeusisColors.AccentCyan,
                                        contentColor = Color(0xFF042029)
                                    )
                                ) {
                                    Text("Download & Install", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                TextButton(
                                    onClick = { showUpdateNotes = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text("Notes", fontSize = 12.sp, color = LeusisColors.AccentCyan)
                                }
                            } else if (updateState.phase == UpdatePhase.READY_TO_INSTALL && info != null) {
                                Button(
                                    onClick = { AppUpdater.installDownloadedApk(context) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = LeusisColors.AccentEmerald,
                                        contentColor = Color(0xFF042029)
                                    )
                                ) {
                                    Text("Install APK", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else if (updateState.phase == UpdatePhase.ERROR) {
                                TextButton(
                                    onClick = { AppUpdater.openReleasePage(context) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text("GitHub", fontSize = 12.sp, color = LeusisColors.AccentCyan)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
