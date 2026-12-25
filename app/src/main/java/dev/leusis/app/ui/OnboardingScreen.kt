package dev.leusis.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.BuildConfig
import dev.leusis.app.core.AgentProfile
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.ProfileClientType
import dev.leusis.app.core.ProfileConfigFormatter
import dev.leusis.app.core.SetupPlatform

private fun openOrInstallTailscale(context: android.content.Context) {
    val launch = context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")
    if (launch != null) {
        context.startActivity(launch)
        return
    }
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.tailscale.ipn"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.tailscale.ipn"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnboardingScreen(
    a11y: Boolean,
    micGranted: Boolean,
    contactsGranted: Boolean,
    notifGranted: Boolean,
    ips: List<Pair<String, String>>,
    tailscaleOnly: Boolean,
    keepAwake: Boolean,
    profiles: List<AgentProfile>,
    activeProfileId: String,
    token: String,
    onRefreshIps: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestContacts: () -> Unit,
    onRequestNotifications: () -> Unit,
    onSelectProfile: (AgentProfile) -> Unit,
    onShowMessage: (String) -> Unit,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var acceptedTerms by rememberSaveable { mutableStateOf(false) }
    var platform by rememberSaveable { mutableStateOf(SetupPlatform.WINDOWS) }
    val geminiKeyConfigured by LeusisState.geminiKeyConfigured.collectAsState()
    val geminiVoice by LeusisState.geminiVoice.collectAsState()
    val geminiLanguage by LeusisState.geminiLanguage.collectAsState()
    var geminiKeyDraft by rememberSaveable { mutableStateOf(LeusisState.geminiApiKey) }
    var showGeminiKey by rememberSaveable { mutableStateOf(false) }

    val totalSteps = 5
    val canAdvance = when (step) {
        0 -> acceptedTerms
        else -> true
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header + Progress
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Leusis Setup",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = LeusisColors.TextPrimary
                )
                Text(
                    text = "Step ${step + 1} of $totalSteps",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = LeusisColors.AccentCyan
                )
            }
            LinearProgressIndicator(
                progress = { (step + 1).toFloat() / totalSteps.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50)),
                color = LeusisColors.AccentCyan,
                trackColor = LeusisColors.SurfaceCard
            )
        }
        HorizontalDivider(color = LeusisColors.BorderSubtle)

        // Step Content
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (step) {
                // Step 1: Welcome & Safety Disclaimer
                0 -> {
                    item {
                        Text(
                            text = "Welcome to Leusis v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LeusisColors.TextPrimary
                        )
                    }
                    item {
                        Text(
                            text = "Leusis runs an embedded MCP server directly on your Android phone so AI agents (Antigravity, Codex, Claude Code, Cursor, or your own harness) can inspect and control your device over Tailscale or trusted Wi-Fi.",
                            fontSize = 13.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 19.sp
                        )
                    }
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = LeusisColors.AccentAmber.copy(alpha = 0.09f),
                            border = BorderStroke(1.dp, LeusisColors.AccentAmber.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = LeusisColors.AccentAmber,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "Safety & Liability Disclaimer",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = LeusisColors.AccentAmber
                                    )
                                }
                                Text(
                                    text = "• Leusis uses Android Accessibility Service to read your screen and perform taps, swipes, and text input.\n" +
                                        "• AI agents can make mistakes or misinterpret UI elements. Use Emergency Pause anytime (double-tap the floating Orb or tap Pause in the header).\n" +
                                        "• Never expose port 8080 to the public internet. Always use a private encrypted mesh such as Tailscale or a trusted home LAN.\n" +
                                        "• This software is provided \"as is\" under the MIT License without warranty. You are solely responsible for actions taken by connected agents.",
                                    fontSize = 12.sp,
                                    color = LeusisColors.TextPrimary.copy(alpha = 0.9f),
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { acceptedTerms = !acceptedTerms },
                            shape = RoundedCornerShape(14.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(
                                1.dp,
                                if (acceptedTerms) LeusisColors.AccentCyan.copy(alpha = 0.6f) else LeusisColors.BorderSubtle
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = acceptedTerms,
                                    onCheckedChange = { acceptedTerms = it },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = LeusisColors.AccentCyan,
                                        checkmarkColor = Color(0xFF042029)
                                    )
                                )
                                Text(
                                    text = "I understand the risks and accept responsibility for connected AI agents.",
                                    fontSize = 12.5.sp,
                                    color = LeusisColors.TextPrimary,
                                    lineHeight = 17.sp
                                )
                            }
                        }
                    }
                }

                // Step 2: Permissions
                1 -> {
                    item {
                        Text(
                            text = "Grant Permissions",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LeusisColors.TextPrimary
                        )
                    }
                    item {
                        Text(
                            text = "Only Accessibility is required for core MCP control. The rest are optional and can be enabled anytime in Settings.",
                            fontSize = 12.5.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 18.sp
                        )
                    }
                    item {
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.AccessibilityNew,
                            title = "Accessibility Service",
                            subtitle = if (a11y) {
                                "Active — ready for UI tree, gestures & screenshots"
                            } else {
                                "Required. On Android 13+ sideloaded APKs: App Info → ⋮ → Allow restricted settings first."
                            },
                            granted = a11y,
                            actionLabel = if (a11y) "Active" else "Open",
                            onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        )
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        item {
                            OnboardingPermissionRow(
                                icon = Icons.Rounded.NotificationsActive,
                                title = "Notifications",
                                subtitle = "Recommended to keep server status visible in the shade.",
                                granted = notifGranted,
                                actionLabel = if (notifGranted) "Granted" else "Allow",
                                onClick = { if (!notifGranted) onRequestNotifications() }
                            )
                        }
                    }
                    item {
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.Mic,
                            title = "Microphone (Optional)",
                            subtitle = "Needed only if you tap the floating Orb for voice commands.",
                            granted = micGranted,
                            actionLabel = if (micGranted) "Granted" else "Allow",
                            onClick = { if (!micGranted) onRequestMic() }
                        )
                    }
                    item {
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.Contacts,
                            title = "Contacts (Optional)",
                            subtitle = "Enables the accent-insensitive search_contacts MCP tool.",
                            granted = contactsGranted,
                            actionLabel = if (contactsGranted) "Granted" else "Allow",
                            onClick = { if (!contactsGranted) onRequestContacts() }
                        )
                    }
                }

                // Step 3: Network & Tailscale
                2 -> {
                    val tsIp = ips.firstOrNull { it.first == "Tailscale" }?.second
                    val wifiIp = ips.firstOrNull { it.first == "Wi-Fi" }?.second
                    item {
                        Text(
                            text = "Private Network & Tailscale",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LeusisColors.TextPrimary
                        )
                    }
                    item {
                        Text(
                            text = "Tailscale creates an encrypted private WireGuard link between your phone and PC — no port forwarding, works even outside home Wi-Fi.",
                            fontSize = 12.5.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 18.sp
                        )
                    }
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(
                                1.dp,
                                if (tsIp != null) LeusisColors.AccentEmerald.copy(alpha = 0.5f) else LeusisColors.BorderSubtle
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (tsIp != null) Icons.Rounded.CheckCircle else Icons.Rounded.VpnLock,
                                            contentDescription = null,
                                            tint = if (tsIp != null) LeusisColors.AccentEmerald else LeusisColors.AccentCyan,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = if (tsIp != null) "Tailscale Connected" else "Tailscale Not Detected",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = LeusisColors.TextPrimary
                                        )
                                    }
                                    IconButton(onClick = onRefreshIps, modifier = Modifier.size(30.dp)) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = "Refresh IPs",
                                            tint = LeusisColors.TextSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (tsIp != null) {
                                    Text(
                                        text = "Tailscale IP: $tsIp",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = LeusisColors.AccentEmerald
                                    )
                                }
                                if (wifiIp != null) {
                                    Text(
                                        text = "Wi-Fi IP: $wifiIp",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = LeusisColors.TextSecondary
                                    )
                                }
                                if (tsIp == null) {
                                    OutlinedButton(
                                        onClick = { openOrInstallTailscale(context) },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.5f))
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = LeusisColors.AccentCyan,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Open / Install Tailscale", color = LeusisColors.AccentCyan, fontSize = 12.5.sp)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                SettingToggleRow(
                                    title = "Tailscale only",
                                    subtitle = "Expose MCP only on 100.x Tailscale VPN (invisible on Wi-Fi/LAN)",
                                    checked = tailscaleOnly,
                                    onCheckedChange = { LeusisState.setTailscaleOnly(context, it) }
                                )
                                HorizontalDivider(color = LeusisColors.BorderSubtle)
                                SettingToggleRow(
                                    title = "Keep awake",
                                    subtitle = "Hold CPU & low-latency Wi-Fi lock for fast agent responses",
                                    checked = keepAwake,
                                    onCheckedChange = { LeusisState.setKeepAwake(context, it) }
                                )
                            }
                        }
                    }
                }

                // Step 4: Connect AI Harness
                3 -> {
                    val active = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()
                    val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                    val primaryUrl = "http://$primaryIp:${LeusisState.port}/mcp"
                    item {
                        Text(
                            text = "Connect Your AI Harness",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = LeusisColors.TextPrimary
                        )
                    }
                    item {
                        Text(
                            text = "Pick your primary AI client to get a ready-to-run 1-line setup command (you can switch or add more anytime in Profiles).",
                            fontSize = 12.5.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 18.sp
                        )
                    }
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(profiles, key = { it.id }) { profile ->
                                val selected = profile.id == active?.id
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onSelectProfile(profile) },
                                    shape = RoundedCornerShape(50),
                                    color = if (selected) LeusisColors.AccentCyan.copy(alpha = 0.16f) else LeusisColors.SurfaceCard,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) LeusisColors.AccentCyan.copy(alpha = 0.65f) else LeusisColors.BorderSubtle
                                    )
                                ) {
                                    Text(
                                        text = profile.name,
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) LeusisColors.TextPrimary else LeusisColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                    if (active != null) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = LeusisColors.SurfaceCard,
                                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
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
                                            text = active.clientType.configTarget,
                                            modifier = Modifier.weight(1f),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.5.sp,
                                            color = LeusisColors.AccentCyan
                                        )
                                        if (ProfileConfigFormatter.supportsOneLinePlatformToggle(active.clientType)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                SetupPlatform.entries.forEach { p ->
                                                    val selected = platform == p
                                                    Surface(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .clickable { platform = p },
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = if (selected) LeusisColors.AccentCyan.copy(alpha = 0.22f) else LeusisColors.SurfaceInner,
                                                        border = BorderStroke(
                                                            1.dp,
                                                            if (selected) LeusisColors.AccentCyan.copy(alpha = 0.6f) else LeusisColors.BorderSubtle
                                                        )
                                                    ) {
                                                        Text(
                                                            text = p.label,
                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (selected) LeusisColors.AccentCyan else LeusisColors.TextMuted
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    Text(
                                        text = "1. Tap Copy 1-Line Setup or Share to PC.\n2. Paste & run in your PC terminal.\n3. Reload MCP Servers in ${active.name}.",
                                        fontSize = 12.sp,
                                        color = LeusisColors.TextSecondary,
                                        lineHeight = 18.sp
                                    )

                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                val snippet = ProfileConfigFormatter.formatOneLineSetup(active, primaryUrl, token, platform)
                                                copySensitiveText(context, "Leusis ${active.name} Setup", snippet)
                                                onShowMessage("Copied 1-line setup (${platform.label})")
                                            },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = LeusisColors.AccentCyan.copy(alpha = 0.18f),
                                                contentColor = LeusisColors.AccentCyan
                                            )
                                        ) {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Copy 1-Line Setup", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val snippet = ProfileConfigFormatter.formatOneLineSetup(active, primaryUrl, token, platform)
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_SUBJECT, "Leusis MCP Setup (${active.name})")
                                                    putExtra(Intent.EXTRA_TEXT, snippet)
                                                }
                                                context.startActivity(Intent.createChooser(shareIntent, "Send setup to PC"))
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                                        ) {
                                            Icon(Icons.Rounded.Share, contentDescription = "Share", tint = LeusisColors.TextPrimary, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = LeusisColors.SurfaceInner,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.Security, contentDescription = null, tint = LeusisColors.AccentEmerald, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "Procedural Memory starts empty on every device and learns automatically in your own language as you use Leusis.",
                                    fontSize = 11.5.sp,
                                    color = LeusisColors.TextSecondary,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }

                // Step 5: Voice & Gemini Live (Optional)
                4 -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Voice & Gemini Live",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.TextPrimary
                            )
                            Surface(
                                color = if (geminiKeyConfigured) {
                                    LeusisColors.AccentEmerald.copy(alpha = 0.16f)
                                } else {
                                    LeusisColors.SurfaceCard
                                },
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(
                                    1.dp,
                                    if (geminiKeyConfigured) LeusisColors.AccentEmerald.copy(alpha = 0.5f) else LeusisColors.BorderSubtle
                                )
                            ) {
                                Text(
                                    text = if (geminiKeyConfigured) "Configured ✓" else "Optional",
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (geminiKeyConfigured) LeusisColors.AccentEmerald else LeusisColors.TextMuted
                                )
                            }
                        }
                    }
                    item {
                        Text(
                            text = "One shared BYOK Gemini API key (free tier supported) powers real-time in-app Live Calls (gemini-live-1) and incoming rings across all profiles — no Linphone or third-party app needed.",
                            fontSize = 12.5.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 18.sp
                        )
                    }
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.5f))
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = null,
                                        tint = LeusisColors.AccentCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Get Free Gemini API Key", color = LeusisColors.AccentCyan, fontSize = 12.sp)
                                }

                                OutlinedTextField(
                                    value = geminiKeyDraft,
                                    onValueChange = { geminiKeyDraft = it },
                                    label = { Text("Gemini API Key (AIza…)", fontSize = 11.5.sp) },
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
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = {
                                            LeusisState.setGeminiApiKey(context, geminiKeyDraft)
                                            onShowMessage(
                                                if (geminiKeyDraft.isBlank()) "Gemini key cleared" else "Gemini API key saved"
                                            )
                                        },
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
                                                onShowMessage("Gemini key cleared")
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
                            }
                        }
                    }
                    item {
                        Text(
                            text = "You can skip this step and configure it anytime in Settings.",
                            fontSize = 11.5.sp,
                            color = LeusisColors.TextMuted
                        )
                    }
                }
            }
        }

        // Bottom Navigation Bar
        HorizontalDivider(color = LeusisColors.BorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(LeusisColors.SurfaceCard)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step-- },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                ) {
                    Text("Back", color = LeusisColors.TextSecondary)
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            if (step < totalSteps - 1) {
                Button(
                    onClick = { step++ },
                    enabled = canAdvance,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentCyan,
                        contentColor = Color(0xFF042029)
                    )
                ) {
                    Text("Continue", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Button(
                    onClick = {
                        if (geminiKeyDraft.isNotBlank() && geminiKeyDraft.trim() != LeusisState.geminiApiKey) {
                            LeusisState.setGeminiApiKey(context, geminiKeyDraft)
                        }
                        onFinish()
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentEmerald,
                        contentColor = Color(0xFF05291E)
                    )
                ) {
                    Text("Finish & Start Leusis", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun OnboardingPermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    val accent = if (granted) LeusisColors.AccentEmerald else LeusisColors.AccentAmber
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = LeusisColors.SurfaceCard,
        border = BorderStroke(1.dp, if (granted) LeusisColors.BorderSubtle else accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = LeusisColors.TextPrimary)
                Text(subtitle, fontSize = 11.5.sp, color = LeusisColors.TextMuted, lineHeight = 15.sp)
            }
            Surface(
                color = accent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = actionLabel,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent
                )
            }
        }
    }
}
