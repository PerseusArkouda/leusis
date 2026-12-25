package dev.leusis.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

internal fun isPermissionGranted(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

internal fun copySensitiveText(
    context: Context,
    label: String,
    text: String
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
    }
    cm.setPrimaryClip(clip)
}

internal fun copyEndpointAndToken(
    context: Context,
    url: String,
    token: String
) = copySensitiveText(context, "Leusis MCP", "URL: $url\nBearer: $token")

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.1.sp,
        color = LeusisColors.TextMuted
    )
}

@Composable
internal fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = LeusisColors.TextPrimary
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = LeusisColors.TextMuted,
                lineHeight = 14.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF042029),
                checkedTrackColor = LeusisColors.AccentCyan,
                uncheckedThumbColor = LeusisColors.TextSecondary,
                uncheckedTrackColor = LeusisColors.SurfaceInner,
                uncheckedBorderColor = LeusisColors.BorderSubtle
            )
        )
    }
}

@Composable
internal fun StatusTile(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    statusText: String,
    isPositive: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit
) {
    val accent = accentOverride ?: if (isPositive) LeusisColors.AccentEmerald else LeusisColors.AccentAmber
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = LeusisColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (isPositive) LeusisColors.BorderSubtle else accent.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
            Column {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = LeusisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = statusText,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun LogLine(line: String) {
    val closeBracket = line.indexOf(']')
    val tsPart = if (line.startsWith('[') && closeBracket > 0) line.substring(0, closeBracket + 1) else ""
    val msgPart = if (tsPart.isNotEmpty()) line.substring(closeBracket + 1) else line
    val msgColor = when {
        msgPart.contains("error", ignoreCase = true) ||
            msgPart.contains("401") ||
            msgPart.contains("failed", ignoreCase = true) ||
            msgPart.contains("PAUSE", ignoreCase = true) ||
            msgPart.contains("disconnected", ignoreCase = true) -> LeusisColors.LogError
        msgPart.contains("MCP") ||
            msgPart.contains("SSE connected") ||
            msgPart.contains("granted") ||
            msgPart.contains("saved") -> LeusisColors.LogInfo
        else -> LeusisColors.TextSecondary
    }
    Text(
        text = buildAnnotatedString {
            if (tsPart.isNotEmpty()) {
                withStyle(SpanStyle(color = LeusisColors.TextMuted)) {
                    append(tsPart)
                }
            }
            withStyle(SpanStyle(color = msgColor)) {
                append(msgPart)
            }
        },
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
}
