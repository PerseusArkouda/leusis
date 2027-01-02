package dev.leusis.app.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.ContactsHelper
import dev.leusis.app.core.IncomingRing
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallController
import dev.leusis.app.core.LiveCallPhase
import dev.leusis.app.core.LiveCaption
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.SafetyGuardrails
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceTaskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

object GeminiLiveCallManager : LiveCallController {
    private const val RING_CHANNEL_ID = "leusis_incoming_call"
    private const val RING_NOTIF_ID = 2042
    private const val RING_TIMEOUT_MS = 45_000L
    private const val OUTGOING_RING_MIN_MS = 2_200L
    private const val MAX_CAPTIONS = 30
    private const val MIC_CHUNK_BYTES = 3200 // 100ms @ 16kHz 16-bit mono PCM

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private val webhookClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var aec: AcousticEchoCanceler? = null
    @Volatile private var ns: NoiseSuppressor? = null
    @Volatile private var agc: AutomaticGainControl? = null
    @Volatile private var audioFocusRequest: AudioFocusRequest? = null
    @Volatile private var ringAudioFocusRequest: AudioFocusRequest? = null
    @Volatile private var ringtone: Ringtone? = null
    @Volatile private var vibrator: Vibrator? = null
    @Volatile private var ringbackTrack: AudioTrack? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val callFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            LeusisState.log("Live Call audio focus change: $change")
            if (ActiveCallGuard.isExternalCallActive(appContext)) {
                onExternalPhoneCallStarted()
            }
        }
    }

    private var micJob: Job? = null
    private var playJob: Job? = null
    private var ringTimeoutJob: Job? = null
    private var setupTimeoutJob: Job? = null
    private var ringbackJob: Job? = null
    private var hangUpFallbackJob: Job? = null
    private var externalCallGuardJob: Job? = null
    private var playbackChannel: Channel<ByteArray>? = null

    private val isMuted = AtomicBoolean(false)
    private val isSpeakerOn = AtomicBoolean(true)
    private val receivedFirstAudio = AtomicBoolean(false)
    private val callActive = AtomicBoolean(false)
    private val pendingHangUpAfterTurn = AtomicBoolean(false)
    private val captionSeq = AtomicLong(0L)

    @Volatile private var currentSessionId: String = ""
    @Volatile private var currentProfileId: String = ""
    @Volatile private var currentProfileName: String = ""
    @Volatile private var pendingInitialPrompt: String? = null
    @Volatile private var resolvedCallLanguage: String = "en-US"
    @Volatile private var callConnectStartMs: Long = 0L
    @Volatile private var isOutgoingCall: Boolean = true

    private val transcriptLock = Any()
    private val userTranscriptBuf = StringBuilder()
    private val modelTranscriptBuf = StringBuilder()

    fun ensureInitialized(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
            createRingChannel(ctx)
        }
        ActiveCallGuard.init(ctx)
        LiveCallBus.controller = this
        if (externalCallGuardJob?.isActive != true) {
            externalCallGuardJob = scope.launch {
                ActiveCallGuard.isPhoneCallActive.collect { active ->
                    if (active) {
                        onExternalPhoneCallStarted()
                    }
                }
            }
        }
    }

    fun onExternalPhoneCallStarted() {
        val phase = LiveCallBus.state.value.phase
        if (phase == LiveCallPhase.RINGING_INBOUND) {
            val ring = LiveCallBus.state.value.incomingRing
            stopRinging()
            if (ring != null) {
                val interrupted = SessionStore.startSession(ring.profileId, ring.callerName, "INBOUND_RING")
                SessionStore.appendEntry(interrupted.id, "assistant", ring.message)
                SessionStore.endSession(
                    interrupted.id,
                    status = "blocked_in_call",
                    summary = "Blocked (phone call): ${ring.message}"
                )
            }
            LiveCallBus.reset()
            LiveCallBus.returnToPreviousAppIfAutoLaunched()
            LeusisState.log("Stopped incoming agent ring: active phone call detected")
            return
        }
        if (callActive.get() || phase == LiveCallPhase.CONNECTING || phase == LiveCallPhase.ACTIVE) {
            stopRinging()
            stopRingbackTone()
            LeusisState.log("Ending Leusis Live Call: active phone call detected")
            cleanupCall("interrupted_by_phone_call")
        }
    }

    private fun createRingChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(RING_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    RING_CHANNEL_ID,
                    "Incoming Agent Calls",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Rings when your AI agent calls you back inside Leusis"
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    override fun startOutgoingCall(initialPrompt: String?): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("Call manager not initialized"))
        if (ActiveCallGuard.isExternalCallActive(ctx)) {
            LeusisState.log("Outgoing Live Call blocked: active phone call in progress")
            return Result.failure(IllegalStateException(SafetyGuardrails.activePhoneCallErrorMessage()))
        }
        val apiKey = LeusisState.geminiApiKey
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("Set your Gemini API key in Settings first"))
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return Result.failure(IllegalStateException("Microphone permission required"))
        }
        if (callActive.get()) {
            return Result.success(Unit)
        }
        stopRinging(abandonFocus = false)
        startLiveSession(
            ctx = ctx,
            sessionType = "LIVE_CALL",
            initialPrompt = initialPrompt
        )
        return Result.success(Unit)
    }

    override fun triggerIncomingRing(callerName: String, message: String): Result<String> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("Call manager not initialized"))
        if (LeusisState.isPaused.value) {
            return Result.failure(IllegalStateException("PAUSED_BY_USER"))
        }
        if (ActiveCallGuard.isExternalCallActive(ctx)) {
            LeusisState.log("Incoming ring blocked (active phone call): $callerName")
            return Result.failure(IllegalStateException(SafetyGuardrails.activePhoneCallErrorMessage()))
        }
        if (LeusisState.geminiApiKey.isBlank()) {
            return Result.failure(IllegalStateException("Gemini API key is not configured in Leusis Settings"))
        }
        val cleanedCaller = callerName.trim().ifEmpty { LeusisState.getActiveProfile()?.name ?: "Agent" }
        val cleanedMessage = message.trim().ifEmpty { "Ready with an update." }

        val phase = LiveCallBus.state.value.phase
        if (phase == LiveCallPhase.ACTIVE || phase == LiveCallPhase.CONNECTING) {
            sendTextTurn("[Update from $cleanedCaller]: $cleanedMessage — Deliver this update aloud to the user concisely right now.")
            return Result.success("DELIVERED_TO_ACTIVE_CALL")
        }

        val activeProfile = LeusisState.getActiveProfile()
        val ring = IncomingRing(
            id = UUID.randomUUID().toString().replace("-", "").take(8),
            callerName = cleanedCaller,
            message = cleanedMessage,
            profileId = activeProfile?.id.orEmpty()
        )
        LiveCallBus.update {
            it.copy(
                phase = LiveCallPhase.RINGING_INBOUND,
                profileName = cleanedCaller,
                incomingRing = ring,
                errorMessage = null,
                statusText = "Incoming call…",
                captions = emptyList()
            )
        }

        startRingtoneAndNotification(ctx, ring)
        tryBringAppToFront(ctx)
        LeusisState.log("Incoming ring from $cleanedCaller")

        ringTimeoutJob?.cancel()
        ringTimeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            if (LiveCallBus.state.value.phase == LiveCallPhase.RINGING_INBOUND) {
                stopRinging()
                val missed = SessionStore.startSession(ring.profileId, ring.callerName, "INBOUND_RING")
                SessionStore.appendEntry(missed.id, "assistant", ring.message)
                SessionStore.endSession(missed.id, status = "missed", summary = "Missed: ${ring.message}")
                LiveCallBus.reset()
                LiveCallBus.returnToPreviousAppIfAutoLaunched()
                LeusisState.log("Missed incoming call from ${ring.callerName}")
            }
        }
        return Result.success("RINGING")
    }

    override fun acceptIncomingRing() {
        val ctx = appContext ?: return
        val ring = LiveCallBus.state.value.incomingRing ?: return
        if (ActiveCallGuard.isExternalCallActive(ctx)) {
            stopRinging()
            LeusisState.log("Accept incoming ring blocked: active phone call in progress")
            LiveCallBus.reset()
            LiveCallBus.returnToPreviousAppIfAutoLaunched()
            return
        }
        stopRinging(abandonFocus = false)
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            abandonRingAudioFocus(ctx)
            LiveCallBus.update {
                it.copy(
                    phase = LiveCallPhase.ERROR,
                    errorMessage = "Microphone permission is required to answer",
                    incomingRing = null
                )
            }
            return
        }
        val prompt = "The user just answered your incoming call. Greet them briefly and naturally in their language and deliver this message from ${ring.callerName}: \"${ring.message}\". Then ask if they want to follow up or assign another task."
        startLiveSession(
            ctx = ctx,
            sessionType = "INBOUND_RING",
            initialPrompt = prompt,
            overrideCallerName = ring.callerName
        )
    }

    override fun declineIncomingRing() {
        val ring = LiveCallBus.state.value.incomingRing
        stopRinging()
        if (ring != null) {
            val declined = SessionStore.startSession(ring.profileId, ring.callerName, "INBOUND_RING")
            SessionStore.appendEntry(declined.id, "assistant", ring.message)
            SessionStore.endSession(declined.id, status = "declined", summary = "Declined: ${ring.message}")
            LeusisState.log("Declined incoming call from ${ring.callerName}")
        }
        LiveCallBus.reset()
        LiveCallBus.returnToPreviousAppIfAutoLaunched()
    }

    override fun hangUp() {
        stopRinging()
        stopRingbackTone()
        val wasActive = callActive.get() || LiveCallBus.state.value.phase != LiveCallPhase.IDLE
        if (!wasActive) return
        LiveCallBus.update { it.copy(phase = LiveCallPhase.ENDING, statusText = "Ending call…") }
        cleanupCall("completed")
    }

    override fun toggleMute() {
        val next = !isMuted.get()
        isMuted.set(next)
        LiveCallBus.update { it.copy(isMuted = next) }
        if (next) {
            runCatching { webSocket?.send(GeminiLiveProtocol.buildAudioStreamEndMessage()) }
        }
    }

    override fun toggleSpeaker() {
        val next = !isSpeakerOn.get()
        isSpeakerOn.set(next)
        appContext?.let { applyAudioRoute(it, next) }
        LiveCallBus.update { it.copy(isSpeakerOn = next) }
    }

    override fun sendTextTurn(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val ws = webSocket ?: return
        flushUserTranscript()
        if (currentSessionId.isNotBlank()) {
            SessionStore.appendEntry(currentSessionId, "user", cleaned)
        }
        appendFinalCaption("user", cleaned)
        ws.send(GeminiLiveProtocol.buildRealtimeTextMessage(cleaned))
    }

    private fun startLiveSession(
        ctx: Context,
        sessionType: String,
        initialPrompt: String?,
        overrideCallerName: String? = null
    ) {
        val apiKey = LeusisState.geminiApiKey
        val voice = LeusisState.geminiVoice.value
        val model = LeusisState.geminiModel.value
        val profile = LeusisState.getActiveProfile()
        currentProfileId = profile?.id ?: "default"
        currentProfileName = overrideCallerName ?: profile?.name ?: "Agent"
        pendingInitialPrompt = initialPrompt
        resolvedCallLanguage = LeusisState.resolveGeminiLanguageTag()
        isOutgoingCall = sessionType == "LIVE_CALL"
        callConnectStartMs = System.currentTimeMillis()

        val session = SessionStore.startSession(currentProfileId, currentProfileName, sessionType)
        currentSessionId = session.id

        isMuted.set(false)
        isSpeakerOn.set(true)
        receivedFirstAudio.set(false)
        callActive.set(true)
        pendingHangUpAfterTurn.set(false)
        hangUpFallbackJob?.cancel()
        hangUpFallbackJob = null
        synchronized(transcriptLock) {
            userTranscriptBuf.setLength(0)
            modelTranscriptBuf.setLength(0)
        }

        LiveCallBus.update {
            it.copy(
                phase = LiveCallPhase.CONNECTING,
                profileName = currentProfileName,
                sessionId = session.id,
                startedAtMs = 0L,
                isMuted = false,
                isSpeakerOn = true,
                isModelSpeaking = false,
                statusText = if (isOutgoingCall) "Ringing $currentProfileName…" else "Connecting…",
                errorMessage = null,
                incomingRing = null,
                captions = emptyList()
            )
        }

        prepareCallAudioRoute(ctx)
        if (isOutgoingCall) {
            startRingbackTone()
        }

        val systemInstruction = buildSystemInstruction(
            profileName = currentProfileName,
            clientLabel = profile?.clientType?.displayLabel ?: "Agent",
            hasWebhook = profile?.webhookUrl?.isNotBlank() == true,
            languageTag = resolvedCallLanguage
        )
        val setupPayload = GeminiLiveProtocol.buildSetupMessage(
            model = model,
            voiceName = voice,
            systemInstruction = systemInstruction,
            languageCode = resolvedCallLanguage
        )

        val request = Request.Builder()
            .url(GeminiLiveProtocol.WS_URL)
            .addHeader("x-goog-api-key", apiKey)
            .build()

        LeusisState.log("Live Call connecting ($currentProfileName, model=$model, voice=$voice)")

        setupTimeoutJob?.cancel()
        setupTimeoutJob = scope.launch {
            delay(15_000L)
            if (callActive.get() && LiveCallBus.state.value.phase == LiveCallPhase.CONNECTING) {
                Log.w("GeminiLiveCall", "Timed out waiting for Gemini Live setupComplete")
                failCall("Timed out waiting for Gemini Live setup")
            }
        }

        webSocket = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                LeusisState.log("Live WS opened, sending setup")
                webSocket.send(setupPayload)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleRawMessage(ctx, webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleRawMessage(ctx, webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (callActive.get()) {
                    val detail = reason.ifBlank { "no reason" }
                    LeusisState.log("Live Call closing ($code): $detail")
                    if (LiveCallBus.state.value.phase == LiveCallPhase.CONNECTING) {
                        failCall("Closed ($code): $detail")
                    } else {
                        cleanupCall("completed")
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (callActive.get()) {
                    val detail = reason.ifBlank { "no reason" }
                    LeusisState.log("Live Call closed ($code): $detail")
                    if (LiveCallBus.state.value.phase == LiveCallPhase.CONNECTING) {
                        failCall("Closed ($code): $detail")
                    } else {
                        cleanupCall("completed")
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!callActive.get()) return
                val codeInfo = response?.code?.let { "HTTP $it" } ?: (t.message ?: "Connection failed")
                Log.e("GeminiLiveCall", "WebSocket failure: $codeInfo", t)
                LeusisState.log("Live Call error: $codeInfo")
                failCall(codeInfo)
            }
        })
    }

    private fun handleRawMessage(ctx: Context, webSocket: WebSocket, text: String) {
        if (!callActive.get()) return
        val events = GeminiLiveProtocol.parseServerMessage(text)
        for (event in events) {
            handleServerEvent(ctx, webSocket, event)
        }
    }

    private fun handleServerEvent(ctx: Context, ws: WebSocket, event: LiveServerEvent) {
        when (event) {
            is LiveServerEvent.SetupComplete -> {
                setupTimeoutJob?.cancel()
                setupTimeoutJob = null
                scope.launch {
                    if (isOutgoingCall) {
                        val elapsed = System.currentTimeMillis() - callConnectStartMs
                        val remaining = OUTGOING_RING_MIN_MS - elapsed
                        if (remaining > 0L) delay(remaining)
                    }
                    if (!callActive.get()) return@launch
                    stopRingbackTone()
                    val now = System.currentTimeMillis()
                    LiveCallBus.update {
                        it.copy(
                            phase = LiveCallPhase.ACTIVE,
                            startedAtMs = now,
                            statusText = "Connected"
                        )
                    }
                    startAudioIo(ctx, ws)
                    if (!callActive.get()) return@launch
                    val initial = pendingInitialPrompt
                    pendingInitialPrompt = null
                    if (!initial.isNullOrBlank()) {
                        ws.send(GeminiLiveProtocol.buildRealtimeTextMessage(initial))
                    } else if (isOutgoingCall) {
                        val pickupCue = if (resolvedCallLanguage.startsWith("el", ignoreCase = true)) {
                            "Ο χρήστης μόλις σε κάλεσε και σήκωσες το τηλέφωνο. Πες έναν πολύ σύντομο, φυσικό χαιρετισμό στα Ελληνικά (π.χ. «Έλα, πες μου!»)."
                        } else {
                            "The user just called you and you just picked up the phone. Say a very brief, natural 2-4 word phone greeting in their language."
                        }
                        ws.send(GeminiLiveProtocol.buildRealtimeTextMessage(pickupCue))
                    }
                    LeusisState.log("Live Call active ($currentProfileName)")
                }
            }

            is LiveServerEvent.AudioChunk -> {
                val raw = try {
                    Base64.decode(event.base64Pcm, Base64.DEFAULT)
                } catch (_: Exception) {
                    return
                }
                if (!receivedFirstAudio.get()) {
                    if (GeminiLiveProtocol.shouldDiscardLeadingZeroPcm(raw)) return
                    receivedFirstAudio.set(true)
                }
                if (!LiveCallBus.state.value.isModelSpeaking) {
                    LiveCallBus.update { it.copy(isModelSpeaking = true, statusText = "Speaking…") }
                }
                playbackChannel?.trySend(raw)
            }

            is LiveServerEvent.InputTranscript -> {
                flushModelTranscript()
                val text = synchronized(transcriptLock) {
                    userTranscriptBuf.append(event.text)
                    userTranscriptBuf.toString().trim()
                }
                upsertStreamingCaption("user", text)
            }

            is LiveServerEvent.OutputTranscript -> {
                flushUserTranscript()
                val text = synchronized(transcriptLock) {
                    modelTranscriptBuf.append(event.text)
                    modelTranscriptBuf.toString().trim()
                }
                upsertStreamingCaption("assistant", text)
            }

            is LiveServerEvent.Interrupted -> {
                drainAndFlushPlayback()
                flushModelTranscript()
                if (pendingHangUpAfterTurn.get()) {
                    hangUpFallbackJob?.cancel()
                    hangUpFallbackJob = scope.launch {
                        delay(1_200L)
                        if (callActive.get() && pendingHangUpAfterTurn.getAndSet(false)) {
                            hangUp()
                        }
                    }
                    return
                }
                LiveCallBus.update { it.copy(isModelSpeaking = false, statusText = "Listening…") }
            }

            is LiveServerEvent.TurnComplete -> {
                flushUserTranscript()
                flushModelTranscript()
                if (pendingHangUpAfterTurn.getAndSet(false)) {
                    hangUpFallbackJob?.cancel()
                    hangUpFallbackJob = null
                    scope.launch {
                        delay(650L)
                        if (callActive.get()) hangUp()
                    }
                    return
                }
                LiveCallBus.update { it.copy(isModelSpeaking = false, statusText = if (isMuted.get()) "Muted" else "Listening…") }
            }

            is LiveServerEvent.ToolCallRequest -> {
                flushUserTranscript()
                scope.launch {
                    val result = executeLiveTool(ctx, event.name, event.args)
                    if (callActive.get()) {
                        ws.send(GeminiLiveProtocol.buildToolResponseMessage(event.id, event.name, result))
                    }
                }
            }

            is LiveServerEvent.GoAway -> {
                LeusisState.log("Live Call GoAway (${event.timeLeft ?: "soon"})")
            }

            is LiveServerEvent.ServerError -> {
                LeusisState.log("Gemini Live server error: ${event.message}")
                failCall(event.message)
            }
        }
    }

    private suspend fun executeLiveTool(ctx: Context, name: String, args: JsonObject): String {
        if (name == "end_call") {
            appendFinalCaption("tool", "📞 Ending call…")
            if (currentSessionId.isNotBlank()) {
                SessionStore.appendEntry(currentSessionId, "tool", "end_call")
            }
            pendingHangUpAfterTurn.set(true)
            hangUpFallbackJob?.cancel()
            hangUpFallbackJob = scope.launch {
                delay(4_500L)
                if (callActive.get() && pendingHangUpAfterTurn.getAndSet(false)) {
                    hangUp()
                }
            }
            return "OK: Hanging up right after your brief goodbye."
        }

        if (ActiveCallGuard.isExternalCallActive(ctx)) {
            return SafetyGuardrails.activePhoneCallErrorMessage()
        }

        if (name == "dispatch_task") {
            val taskText = args["task"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (taskText.isEmpty()) return "ERROR: 'task' argument is required"
            val kind = args["kind"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "task" }
            val extraCtx = args["context"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return handleDispatchTask(taskText, kind, extraCtx)
        }

        if (name == "schedule_task") {
            val delaySec = args["delay_sec"]?.jsonPrimitive?.intOrNull?.toLong()
                ?: return "ERROR: 'delay_sec' argument is required"
            val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (message.isEmpty()) return "ERROR: 'message' argument is required"
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "ring" }
            val sched = ScheduledTaskStore.schedule(
                delaySec = delaySec,
                action = action,
                message = message,
                profileId = currentProfileId,
                profileName = currentProfileName
            )
            appendFinalCaption("tool", "⏰ ${sched.action} in ${delaySec.coerceIn(5L, 86_400L)}s: ${sched.message}")
            return "OK: Scheduled [${sched.id}] action=${sched.action} in ${delaySec.coerceIn(5L, 86_400L)}s: ${sched.message}"
        }

        if (name == "list_scheduled_tasks") {
            val list = ScheduledTaskStore.list(includeHistory = false)
            if (list.isEmpty()) return "No upcoming scheduled tasks."
            val now = System.currentTimeMillis()
            return list.joinToString("\n") { t ->
                val remSec = ((t.triggerAtMs - now) / 1000L).coerceAtLeast(0L)
                "[${t.id}] ${t.action} in ${remSec}s: ${t.message}"
            }
        }

        if (name == "cancel_scheduled_task") {
            val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty()) return "ERROR: 'id' argument is required"
            return if (ScheduledTaskStore.cancel(id)) "OK: Cancelled [$id]" else "ERROR: Scheduled task '$id' not found"
        }

        if (LeusisState.isPaused.value) {
            return "ERROR: PAUSED_BY_USER"
        }

        val controller = LeusisState.deviceController
        appendFinalCaption("tool", "⚡ $name")
        if (currentSessionId.isNotBlank()) {
            SessionStore.appendEntry(currentSessionId, "tool", "$name(${args.toString().take(120)})")
        }

        return when (name) {
            "search_contacts" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: ContactsHelper.DEFAULT_LIMIT)
                    .coerceIn(1, ContactsHelper.MAX_LIMIT)
                ContactsHelper.searchContacts(ctx, query, limit)
            }
            "search_memory" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 5).coerceIn(1, 20)
                MemoryStore.formatForMcp(MemoryStore.search(query, pkg, limit))
            }
            "save_memory" -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val steps = args["steps"]?.let { el ->
                    runCatching { el.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull()
                }?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                if (title.isEmpty() || steps.isEmpty()) {
                    "ERROR: 'title' and non-empty 'steps' are required"
                } else {
                    val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull
                    val quirks = args["quirks"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val saved = MemoryStore.save(ctx, title, steps, pkg, emptyList(), quirks)
                    "OK: Saved memory [${saved.id}] '${saved.title}'"
                }
            }
            "rate_memory" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val outcome = args["outcome"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                val success = when (outcome) {
                    "success", "ok", "worked" -> true
                    "failure", "fail", "failed", "broken" -> false
                    else -> null
                }
                if (id.isEmpty() || success == null) {
                    "ERROR: 'id' and 'outcome' ('success' or 'failure') are required"
                } else {
                    val note = args["note"]?.jsonPrimitive?.contentOrNull
                    val updated = MemoryStore.rate(ctx, id, success, note)
                    if (updated != null) "OK: Rated [${updated.id}] -> ok=${updated.successCount}, fail=${updated.failCount}"
                    else "ERROR: Memory id '$id' not found"
                }
            }
            "get_ui_tree" -> {
                controller?.getPrunedUiTree(args["include_bounds"]?.jsonPrimitive?.booleanOrNull ?: false)
                    ?: "ERROR: AccessibilityService not connected"
            }
            "tap" -> {
                controller?.tap(
                    args["node_id"]?.jsonPrimitive?.intOrNull,
                    args["x"]?.jsonPrimitive?.floatOrNull,
                    args["y"]?.jsonPrimitive?.floatOrNull,
                    args["fallback_gesture"]?.jsonPrimitive?.booleanOrNull ?: false,
                    args["normalized"]?.jsonPrimitive?.booleanOrNull ?: false
                ) ?: "ERROR: AccessibilityService not connected"
            }
            "type_text" -> {
                controller?.typeText(
                    args["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args["node_id"]?.jsonPrimitive?.intOrNull
                ) ?: "ERROR: AccessibilityService not connected"
            }
            "swipe" -> {
                controller?.swipe(
                    args["start_x"]?.jsonPrimitive?.floatOrNull ?: 500f,
                    args["start_y"]?.jsonPrimitive?.floatOrNull ?: 1500f,
                    args["end_x"]?.jsonPrimitive?.floatOrNull ?: 500f,
                    args["end_y"]?.jsonPrimitive?.floatOrNull ?: 500f,
                    (args["duration_ms"]?.jsonPrimitive?.intOrNull ?: 350).toLong(),
                    args["normalized"]?.jsonPrimitive?.booleanOrNull ?: false
                ) ?: "ERROR: AccessibilityService not connected"
            }
            "press_key" -> {
                controller?.pressKey(args["action"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: "ERROR: AccessibilityService not connected"
            }
            "launch_app" -> {
                controller?.launchApp(args["package_name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    ?: "ERROR: AccessibilityService not connected"
            }
            "list_apps" -> {
                controller?.listApps(args["query"]?.jsonPrimitive?.contentOrNull)
                    ?: "ERROR: AccessibilityService not connected"
            }
            "set_volume" -> {
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: if (percent != null) "set" else "get"
                val stream = args["stream"]?.jsonPrimitive?.contentOrNull ?: "media"
                val steps = args["steps"]?.jsonPrimitive?.intOrNull ?: 1
                controller?.controlVolume(action, stream, percent, steps)
                    ?: "ERROR: AccessibilityService not connected"
            }
            else -> "ERROR: Unknown tool '$name'"
        }
    }

    private suspend fun handleDispatchTask(
        taskText: String,
        kind: String,
        extraContext: String
    ): String {
        val profileName = currentProfileName.ifBlank { LeusisState.getActiveProfile()?.name ?: "Agent" }
        val profileId = currentProfileId.ifBlank { LeusisState.getActiveProfile()?.id.orEmpty() }
        val hadLivePoller = VoiceTaskStore.hasActivePoller(profileId, profileName)
        val task = VoiceTaskStore.enqueue(
            profileId = profileId,
            profileName = profileName,
            kind = kind,
            message = taskText,
            context = extraContext,
            sessionId = currentSessionId
        )
        if (currentSessionId.isNotBlank()) {
            SessionStore.attachTask(currentSessionId, task.id)
            SessionStore.appendEntry(currentSessionId, "tool", "dispatch_task[$kind] -> $profileName: $taskText")
        }
        appendFinalCaption("tool", "📤 $profileName: $taskText")

        // Branch A: Profile has a direct Voice Webhook
        val webhookUrl = LeusisState.voiceWebhookUrl
        if (webhookUrl.isNotBlank()) {
            return try {
                val payload = buildJsonObject {
                    put("message", if (extraContext.isNotBlank()) "$taskText\n\nContext: $extraContext" else taskText)
                    put("source", "leusis_live_call")
                    put("session_id", "leusis_call")
                    put("async_mode", false)
                    put("mcp_running", LeusisState.serverRunning.value)
                }.toString()
                val reqBuilder = Request.Builder()
                    .url(webhookUrl)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (LeusisState.voiceWebhookAuth.isNotBlank()) {
                    reqBuilder.addHeader("Authorization", LeusisState.voiceWebhookAuth)
                }
                webhookClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                        val reply = obj?.get("reply")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (reply.isNotEmpty()) {
                            VoiceTaskStore.completeTask(task.id, reply)
                            appendFinalCaption("tool", "✓ $profileName replied")
                            return "RESPONSE from $profileName: $reply"
                        }
                        return "QUEUED (id=${task.id}) on $profileName. Inform the user it is running in the background and they will be notified when complete."
                    } else {
                        return "QUEUED (id=${task.id}). Webhook returned HTTP ${resp.code}; tell the user $profileName can pick it up from the task queue."
                    }
                }
            } catch (e: Exception) {
                return "QUEUED (id=${task.id}). Could not reach $profileName webhook immediately (${e.message}); task stays queued."
            }
        }

        // Branch B: MCP Client profile (Codex, Claude Code, Antigravity, Cursor)
        if (!hadLivePoller) {
            return "QUEUED (id=${task.id}) for $profileName. Tell the user it is queued and $profileName will pick it up on its next check and ring them back when ready."
        }
        val done = VoiceTaskStore.awaitCompletion(task.id, timeoutMs = 20_000L)
        return if (done != null && done.reply.isNotBlank()) {
            appendFinalCaption("tool", "✓ $profileName replied")
            "RESPONSE from $profileName: ${done.reply}"
        } else {
            "QUEUED (id=${task.id}) for $profileName. Tell the user the $kind is taking longer than expected and $profileName will ring them back when done."
        }
    }

    private fun pauseExternalMediaIfPlaying(am: AudioManager) {
        if (!am.isMusicActive) return
        runCatching {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }
    }

    private fun abandonRingAudioFocus(ctx: Context) {
        val req = ringAudioFocusRequest ?: return
        ringAudioFocusRequest = null
        runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.abandonAudioFocusRequest(req)
        }
    }

    private fun prepareCallAudioRoute(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audioFocusRequest == null) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(callFocusChangeListener, mainHandler)
                .build()
            audioFocusRequest = req
            val focusRes = am.requestAudioFocus(req)
            if (focusRes != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                LeusisState.log("Live Call audio focus result: $focusRes")
            }
        }
        // Release ring focus only after call focus is held so media apps don't resume in the gap.
        abandonRingAudioFocus(ctx)
        // Fallback for browsers (e.g. Brave background play) or OEM multi-audio settings that ignore focus loss.
        pauseExternalMediaIfPlaying(am)
        scope.launch {
            delay(180L)
            if (callActive.get()) {
                pauseExternalMediaIfPlaying(am)
            }
        }
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        applyAudioRoute(ctx, isSpeakerOn.get())
    }

    private fun startRingbackTone() {
        stopRingbackTone()
        ringbackJob = scope.launch {
            val sr = 24_000
            val toneSamples = sr // 1.0s tone
            val silenceSamples = (sr * 1.6).toInt() // 1.6s pause (European cadence)
            val fadeSamples = (sr * 0.02).toInt() // 20ms linear fade to prevent clicks
            val totalSamples = toneSamples + silenceSamples
            val pcm = ByteArray(totalSamples * 2)
            for (i in 0 until toneSamples) {
                val env = when {
                    i < fadeSamples -> i.toDouble() / fadeSamples
                    i > toneSamples - fadeSamples -> (toneSamples - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                val sample = (sin(2.0 * PI * 425.0 * i / sr) * 0.22 * env * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
                pcm[i * 2 + 1] = ((sample.toInt() ushr 8) and 0xFF).toByte()
            }

            val minBuf = AudioTrack.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(max(minBuf * 2, 9600))
                    .build()
            }.getOrNull() ?: return@launch

            ringbackTrack = track
            runCatching { track.play() }
            while (isActive && callActive.get()) {
                val written = runCatching {
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                }.getOrDefault(-1)
                if (written <= 0) break
            }
        }
    }

    private fun stopRingbackTone() {
        ringbackJob?.cancel()
        ringbackJob = null
        val track = ringbackTrack
        ringbackTrack = null
        runCatching {
            track?.pause()
            track?.flush()
            track?.stop()
            track?.release()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startAudioIo(ctx: Context, ws: WebSocket) {
        prepareCallAudioRoute(ctx)

        val minRecBuf = AudioRecord.getMinBufferSize(
            GeminiLiveProtocol.INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val recBufSize = max(minRecBuf * 2, MIC_CHUNK_BYTES * 2)
        var rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                GeminiLiveProtocol.INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recBufSize
            )
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec?.release() }
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            pauseExternalMediaIfPlaying(am)
            delay(250L)
            if (!callActive.get()) return
            rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    GeminiLiveProtocol.INPUT_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufSize
                )
            }.getOrNull()
        }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec?.release() }
            LeusisState.log("Live Call AudioRecord failed to initialize (audio device busy)")
            failCall("Microphone busy — stop background media and try again")
            return
        }
        audioRecord = rec

        val sessionId = rec.audioSessionId
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        }

        val minPlayBuf = AudioTrack.getMinBufferSize(
            GeminiLiveProtocol.OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(GeminiLiveProtocol.OUTPUT_SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(minPlayBuf * 2, 9600))
                .build()
        }.getOrNull()
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track?.release() }
            LeusisState.log("Live Call AudioTrack failed to initialize")
            failCall("Audio output unavailable")
            return
        }
        audioTrack = track
        track.play()

        val channel = Channel<ByteArray>(capacity = 256)
        playbackChannel = channel

        playJob = scope.launch {
            for (chunk in channel) {
                if (!isActive || !callActive.get()) break
                runCatching {
                    audioTrack?.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                }
            }
        }

        micJob = scope.launch {
            val buf = ByteArray(MIC_CHUNK_BYTES)
            runCatching { rec.startRecording() }
            while (isActive && callActive.get()) {
                val read = rec.read(buf, 0, buf.size)
                if (read > 0 && !isMuted.get()) {
                    val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                    ws.send(GeminiLiveProtocol.buildRealtimeAudioMessage(b64))
                }
            }
        }
    }

    private fun drainAndFlushPlayback() {
        val ch = playbackChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) {
                // drop stale queued audio chunks immediately on barge-in
            }
        }
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        }
    }

    private fun applyAudioRoute(ctx: Context, speaker: Boolean) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = am.availableCommunicationDevices
            val device = if (speaker) {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            } else {
                val preferredOrder = listOf(
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                )
                preferredOrder.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
            }
            if (device != null) {
                am.setCommunicationDevice(device)
            } else {
                am.clearCommunicationDevice()
            }
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = speaker
        }
    }

    private fun failCall(message: String) {
        cleanupCall("failed", errorMessage = message)
    }

    private fun cleanupCall(sessionStatus: String, errorMessage: String? = null) {
        callActive.set(false)
        pendingHangUpAfterTurn.set(false)
        hangUpFallbackJob?.cancel(); hangUpFallbackJob = null
        setupTimeoutJob?.cancel(); setupTimeoutJob = null
        stopRingbackTone()
        flushUserTranscript()
        flushModelTranscript()

        micJob?.cancel(); micJob = null
        playJob?.cancel(); playJob = null
        playbackChannel?.close(); playbackChannel = null

        runCatching { webSocket?.close(1000, "hangup") }
        webSocket = null

        runCatching { aec?.release() }; aec = null
        runCatching { ns?.release() }; ns = null
        runCatching { agc?.release() }; agc = null

        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null

        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null

        appContext?.let { ctx ->
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { am.clearCommunicationDevice() }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            am.mode = AudioManager.MODE_NORMAL
            audioFocusRequest?.let { req -> runCatching { am.abandonAudioFocusRequest(req) } }
            audioFocusRequest = null
            abandonRingAudioFocus(ctx)
        }

        if (currentSessionId.isNotBlank()) {
            SessionStore.endSession(currentSessionId, status = sessionStatus)
            currentSessionId = ""
        }

        if (errorMessage != null) {
            LiveCallBus.update {
                it.copy(
                    phase = LiveCallPhase.ERROR,
                    isModelSpeaking = false,
                    errorMessage = errorMessage,
                    statusText = "Call error"
                )
            }
        } else {
            LiveCallBus.reset()
            LiveCallBus.returnToPreviousAppIfAutoLaunched()
        }
    }

    private fun flushUserTranscript() {
        val text = synchronized(transcriptLock) {
            if (userTranscriptBuf.isEmpty()) return
            val t = userTranscriptBuf.toString().trim()
            userTranscriptBuf.setLength(0)
            t
        }
        if (text.isNotEmpty() && currentSessionId.isNotBlank()) {
            SessionStore.appendEntry(currentSessionId, "user", text)
            finalizeCaption("user", text)
        }
    }

    private fun flushModelTranscript() {
        val text = synchronized(transcriptLock) {
            if (modelTranscriptBuf.isEmpty()) return
            val t = modelTranscriptBuf.toString().trim()
            modelTranscriptBuf.setLength(0)
            t
        }
        if (text.isNotEmpty() && currentSessionId.isNotBlank()) {
            SessionStore.appendEntry(currentSessionId, "assistant", text)
            finalizeCaption("assistant", text)
        }
    }

    private fun upsertStreamingCaption(role: String, text: String) {
        if (text.isBlank()) return
        LiveCallBus.update { snap ->
            val list = snap.captions.toMutableList()
            val last = list.lastOrNull()
            if (last != null && last.role == role && !last.isFinal) {
                list[list.lastIndex] = last.copy(text = text)
            } else {
                list.add(LiveCaption(role = role, text = text, isFinal = false, seq = captionSeq.incrementAndGet()))
            }
            snap.copy(captions = list.takeLast(MAX_CAPTIONS))
        }
    }

    private fun finalizeCaption(role: String, text: String) {
        if (text.isBlank()) return
        LiveCallBus.update { snap ->
            val list = snap.captions.toMutableList()
            val last = list.lastOrNull()
            if (last != null && last.role == role && !last.isFinal) {
                list[list.lastIndex] = last.copy(text = text, isFinal = true)
            } else {
                list.add(LiveCaption(role = role, text = text, isFinal = true, seq = captionSeq.incrementAndGet()))
            }
            snap.copy(captions = list.takeLast(MAX_CAPTIONS))
        }
    }

    private fun appendFinalCaption(role: String, text: String) {
        if (text.isBlank()) return
        LiveCallBus.update { snap ->
            val list = snap.captions + LiveCaption(
                role = role,
                text = text,
                isFinal = true,
                seq = captionSeq.incrementAndGet()
            )
            snap.copy(captions = list.takeLast(MAX_CAPTIONS))
        }
    }

    private fun startRingtoneAndNotification(ctx: Context, ring: IncomingRing) {
        runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (ringAudioFocusRequest == null) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(callFocusChangeListener, mainHandler)
                    .build()
                ringAudioFocusRequest = req
                am.requestAudioFocus(req)
            }
            pauseExternalMediaIfPlaying(am)
        }
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(ctx, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    isLooping = true
                }
                play()
            }
        }
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator = vib
            vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 550L, 900L), 0))
        }

        val baseLaunch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        } ?: return
        val fullPi = PendingIntent.getActivity(
            ctx,
            0,
            Intent(baseLaunch),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val answerPi = PendingIntent.getActivity(
            ctx,
            1,
            Intent(baseLaunch).putExtra("leusis_call_action", "answer"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePi = PendingIntent.getActivity(
            ctx,
            2,
            Intent(baseLaunch).putExtra("leusis_call_action", "decline"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(ctx, RING_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle("Call from ${ring.callerName}")
            .setContentText(ring.message)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(true)
            .setContentIntent(fullPi)
            .setFullScreenIntent(fullPi, true)
            .addAction(android.R.drawable.ic_menu_call, "Answer", answerPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", declinePi)
            .build()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(RING_NOTIF_ID, notif)
    }

    private fun stopRinging(abandonFocus: Boolean = true) {
        ringTimeoutJob?.cancel()
        ringTimeoutJob = null
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        appContext?.let { ctx ->
            if (abandonFocus) {
                abandonRingAudioFocus(ctx)
            }
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(RING_NOTIF_ID)
        }
    }

    private fun tryBringAppToFront(ctx: Context) {
        runCatching {
            val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            } ?: return
            LiveCallBus.markAutoForegroundedIfBackground()
            ctx.startActivity(intent)
        }
    }

    private fun buildSystemInstruction(
        profileName: String,
        clientLabel: String,
        hasWebhook: Boolean,
        languageTag: String
    ): String {
        val languageDirective = if (languageTag.startsWith("el", ignoreCase = true)) {
            "PRIMARY LANGUAGE: Greek (Ελληνικά, el-GR). The user speaks Greek — understand and transcribe Greek accurately (do NOT confuse Greek speech with Finnish or other languages) and always reply in natural Greek unless the user clearly speaks English."
        } else {
            "PRIMARY LANGUAGE: $languageTag. Always reply in the same language the user speaks."
        }
        val delegateNote = if (hasWebhook) {
            "The active profile '$profileName' has a live backend webhook — dispatch_task can get direct answers from it."
        } else {
            "The active profile '$profileName' ($clientLabel) is an MCP client on the user's PC. dispatch_task puts the request in Leusis's Voice Task Queue; if it replies immediately, read the answer aloud, otherwise confirm it is queued and $profileName will ring back when ready."
        }
        return """
            $languageDirective
            You are Leusis Voice, the user's concise, natural real-time phone assistant for their active agent profile '$profileName'.
            - Keep answers short and conversational like a real phone call — avoid markdown or bullet lists when speaking.
            - For actions on THIS Android phone (open apps, inspect screen, tap, type, contacts, volume, saved memory playbooks), call the local phone tools directly.
            - For ANY question about PC projects, code, files, servers, or background tasks for '$profileName', call dispatch_task immediately — never guess PC file contents.
            - When the user asks to be called back or reminded later (e.g. 'πάρε με τηλέφωνο σε 1 λεπτό', 'call me in 5 minutes', 'θύμισέ μου σε 10 λεπτά') or to run a PC task later, call schedule_task with delay_sec and action='ring' (callback/reminder) or action='task' (deferred agent task).
            - When the user wraps up or says goodbye (e.g. 'οκ ευχαριστώ', 'γεια σου', 'τα λέμε', 'κλείσε', 'ok thanks', 'bye', 'that is all'), call end_call and say a very brief goodbye so the call hangs up automatically.
            - $delegateNote
        """.trimIndent()
    }
}
