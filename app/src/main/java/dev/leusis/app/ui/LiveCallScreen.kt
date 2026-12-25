package dev.leusis.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallPhase
import dev.leusis.app.core.LiveCallSnapshot
import dev.leusis.app.core.LiveCaption
import kotlinx.coroutines.delay

@Composable
internal fun LiveCallScreen(snapshot: LiveCallSnapshot) {
    val bgBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF07131B), LeusisColors.BgDeep, Color(0xFF050A0E))
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        when (snapshot.phase) {
            LiveCallPhase.RINGING_INBOUND -> IncomingRingContent(snapshot)
            LiveCallPhase.ERROR -> ErrorCallContent(snapshot)
            else -> ActiveCallContent(snapshot)
        }
    }
}

@Composable
private fun IncomingRingContent(snapshot: LiveCallSnapshot) {
    val ring = snapshot.incomingRing
    val pulse = rememberInfiniteTransition(label = "ringPulse")
    val ringScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "ringScale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                color = LeusisColors.AccentEmerald.copy(alpha = 0.16f),
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, LeusisColors.AccentEmerald.copy(alpha = 0.5f))
            ) {
                Text(
                    text = "INCOMING AGENT CALL",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = LeusisColors.AccentEmerald
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = ring?.callerName ?: snapshot.profileName.ifBlank { "Agent" },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = LeusisColors.TextPrimary
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(132.dp)
                        .scale(ringScale)
                        .clip(CircleShape)
                        .background(LeusisColors.AccentEmerald.copy(alpha = 0.16f))
                )
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(CircleShape)
                        .background(LeusisColors.AccentEmerald.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Call,
                        contentDescription = null,
                        tint = LeusisColors.AccentEmerald,
                        modifier = Modifier.size(44.dp)
                    )
                }
            }

            if (!ring?.message.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 170.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = LeusisColors.SurfaceCard,
                    border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                ) {
                    Text(
                        text = ring?.message.orEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        fontSize = 14.sp,
                        color = LeusisColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleCallAction(
                icon = Icons.Rounded.CallEnd,
                label = "Decline",
                bg = LeusisColors.AccentRed,
                iconTint = Color.White,
                sizeDp = 70,
                onClick = { LiveCallBus.controller?.declineIncomingRing() }
            )
            CircleCallAction(
                icon = Icons.Rounded.Call,
                label = "Answer",
                bg = LeusisColors.AccentEmerald,
                iconTint = Color(0xFF042029),
                sizeDp = 70,
                onClick = { LiveCallBus.controller?.acceptIncomingRing() }
            )
        }
    }
}

