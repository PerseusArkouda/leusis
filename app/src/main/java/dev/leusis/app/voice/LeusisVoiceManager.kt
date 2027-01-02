package dev.leusis.app.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import dev.leusis.app.R
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.AgentCallLauncher
import dev.leusis.app.core.AgentCallRouter
import dev.leusis.app.core.CallLaunchResult
import dev.leusis.app.core.CallRoute
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallPhase
import dev.leusis.app.core.OrbState
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceCallCommandKind
import dev.leusis.app.core.VoiceCallCommandMatcher
import dev.leusis.app.core.VoiceScheduleMatcher
import dev.leusis.app.core.VoiceTaskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class LeusisVoiceManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var audioFocusRequest: AudioFocusRequest? = null
    private val speechAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    private val voiceFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (isSpeaking) {
                stopSpeaking()
            }
        }
    }

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var pendingSpeech: Triple<String, Int, Boolean>? = null
    private val utteranceSeq = AtomicLong(0L)
    @Volatile private var currentUtteranceId: String? = null
    @Volatile private var isSpeaking = false
    @Volatile private var isListening = false
    private var sseJob: Job? = null

    private var lastPartialText = ""
    private var speechDetected = false
    private var listenResultHandled = false
    private var listenSessionSeq = 0L

    @Volatile private var autoListenOnUtteranceId: String? = null
    @Volatile private var isBargeInMode = false
    private var bargeInRetries = 0
    @Volatile private var orbSessionId: String = ""
    @Volatile private var orbSessionProfileId: String = ""
    @Volatile private var orbSessionLastMs: Long = 0L

    private fun getOrCreateOrbSession(): String {
        val now = System.currentTimeMillis()
        val active = LeusisState.getActiveProfile()
        val activeId = active?.id ?: "default"
        if (orbSessionId.isNotBlank() &&
            orbSessionProfileId == activeId &&
            now - orbSessionLastMs < 5 * 60_000L
        ) {
            orbSessionLastMs = now
            return orbSessionId
        }
        val session = SessionStore.startSession(
            profileId = activeId,
            profileName = active?.name ?: "Agent",
            type = "ORB_VOICE"
        )
        orbSessionId = session.id
        orbSessionProfileId = activeId
        orbSessionLastMs = now
        return session.id
    }

    private val autoListenRunnable = Runnable {
        if (!isSpeaking && !isListening && !LeusisState.isPaused.value && !ActiveCallGuard.isExternalCallActive(context)) {
            startRecognitionSession(bargeIn = false)
        }
    }

    private val startBargeInRunnable = Runnable {
        startRecognitionSession(bargeIn = true)
    }

    private val silenceStopRunnable = Runnable {
        if (isListening && !listenResultHandled) {
            LeusisState.log("Voice: Auto-stop after silence")
            finishListeningForResults()
        }
    }

    private val noSpeechTimeoutRunnable = Runnable {
        if (isListening && !speechDetected && !listenResultHandled) {
            LeusisState.log("Voice: No speech timeout")
            cancelListeningInternal()
        }
    }

    private val resultFallbackRunnable = Runnable {
        if (!listenResultHandled) {
            val fallback = lastPartialText.trim()
            listenResultHandled = true
            isListening = false
            destroyRecognizerInternal()
            abandonAudioDuck()
            if (fallback.isNotEmpty()) {
                LeusisState.log("Voice (partial): \"$fallback\"")
                LeusisState.showStatusPill("«$fallback»")
                dispatchToWebhook(fallback)
            } else {
                LeusisState.setOrbState(OrbState.IDLE)
            }
        }
    }

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setAudioAttributes(speechAudioAttributes)
                tts?.language = Locale.getDefault()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking = true
                        LeusisState.setOrbState(OrbState.SPEAKING)
                        if (isHeadsetConnected()) {
                            bargeInRetries = 0
                            mainHandler.removeCallbacks(startBargeInRunnable)
                            mainHandler.postDelayed(startBargeInRunnable, 350L)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == null || utteranceId == currentUtteranceId) {
                            val shouldFollowUp = utteranceId != null && utteranceId == autoListenOnUtteranceId
                            autoListenOnUtteranceId = null
                            currentUtteranceId = null
                            isSpeaking = false
                            mainHandler.post { stopBargeInInternal() }
                            abandonAudioDuck()
                            if (shouldFollowUp && !LeusisState.isPaused.value) {
                                LeusisState.log("Voice: Question detected — waiting for reply")
                                mainHandler.removeCallbacks(autoListenRunnable)
                                mainHandler.postDelayed(autoListenRunnable, 380L)
                            } else if (LeusisState.orbState.value == OrbState.SPEAKING) {
                                LeusisState.setOrbState(OrbState.IDLE)
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == null || utteranceId == currentUtteranceId) {
                            autoListenOnUtteranceId = null
                            currentUtteranceId = null
                            isSpeaking = false
                            mainHandler.post { stopBargeInInternal() }
                            abandonAudioDuck()
                            if (LeusisState.orbState.value == OrbState.SPEAKING) {
                                LeusisState.setOrbState(OrbState.IDLE)
                            }
                        }
                    }
                })
                ttsReady = true
                val queued = pendingSpeech
                pendingSpeech = null
                if (queued != null && !LeusisState.isPaused.value) {
                    speak(queued.first, queued.second, queued.third)
                }
            }
        }

        scope.launch {
            LeusisState.voiceConfigVersion.collect {
                val activeId = LeusisState.getActiveProfile()?.id.orEmpty()
                if (orbSessionProfileId.isNotBlank() && orbSessionProfileId != activeId) {
                    orbSessionId = ""
                    orbSessionProfileId = ""
                }
                restartSseLoop()
            }
        }

        scope.launch {
            ActiveCallGuard.isPhoneCallActive.collect { active ->
                if (active) {
                    mainHandler.post {
                        stopSpeaking()
                        if (isListening || isBargeInMode) {
                            isBargeInMode = false
                            cancelListeningInternal()
                        }
                    }
                }
            }
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Synchronized
    private fun requestAudioDuck(exclusive: Boolean = false) {
        abandonAudioDuck()
        val gain = if (exclusive) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        }
        val req = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(speechAudioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(voiceFocusChangeListener, mainHandler)
            .build()
        audioFocusRequest = req
        audioManager.requestAudioFocus(req)
        if (exclusive) {
            pauseExternalMediaIfPlaying()
        }
    }

    private fun pauseExternalMediaIfPlaying() {
        if (!audioManager.isMusicActive) return
        runCatching {
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }
    }

    @Synchronized
    private fun abandonAudioDuck() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
    }

    private fun restartSseLoop() {
        sseJob?.cancel()
        val eventsUrl = LeusisState.getVoiceEventsUrl() ?: return
        sseJob = scope.launch {
            while (isActive) {
                var conn: HttpURLConnection? = null
                var completionHandle: kotlinx.coroutines.DisposableHandle? = null
                try {
                    val c = (URL(eventsUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 35_000
                        setRequestProperty("Accept", "text/event-stream")
                        if (LeusisState.voiceWebhookAuth.isNotBlank()) {
                            setRequestProperty("Authorization", LeusisState.voiceWebhookAuth)
                        }
                    }
                    conn = c
                    completionHandle = coroutineContext[Job]?.invokeOnCompletion {
                        try {
                            c.disconnect()
                        } catch (_: Exception) {
                        }
                    }
                    val code = c.responseCode
                    if (code in 200..299) {
                        LeusisState.log("SSE connected")
                        val dataBuffer = StringBuilder()
                        BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { reader ->
                            while (isActive) {
                                val line = reader.readLine() ?: break
                                when {
                                    line.isEmpty() -> {
                                        if (dataBuffer.isNotEmpty()) {
                                            handleSsePayload(dataBuffer.toString())
                                            dataBuffer.setLength(0)
                                        }
                                    }
                                    line.startsWith("data:") -> {
                                        val chunk = line.removePrefix("data:").trimStart()
                                        if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                        dataBuffer.append(chunk)
                                    }
                                }
                            }
                            if (dataBuffer.isNotEmpty()) {
                                handleSsePayload(dataBuffer.toString())
                            }
                        }
                    } else {
                        LeusisState.log("SSE HTTP $code")
                    }
                } catch (_: Exception) {
                    // Reconnect quietly after short backoff
                } finally {
                    completionHandle?.dispose()
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {
                    }
                }
                if (isActive) delay(3_000L)
            }
        }
    }

    private fun handleSsePayload(raw: String) {
        try {
            if (ActiveCallGuard.isExternalCallActive(context)) return
            val obj = json.parseToJsonElement(raw).jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "state" -> {
                    val state = obj["state"]?.jsonPrimitive?.contentOrNull
                    val detail = obj["detail"]?.jsonPrimitive?.contentOrNull
                    when (state) {
                        "thinking" -> LeusisState.setOrbState(OrbState.THINKING)
                        "working" -> {
                            LeusisState.setOrbState(OrbState.ACTING)
                            if (!detail.isNullOrBlank()) {
                                LeusisState.showStatusPill(detail)
                            }
                        }
                        "idle" -> {
                            if (!isSpeaking && !isListening) {
                                LeusisState.setOrbState(OrbState.IDLE)
                            }
                        }
                    }
                }
                "speak" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val kind = obj["kind"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val expectReply = obj["expect_reply"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                        ?: (kind != "ack" && looksLikeQuestion(text))
                    if (text.isNotBlank()) {
                        if (kind == "ack" && isSpeaking) {
                            LeusisState.log("Ack skipped (already speaking)")
                        } else {
                            LeusisState.log(if (kind == "ack") "Ack: ${text.take(80)}" else "Reply: ${text.take(80)}")
                            if (LeusisState.subtitlesEnabled.value) {
                                LeusisState.showStatusPill("💬 $text")
                            }
                            if (kind != "ack" && orbSessionId.isNotBlank()) {
                                SessionStore.appendEntry(orbSessionId, "assistant", text)
                                orbSessionLastMs = System.currentTimeMillis()
                            }
                            if (LeusisState.ttsEnabled.value && LiveCallBus.state.value.phase == LiveCallPhase.IDLE) {
                                val queueMode = if (kind != "ack" && isSpeaking) {
                                    TextToSpeech.QUEUE_ADD
                                } else {
                                    TextToSpeech.QUEUE_FLUSH
                                }
                                speak(text, queueMode, autoListenAfter = (kind != "ack" && expectReply))
                            } else if (!isListening && kind != "ack") {
                                LeusisState.setOrbState(OrbState.IDLE)
                            }
                        }
                    }
                }
                "cancelled" -> {
                    stopSpeaking()
                    LeusisState.setOrbState(OrbState.IDLE)
                    LeusisState.showStatusPill(context.getString(R.string.pill_cancelled))
                }
                "error" -> {
                    val detail = obj["detail"]?.jsonPrimitive?.contentOrNull ?: "Error"
                    LeusisState.log("Agent error: $detail")
                    LeusisState.showStatusPill("⚠️ $detail")
                    LeusisState.setOrbState(OrbState.IDLE)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun looksLikeQuestion(text: String): Boolean {
        val trimmed = text.trim().trimEnd('"', '\'', '»', '”', '’', ')', ']', ' ')
        return trimmed.endsWith("?") || trimmed.endsWith(";") || trimmed.endsWith(";")
    }

    private fun isHeadsetConnected(): Boolean {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_HEARING_AID -> true
                else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
    }

    fun speak(
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        autoListenAfter: Boolean = false
    ) {
        if (text.isBlank()) return
        if (ActiveCallGuard.isExternalCallActive(context)) {
            LeusisState.log("TTS blocked: active phone call in progress")
            return
        }
        if (!ttsReady) {
            pendingSpeech = Triple(text, queueMode, autoListenAfter)
            return
        }
        val id = "leusis_tts_${utteranceSeq.incrementAndGet()}"
        currentUtteranceId = id
        autoListenOnUtteranceId = if (autoListenAfter) {
            id
        } else if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            null
        } else {
            autoListenOnUtteranceId
        }
        isSpeaking = true
        mainHandler.removeCallbacks(autoListenRunnable)
        mainHandler.post {
            if (ActiveCallGuard.isExternalCallActive(context)) {
                autoListenOnUtteranceId = null
                currentUtteranceId = null
                isSpeaking = false
                stopBargeInInternal()
                abandonAudioDuck()
                if (LeusisState.orbState.value == OrbState.SPEAKING) {
                    LeusisState.setOrbState(OrbState.IDLE)
                }
                return@post
            }
            if (ttsReady && currentUtteranceId == id) {
                isSpeaking = true
                LeusisState.setOrbState(OrbState.SPEAKING)
                if (queueMode == TextToSpeech.QUEUE_FLUSH || audioFocusRequest == null) {
                    requestAudioDuck()
                }
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                }
                val res = tts?.speak(text, queueMode, params, id)
                if (res != TextToSpeech.SUCCESS && currentUtteranceId == id) {
                    autoListenOnUtteranceId = null
                    currentUtteranceId = null
                    isSpeaking = false
                    stopBargeInInternal()
                    abandonAudioDuck()
                    if (LeusisState.orbState.value == OrbState.SPEAKING) {
                        LeusisState.setOrbState(OrbState.IDLE)
                    }
                }
            }
        }
    }

    fun stopSpeaking() {
        pendingSpeech = null
        autoListenOnUtteranceId = null
        currentUtteranceId = null
        isSpeaking = false
        mainHandler.post {
            mainHandler.removeCallbacks(autoListenRunnable)
            stopBargeInInternal()
            tts?.stop()
            abandonAudioDuck()
        }
    }

    private fun stopSpeakingForBargeIn() {
        pendingSpeech = null
        autoListenOnUtteranceId = null
        currentUtteranceId = null
        isSpeaking = false
        mainHandler.removeCallbacks(autoListenRunnable)
        mainHandler.removeCallbacks(startBargeInRunnable)
        tts?.stop()
        sendCancelRequest()
    }

    private fun stopBargeInInternal() {
        mainHandler.removeCallbacks(startBargeInRunnable)
        if (isBargeInMode) {
            isBargeInMode = false
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            destroyRecognizerInternal()
        }
    }

    fun toggleListening() {
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
            return
        }
        if (ActiveCallGuard.isExternalCallActive(context)) {
            LeusisState.log("Voice ignored: active phone call in progress")
            return
        }
        val current = LeusisState.orbState.value
        if (current == OrbState.THINKING || current == OrbState.ACTING || current == OrbState.SPEAKING) {
            interruptAndSteer()
            return
        }
        mainHandler.post {
            if (isListening) {
                stopListeningInternal()
            } else {
                startRecognitionSession(bargeIn = false)
            }
        }
    }

    private fun interruptAndSteer() {
        stopSpeaking()
        sendCancelRequest()
        LeusisState.showStatusPill(context.getString(R.string.pill_interrupt_listening))
        LeusisState.log("Voice: Steer interrupt requested")
        mainHandler.postDelayed({
            if (!LeusisState.isPaused.value && !isListening) {
                startRecognitionSession(bargeIn = false)
            }
        }, 140L)
    }

    private fun sendCancelRequest() {
        val cancelUrl = LeusisState.getVoiceCancelUrl() ?: return
        scope.launch {
            try {
                val conn = (URL(cancelUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    if (LeusisState.voiceWebhookAuth.isNotBlank()) {
                        setRequestProperty("Authorization", LeusisState.voiceWebhookAuth)
                    }
                }
                val payload = buildJsonObject { put("session_id", "leusis_voice") }.toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
                conn.disconnect()
            } catch (e: Exception) {
                LeusisState.log("Cancel error: ${e.message}")
            }
        }
    }

    fun submitEditedTranscript(rawText: String) {
        val cleaned = rawText.trim()
        if (cleaned.isEmpty()) return
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
            return
        }
        if (ActiveCallGuard.isExternalCallActive(context)) {
            LeusisState.log("Voice ignored: active phone call in progress")
            return
        }
        mainHandler.post {
            if (isListening || isBargeInMode) {
                isBargeInMode = false
                cancelListeningInternal()
            }
            stopSpeaking()
            LeusisState.log("Voice (edited): \"$cleaned\"")
            LeusisState.showStatusPill("«$cleaned»")
            dispatchToWebhook(cleaned)
        }
    }

    private fun cancelListeningTimers() {
        mainHandler.removeCallbacks(silenceStopRunnable)
        mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
        mainHandler.removeCallbacks(resultFallbackRunnable)
    }

    private fun destroyRecognizerInternal() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun finishListeningForResults() {
        isListening = false
        mainHandler.removeCallbacks(silenceStopRunnable)
        mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
        mainHandler.removeCallbacks(resultFallbackRunnable)
        mainHandler.postDelayed(resultFallbackRunnable, 2_000L)
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
    }

    private fun cancelListeningInternal() {
        listenResultHandled = true
        isListening = false
        cancelListeningTimers()
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        destroyRecognizerInternal()
        abandonAudioDuck()
        LeusisState.setOrbState(OrbState.IDLE)
    }

    private fun buildRecognitionIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
    }

    private fun startRecognitionSession(bargeIn: Boolean) {
        if (ActiveCallGuard.isExternalCallActive(context)) {
            return
        }
        if (bargeIn && (!isSpeaking || isListening || isBargeInMode || LeusisState.isPaused.value || !isHeadsetConnected())) {
            return
        }
        if (!hasMicPermission()) {
            if (!bargeIn) {
                LeusisState.log("Voice ERROR: RECORD_AUDIO permission not granted")
                LeusisState.showStatusPill(context.getString(R.string.pill_mic_required))
            }
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            if (!bargeIn) {
                LeusisState.log("Voice ERROR: SpeechRecognizer not available")
            }
            return
        }
        try {
            cancelListeningTimers()
            val sessionId = ++listenSessionSeq
            if (bargeIn) isBargeInMode = true
            lastPartialText = ""
            speechDetected = false
            listenResultHandled = false
            destroyRecognizerInternal()
            if (!bargeIn) {
                requestAudioDuck(exclusive = true)
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(createRecognitionListener(sessionId, bargeIn))
            }
            recognizer?.startListening(buildRecognitionIntent())
        } catch (e: Exception) {
            if (bargeIn) {
                isBargeInMode = false
                destroyRecognizerInternal()
            } else {
                cancelListeningTimers()
                isListening = false
                destroyRecognizerInternal()
                abandonAudioDuck()
                LeusisState.setOrbState(OrbState.IDLE)
                LeusisState.log("Voice start failed: ${e.message}")
            }
        }
    }

    private fun createRecognitionListener(sessionId: Long, startedAsBargeIn: Boolean): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (sessionId != listenSessionSeq || startedAsBargeIn) return
                isListening = true
                if (audioFocusRequest == null) {
                    requestAudioDuck(exclusive = true)
                }
                LeusisState.setOrbState(OrbState.LISTENING)
                LeusisState.log("Voice: Listening...")
                if (!LeusisState.serverRunning.value) {
                    LeusisState.showStatusPill(context.getString(R.string.pill_voice_only))
                }
                mainHandler.postDelayed(noSpeechTimeoutRunnable, 7_000L)
            }

            override fun onBeginningOfSpeech() {
                if (sessionId != listenSessionSeq) return
                speechDetected = true
                if (!startedAsBargeIn) {
                    mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                }
            }

            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                if (sessionId != listenSessionSeq) return
                if (!isBargeInMode) {
                    isListening = false
                    mainHandler.removeCallbacks(silenceStopRunnable)
                    mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                    mainHandler.removeCallbacks(resultFallbackRunnable)
                    mainHandler.postDelayed(resultFallbackRunnable, 2_500L)
                }
            }

            override fun onError(error: Int) {
                if (sessionId != listenSessionSeq || listenResultHandled) return
                if (isBargeInMode) {
                    isBargeInMode = false
                    destroyRecognizerInternal()
                    if (isSpeaking && isHeadsetConnected() && bargeInRetries < 6) {
                        bargeInRetries++
                        mainHandler.postDelayed(startBargeInRunnable, 500L)
                    }
                    return
                }
                cancelListeningTimers()
                isListening = false
                destroyRecognizerInternal()
                abandonAudioDuck()
                val recovered = lastPartialText.trim()
                val recoverableError = startedAsBargeIn ||
                    error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_CLIENT
                if (recovered.isNotEmpty() && recoverableError) {
                    listenResultHandled = true
                    LeusisState.log(
                        if (startedAsBargeIn) "Voice (barge-in recovered): \"$recovered\""
                        else "Voice (recovered): \"$recovered\""
                    )
                    LeusisState.showStatusPill("«$recovered»")
                    dispatchToWebhook(recovered)
                } else {
                    listenResultHandled = true
                    LeusisState.setOrbState(OrbState.IDLE)
                    if (!startedAsBargeIn) {
                        LeusisState.log("Voice error code: $error")
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (sessionId != listenSessionSeq || listenResultHandled) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val transcript = matches?.firstOrNull()?.trim().orEmpty().ifEmpty { lastPartialText.trim() }
                if (isBargeInMode) {
                    isBargeInMode = false
                    destroyRecognizerInternal()
                    if (transcript.length >= 2) {
                        listenResultHandled = true
                        stopSpeakingForBargeIn()
                        abandonAudioDuck()
                        LeusisState.log("Voice (barge-in): \"$transcript\"")
                        LeusisState.showStatusPill("«$transcript»")
                        dispatchToWebhook(transcript)
                    } else if (isSpeaking && isHeadsetConnected() && bargeInRetries < 6) {
                        bargeInRetries++
                        mainHandler.postDelayed(startBargeInRunnable, 400L)
                    }
                    return
                }
                listenResultHandled = true
                cancelListeningTimers()
                isListening = false
                destroyRecognizerInternal()
                abandonAudioDuck()
                if (transcript.isNotEmpty()) {
                    LeusisState.log(if (startedAsBargeIn) "Voice (barge-in): \"$transcript\"" else "Voice: \"$transcript\"")
                    LeusisState.showStatusPill("«$transcript»")
                    dispatchToWebhook(transcript)
                } else {
                    LeusisState.setOrbState(OrbState.IDLE)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionId != listenSessionSeq || listenResultHandled) return
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                val minLen = if (startedAsBargeIn) 2 else 1
                if (partial.length >= minLen && partial != lastPartialText) {
                    if (isBargeInMode) {
                        isBargeInMode = false
                        isListening = true
                        stopSpeakingForBargeIn()
                        requestAudioDuck()
                        LeusisState.setOrbState(OrbState.LISTENING)
                        LeusisState.log("Voice: Auto barge-in steer triggered")
                    }
                    lastPartialText = partial
                    speechDetected = true
                    if (!startedAsBargeIn) {
                        mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                    }
                    LeusisState.showStatusPill("«$partial»")
                    mainHandler.removeCallbacks(silenceStopRunnable)
                    mainHandler.postDelayed(silenceStopRunnable, 1_600L)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }

    private fun stopListeningInternal() {
        if (lastPartialText.isNotBlank() && !listenResultHandled) {
            finishListeningForResults()
        } else {
            cancelListeningInternal()
        }
    }

    private fun dispatchToWebhook(transcript: String) {
        if (ActiveCallGuard.isExternalCallActive(context)) {
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.log("Voice dispatch blocked: active phone call in progress")
            return
        }
        val activeCallUri = LeusisState.activeCallUri
        val activeProfileName = LeusisState.getActiveProfile()?.name.orEmpty()
        val callKind = VoiceCallCommandMatcher.matchCommand(transcript, activeProfileName)
        if (callKind != null) {
            when (val route = AgentCallRouter.resolve(activeCallUri, LeusisState.geminiApiKey.isNotBlank())) {
                is CallRoute.ExternalUri -> {
                    LeusisState.setOrbState(OrbState.IDLE)
                    mainHandler.post {
                        when (val res = AgentCallLauncher.launchCall(context, route.parsed.normalizedUri)) {
                            is CallLaunchResult.Launched -> {
                                val label = activeProfileName.ifBlank { res.parsed.displayTarget }
                                LeusisState.showStatusPill("📞 Calling $label...")
                            }
                            is CallLaunchResult.NoSipClient -> {
                                LeusisState.log("Voice call skipped: no SIP client installed")
                                LeusisState.showStatusPill("Install Linphone for SIP calls")
                            }
                            is CallLaunchResult.Error -> {
                                LeusisState.log("Voice call error: ${res.message}")
                                LeusisState.showStatusPill("Call failed: ${res.message}")
                            }
                        }
                    }
                    return
                }
                is CallRoute.InvalidCallUri -> {
                    LeusisState.setOrbState(OrbState.IDLE)
                    LeusisState.log("Voice call error: ${route.message}")
                    LeusisState.showStatusPill("⚠️ Call failed: ${route.message}")
                    return
                }
                CallRoute.GeminiLive -> {
                    LeusisState.setOrbState(OrbState.IDLE)
                    mainHandler.post {
                        GeminiLiveCallManager.ensureInitialized(context)
                        if (callKind == VoiceCallCommandKind.INBOUND_RING) {
                            val caller = activeProfileName.ifBlank { "Agent" }
                            val res = LiveCallBus.controller?.triggerIncomingRing(
                                callerName = caller,
                                message = "Tap Answer to start talking with $caller."
                            )
                            if (res?.isSuccess == true) {
                                LeusisState.showStatusPill("📞 Incoming call from $caller…")
                            } else {
                                val err = res?.exceptionOrNull()?.message ?: "Call failed"
                                LeusisState.showStatusPill(err)
                                LeusisState.log("Live Call ring error: $err")
                            }
                        } else {
                            val res = LiveCallBus.controller?.startOutgoingCall()
                            if (res?.isSuccess == true) {
                                runCatching {
                                    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                                        addFlags(
                                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                        )
                                    }
                                    if (launch != null) {
                                        LiveCallBus.markAutoForegroundedIfBackground()
                                        context.startActivity(launch)
                                    }
                                }
                                LeusisState.showStatusPill("📞 Starting Live Call…")
                            } else {
                                val err = res?.exceptionOrNull()?.message ?: "Call failed"
                                LeusisState.showStatusPill(err)
                                LeusisState.log("Live Call start error: $err")
                            }
                        }
                    }
                    return
                }
                CallRoute.None -> Unit
            }
        }

        val parsedSchedule = VoiceScheduleMatcher.parse(transcript)
        if (parsedSchedule != null) {
            val active = LeusisState.getActiveProfile()
            ScheduledTaskStore.schedule(
                delaySec = parsedSchedule.delaySec,
                action = parsedSchedule.action,
                message = parsedSchedule.message,
                profileId = active?.id.orEmpty(),
                profileName = active?.name ?: "Agent"
            )
            val human = ScheduledTaskStore.formatDelayHuman(parsedSchedule.delaySec, greek = parsedSchedule.isGreek)
            val confirm = if (parsedSchedule.isGreek) {
                "Έγινε, θα σε καλέσω σε $human."
            } else {
                "Done, I will call you in $human."
            }
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.showStatusPill("⏰ $confirm")
            if (LeusisState.ttsEnabled.value && LiveCallBus.state.value.phase == LiveCallPhase.IDLE) {
                speak(confirm)
            }
            return
        }

        val sessionId = getOrCreateOrbSession()
        SessionStore.appendEntry(sessionId, "user", transcript)

        val targetUrl = LeusisState.voiceWebhookUrl
        if (targetUrl.isBlank()) {
            val active = LeusisState.getActiveProfile()
            val profileId = active?.id.orEmpty()
            val profileName = active?.name ?: "Agent"
            val hadLivePoller = VoiceTaskStore.hasActivePoller(profileId, profileName)
            val task = VoiceTaskStore.enqueue(
                profileId = profileId,
                profileName = profileName,
                kind = "question",
                message = transcript,
                sessionId = sessionId
            )
            SessionStore.attachTask(sessionId, task.id)
            if (!hadLivePoller) {
                LeusisState.setOrbState(OrbState.IDLE)
                LeusisState.showStatusPill("📤 Queued for $profileName (watcher offline)")
                return
            }
            LeusisState.setOrbState(OrbState.THINKING)
            LeusisState.showStatusPill("📤 Sent to $profileName…")
            scope.launch {
                val completed = VoiceTaskStore.awaitCompletion(task.id, timeoutMs = 45_000L)
                if (completed != null && completed.reply.isNotBlank()) {
                    LeusisState.log("Orb reply [${task.id}]: ${completed.reply.take(80)}")
                    SessionStore.appendEntry(sessionId, "assistant", completed.reply)
                    orbSessionLastMs = System.currentTimeMillis()
                    if (LeusisState.subtitlesEnabled.value) {
                        LeusisState.showStatusPill("💬 ${completed.reply}")
                    }
                    if (LeusisState.ttsEnabled.value && LiveCallBus.state.value.phase == LiveCallPhase.IDLE) {
                        speak(
                            completed.reply,
                            TextToSpeech.QUEUE_FLUSH,
                            autoListenAfter = looksLikeQuestion(completed.reply)
                        )
                    } else {
                        LeusisState.setOrbState(OrbState.IDLE)
                    }
                } else {
                    LeusisState.setOrbState(OrbState.IDLE)
                    LeusisState.showStatusPill("⏳ $profileName is working — will ring back")
                }
            }
            return
        }

        LeusisState.setOrbState(OrbState.THINKING)
        scope.launch {
            var asyncAccepted = false
            try {
                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 45_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    if (LeusisState.voiceWebhookAuth.isNotBlank()) {
                        setRequestProperty("Authorization", LeusisState.voiceWebhookAuth)
                    }
                }

                val payload = buildJsonObject {
                    put("message", transcript)
                    put("source", "leusis")
                    put("async_mode", true)
                    put("mcp_running", LeusisState.serverRunning.value)
                }.toString()

                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val responseBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()

                if (code in 200..299) {
                    val obj = try {
                        json.parseToJsonElement(responseBody).jsonObject
                    } catch (_: Exception) {
                        null
                    }
                    val status = obj?.get("status")?.jsonPrimitive?.contentOrNull
                    if (status == "accepted") {
                        asyncAccepted = true
                    } else {
                        val reply = obj?.get("reply")?.jsonPrimitive?.contentOrNull
                        val errMsg = obj?.get("error")?.jsonPrimitive?.contentOrNull
                            ?: obj?.get("detail")?.jsonPrimitive?.contentOrNull
                        if (!reply.isNullOrBlank()) {
                            LeusisState.log("Reply: ${reply.take(80)}")
                            SessionStore.appendEntry(sessionId, "assistant", reply)
                            if (LeusisState.subtitlesEnabled.value) {
                                LeusisState.showStatusPill("💬 $reply")
                            }
                            if (LeusisState.ttsEnabled.value && LiveCallBus.state.value.phase == LiveCallPhase.IDLE) speak(reply)
                        } else if (!errMsg.isNullOrBlank()) {
                            LeusisState.log("Webhook error response: $errMsg")
                            LeusisState.showStatusPill("⚠️ $errMsg")
                        }
                    }
                } else {
                    LeusisState.log("Webhook HTTP $code")
                    LeusisState.showStatusPill("⚠️ Webhook HTTP $code")
                }
            } catch (e: Exception) {
                LeusisState.log("Webhook error: ${e.message}")
                LeusisState.showStatusPill("⚠️ Webhook error: ${e.message ?: "connection failed"}")
            } finally {
                if (!asyncAccepted && !isSpeaking) {
                    LeusisState.setOrbState(OrbState.IDLE)
                }
            }
        }
    }

    fun destroy() {
        sseJob?.cancel()
        scope.cancel()
        mainHandler.post {
            mainHandler.removeCallbacks(autoListenRunnable)
            mainHandler.removeCallbacks(startBargeInRunnable)
            isBargeInMode = false
            pendingSpeech = null
            cancelListeningTimers()
            destroyRecognizerInternal()
            tts?.stop()
            tts?.shutdown()
            tts = null
            abandonAudioDuck()
        }
    }
}
