package dev.leusis.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.ScheduledTask
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.TextUtils
import dev.leusis.app.core.VoiceSession
import dev.leusis.app.core.VoiceTask
import dev.leusis.app.core.VoiceTaskStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogsSubTab(val label: String) {
    SESSIONS("Sessions"),
    TASKS("Tasks"),
    LOGS("Logs")
}

@Composable
internal fun LogsTab(
    logs: List<String>,
    sessions: List<VoiceSession> = emptyList(),
    tasks: List<VoiceTask> = emptyList(),
    scheduledTasks: List<ScheduledTask> = emptyList(),
    onShowMessage: (String) -> Unit
) {
    var activeSubTab by rememberSaveable { mutableStateOf(LogsSubTab.SESSIONS) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 3-way segmented selector
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = LeusisColors.SurfaceInner,
            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LogsSubTab.entries.forEach { tab ->
                    val count = when (tab) {
                        LogsSubTab.SESSIONS -> sessions.size
                        LogsSubTab.TASKS -> {
                            val activeSched = scheduledTasks.count { it.status == "scheduled" }
                            val activeVoice = tasks.count { it.status == "pending" || it.status == "in_progress" }
                            (activeSched + activeVoice).takeIf { it > 0 } ?: tasks.size
                        }
                        LogsSubTab.LOGS -> logs.size
                    }
                    val selected = activeSubTab == tab
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { activeSubTab = tab },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) LeusisColors.AccentCyan.copy(alpha = 0.16f) else Color.Transparent,
                        border = if (selected) BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.45f)) else null
                    ) {
                        Text(
                            text = "${tab.label} ($count)",
                            modifier = Modifier.padding(vertical = 8.dp),
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) LeusisColors.AccentCyan else LeusisColors.TextSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        when (activeSubTab) {
            LogsSubTab.SESSIONS -> SessionsView(sessions, onShowMessage)
            LogsSubTab.TASKS -> TasksView(tasks, scheduledTasks, onShowMessage)
            LogsSubTab.LOGS -> LiveLogsView(logs, onShowMessage)
        }
    }
}