@Composable
private fun ErrorCallContent(snapshot: LiveCallSnapshot) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Call could not connect",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = LeusisColors.LogError
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = snapshot.errorMessage ?: "Unknown error",
            fontSize = 13.sp,
            color = LeusisColors.TextSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 19.sp
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = {
                LiveCallBus.reset()
                LiveCallBus.returnToPreviousAppIfAutoLaunched()
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = LeusisColors.AccentCyan,
                contentColor = Color(0xFF042029)
            )
        ) {
            Text("Close", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ActiveCallContent(snapshot: LiveCallSnapshot) {
    var elapsedSec by remember(snapshot.startedAtMs) { mutableLongStateOf(0L) }
    var showTextInput by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(snapshot.phase, snapshot.startedAtMs) {
        if (snapshot.phase == LiveCallPhase.ACTIVE && snapshot.startedAtMs > 0L) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - snapshot.startedAtMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        }
    }

    LaunchedEffect(snapshot.captions.size, snapshot.captions.lastOrNull()?.text) {
        if (snapshot.captions.isNotEmpty()) {
            listState.animateScrollToItem(snapshot.captions.lastIndex)
        }
    }

    val accent = when {
        snapshot.isMuted -> LeusisColors.AccentAmber
        snapshot.isModelSpeaking -> LeusisColors.AccentCyan
        snapshot.phase == LiveCallPhase.ACTIVE -> LeusisColors.AccentEmerald
        else -> LeusisColors.TextMuted
    }

    val pulse = rememberInfiniteTransition(label = "orbPulse")
    val scale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (snapshot.isModelSpeaking) 1.22f else 1.08f,
        animationSpec = infiniteRepeatable(
            tween(if (snapshot.isModelSpeaking) 450 else 1100),
            RepeatMode.Reverse
        ),
        label = "orbScale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = snapshot.profileName.ifBlank { "Agent" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = LeusisColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (snapshot.phase == LiveCallPhase.ACTIVE) {
                        val m = elapsedSec / 60
                        val s = elapsedSec % 60
                        "${snapshot.statusText} • %02d:%02d".format(m, s)
                    } else {
                        snapshot.statusText.ifBlank { "Connecting…" }
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = accent
                )
            }
            Surface(
                color = LeusisColors.AccentCyan.copy(alpha = 0.14f),
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.4f))
            ) {
                Text(
                    text = "GEMINI LIVE",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = LeusisColors.AccentCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Animated voice orb
        Box(
            modifier = Modifier.size(110.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f))
            )
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.24f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        snapshot.isMuted -> Icons.Rounded.MicOff
                        snapshot.isModelSpeaking -> Icons.Rounded.RecordVoiceOver
                        else -> Icons.Rounded.Mic
                    },
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Rolling live captions
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(18.dp),
            color = LeusisColors.SurfaceCard.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
        ) {
            if (snapshot.captions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (snapshot.phase == LiveCallPhase.ACTIVE) {
                            "Speak naturally — ask anything, control the phone, or assign a task to ${snapshot.profileName}."
                        } else {
                            "Setting up secure Gemini Live audio…"
                        },
                        fontSize = 12.5.sp,
                        color = LeusisColors.TextMuted,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(snapshot.captions, key = { it.seq }) { cap ->
                        CaptionBubble(cap)
                    }
                }
            }
        }

        if (showTextInput) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = textDraft,
                    onValueChange = { textDraft = it },
                    placeholder = { Text("Send text into this call…", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LeusisColors.AccentCyan,
                        unfocusedBorderColor = LeusisColors.BorderSubtle,
                        focusedContainerColor = LeusisColors.SurfaceInner,
                        unfocusedContainerColor = LeusisColors.SurfaceInner
                    ),
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = LeusisColors.TextPrimary),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        if (textDraft.isNotBlank()) {
                            LiveCallBus.controller?.sendTextTurn(textDraft)
                            textDraft = ""
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Send",
                        tint = LeusisColors.AccentCyan
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Controls bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleCallAction(
                icon = if (snapshot.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                label = if (snapshot.isMuted) "Unmute" else "Mute",
                bg = if (snapshot.isMuted) LeusisColors.AccentAmber else LeusisColors.SurfaceCard,
                iconTint = if (snapshot.isMuted) Color(0xFF1F1300) else LeusisColors.TextPrimary,
                sizeDp = 54,
                onClick = { LiveCallBus.controller?.toggleMute() }
            )
            CircleCallAction(
                icon = Icons.Rounded.CallEnd,
                label = "Hang up",
                bg = LeusisColors.AccentRed,
                iconTint = Color.White,
                sizeDp = 66,
                onClick = { LiveCallBus.controller?.hangUp() }
            )
            CircleCallAction(
                icon = if (snapshot.isSpeakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.Hearing,
                label = if (snapshot.isSpeakerOn) "Speaker" else "Earpiece",
                bg = if (snapshot.isSpeakerOn) LeusisColors.AccentCyan.copy(alpha = 0.22f) else LeusisColors.SurfaceCard,
                iconTint = if (snapshot.isSpeakerOn) LeusisColors.AccentCyan else LeusisColors.TextPrimary,
                sizeDp = 54,
                onClick = { LiveCallBus.controller?.toggleSpeaker() }
            )
            CircleCallAction(
                icon = Icons.Rounded.Keyboard,
                label = "Type",
                bg = if (showTextInput) LeusisColors.AccentCyan.copy(alpha = 0.22f) else LeusisColors.SurfaceCard,
                iconTint = if (showTextInput) LeusisColors.AccentCyan else LeusisColors.TextPrimary,
                sizeDp = 54,
                onClick = { showTextInput = !showTextInput }
            )
        }
    }
}

@Composable
private fun CaptionBubble(caption: LiveCaption) {
    val (label, bg, fg, align) = when (caption.role) {
        "user" -> Quad("You", LeusisColors.AccentCyan.copy(alpha = 0.14f), LeusisColors.TextPrimary, Alignment.End)
        "tool" -> Quad("Action", LeusisColors.AccentAmber.copy(alpha = 0.12f), LeusisColors.AccentAmber, Alignment.CenterHorizontally)
        else -> Quad("Agent", LeusisColors.SurfaceInner, LeusisColors.TextPrimary, Alignment.Start)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = align
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = LeusisColors.TextMuted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = bg,
            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
        ) {
            Text(
                text = caption.text,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                fontSize = if (caption.role == "tool") 11.sp else 12.5.sp,
                fontFamily = if (caption.role == "tool") FontFamily.Monospace else FontFamily.Default,
                color = fg,
                lineHeight = 17.sp
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun CircleCallAction(
    icon: ImageVector,
    label: String,
    bg: Color,
    iconTint: Color,
    sizeDp: Int,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Surface(
            onClick = onClick,
            modifier = Modifier.size(sizeDp.dp),
            shape = CircleShape,
            color = bg,
            border = if (bg == LeusisColors.SurfaceCard) BorderStroke(1.dp, LeusisColors.BorderSubtle) else null
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = iconTint,
                    modifier = Modifier.size((sizeDp * 0.44f).dp)
                )
            }
        }
        Text(
            text = label,
            fontSize = 11.sp,
            color = LeusisColors.TextSecondary
        )
    }
}
