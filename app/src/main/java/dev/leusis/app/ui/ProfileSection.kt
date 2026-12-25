package dev.leusis.app.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.core.AgentCallLauncher
import dev.leusis.app.core.AgentProfile
import dev.leusis.app.core.CallLaunchResult
import dev.leusis.app.core.CallScheme
import dev.leusis.app.core.CallUriHelper
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.ParsedCallUri
import dev.leusis.app.core.ProfileClientType
import dev.leusis.app.core.ProfileConfigFormatter
import dev.leusis.app.core.SetupPlatform
import java.util.UUID

private fun clientTypeColor(type: ProfileClientType): Color = when (type) {
    ProfileClientType.ANTIGRAVITY -> LeusisColors.AccentCyan
    ProfileClientType.CODEX -> LeusisColors.AccentEmerald
    ProfileClientType.CLAUDE_CODE -> LeusisColors.AccentAmber
    ProfileClientType.CURSOR -> Color(0xFFA78BFA)
    ProfileClientType.GENERIC_HTTP -> LeusisColors.AccentSky
}

@Composable
internal fun AgentProfilesCard(
    profiles: List<AgentProfile>,
    activeProfileId: String,
    primaryEndpointUrl: String,
    token: String,
    onOpenGuide: () -> Unit = {},
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val active = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()
    var editingProfile by remember { mutableStateOf<AgentProfile?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var confirmDeleteProfile by remember { mutableStateOf<AgentProfile?>(null) }

    if (showCreateDialog) {
        ProfileEditorDialog(
            initial = null,
            onDismiss = { showCreateDialog = false },
            onSave = { created ->
                showCreateDialog = false
                LeusisState.upsertProfile(context, created, activate = true)
                onShowMessage("Created & activated ${created.name}")
            }
        )
    }

    editingProfile?.let { current ->
        ProfileEditorDialog(
            initial = current,
            onDismiss = { editingProfile = null },
            onSave = { updated ->
                editingProfile = null
                LeusisState.upsertProfile(context, updated, activate = updated.id == activeProfileId)
                onShowMessage("Updated ${updated.name}")
            }
        )
    }

    confirmDeleteProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteProfile = null },
            containerColor = LeusisColors.SurfaceCard,
            title = { Text("Delete profile?", color = LeusisColors.TextPrimary) },
            text = {
                Text(
                    "Remove \"${target.name}\" and its saved voice webhook settings?",
                    color = LeusisColors.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteProfile = null
                        if (LeusisState.deleteProfile(context, target.id)) {
                            onShowMessage("Deleted ${target.name}")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentRed,
                        contentColor = Color.White
                    )
                ) {
                    Text("Delete", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteProfile = null }) {
                    Text("Cancel", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = LeusisColors.SurfaceCard,
        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = LeusisColors.AccentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Agent Profiles",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(
                        onClick = onOpenGuide,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Guide?", fontSize = 11.5.sp, color = LeusisColors.AccentCyan)
                    }
                    OutlinedButton(
                        onClick = { showCreateDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = LeusisColors.AccentCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add", fontSize = 11.5.sp, color = LeusisColors.TextPrimary)
                    }
                }
            }

            // Profile selector chips
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(profiles, key = { it.id }) { profile ->
                    val isSelected = profile.id == active?.id
                    val dotColor = clientTypeColor(profile.clientType)
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                if (!isSelected) {
                                    LeusisState.selectProfile(context, profile.id)
                                    onShowMessage("Active profile: ${profile.name}")
                                }
                            },
                        shape = RoundedCornerShape(50),
                        color = if (isSelected) LeusisColors.AccentCyan.copy(alpha = 0.16f) else LeusisColors.SurfaceInner,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) LeusisColors.AccentCyan.copy(alpha = 0.65f) else LeusisColors.BorderSubtle
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Text(
                                text = profile.name,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) LeusisColors.TextPrimary else LeusisColors.TextSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Active profile panel
            if (active != null) {
                ActiveProfilePanel(
                    profile = active,
                    canDelete = profiles.size > 1,
                    primaryEndpointUrl = primaryEndpointUrl,
                    token = token,
                    onEdit = { editingProfile = active },
                    onDelete = { confirmDeleteProfile = active },
                    onOpenGuide = onOpenGuide,
                    onShowMessage = onShowMessage
                )
            }
        }
    }
}

