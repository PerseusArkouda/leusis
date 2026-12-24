package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class OrbState {
    IDLE, LISTENING, THINKING, ACTING, SPEAKING, CONFIRMING, PAUSED, ERROR
}

data class ConfirmationRequest(
    val title: String,
    val details: String,
    val deferred: CompletableDeferred<Boolean>
)

object LeusisState {
    private const val PREFS = "leusis_prefs"
    private const val KEY_TOKEN = "mcp_token"
    private const val KEY_WEBHOOK_URL = "voice_webhook_url"
    private const val KEY_WEBHOOK_AUTH = "voice_webhook_auth"
    private const val KEY_TTS_ENABLED = "tts_enabled"
    private const val KEY_SUBTITLES_ENABLED = "subtitles_enabled"

    val sensitiveKeywords = listOf(
        "αποστολή", "πληρωμή", "διαγραφή", "αγορά", "μεταφορά",
        "send", "pay", "delete", "purchase", "transfer"
    )

    private val _serverRunning = MutableStateFlow(false)
    val serverRunning = _serverRunning.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected = _accessibilityConnected.asStateFlow()

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState = _orbState.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused = _isPaused.asStateFlow()

    private val _orbVisible = MutableStateFlow(true)
    val orbVisible = _orbVisible.asStateFlow()

    private val _ttsEnabled = MutableStateFlow(true)
    val ttsEnabled = _ttsEnabled.asStateFlow()

    private val _subtitlesEnabled = MutableStateFlow(true)
    val subtitlesEnabled = _subtitlesEnabled.asStateFlow()

    private val _statusPill = MutableStateFlow<String?>(null)
    val statusPill = _statusPill.asStateFlow()

    private val _voiceConfigVersion = MutableStateFlow(0)
    val voiceConfigVersion = _voiceConfigVersion.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<ConfirmationRequest?>(null)
    val pendingConfirmation = _pendingConfirmation.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs = _logs.asStateFlow()

    var port: Int = 8080
    var authToken: String = ""
        private set
    var voiceWebhookUrl: String = ""
        private set
    var voiceWebhookAuth: String = ""
        private set

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var token = prefs.getString(KEY_TOKEN, null)
        if (token.isNullOrBlank()) {
            token = generateToken()
            prefs.edit().putString(KEY_TOKEN, token).apply()
        }
        authToken = token
        voiceWebhookUrl = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        voiceWebhookAuth = prefs.getString(KEY_WEBHOOK_AUTH, "") ?: ""
        _ttsEnabled.value = prefs.getBoolean(KEY_TTS_ENABLED, true)
        _subtitlesEnabled.value = prefs.getBoolean(KEY_SUBTITLES_ENABLED, true)
        _voiceConfigVersion.value += 1
    }

    fun saveVoiceConfig(
        context: Context,
        url: String,
        auth: String,
        tts: Boolean,
        subtitles: Boolean = _subtitlesEnabled.value
    ) {
        voiceWebhookUrl = url.trim()
        voiceWebhookAuth = auth.trim()
        _ttsEnabled.value = tts
        _subtitlesEnabled.value = subtitles
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WEBHOOK_URL, voiceWebhookUrl)
            .putString(KEY_WEBHOOK_AUTH, voiceWebhookAuth)
            .putBoolean(KEY_TTS_ENABLED, tts)
            .putBoolean(KEY_SUBTITLES_ENABLED, subtitles)
            .apply()
        _voiceConfigVersion.value += 1
        log("Voice config saved (tts=$tts, subtitles=$subtitles)")
    }

    fun getVoiceEventsUrl(sessionId: String = "leusis_voice"): String? {
        val url = voiceWebhookUrl.trim()
        if (url.isBlank()) return null
        val base = url.replace(Regex("/webhook/?$"), "/events")
        return "$base?session_id=$sessionId"
    }

    fun getVoiceCancelUrl(): String? {
        val url = voiceWebhookUrl.trim()
        if (url.isBlank()) return null
        return url.replace(Regex("/webhook/?$"), "/cancel")
    }

    fun showStatusPill(text: String?) {
        _statusPill.value = text
    }

    fun regenerateToken(context: Context): String {
        val token = generateToken()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TOKEN, token).apply()
        authToken = token
        log("Auth token regenerated")
        return token
    }

    fun setServerRunning(running: Boolean) {
        _serverRunning.value = running
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }

    fun setOrbState(state: OrbState) {
        if (_isPaused.value && state != OrbState.PAUSED) return
        _orbState.value = state
    }

    fun togglePause(): Boolean {
        val next = !_isPaused.value
        _isPaused.value = next
        _orbState.value = if (next) OrbState.PAUSED else OrbState.IDLE
        if (next) {
            resolveConfirmation(false)
        }
        log(if (next) "EMERGENCY PAUSE enabled" else "Resumed from pause")
        return next
    }

    fun setOrbVisible(visible: Boolean) {
        _orbVisible.value = visible
    }

    suspend fun requestUserConfirmation(title: String, details: String, timeoutMs: Long = 60_000L): Boolean {
        if (_isPaused.value) return false
        val deferred = CompletableDeferred<Boolean>()
        _pendingConfirmation.value = ConfirmationRequest(title, details, deferred)
        setOrbState(OrbState.CONFIRMING)
        log("Confirmation requested: $title")

        val approved = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        _pendingConfirmation.value = null
        setOrbState(if (_isPaused.value) OrbState.PAUSED else OrbState.IDLE)
        log("Confirmation result ($title): ${if (approved) "APPROVED" else "DENIED"}")
        return approved
    }

    fun resolveConfirmation(approved: Boolean) {
        val req = _pendingConfirmation.value ?: return
        if (!req.deferred.isCompleted) {
            req.deferred.complete(approved)
        }
        _pendingConfirmation.value = null
    }

    fun log(message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = "[$ts] $message"
        _logs.value = (listOf(entry) + _logs.value).take(100)
    }

    fun getDeviceIps(): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val label = when {
                            ip.startsWith("100.") -> "Tailscale"
                            iface.name.startsWith("wlan") -> "Wi-Fi"
                            else -> iface.name
                        }
                        result.add(label to ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.sortedByDescending { it.first == "Tailscale" }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}