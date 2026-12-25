package dev.leusis.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class GuideCommand(val label: String, val command: String)

private data class GuideItem(
    val title: String,
    val body: String,
    val commands: List<GuideCommand> = emptyList()
)

private val QUICK_GUIDES = listOf(
    GuideItem(
        title = "1. Connect Antigravity / Codex / Claude / Cursor",
        body = "Open the Profiles tab → tap your harness chip → pick Win or Mac/Linux → tap Copy 1-Line Setup (or Share to PC) → paste & run in your PC terminal → reload MCP Servers in your AI client."
    ),
    GuideItem(
        title = "2. 0-Token PC Watcher & Multi-Harness Auto Mode",
        body = "Keep one watcher running on your PC with 0 LLM tokens while idle (it wakes your CLI only when a voice task arrives and silently polls wait_for_voice_task).\nUse 'auto' to route tasks from any phone profile to the matching installed CLI: agy (Antigravity), codex, claude, or agent / cursor-agent (Cursor). Pass -Model / --model to pick a faster or stronger model (e.g. from 'agy models').\nTap any command below to copy:",
        commands = listOf(
            GuideCommand(
                label = "Windows (PowerShell)",
                command = """.\tools\leusis_watcher.ps1 -Harness auto -AutoApprove -Cwd ."""
            ),
            GuideCommand(
                label = "Mac / Linux (Python)",
                command = "python3 tools/leusis_watcher.py --harness auto --auto-approve --cwd ."
            ),
            GuideCommand(
                label = "With specific model (PowerShell)",
                command = """.\tools\leusis_watcher.ps1 -Harness auto -AutoApprove -Model gemini-4-carbon-low -Cwd ."""
            ),
            GuideCommand(
                label = "With specific model (Python)",
                command = "python3 tools/leusis_watcher.py --harness auto --auto-approve --model gemini-4-carbon-low --cwd ."
            )
        )
    ),
    GuideItem(
        title = "3. Auto-Start PC Watcher on Boot (Win / Mac / Linux)",
        body = "• Windows: run the Task Scheduler command below (runs hidden at login), or drop a shortcut into shell:startup with -WindowStyle Hidden.\n• macOS: create ~/Library/LaunchAgents/dev.leusis.watcher.plist with RunAtLoad=true & KeepAlive=true (see README), then run launchctl.\n• Linux: create ~/.config/systemd/user/leusis-watcher.service with Restart=always (see README), then enable it.\nTap any command below to copy:",
        commands = listOf(
            GuideCommand(
                label = "Windows Task Scheduler",
                command = """schtasks /Create /TN "LeusisWatcher" /SC ONLOGON /RL LIMITED /TR "powershell -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\path\to\leusis_watcher.ps1 -Harness auto -AutoApprove -Cwd C:\path\to\project""""
            ),
            GuideCommand(
                label = "macOS launchctl",
                command = "launchctl load ~/Library/LaunchAgents/dev.leusis.watcher.plist"
            ),
            GuideCommand(
                label = "Linux systemd --user",
                command = "systemctl --user enable --now leusis-watcher"
            )
        )
    ),
    GuideItem(
        title = "4. In-App Live Call (BYOK Gemini Live)",
        body = "Open Settings → enter one shared Gemini API Key (free tier works at aistudio.google.com) → pick your voice & language.\nUses gemini-live-1 for real-time full-duplex audio with hardware echo cancellation and barge-in. Tap the central Call button on Home, or tap the Floating Orb and say \"Call me\" / \"Κάλεσέ με\" (rings with Answer/Decline) or \"Call <profile>\" (outgoing call). All calls and transcripts are saved in Logs → Sessions."
    ),
    GuideItem(
        title = "5. Floating Orb & Scheduled Callbacks",
        body = "• Gestures: Single tap = speak (or interrupt/steer), Double tap = Emergency Pause, Long press = open Leusis, Drag = move & snap.\n• MCP-only profiles (no webhook): speaking to the Orb sends your request to the Voice Task Queue — when the PC watcher replies within 45s, Leusis speaks the answer aloud via TTS and shows the subtitle pill.\n• Scheduled callbacks & reminders (0 tokens, local on phone): say \"Call me in 1 minute\" / \"Πάρε με τηλέφωνο σε 1 λεπτό\" or \"Remind me in 5 minutes to ...\" / \"Θύμισέ μου σε 5 λεπτά να ...\". Inside Live Calls & MCP, agents can also call schedule_task, list_scheduled_tasks, and cancel_scheduled_task. Manage or cancel upcoming items in Logs → Tasks."
    ),
    GuideItem(
        title = "6. Safety Guardrails & YOLO Mode",
        body = "Enabled by default to protect every user regardless of which AI harness connects:\n• Protected Apps Blocklist: blocks UI reading, tapping, typing, swiping, screenshots, and launching for banking, fintech, wallet, crypto, 2FA authenticator, and password-manager apps (returns BLOCKED_PROTECTED_APP).\n• Password Redaction: password fields (isPassword) are replaced with [REDACTED_PASSWORD] in UI trees.\n• Sensitive Tap Confirmation: tapping buttons matching Send, Pay, Call, Dial, Delete, Purchase, Transfer, or Checkout (Greek & English) opens an Approve/Deny overlay card.\n\nPower users who fully trust their agents can disable all three in Settings → Safety & Guardrails → YOLO Mode (a red YOLO badge appears in the header while active)."
    ),
    GuideItem(
        title = "7. MCP Token vs Voice Webhook Auth",
        body = "They are two different credentials:\n• Home → Rotate / Custom Token controls the inbound Bearer token used by ALL MCP clients (Antigravity, Codex, Claude, Cursor, Custom HTTP).\n• Profile → Outbound Voice Auth Header is only sent when you tap the Orb to talk to a Voice Webhook server."
    ),
    GuideItem(
        title = "8. What is 'Tailscale only'?",
        body = "By default, Leusis listens on both Wi-Fi and Tailscale (0.0.0.0:8080). Enabling 'Tailscale only' binds strictly to your 100.x Tailscale VPN IP, making port 8080 completely invisible on public Wi-Fi or LAN. Restart the server after toggling."
    ),
    GuideItem(
        title = "9. Procedural Memory",
        body = "Memory starts completely empty on every phone and saves navigation recipes only in the language & apps you actually use. Export/Import JSON anytime in the Memory tab."
    ),
    GuideItem(
        title = "10. Optional: External SIP / Linphone",
        body = "Prefer SIP instead of Gemini Live? In Profiles → set a Call URI (e.g. sip:100@100.x.x.x or +30...). In Linphone choose \"Use SIP Account\", enter your server's credentials, Tailscale IP domain, and Transport: UDP."
    )
)