@Composable
private fun SessionsView(
    sessions: List<VoiceSession>,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var expandedId by remember { mutableStateOf<String?>(null) }

    val filtered = remember(sessions, query) {
        val norm = TextUtils.stripAccents(query.trim())
        if (norm.isEmpty()) sessions
        else sessions.filter { s ->
            TextUtils.stripAccents(s.profileName).contains(norm) ||
                TextUtils.stripAccents(s.summary).contains(norm) ||
                TextUtils.stripAccents(s.type).contains(norm) ||
                s.entries.any { TextUtils.stripAccents(it.text).contains(norm) }
        }
    }

    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(16.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search sessions…", fontSize = 12.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = LeusisColors.TextMuted,
                            modifier = Modifier.size(17.dp)
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LeusisColors.AccentCyan,
                        unfocusedBorderColor = LeusisColors.BorderSubtle,
                        focusedContainerColor = LeusisColors.SurfaceCard,
                        unfocusedContainerColor = LeusisColors.SurfaceCard
                    ),
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = LeusisColors.TextPrimary),
                    modifier = Modifier.weight(1f)
                )
                if (sessions.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            copySensitiveText(context, "Leusis Sessions JSON", SessionStore.exportJson())
                            onShowMessage("Exported ${sessions.size} session(s) JSON")
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Export JSON",
                            tint = LeusisColors.TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Text(
                    text = "No call or voice sessions recorded yet. Start a Live Call or talk to the Orb!",
                    fontSize = 12.sp,
                    color = LeusisColors.TextMuted,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(8.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { it.id }) { s ->
                        val expanded = expandedId == s.id
                        val durSec = if (s.endedAt > s.startedAt) (s.endedAt - s.startedAt) / 1000L else 0L
                        val statusColor = when (s.status) {
                            "active" -> LeusisColors.AccentEmerald
                            "missed", "declined", "failed" -> LeusisColors.AccentAmber
                            else -> LeusisColors.AccentCyan
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { expandedId = if (expanded) null else s.id },
                            shape = RoundedCornerShape(12.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Surface(
                                            color = statusColor.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(5.dp)
                                        ) {
                                            Text(
                                                text = s.type,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = statusColor
                                            )
                                        }
                                        Text(
                                            text = s.profileName,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = LeusisColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "${fmt.format(Date(s.startedAt))} • ${durSec}s",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = LeusisColors.TextMuted
                                        )
                                        Icon(
                                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = null,
                                            tint = LeusisColors.TextMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = s.summary.ifBlank { "${s.entries.size} message(s)" },
                                    fontSize = 11.5.sp,
                                    color = LeusisColors.TextSecondary,
                                    maxLines = if (expanded) 4 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (expanded) {
                                    HorizontalDivider(color = LeusisColors.BorderSubtle)
                                    if (s.entries.isEmpty()) {
                                        Text("(no messages)", fontSize = 11.sp, color = LeusisColors.TextMuted)
                                    } else {
                                        s.entries.forEach { entry ->
                                            val roleColor = when (entry.role) {
                                                "user" -> LeusisColors.AccentCyan
                                                "tool" -> LeusisColors.AccentAmber
                                                else -> LeusisColors.AccentEmerald
                                            }
                                            Text(
                                                text = "${entry.role.uppercase()}: ${entry.text}",
                                                fontSize = 11.sp,
                                                fontFamily = if (entry.role == "tool") FontFamily.Monospace else FontFamily.Default,
                                                color = roleColor,
                                                lineHeight = 15.sp
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(
                                            onClick = {
                                                val txt = s.entries.joinToString("\n") { "${it.role.uppercase()}: ${it.text}" }
                                                copySensitiveText(context, "Leusis Session ${s.id}", txt)
                                                onShowMessage("Copied session transcript")
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Copy", fontSize = 11.sp, color = LeusisColors.AccentCyan)
                                        }
                                        TextButton(
                                            onClick = {
                                                SessionStore.deleteSession(s.id)
                                                onShowMessage("Deleted session")
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Delete", fontSize = 11.sp, color = LeusisColors.LogError)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TasksView(
    tasks: List<VoiceTask>,
    scheduledTasks: List<ScheduledTask>,
    onShowMessage: (String) -> Unit
) {
    val activeScheduled = remember(scheduledTasks) {
        scheduledTasks.filter { it.status == "scheduled" }.sortedBy { it.triggerAtMs }
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(16.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Voice Task Queue (${tasks.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = LeusisColors.TextPrimary
                )
                if (tasks.any { it.status == "completed" || it.status == "failed" }) {
                    TextButton(
                        onClick = {
                            val removed = VoiceTaskStore.clearCompleted()
                            onShowMessage("Cleared $removed completed task(s)")
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text("Clear done", fontSize = 11.5.sp, color = LeusisColors.TextSecondary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = LeusisColors.BorderSubtle)
            Spacer(modifier = Modifier.height(8.dp))

            if (tasks.isEmpty() && activeScheduled.isEmpty()) {
                Text(
                    text = "No delegated voice tasks or scheduled callbacks yet. Ask your agent about a PC project, or say \"Call me in 1 minute\"!",
                    fontSize = 12.sp,
                    color = LeusisColors.TextMuted,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(4.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (activeScheduled.isNotEmpty()) {
                        item(key = "scheduled_header") {
                            Text(
                                text = "Scheduled (${activeScheduled.size})",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.AccentCyan,
                                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                            )
                        }
                        items(activeScheduled, key = { "sched_${it.id}" }) { s ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = LeusisColors.SurfaceCard,
                                border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier.padding(11.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Surface(
                                                color = LeusisColors.AccentCyan.copy(alpha = 0.14f),
                                                shape = RoundedCornerShape(5.dp)
                                            ) {
                                                Text(
                                                    text = s.action.uppercase(),
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = LeusisColors.AccentCyan
                                                )
                                            }
                                            Text(
                                                text = "${s.profileName} • at ${timeFmt.format(Date(s.triggerAtMs))}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.5.sp,
                                                color = LeusisColors.TextSecondary
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                ScheduledTaskStore.cancel(s.id)
                                                onShowMessage("Cancelled scheduled ${s.action}")
                                            },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "Cancel scheduled task",
                                                tint = LeusisColors.LogError,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = s.message,
                                        fontSize = 12.sp,
                                        color = LeusisColors.TextPrimary,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }
                    }
                    items(tasks, key = { it.id }) { t ->
                        val color = when (t.status) {
                            "completed" -> LeusisColors.AccentEmerald
                            "failed" -> LeusisColors.LogError
                            "in_progress" -> LeusisColors.AccentCyan
                            else -> LeusisColors.AccentAmber
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = LeusisColors.SurfaceCard,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            color = color.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(5.dp)
                                        ) {
                                            Text(
                                                text = t.status.uppercase(),
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = color
                                            )
                                        }
                                        Text(
                                            text = "${t.profileName} • ${t.id}",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.5.sp,
                                            color = LeusisColors.TextSecondary
                                        )
                                    }
                                    IconButton(
                                        onClick = { VoiceTaskStore.deleteTask(t.id) },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete task",
                                            tint = LeusisColors.TextMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = t.message,
                                    fontSize = 12.sp,
                                    color = LeusisColors.TextPrimary,
                                    lineHeight = 16.sp
                                )
                                if (t.reply.isNotBlank()) {
                                    Text(
                                        text = "Reply: ${t.reply}",
                                        fontSize = 11.sp,
                                        color = LeusisColors.AccentEmerald,
                                        lineHeight = 15.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveLogsView(
    logs: List<String>,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(16.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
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
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = LeusisColors.AccentCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Live Logs (${logs.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary
                    )
                }
                if (logs.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                copySensitiveText(context, "Leusis Logs", logs.joinToString("\n"))
                                onShowMessage("Copied ${logs.size} log line(s)")
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy logs",
                                tint = LeusisColors.TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        TextButton(
                            onClick = {
                                LeusisState.clearLogs()
                                onShowMessage("Logs cleared")
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text("Clear", fontSize = 12.sp, color = LeusisColors.TextSecondary)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = LeusisColors.BorderSubtle)
            Spacer(modifier = Modifier.height(8.dp))

            if (logs.isEmpty()) {
                Text(
                    text = "No events yet",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextMuted
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(logs) { line ->
                        LogLine(line)
                    }
                }
            }
        }
    }
}
