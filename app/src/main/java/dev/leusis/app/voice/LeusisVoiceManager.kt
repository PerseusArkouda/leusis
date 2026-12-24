package dev.leusis.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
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
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val utteranceSeq = AtomicLong(0L)
    @Volatile private var currentUtteranceId: String? = null
    @Volatile private var isSpeaking = false
    private var isListening = false
    private var sseJob: Job? = null

    private var lastPartialText = ""
    private var speechDetected = false
    private var listenResultHandled = false
    private var listenSessionSeq = 0L

    @Volatile private var autoListenOnUtteranceId: String? = null
    @Volatile private var isBargeInMode = false
    private var bargeInRetries = 0

    private val autoListenRunnable = Runnable {
        if (!isSpeaking && !isListening && !LeusisState.isPaused.value) {
            startListeningInternal()
        }
    }

    private val startBargeInRunnable = Runnable {
        startBargeInInternal()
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    tts?.setAudioAttributes(speechAudioAttributes)
                }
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
            }
        }

        // Auto-(re)connect SSE whenever voice config is initialized or updated
        scope.launch {
            LeusisState.voiceConfigVersion.collect {
                restartSseLoop()
            }
        }
    }

    @Synchronized
    private fun requestAudioDuck() {
        abandonAudioDuck()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(speechAudioAttributes)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        }
    }

    @Synchronized
    private fun abandonAudioDuck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    private fun restartSseLoop() {
        sseJob?.cancel()
        val eventsUrl = LeusisState.getVoiceEventsUrl() ?: return
        sseJob = scope.launch {
            while (isActive) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(eventsUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 35_000 // server sends keepalive every 15s
                        setRequestProperty("Accept", "text/event-stream")
                        if (LeusisState.voiceWebhookAuth.isNotBlank()) {
                            setRequestProperty("Authorization", LeusisState.voiceWebhookAuth)
                        }
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        LeusisState.log("SSE connected")
                        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                            while (isActive) {
                                val line = reader.readLine() ?: break
                                if (line.startsWith("data:")) {
                                    val raw = line.removePrefix("data:").trim()
                                    if (raw.isNotEmpty()) handleSsePayload(raw)
                                }
                            }
                        }
                    } else {
                        LeusisState.log("SSE HTTP $code")
                    }
                } catch (_: Exception) {
                    // Reconnect quietly after short backoff
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
                if (isActive) delay(3_000L)
            }
        }
    }

    private fun handleSsePayload(raw: String) {
        try {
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
                            if (LeusisState.ttsEnabled.value) {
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
                    LeusisState.showStatusPill("Ακυρώθηκε")
                }
                "error" -> {
                    val detail = obj["detail"]?.jsonPrimitive?.contentOrNull ?: "Error"
                    LeusisState.log("Agent error: $detail")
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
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
        @Suppress("DEPRECATION")
        return audioManager.isWiredHeadsetOn || audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn
    }

    fun speak(
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        autoListenAfter: Boolean = false
    ) {
        if (text.isBlank()) return
        val id = "leusis_tts_${utteranceSeq.incrementAndGet()}"
        if (ttsReady) {
            currentUtteranceId = id
            autoListenOnUtteranceId = if (autoListenAfter) id else if (queueMode == TextToSpeech.QUEUE_FLUSH) null else autoListenOnUtteranceId
            isSpeaking = true
        }
        mainHandler.removeCallbacks(autoListenRunnable)
        mainHandler.post {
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

    private fun startBargeInInternal() {
        if (!isSpeaking || isListening || isBargeInMode || LeusisState.isPaused.value || !isHeadsetConnected()) {
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return
        try {
            cancelListeningTimers()
            val sessionId = ++listenSessionSeq
            isBargeInMode = true
            lastPartialText = ""
            speechDetected = false
            listenResultHandled = false
            destroyRecognizerInternal()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {
                        if (sessionId != listenSessionSeq) return
                        speechDetected = true
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (sessionId != listenSessionSeq) return
                        if (!isBargeInMode) {
                            isListening = false
                            mainHandler.removeCallbacks(silenceStopRunnable)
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
                        if (recovered.isNotEmpty()) {
                            listenResultHandled = true
                            LeusisState.log("Voice (barge-in recovered): \"$recovered\"")
                            LeusisState.showStatusPill("«$recovered»")
                            dispatchToWebhook(recovered)
                        } else {
                            listenResultHandled = true
                            LeusisState.setOrbState(OrbState.IDLE)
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
                            LeusisState.log("Voice (barge-in): \"$transcript\"")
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
                        if (partial.length >= 2 && partial != lastPartialText) {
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
                            LeusisState.showStatusPill("«$partial»")
                            mainHandler.removeCallbacks(silenceStopRunnable)
                            mainHandler.postDelayed(silenceStopRunnable, 1_600L)
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            }
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            isBargeInMode = false
            destroyRecognizerInternal()
        }
    }

    fun toggleListening() {
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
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
                startListeningInternal()
            }
        }
    }

    private fun interruptAndSteer() {
        stopSpeaking()
        sendCancelRequest()
        LeusisState.showStatusPill("Διακοπή — σε ακούω...")
        LeusisState.log("Voice: Steer interrupt requested")
        mainHandler.postDelayed({
            if (!LeusisState.isPaused.value && !isListening) {
                startListeningInternal()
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

    fun cancelActiveTask() {
        stopSpeaking()
        LeusisState.setOrbState(OrbState.IDLE)
        LeusisState.showStatusPill("Σταμάτησε")
        LeusisState.log("Voice: Cancel requested")
        sendCancelRequest()
    }

    fun submitEditedTranscript(rawText: String) {
        val cleaned = rawText.trim()
        if (cleaned.isEmpty()) return
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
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

    private fun startListeningInternal() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            LeusisState.log("Voice ERROR: SpeechRecognizer not available")
            return
        }
        try {
            cancelListeningTimers()
            val sessionId = ++listenSessionSeq
            lastPartialText = ""
            speechDetected = false
            listenResultHandled = false
            destroyRecognizerInternal()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (sessionId != listenSessionSeq) return
                        isListening = true
                        requestAudioDuck()
                        LeusisState.setOrbState(OrbState.LISTENING)
                        LeusisState.log("Voice: Listening...")
                        if (!LeusisState.serverRunning.value) {
                            LeusisState.showStatusPill("Voice-only (MCP κλειστός)")
                        }
                        mainHandler.postDelayed(noSpeechTimeoutRunnable, 7_000L)
                    }
                    override fun onBeginningOfSpeech() {
                        if (sessionId != listenSessionSeq) return
                        speechDetected = true
                        mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (sessionId != listenSessionSeq) return
                        isListening = false
                        mainHandler.removeCallbacks(silenceStopRunnable)
                        mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                        mainHandler.removeCallbacks(resultFallbackRunnable)
                        mainHandler.postDelayed(resultFallbackRunnable, 2_500L)
                    }
                    override fun onError(error: Int) {
                        if (sessionId != listenSessionSeq || listenResultHandled) return
                        cancelListeningTimers()
                        isListening = false
                        destroyRecognizerInternal()
                        abandonAudioDuck()
                        val recovered = lastPartialText.trim()
                        if (recovered.isNotEmpty() && (
                                error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                                error == SpeechRecognizer.ERROR_CLIENT
                            )
                        ) {
                            listenResultHandled = true
                            LeusisState.log("Voice (recovered): \"$recovered\"")
                            LeusisState.showStatusPill("«$recovered»")
                            dispatchToWebhook(recovered)
                        } else {
                            listenResultHandled = true
                            LeusisState.setOrbState(OrbState.IDLE)
                            LeusisState.log("Voice error code: $error")
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        if (sessionId != listenSessionSeq || listenResultHandled) return
                        listenResultHandled = true
                        cancelListeningTimers()
                        isListening = false
                        destroyRecognizerInternal()
                        abandonAudioDuck()
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val transcript = matches?.firstOrNull()?.trim().orEmpty().ifEmpty { lastPartialText.trim() }
                        if (transcript.isNotEmpty()) {
                            LeusisState.log("Voice: \"$transcript\"")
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
                        if (partial.isNotEmpty() && partial != lastPartialText) {
                            lastPartialText = partial
                            speechDetected = true
                            mainHandler.removeCallbacks(noSpeechTimeoutRunnable)
                            LeusisState.showStatusPill("«$partial»")
                            mainHandler.removeCallbacks(silenceStopRunnable)
                            mainHandler.postDelayed(silenceStopRunnable, 1_600L)
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            }
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            cancelListeningTimers()
            isListening = false
            destroyRecognizerInternal()
            abandonAudioDuck()
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.log("Voice start failed: ${e.message}")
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
        val targetUrl = LeusisState.voiceWebhookUrl
        if (targetUrl.isBlank()) {
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.log("Voice: No webhook URL configured")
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
                    val obj = try { json.parseToJsonElement(responseBody).jsonObject } catch (_: Exception) { null }
                    val status = obj?.get("status")?.jsonPrimitive?.contentOrNull
                    if (status == "accepted") {
                        asyncAccepted = true
                    } else {
                        val reply = obj?.get("reply")?.jsonPrimitive?.contentOrNull
                        if (!reply.isNullOrBlank()) {
                            LeusisState.log("Reply: ${reply.take(80)}")
                            if (LeusisState.subtitlesEnabled.value) {
                                LeusisState.showStatusPill("💬 $reply")
                            }
                            if (LeusisState.ttsEnabled.value) speak(reply)
                        }
                    }
                } else {
                    LeusisState.log("Webhook HTTP $code")
                }
            } catch (e: Exception) {
                LeusisState.log("Webhook error: ${e.message}")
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
            cancelListeningTimers()
            destroyRecognizerInternal()
            tts?.stop()
            tts?.shutdown()
            tts = null
            abandonAudioDuck()
        }
    }
}