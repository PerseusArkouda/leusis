package dev.leusis.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.core.AgentCallLauncher
import dev.leusis.app.core.ParsedCallUri

@Composable
internal fun NoSipClientDialog(
    parsed: ParsedCallUri,
    onDismiss: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LeusisColors.SurfaceCard,
        title = {
            Text(
                text = "No SIP app found",
                color = LeusisColors.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Install a SIP client such as Linphone to place free encrypted sip: calls directly to your agent over Tailscale.",
                    color = LeusisColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = LeusisColors.SurfaceInner,
                    border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                ) {
                    Text(
                        text = parsed.normalizedUri,
                        modifier = Modifier.padding(10.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = LeusisColors.AccentCyan
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val opened = AgentCallLauncher.openLinphoneInstall(context)
                    onDismiss()
                    if (!opened) {
                        onShowMessage("Could not open Play Store")
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = LeusisColors.AccentCyan,
                    contentColor = Color(0xFF042029)
                )
            ) {
                Text("Install Linphone", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        copySensitiveText(context, "Leusis SIP URI", parsed.normalizedUri)
                        onShowMessage("Copied SIP URI")
                        onDismiss()
                    }
                ) {
                    Text("Copy URI", color = LeusisColors.AccentCyan)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = LeusisColors.TextSecondary)
                }
            }
        }
    )
}