@Composable
private fun ActiveProfilePanel(
    profile: AgentProfile,
    canDelete: Boolean,
    primaryEndpointUrl: String,
    token: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onOpenGuide: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val badgeColor = clientTypeColor(profile.clientType)

    var linphoneInstalled by remember { mutableStateOf(AgentCallLauncher.isLinphoneInstalled(context)) }
    var sipHandlerAvailable by remember { mutableStateOf(AgentCallLauncher.isSipHandlerAvailable(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                linphoneInstalled = AgentCallLauncher.isLinphoneInstalled(context)
                sipHandlerAvailable = AgentCallLauncher.isSipHandlerAvailable(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var webhookUrl by rememberSaveable(profile.id, profile.webhookUrl) { mutableStateOf(profile.webhookUrl) }
    var webhookAuth by rememberSaveable(profile.id, profile.webhookAuth) { mutableStateOf(profile.webhookAuth) }
    var callUri by rememberSaveable(profile.id, profile.callUri) { mutableStateOf(profile.callUri) }
    var callUriError by remember(profile.id) { mutableStateOf<String?>(null) }
    var missingSipClient by remember { mutableStateOf<ParsedCallUri?>(null) }
    var ttsEnabled by rememberSaveable(profile.id, profile.ttsEnabled) { mutableStateOf(profile.ttsEnabled) }
    var subtitlesEnabled by rememberSaveable(profile.id, profile.subtitlesEnabled) { mutableStateOf(profile.subtitlesEnabled) }
    var showWebhookAuth by rememberSaveable(profile.id) { mutableStateOf(false) }
    var setupPlatform by rememberSaveable { mutableStateOf(SetupPlatform.WINDOWS) }

    missingSipClient?.let { missing ->
        NoSipClientDialog(
            parsed = missing,
            onDismiss = { missingSipClient = null },
            onShowMessage = onShowMessage
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            // Active profile header + actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = profile.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        color = badgeColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = profile.clientType.displayLabel,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeColor
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Edit profile",
                            tint = LeusisColors.TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (canDelete) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete profile",
                                tint = LeusisColors.LogError,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // One-tap Plug-and-Play MCP Setup bar
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = LeusisColors.SurfaceCard,
                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.3f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = profile.clientType.configTarget,
                            modifier = Modifier.weight(1f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = LeusisColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (ProfileConfigFormatter.supportsOneLinePlatformToggle(profile.clientType)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                SetupPlatform.entries.forEach { p ->
                                    val selected = setupPlatform == p
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { setupPlatform = p },
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (selected) badgeColor.copy(alpha = 0.22f) else LeusisColors.SurfaceInner,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) badgeColor.copy(alpha = 0.6f) else LeusisColors.BorderSubtle
                                        )
                                    ) {
                                        Text(
                                            text = p.label,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (selected) badgeColor else LeusisColors.TextMuted
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val isOneLiner = profile.clientType != ProfileClientType.GENERIC_HTTP
                        Button(
                            onClick = {
                                val snippet = ProfileConfigFormatter.formatOneLineSetup(
                                    profile,
                                    primaryEndpointUrl,
                                    token,
                                    setupPlatform
                                )
                                copySensitiveText(context, "Leusis ${profile.name} Setup", snippet)
                                LeusisState.log("Copied ${profile.name} setup (${setupPlatform.label})")
                                onShowMessage(
                                    if (isOneLiner) "Copied 1-line setup (${setupPlatform.label})"
                                    else "Copied ${profile.name} MCP config"
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp),
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = badgeColor.copy(alpha = 0.16f),
                                contentColor = badgeColor
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isOneLiner) "Copy 1-Line Setup" else "Copy Config",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (isOneLiner) {
                            OutlinedButton(
                                onClick = {
                                    val raw = ProfileConfigFormatter.formatMcpConfig(profile, primaryEndpointUrl, token)
                                    copySensitiveText(context, "Leusis ${profile.name} Raw", raw)
                                    LeusisState.log("Copied ${profile.name} raw config")
                                    onShowMessage("Copied raw ${profile.name} config")
                                },
                                modifier = Modifier.height(36.dp),
                                shape = RoundedCornerShape(9.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                            ) {
                                Text("Raw", fontSize = 11.sp, color = LeusisColors.TextSecondary)
                            }
                        }

                        IconButton(
                            onClick = {
                                val snippet = ProfileConfigFormatter.formatOneLineSetup(
                                    profile,
                                    primaryEndpointUrl,
                                    token,
                                    setupPlatform
                                )
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Leusis MCP Setup (${profile.name})")
                                    putExtra(Intent.EXTRA_TEXT, snippet)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Send setup to PC"))
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Share setup command",
                                tint = LeusisColors.TextSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }

                    Text(
                        text = "Share or paste into your PC terminal, then reload your MCP client.",
                        fontSize = 10.sp,
                        color = LeusisColors.TextMuted,
                        lineHeight = 13.sp
                    )
                }
            }

            HorizontalDivider(color = LeusisColors.BorderSubtle)

            // Voice Webhook section for this profile
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "VOICE WEBHOOK",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp,
                    color = LeusisColors.TextMuted
                )
                Text(
                    text = if (webhookUrl.isNotBlank()) "Configured" else "Optional",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (webhookUrl.isNotBlank()) LeusisColors.AccentEmerald else LeusisColors.TextMuted
                )
            }

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = LeusisColors.AccentCyan,
                unfocusedBorderColor = LeusisColors.BorderSubtle,
                focusedContainerColor = LeusisColors.SurfaceCard,
                unfocusedContainerColor = LeusisColors.SurfaceCard,
                focusedLabelColor = LeusisColors.AccentCyan,
                unfocusedLabelColor = LeusisColors.TextMuted,
                cursorColor = LeusisColors.AccentCyan
            )

            OutlinedTextField(
                value = webhookUrl,
                onValueChange = { webhookUrl = it },
                label = { Text("Webhook URL", fontSize = 11.5.sp) },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = fieldColors,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = webhookAuth,
                onValueChange = { webhookAuth = it },
                label = { Text("Outbound Voice Auth Header (optional)", fontSize = 11.sp) },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = fieldColors,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextPrimary
                ),
                visualTransformation = if (showWebhookAuth) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { showWebhookAuth = !showWebhookAuth }) {
                        Icon(
                            imageVector = if (showWebhookAuth) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showWebhookAuth) "Hide header" else "Show header",
                            tint = LeusisColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Direct Call (SIP / Phone) section
            val parsedCallBadge = remember(callUri) {
                if (callUri.isBlank()) null else CallUriHelper.normalize(callUri).getOrNull()
            }
            val callBadgeLabel = parsedCallBadge?.scheme?.badge ?: "Optional"
            val callBadgeColor = when (parsedCallBadge?.scheme) {
                CallScheme.SIP -> LeusisColors.AccentCyan
                CallScheme.TEL -> LeusisColors.AccentEmerald
                null -> LeusisColors.TextMuted
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "DIRECT CALL (SIP / PHONE)",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp,
                    color = LeusisColors.TextMuted
                )
                Text(
                    text = callBadgeLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = callBadgeColor
                )
            }

            // Linphone / SIP client pre-check banner
            if (!sipHandlerAvailable) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = LeusisColors.AccentAmber.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, LeusisColors.AccentAmber.copy(alpha = 0.4f))
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(LeusisColors.AccentAmber)
                            )
                            Text(
                                text = "Linphone not installed",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.AccentAmber
                            )
                        }
                        Text(
                            text = "Install Linphone (free) for encrypted SIP calls over Tailscale.",
                            fontSize = 10.5.sp,
                            color = LeusisColors.TextSecondary,
                            lineHeight = 14.sp
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (!AgentCallLauncher.openLinphoneInstall(context)) {
                                        onShowMessage("Could not open Play Store")
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LeusisColors.AccentAmber,
                                    contentColor = Color(0xFF1F1300)
                                )
                            ) {
                                Text("Install Linphone", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(
                                onClick = onOpenGuide,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Linphone Guide", fontSize = 11.sp, color = LeusisColors.AccentCyan)
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val readyColor = if (linphoneInstalled) LeusisColors.AccentEmerald else LeusisColors.AccentCyan
                    Surface(
                        color = readyColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, readyColor.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = if (linphoneInstalled) "Linphone Ready ✓" else "SIP App Ready ✓",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = readyColor
                        )
                    }
                    TextButton(
                        onClick = onOpenGuide,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text("Linphone Guide?", fontSize = 11.sp, color = LeusisColors.AccentCyan)
                    }
                }
            }

            OutlinedTextField(
                value = callUri,
                onValueChange = {
                    callUri = it
                    callUriError = null
                },
                label = { Text("Call URI (e.g. sip:agent@100.x.x.x or +30...)", fontSize = 11.sp) },
                singleLine = true,
                isError = callUriError != null,
                shape = RoundedCornerShape(10.dp),
                colors = fieldColors,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextPrimary
                ),
                trailingIcon = {
                    IconButton(
                        enabled = callUri.isNotBlank(),
                        onClick = {
                            when (val res = AgentCallLauncher.launchCall(context, callUri)) {
                                is CallLaunchResult.Launched -> {
                                    callUriError = null
                                }
                                is CallLaunchResult.NoSipClient -> {
                                    callUriError = null
                                    missingSipClient = res.parsed
                                }
                                is CallLaunchResult.Error -> {
                                    callUriError = res.message
                                    onShowMessage(res.message)
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Call,
                            contentDescription = "Call ${profile.name}",
                            tint = if (callUri.isNotBlank()) callBadgeColor else LeusisColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            if (callUriError != null) {
                Text(
                    text = callUriError!!,
                    fontSize = 10.5.sp,
                    color = LeusisColors.LogError
                )
            } else {
                Text(
                    text = "Works free with Linphone over Tailscale, or your own SIP/phone number.",
                    fontSize = 10.sp,
                    color = LeusisColors.TextMuted,
                    lineHeight = 13.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ProfileSwitch(
                        label = "TTS",
                        checked = ttsEnabled,
                        onCheckedChange = {
                            ttsEnabled = it
                            LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, it, subtitlesEnabled, profile.callUri)
                        }
                    )
                    ProfileSwitch(
                        label = "Subtitles",
                        checked = subtitlesEnabled,
                        onCheckedChange = {
                            subtitlesEnabled = it
                            LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, ttsEnabled, it, profile.callUri)
                        }
                    )
                }
                Button(
                    onClick = {
                        val normalizedParsed = if (callUri.isBlank()) {
                            null
                        } else {
                            CallUriHelper.normalize(callUri).getOrElse { err ->
                                callUriError = err.message ?: "Invalid call URI"
                                return@Button
                            }
                        }
                        val normalizedCall = normalizedParsed?.normalizedUri.orEmpty()
                        callUri = normalizedCall
                        callUriError = null
                        LeusisState.saveVoiceConfig(
                            context,
                            webhookUrl,
                            webhookAuth,
                            ttsEnabled,
                            subtitlesEnabled,
                            normalizedCall
                        )
                        if (normalizedParsed?.scheme == CallScheme.SIP && !sipHandlerAvailable) {
                            onShowMessage("Saved — install Linphone to place SIP calls")
                        } else {
                            onShowMessage("Saved ${profile.name} settings")
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentCyan,
                        contentColor = Color(0xFF042029)
                    )
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                }
            }
        }
    }
}

@Composable
private fun ProfileSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(label, fontSize = 12.sp, color = LeusisColors.TextSecondary)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF042029),
                checkedTrackColor = LeusisColors.AccentCyan,
                uncheckedThumbColor = LeusisColors.TextSecondary,
                uncheckedTrackColor = LeusisColors.SurfaceCard,
                uncheckedBorderColor = LeusisColors.BorderSubtle
            )
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileEditorDialog(
    initial: AgentProfile?,
    onDismiss: () -> Unit,
    onSave: (AgentProfile) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var selectedType by remember { mutableStateOf(initial?.clientType ?: ProfileClientType.GENERIC_HTTP) }
    var webhookUrl by remember { mutableStateOf(initial?.webhookUrl ?: "") }
    var webhookAuth by remember { mutableStateOf(initial?.webhookAuth ?: "") }
    var callUri by remember { mutableStateOf(initial?.callUri ?: "") }
    var callUriError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LeusisColors.SurfaceCard,
        title = {
            Text(
                text = if (initial == null) "New Profile" else "Edit Profile",
                color = LeusisColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Profile Name", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Client Type",
                    fontSize = 12.sp,
                    color = LeusisColors.TextSecondary,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ProfileClientType.entries.forEach { type ->
                        val selected = selectedType == type
                        val accent = clientTypeColor(type)
                        FilterChip(
                            selected = selected,
                            onClick = { selectedType = type },
                            label = { Text(type.displayLabel, fontSize = 11.5.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent.copy(alpha = 0.2f),
                                selectedLabelColor = accent
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = webhookUrl,
                    onValueChange = { webhookUrl = it },
                    label = { Text("Voice Webhook URL (optional)", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = webhookAuth,
                    onValueChange = { webhookAuth = it },
                    label = { Text("Webhook Auth Header (optional)", fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = callUri,
                    onValueChange = {
                        callUri = it
                        callUriError = null
                    },
                    label = { Text("Call URI (sip: or tel:, optional)", fontSize = 12.sp) },
                    singleLine = true,
                    isError = callUriError != null,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (callUriError != null) {
                    Text(
                        text = callUriError!!,
                        fontSize = 11.sp,
                        color = LeusisColors.LogError
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalizedCall = if (callUri.isBlank()) {
                        ""
                    } else {
                        CallUriHelper.normalize(callUri).getOrElse { err ->
                            callUriError = err.message ?: "Invalid call URI"
                            return@Button
                        }.normalizedUri
                    }
                    val trimmedName = name.trim().ifEmpty { selectedType.displayLabel }
                    val profile = AgentProfile(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        name = trimmedName,
                        clientType = selectedType,
                        webhookUrl = webhookUrl.trim(),
                        webhookAuth = webhookAuth.trim(),
                        ttsEnabled = initial?.ttsEnabled ?: true,
                        subtitlesEnabled = initial?.subtitlesEnabled ?: true,
                        callUri = normalizedCall
                    )
                    onSave(profile)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = LeusisColors.AccentCyan,
                    contentColor = Color(0xFF042029)
                )
            ) {
                Text(if (initial == null) "Create" else "Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = LeusisColors.TextSecondary)
            }
        }
    )
}
