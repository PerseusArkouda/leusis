package dev.leusis.app.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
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
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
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
                    }
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == null || utteranceId == currentUtteranceId) {
                            currentUtteranceId = null
                            isSpeaking = false
                            abandonAudioDuck()
                            if (LeusisState.orbState.value == OrbState.SPEAKING) {
                                LeusisState.setOrbState(OrbState.IDLE)
                            }
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == null || utteranceId == currentUtteranceId) {
                            currentUtteranceId = null
                            isSpeaking = false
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
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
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
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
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
                    if (text.isNotBlank()) {
                        if (kind == "ack" && isSpeaking) {
                            LeusisState.log("Ack skipped (already speaking)")
                        } else {
                            LeusisState.log(if (kind == "ack") "Ack: ${text.take(80)}" else "Reply: ${text.take(80)}")
                            if (LeusisState.ttsEnabled.value) {
                                val queueMode = if (kind != "ack" && isSpeaking) {
                                    TextToSpeech.QUEUE_ADD
                                } else {
                                    TextToSpeech.QUEUE_FLUSH
                                }
                                speak(text, queueMode)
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

    fun speak(text: String, queueMode: Int = TextToSpeech.QUEUE_FLUSH) {
        if (text.isBlank()) return
        val id = "leusis_tts_${utteranceSeq.incrementAndGet()}"
        if (ttsReady) {
            currentUtteranceId = id
            isSpeaking = true
        }
        mainHandler.post {
            if (ttsReady && currentUtteranceId == id) {
                isSpeaking = true
                LeusisState.setOrbState(OrbState.SPEAKING)
                if (queueMode == TextToSpeech.QUEUE_FLUSH || audioFocusRequest == null) {
                    requestAudioDuck()
                }
                val res = tts?.speak(text, queueMode, null, id)
                if (res != TextToSpeech.SUCCESS && currentUtteranceId == id) {
                    currentUtteranceId = null
                    isSpeaking = false
                    abandonAudioDuck()
                    if (LeusisState.orbState.value == OrbState.SPEAKING) {
                        LeusisState.setOrbState(OrbState.IDLE)
                    }
                }
            }
        }
    }

    fun stopSpeaking() {
        currentUtteranceId = null
        isSpeaking = false
        mainHandler.post {
            tts?.stop()
            abandonAudioDuck()
        }
    }

    fun toggleListening() {
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
            return
        }
        val current = LeusisState.orbState.value
        if (current == OrbState.THINKING || current == OrbState.ACTING || current == OrbState.SPEAKING) {
            cancelActiveTask()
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

    fun cancelActiveTask() {
        stopSpeaking()
        LeusisState.setOrbState(OrbState.IDLE)
        LeusisState.showStatusPill("Σταμάτησε")
        LeusisState.log("Voice: Cancel requested")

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

    private fun startListeningInternal() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            LeusisState.log("Voice ERROR: SpeechRecognizer not available")
            return
        }
        try {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        requestAudioDuck()
                        LeusisState.setOrbState(OrbState.LISTENING)
                        LeusisState.log("Voice: Listening...")
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        isListening = false
                    }
                    override fun onError(error: Int) {
                        isListening = false
                        abandonAudioDuck()
                        LeusisState.setOrbState(OrbState.IDLE)
                        LeusisState.log("Voice error code: $error")
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        abandonAudioDuck()
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val transcript = matches?.firstOrNull()?.trim().orEmpty()
                        if (transcript.isNotEmpty()) {
                            LeusisState.log("Voice: \"$transcript\"")
                            LeusisState.showStatusPill("«$transcript»")
                            dispatchToWebhook(transcript)
                        } else {
                            LeusisState.setOrbState(OrbState.IDLE)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            abandonAudioDuck()
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.log("Voice start failed: ${e.message}")
        }
    }

    private fun stopListeningInternal() {
        isListening = false
        abandonAudioDuck()
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
        LeusisState.setOrbState(OrbState.IDLE)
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
            recognizer?.destroy()
            recognizer = null
            tts?.stop()
            tts?.shutdown()
            tts = null
            abandonAudioDuck()
        }
    }
}