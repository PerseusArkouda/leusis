package dev.leusis.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import dev.leusis.app.core.DevicePlaybook
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.TextUtils

@Composable
internal fun MemoryCard(
    playbooks: List<DevicePlaybook>,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<DevicePlaybook?>(null) }

    val filtered = remember(playbooks, searchQuery) {
        val needle = TextUtils.stripAccents(searchQuery.trim())
        if (needle.isEmpty()) playbooks
        else playbooks.filter { pb ->
            TextUtils.stripAccents(pb.title).contains(needle) ||
                TextUtils.stripAccents(pb.appPackage).contains(needle) ||
                pb.tags.any { TextUtils.stripAccents(it).contains(needle) } ||
                TextUtils.stripAccents(pb.quirks).contains(needle)
        }
    }

    if (showImportDialog) {
        var rawJson by remember { mutableStateOf("") }
        var errorMsg by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = LeusisColors.SurfaceCard,
            title = { Text("Import Playbooks JSON", color = LeusisColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = rawJson,
                        onValueChange = {
                            rawJson = it
                            errorMsg = null
                        },
                        label = { Text("Paste JSON array", fontSize = 11.5.sp) },
                        minLines = 4,
                        maxLines = 8,
                        shape = RoundedCornerShape(10.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = LeusisColors.TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, fontSize = 11.5.sp, color = LeusisColors.LogError)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val res = MemoryStore.importJson(context, rawJson)
                        res.fold(
                            onSuccess = { count ->
                                showImportDialog = false
                                onShowMessage("Imported $count playbook(s)")
                            },
                            onFailure = { err ->
                                errorMsg = err.message ?: "Invalid JSON"
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentCyan,
                        contentColor = Color(0xFF042029)
                    )
                ) {
                    Text("Import", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("Cancel", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = LeusisColors.SurfaceCard,
            title = { Text("Delete playbook?", color = LeusisColors.TextPrimary) },
            text = {
                Text(
                    "Remove \"${target.title}\" from device memory?",
                    color = LeusisColors.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTarget = null
                        if (MemoryStore.delete(context, target.id)) {
                            onShowMessage("Deleted playbook")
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
                TextButton(onClick = { deleteTarget = null }) {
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
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = null,
                        tint = LeusisColors.AccentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Procedural Memory",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary
                    )
                    Surface(
                        color = LeusisColors.SurfaceInner,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                    ) {
                        Text(
                            text = "${playbooks.size}",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = LeusisColors.TextSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            val exported = MemoryStore.exportJson()
                            copySensitiveText(context, "Leusis Memory JSON", exported)
                            onShowMessage("Exported ${playbooks.size} playbook(s) to clipboard")
                        },
                        modifier = Modifier.size(32.dp),
                        enabled = playbooks.isNotEmpty()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileDownload,
                            contentDescription = "Export memory JSON",
                            tint = if (playbooks.isNotEmpty()) LeusisColors.TextSecondary else LeusisColors.TextMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileUpload,
                            contentDescription = "Import memory JSON",
                            tint = LeusisColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (playbooks.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Filter playbooks", fontSize = 11.5.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LeusisColors.AccentCyan,
                        unfocusedBorderColor = LeusisColors.BorderSubtle,
                        focusedContainerColor = LeusisColors.SurfaceInner,
                        unfocusedContainerColor = LeusisColors.SurfaceInner
                    ),
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = LeusisColors.TextPrimary),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (filtered.isEmpty()) {
                Text(
                    text = if (playbooks.isEmpty()) {
                        "No playbooks saved yet. Agents can call save_memory after solving tricky tasks so future runs succeed on the first try."
                    } else {
                        "No playbooks match \"$searchQuery\""
                    },
                    fontSize = 11.5.sp,
                    color = LeusisColors.TextMuted,
                    lineHeight = 16.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    filtered.forEach { pb ->
                        val isExpanded = expandedId == pb.id
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { expandedId = if (isExpanded) null else pb.id },
                            shape = RoundedCornerShape(12.dp),
                            color = LeusisColors.SurfaceInner,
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
                                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                        Text(
                                            text = pb.title,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = LeusisColors.TextPrimary,
                                            maxLines = if (isExpanded) 3 else 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = pb.appPackage,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                color = LeusisColors.AccentSky,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Text(
                                                text = "✓${pb.successCount}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                color = LeusisColors.AccentEmerald
                                            )
                                            if (pb.failCount > 0) {
                                                Text(
                                                    text = "✗${pb.failCount}",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.sp,
                                                    color = LeusisColors.LogError
                                                )
                                            }
                                        }
                                    }
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null,
                                        tint = LeusisColors.TextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                if (isExpanded) {
                                    HorizontalDivider(color = LeusisColors.BorderSubtle)
                                    pb.steps.forEachIndexed { idx, step ->
                                        Text(
                                            text = "${idx + 1}. $step",
                                            fontSize = 11.5.sp,
                                            color = LeusisColors.TextSecondary,
                                            lineHeight = 15.sp
                                        )
                                    }
                                    if (pb.quirks.isNotBlank()) {
                                        Text(
                                            text = "Quirks: ${pb.quirks}",
                                            fontSize = 11.sp,
                                            color = LeusisColors.AccentAmber,
                                            lineHeight = 15.sp
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "id: ${pb.id}" + if (pb.appVersion.isNotBlank()) " · v${pb.appVersion}" else "",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = LeusisColors.TextMuted
                                        )
                                        TextButton(
                                            onClick = { deleteTarget = pb },
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = null,
                                                tint = LeusisColors.LogError,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = " Delete",
                                                fontSize = 11.sp,
                                                color = LeusisColors.LogError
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
    }
}