@Composable
internal fun QuickGuidesDialog(
    onDismiss: () -> Unit,
    onRerunOnboarding: () -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    var expandedIndex by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LeusisColors.SurfaceCard,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Quick Guides",
                    fontWeight = FontWeight.SemiBold,
                    color = LeusisColors.TextPrimary
                )
                Text(
                    text = "Tap any title to expand • tap commands to copy",
                    fontSize = 11.sp,
                    color = LeusisColors.TextMuted
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QUICK_GUIDES.forEachIndexed { idx, item ->
                    GuideAccordionCard(
                        item = item,
                        expanded = expandedIndex == idx,
                        onToggle = { expandedIndex = if (expandedIndex == idx) null else idx },
                        onCopyCommand = { cmd ->
                            copySensitiveText(context, cmd.label, cmd.command)
                            onShowMessage("Copied ${cmd.label}")
                        }
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onRerunOnboarding) {
                Text("Run Setup Wizard", color = LeusisColors.AccentCyan)
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LeusisColors.AccentCyan,
                    contentColor = Color(0xFF042029)
                )
            ) {
                Text("Close", fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

@Composable
private fun GuideAccordionCard(
    item: GuideItem,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopyCommand: (GuideCommand) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(12.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(
            1.dp,
            if (expanded) LeusisColors.AccentCyan.copy(alpha = 0.45f) else LeusisColors.BorderSubtle
        )
    ) {
        Column(
            modifier = Modifier
                .animateContentSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = item.title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (expanded) LeusisColors.AccentCyan else LeusisColors.TextPrimary,
                    lineHeight = 16.sp
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = if (expanded) LeusisColors.AccentCyan else LeusisColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (expanded) {
                Text(
                    text = item.body,
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextSecondary,
                    lineHeight = 16.5.sp
                )
                item.commands.forEach { cmd ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { onCopyCommand(cmd) },
                        shape = RoundedCornerShape(9.dp),
                        color = LeusisColors.BgDeep,
                        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = cmd.label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = LeusisColors.AccentCyan
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy command",
                                    tint = LeusisColors.TextMuted,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = cmd.command,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.2.sp,
                                color = LeusisColors.TextPrimary,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
