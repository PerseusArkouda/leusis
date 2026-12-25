package dev.leusis.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LiveCallPhase {
    IDLE,
    RINGING_INBOUND,
    CONNECTING,
    ACTIVE,
    ENDING,
    ERROR
}

data class IncomingRing(
    val id: String,
    val callerName: String,
    val message: String,
    val profileId: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class LiveCaption(
    val role: String,
    val text: String,
    val isFinal: Boolean = true,
    val seq: Long = 0L
)

data class LiveCallSnapshot(
    val phase: LiveCallPhase = LiveCallPhase.IDLE,
    val profileName: String = "",
    val sessionId: String = "",
    val startedAtMs: Long = 0L,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = true,
    val isModelSpeaking: Boolean = false,
    val statusText: String = "",
    val errorMessage: String? = null,
    val incomingRing: IncomingRing? = null,
    val captions: List<LiveCaption> = emptyList()
)

interface LiveCallController {
    fun startOutgoingCall(initialPrompt: String? = null): Result<Unit>
    fun triggerIncomingRing(callerName: String, message: String): Result<String>
    fun acceptIncomingRing()
    fun declineIncomingRing()
    fun hangUp()
    fun toggleMute()
    fun toggleSpeaker()
    fun sendTextTurn(text: String)
}

object LiveCallBus {
    private val _state = MutableStateFlow(LiveCallSnapshot())
    val state = _state.asStateFlow()

    @Volatile
    var controller: LiveCallController? = null

    @Volatile
    var isActivityForeground: Boolean = false

    @Volatile
    var autoForegroundedForCall: Boolean = false

    @Volatile
    var onReturnToPreviousApp: (() -> Unit)? = null

    fun markAutoForegroundedIfBackground() {
        if (!isActivityForeground) {
            autoForegroundedForCall = true
        }
    }

    fun returnToPreviousAppIfAutoLaunched() {
        if (autoForegroundedForCall) {
            autoForegroundedForCall = false
            onReturnToPreviousApp?.invoke()
        }
    }

    fun update(transform: (LiveCallSnapshot) -> LiveCallSnapshot) {
        _state.update(transform)
    }

    fun reset() {
        _state.value = LiveCallSnapshot()
    }
}
