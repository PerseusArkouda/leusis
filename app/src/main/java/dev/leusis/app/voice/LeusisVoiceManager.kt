package dev.leusis.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class LeusisVoiceManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isListening = false

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                ttsReady = true
            }
        }
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        mainHandler.post {
            if (ttsReady) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "leusis_tts")
            }
        }
    }

    fun toggleListening() {
        if (LeusisState.isPaused.value) {
            LeusisState.log("Voice ignored: Leusis is PAUSED")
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
                        LeusisState.setOrbState(OrbState.IDLE)
                        LeusisState.log("Voice error code: $error")
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val transcript = matches?.firstOrNull()?.trim().orEmpty()
                        if (transcript.isNotEmpty()) {
                            LeusisState.log("Voice: \"$transcript\"")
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
            LeusisState.setOrbState(OrbState.IDLE)
            LeusisState.log("Voice start failed: ${e.message}")
        }
    }

    private fun stopListeningInternal() {
        isListening = false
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
                }.toString()

                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val responseBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()

                if (code in 200..299) {
                    val reply = extractReply(responseBody)
                    if (!reply.isNullOrBlank()) {
                        LeusisState.log("Reply: ${reply.take(80)}")
                        if (LeusisState.ttsEnabled.value) speak(reply)
                    } else {
                        LeusisState.log("Webhook OK ($code)")
                    }
                } else {
                    LeusisState.log("Webhook HTTP $code")
                }
            } catch (e: Exception) {
                LeusisState.log("Webhook error: ${e.message}")
            } finally {
                LeusisState.setOrbState(OrbState.IDLE)
            }
        }
    }

    private fun extractReply(body: String): String? {
        if (body.isBlank()) return null
        return try {
            val obj = json.parseToJsonElement(body).jsonObject
            obj["reply"]?.jsonPrimitive?.contentOrNull
                ?: obj["response"]?.jsonPrimitive?.contentOrNull
                ?: obj["text"]?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            body.take(200)
        }
    }

    fun destroy() {
        scope.cancel()
        mainHandler.post {
            recognizer?.destroy()
            recognizer = null
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }
}
