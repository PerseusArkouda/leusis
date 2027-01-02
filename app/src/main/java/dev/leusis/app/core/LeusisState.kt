package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class OrbState {
    IDLE, LISTENING, THINKING, ACTING, SPEAKING, CONFIRMING, PAUSED, ERROR
}

data class ConfirmationRequest(
    val title: String,
    val details: String,
    val deferred: CompletableDeferred<Boolean>
)

data class StatusPillMessage(
    val text: String?,
    val seq: Long = 0L
)

object LeusisState {
    private const val PREFS = "leusis_prefs"
    private const val KEY_TOKEN = "mcp_token"
    private const val KEY_WEBHOOK_URL = "voice_webhook_url"
    private const val KEY_WEBHOOK_AUTH = "voice_webhook_auth"
    private const val KEY_TTS_ENABLED = "tts_enabled"
    private const val KEY_SUBTITLES_ENABLED = "subtitles_enabled"
    private const val KEY_TAILSCALE_ONLY = "tailscale_only"
    private const val KEY_KEEP_AWAKE = "keep_awake"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    private const val KEY_SERVER_WANTED_RUNNING = "server_wanted_running"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_PROFILES_JSON = "agent_profiles_json"
    private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
    private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    private const val KEY_GEMINI_VOICE = "gemini_voice"
    private const val KEY_GEMINI_MODEL = "gemini_model"
    private const val KEY_GEMINI_LANGUAGE = "gemini_language"
    private const val KEY_SEEDED_CURSOR_PROFILE = "seeded_cursor_profile"
    private const val KEY_YOLO_MODE = "yolo_mode"
    private const val KEY_AUTO_UPDATE_CHECK = "auto_update_check"
    private const val KEY_OFFLINE_ALERTS_ENABLED = "offline_alerts_enabled"
    private const val KEY_TAILSCALE_OFFLINE_ALERTS_ENABLED = "tailscale_offline_alerts_enabled"
    private const val KEY_TAILSCALE_EVER_SEEN = "tailscale_ever_seen"

    val GEMINI_PRESET_VOICES = listOf("Fola", "Aoede", "Puck", "Kore", "Charon", "Fenrir")
    val GEMINI_LANGUAGE_OPTIONS = listOf(
        "auto" to "Auto",
        "el-GR" to "Ελληνικά",
        "en-US" to "English",
        "de-DE" to "Deutsch",
        "fr-FR" to "Français",
        "es-ES" to "Español",
        "it-IT" to "Italiano"
    )
    const val DEFAULT_GEMINI_LIVE_MODEL = "gemini-live-1"

    private val profileJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val webhookSuffixRegex = Regex("/webhook/?$")
    private val logTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

    val sensitiveKeywords = listOf(
        "αποστολή", "πληρωμή", "διαγραφή", "αγορά", "μεταφορά",
        "κλήση", "κάλεσε", "επιβεβαίωση παραγγελίας", "ολοκλήρωση παραγγελίας",
        "send", "pay", "delete", "purchase", "transfer",
        "call", "dial", "checkout", "confirm order"
    )

    private val pillSeq = AtomicLong(0L)
    private val confirmationMutex = Mutex()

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

    private val _tailscaleOnly = MutableStateFlow(false)
    val tailscaleOnly = _tailscaleOnly.asStateFlow()

    private val _keepAwake = MutableStateFlow(false)
    val keepAwake = _keepAwake.asStateFlow()

    private val _keepScreenOn = MutableStateFlow(false)
    val keepScreenOn = _keepScreenOn.asStateFlow()

    private val _yoloMode = MutableStateFlow(false)
    val yoloMode = _yoloMode.asStateFlow()

    private val _autoUpdateCheck = MutableStateFlow(true)
    val autoUpdateCheck = _autoUpdateCheck.asStateFlow()

    private val _offlineAlertsEnabled = MutableStateFlow(true)
    val offlineAlertsEnabled = _offlineAlertsEnabled.asStateFlow()

    private val _tailscaleOfflineAlertsEnabled = MutableStateFlow(true)
    val tailscaleOfflineAlertsEnabled = _tailscaleOfflineAlertsEnabled.asStateFlow()

    private val _serverWantedRunning = MutableStateFlow(true)
    val serverWantedRunning = _serverWantedRunning.asStateFlow()

    private val _onboardingCompleted = MutableStateFlow(true)
    val onboardingCompleted = _onboardingCompleted.asStateFlow()

    private val _profiles = MutableStateFlow<List<AgentProfile>>(emptyList())
    val profiles = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow("")
    val activeProfileId = _activeProfileId.asStateFlow()

    private val _geminiKeyConfigured = MutableStateFlow(false)
    val geminiKeyConfigured = _geminiKeyConfigured.asStateFlow()

    private val _geminiVoice = MutableStateFlow("Fola")
    val geminiVoice = _geminiVoice.asStateFlow()

    private val _geminiModel = MutableStateFlow(DEFAULT_GEMINI_LIVE_MODEL)
    val geminiModel = _geminiModel.asStateFlow()

    private val _geminiLanguage = MutableStateFlow("auto")
    val geminiLanguage = _geminiLanguage.asStateFlow()

    private val _statusPill = MutableStateFlow(StatusPillMessage(null, 0L))
    val statusPill = _statusPill.asStateFlow()

    private val _voiceConfigVersion = MutableStateFlow(0)
    val voiceConfigVersion = _voiceConfigVersion.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<ConfirmationRequest?>(null)
    val pendingConfirmation = _pendingConfirmation.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs = _logs.asStateFlow()

    @Volatile
    var deviceController: DeviceController? = null

    @Volatile
    var port: Int = 8080

    @Volatile
    var authToken: String = ""
        private set

    @Volatile
    var voiceWebhookUrl: String = ""
        private set

    @Volatile
    var voiceWebhookAuth: String = ""
        private set

    @Volatile
    var activeCallUri: String = ""
        private set

    @Volatile
    var geminiApiKey: String = ""
        private set

    @Volatile
    var tailscaleEverSeen: Boolean = false
        private set

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var token = prefs.getString(KEY_TOKEN, null)
        if (token.isNullOrBlank()) {
            token = generateToken()
            prefs.edit().putString(KEY_TOKEN, token).apply()
        }
        authToken = token
        val legacyUrl = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        val legacyAuth = prefs.getString(KEY_WEBHOOK_AUTH, "") ?: ""
        val legacyTts = prefs.getBoolean(KEY_TTS_ENABLED, true)
        val legacySubtitles = prefs.getBoolean(KEY_SUBTITLES_ENABLED, true)
        _tailscaleOnly.value = prefs.getBoolean(KEY_TAILSCALE_ONLY, false)
        _keepAwake.value = prefs.getBoolean(KEY_KEEP_AWAKE, false)
        _keepScreenOn.value = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
        _yoloMode.value = prefs.getBoolean(KEY_YOLO_MODE, false)
        _autoUpdateCheck.value = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, true)
        _offlineAlertsEnabled.value = prefs.getBoolean(KEY_OFFLINE_ALERTS_ENABLED, true)
        _tailscaleOfflineAlertsEnabled.value = prefs.getBoolean(KEY_TAILSCALE_OFFLINE_ALERTS_ENABLED, true)
        tailscaleEverSeen = prefs.getBoolean(KEY_TAILSCALE_EVER_SEEN, false)
        _serverWantedRunning.value = prefs.getBoolean(KEY_SERVER_WANTED_RUNNING, true)
        _onboardingCompleted.value = when {
            prefs.contains(KEY_ONBOARDING_COMPLETED) -> prefs.getBoolean(KEY_ONBOARDING_COMPLETED, true)
            prefs.contains(KEY_PROFILES_JSON) || !prefs.getString(KEY_WEBHOOK_URL, "").isNullOrBlank() -> true
            else -> false
        }
        val savedGeminiKey = prefs.getString(KEY_GEMINI_API_KEY, "")?.trim().orEmpty()
        geminiApiKey = savedGeminiKey
        _geminiKeyConfigured.value = savedGeminiKey.isNotEmpty()
        _geminiVoice.value = prefs.getString(KEY_GEMINI_VOICE, "Fola")?.takeIf { it.isNotBlank() } ?: "Fola"
        _geminiModel.value = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_LIVE_MODEL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_GEMINI_LIVE_MODEL
        _geminiLanguage.value = prefs.getString(KEY_GEMINI_LANGUAGE, "auto")
            ?.takeIf { it.isNotBlank() } ?: "auto"

        val rawProfiles = prefs.getString(KEY_PROFILES_JSON, null)
        val loadedProfiles: List<AgentProfile>? = if (!rawProfiles.isNullOrBlank()) {
            try {
                profileJson.decodeFromString<List<AgentProfile>>(rawProfiles).takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        if (loadedProfiles != null) {
            val seededCursor = prefs.getBoolean(KEY_SEEDED_CURSOR_PROFILE, false)
            val migratedProfiles = if (!seededCursor && loadedProfiles.none { it.clientType == ProfileClientType.CURSOR }) {
                loadedProfiles + AgentProfile(
                    id = "cursor",
                    name = "Cursor",
                    clientType = ProfileClientType.CURSOR
                )
            } else {
                loadedProfiles
            }
            _profiles.value = migratedProfiles
            val savedActiveId = prefs.getString(KEY_ACTIVE_PROFILE_ID, "") ?: ""
            val resolvedId = migratedProfiles.firstOrNull { it.id == savedActiveId }?.id ?: migratedProfiles.first().id
            _activeProfileId.value = resolvedId
            if (!seededCursor) {
                if (migratedProfiles.size != loadedProfiles.size) {
                    persistProfiles(prefs, migratedProfiles, resolvedId)
                }
                prefs.edit().putBoolean(KEY_SEEDED_CURSOR_PROFILE, true).apply()
            }
        } else {
            val defaults = buildList {
                if (legacyUrl.isNotBlank()) {
                    add(
                        AgentProfile(
                            id = "custom_webhook",
                            name = "Custom Webhook",
                            clientType = ProfileClientType.GENERIC_HTTP,
                            webhookUrl = legacyUrl,
                            webhookAuth = legacyAuth,
                            ttsEnabled = legacyTts,
                            subtitlesEnabled = legacySubtitles
                        )
                    )
                }
                add(
                    AgentProfile(
                        id = "antigravity",
                        name = "Antigravity",
                        clientType = ProfileClientType.ANTIGRAVITY
                    )
                )
                add(
                    AgentProfile(
                        id = "codex",
                        name = "Codex",
                        clientType = ProfileClientType.CODEX
                    )
                )
                add(
                    AgentProfile(
                        id = "claude_code",
                        name = "Claude Code",
                        clientType = ProfileClientType.CLAUDE_CODE
                    )
                )
                add(
                    AgentProfile(
                        id = "cursor",
                        name = "Cursor",
                        clientType = ProfileClientType.CURSOR
                    )
                )
            }
            val defaultActiveId = if (legacyUrl.isNotBlank()) "custom_webhook" else "antigravity"
            _profiles.value = defaults
            _activeProfileId.value = defaultActiveId
            persistProfiles(prefs, defaults, defaultActiveId)
            prefs.edit().putBoolean(KEY_SEEDED_CURSOR_PROFILE, true).apply()
        }

        syncActiveProfileToVoiceState()
    }

    fun getActiveProfile(): AgentProfile? {
        val currentId = _activeProfileId.value
        return _profiles.value.firstOrNull { it.id == currentId } ?: _profiles.value.firstOrNull()
    }

    private fun syncActiveProfileToVoiceState() {
        val active = getActiveProfile()
        if (active != null) {
            voiceWebhookUrl = active.webhookUrl.trim()
            voiceWebhookAuth = active.webhookAuth.trim()
            activeCallUri = active.callUri.trim()
            _ttsEnabled.value = active.ttsEnabled
            _subtitlesEnabled.value = active.subtitlesEnabled
        }
        _voiceConfigVersion.update { it + 1 }
    }

    private fun persistProfiles(
        prefs: android.content.SharedPreferences,
        list: List<AgentProfile>,
        activeId: String
    ) {
        val active = list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
        val editor = prefs.edit()
            .putString(KEY_PROFILES_JSON, profileJson.encodeToString(list))
            .putString(KEY_ACTIVE_PROFILE_ID, activeId)
        if (active != null) {
            editor
                .putString(KEY_WEBHOOK_URL, active.webhookUrl.trim())
                .putString(KEY_WEBHOOK_AUTH, active.webhookAuth.trim())
                .putBoolean(KEY_TTS_ENABLED, active.ttsEnabled)
                .putBoolean(KEY_SUBTITLES_ENABLED, active.subtitlesEnabled)
        }
        editor.apply()
    }

    fun selectProfile(context: Context, profileId: String) {
        val target = selectProfileInMemory(profileId) ?: return
        persistProfiles(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            _profiles.value,
            target.id
        )
        log("Active profile: ${target.name} (${target.clientType.displayLabel})")
    }

    fun upsertProfile(context: Context, profile: AgentProfile, activate: Boolean = false) {
        val wasActive = upsertProfileInMemory(profile, activate)
        persistProfiles(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            _profiles.value,
            _activeProfileId.value
        )
        log(if (wasActive) "Profile saved (active): ${profile.name}" else "Profile saved: ${profile.name}")
    }

    fun deleteProfile(context: Context, profileId: String): Boolean {
        val removed = deleteProfileInMemory(profileId) ?: return false
        persistProfiles(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            _profiles.value,
            _activeProfileId.value
        )
        log("Profile deleted: ${removed.name}")
        return true
    }

    fun saveVoiceConfig(
        context: Context,
        url: String,
        auth: String,
        tts: Boolean,
        subtitles: Boolean = _subtitlesEnabled.value,
        callUri: String = getActiveProfile()?.callUri ?: ""
    ) {
        val trimmedUrl = url.trim()
        val trimmedAuth = auth.trim()
        val trimmedCallUri = callUri.trim()
        val active = getActiveProfile()
        if (active != null) {
            val updated = active.copy(
                webhookUrl = trimmedUrl,
                webhookAuth = trimmedAuth,
                ttsEnabled = tts,
                subtitlesEnabled = subtitles,
                callUri = trimmedCallUri
            )
            upsertProfileInMemory(updated, activate = true)
            persistProfiles(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                _profiles.value,
                updated.id
            )
        } else {
            voiceWebhookUrl = trimmedUrl
            voiceWebhookAuth = trimmedAuth
            activeCallUri = trimmedCallUri
            _ttsEnabled.value = tts
            _subtitlesEnabled.value = subtitles
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_WEBHOOK_URL, trimmedUrl)
                .putString(KEY_WEBHOOK_AUTH, trimmedAuth)
                .putBoolean(KEY_TTS_ENABLED, tts)
                .putBoolean(KEY_SUBTITLES_ENABLED, subtitles)
                .apply()
            _voiceConfigVersion.update { it + 1 }
        }
        log("Voice config saved (tts=$tts, subtitles=$subtitles)")
    }

    fun setTailscaleOnly(context: Context, enabled: Boolean) {
        _tailscaleOnly.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_TAILSCALE_ONLY, enabled)
            .apply()
        log("Tailscale-only bind: ${if (enabled) "ON" else "OFF"} (restart server to apply)")
    }

    fun setAutoUpdateCheck(context: Context, enabled: Boolean) {
        _autoUpdateCheck.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_UPDATE_CHECK, enabled)
            .apply()
        log("Auto-update check: ${if (enabled) "ON" else "OFF"}")
    }

    fun setOfflineAlertsEnabled(context: Context, enabled: Boolean) {
        _offlineAlertsEnabled.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_OFFLINE_ALERTS_ENABLED, enabled)
            .apply()
        log("Watcher offline alerts: ${if (enabled) "ON" else "OFF"}")
    }

    fun setTailscaleOfflineAlertsEnabled(context: Context, enabled: Boolean) {
        _tailscaleOfflineAlertsEnabled.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_TAILSCALE_OFFLINE_ALERTS_ENABLED, enabled)
            .apply()
        log("Tailscale offline alerts: ${if (enabled) "ON" else "OFF"}")
    }

    fun markTailscaleSeen(context: Context) {
        if (tailscaleEverSeen) return
        tailscaleEverSeen = true
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_TAILSCALE_EVER_SEEN, true)
            .apply()
    }

    fun setKeepAwake(context: Context, enabled: Boolean) {
        _keepAwake.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KEEP_AWAKE, enabled)
            .apply()
        log("Keep awake (CPU/Wi-Fi): ${if (enabled) "ON" else "OFF"}")
    }

    fun setKeepScreenOn(context: Context, enabled: Boolean) {
        _keepScreenOn.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KEEP_SCREEN_ON, enabled)
            .apply()
        log("Keep screen on: ${if (enabled) "ON" else "OFF"}")
    }

    fun setServerWantedRunning(context: Context, wanted: Boolean) {
        _serverWantedRunning.value = wanted
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SERVER_WANTED_RUNNING, wanted)
            .apply()
    }

    fun setYoloMode(context: Context, enabled: Boolean) {
        _yoloMode.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_YOLO_MODE, enabled)
            .apply()
        log("Safety Guardrails: ${if (enabled) "DISABLED (YOLO mode)" else "ENABLED"}")
    }

    fun setOnboardingCompleted(context: Context, completed: Boolean) {
        _onboardingCompleted.value = completed
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ONBOARDING_COMPLETED, completed)
            .apply()
    }

    fun setGeminiApiKey(context: Context, rawKey: String) {
        val trimmed = rawKey.trim()
        geminiApiKey = trimmed
        _geminiKeyConfigured.value = trimmed.isNotEmpty()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_GEMINI_API_KEY, trimmed)
            .apply()
        log(if (trimmed.isNotEmpty()) "Gemini Live API key saved" else "Gemini Live API key cleared")
    }

    fun setGeminiVoice(context: Context, voice: String) {
        val cleaned = voice.trim().ifEmpty { "Fola" }
        _geminiVoice.value = cleaned
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_GEMINI_VOICE, cleaned)
            .apply()
        log("Gemini Live voice: $cleaned")
    }

    fun setGeminiModel(context: Context, model: String) {
        val cleaned = model.trim().ifEmpty { DEFAULT_GEMINI_LIVE_MODEL }
        _geminiModel.value = cleaned
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_GEMINI_MODEL, cleaned)
            .apply()
    }

    fun setGeminiLanguage(context: Context, tag: String) {
        val cleaned = tag.trim().ifEmpty { "auto" }
        _geminiLanguage.value = cleaned
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_GEMINI_LANGUAGE, cleaned)
            .apply()
        log("Gemini Live language: $cleaned")
    }

    fun resolveGeminiLanguageTag(): String {
        val pref = _geminiLanguage.value.trim()
        return if (pref.isEmpty() || pref.equals("auto", ignoreCase = true)) {
            Locale.getDefault().toLanguageTag()
        } else {
            pref
        }
    }

    fun getVoiceEventsUrl(sessionId: String = "leusis_voice"): String? {
        val url = voiceWebhookUrl.trim()
        if (url.isBlank() || !webhookSuffixRegex.containsMatchIn(url)) return null
        val base = url.replace(webhookSuffixRegex, "/events")
        return "$base?session_id=$sessionId"
    }

    fun getVoiceCancelUrl(): String? {
        val url = voiceWebhookUrl.trim()
        if (url.isBlank() || !webhookSuffixRegex.containsMatchIn(url)) return null
        return url.replace(webhookSuffixRegex, "/cancel")
    }

    fun showStatusPill(text: String?) {
        _statusPill.value = StatusPillMessage(text, pillSeq.incrementAndGet())
    }

    fun regenerateToken(context: Context): String {
        val token = generateToken()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TOKEN, token).apply()
        authToken = token
        log("Auth token regenerated")
        return token
    }

    internal fun validateCustomToken(rawToken: String): Result<String> {
        val trimmed = rawToken.trim()
        if (trimmed.length < 16) {
            return Result.failure(IllegalArgumentException("Token must be at least 16 characters"))
        }
        if (trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Token cannot contain spaces or newlines"))
        }
        return Result.success(trimmed)
    }

    fun setCustomToken(context: Context, rawToken: String): Result<String> {
        return validateCustomToken(rawToken).onSuccess { token ->
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TOKEN, token).apply()
            authToken = token
            log("Custom auth token saved")
        }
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

    suspend fun requestUserConfirmation(
        title: String,
        details: String,
        timeoutMs: Long = 60_000L
    ): Boolean = confirmationMutex.withLock {
        if (_isPaused.value || ActiveCallGuard.isExternalCallActive()) return@withLock false
        val deferred = CompletableDeferred<Boolean>()
        val req = ConfirmationRequest(title, details, deferred)
        _pendingConfirmation.value = req
        setOrbState(OrbState.CONFIRMING)
        log("Confirmation requested: $title")

        val approved = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        } finally {
            _pendingConfirmation.compareAndSet(req, null)
            setOrbState(if (_isPaused.value) OrbState.PAUSED else OrbState.IDLE)
        }
        log("Confirmation result ($title): ${if (approved) "APPROVED" else "DENIED"}")
        approved
    }

    fun resolveConfirmation(approved: Boolean) {
        val req = _pendingConfirmation.getAndUpdate { null } ?: return
        if (!req.deferred.isCompleted) {
            req.deferred.complete(approved)
        }
    }

    fun log(message: String) {
        val ts = LocalTime.now().format(logTimeFormatter)
        val entry = "[$ts] $message"
        _logs.update { (listOf(entry) + it).take(100) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun getDeviceIps(): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ifaceName = iface.name.lowercase(Locale.ROOT)
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val label = when {
                            isTailscaleAddress(ifaceName, addr.address) -> "Tailscale"
                            ifaceName.startsWith("wlan") -> "Wi-Fi"
                            else -> iface.name
                        }
                        result.add(label to ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.sortedBy { (label, _) ->
            when (label) {
                "Tailscale" -> 0
                "Wi-Fi" -> 1
                else -> 2
            }
        }
    }

    fun getTailscaleIp(): String? = getDeviceIps().firstOrNull { it.first == "Tailscale" }?.second

    private fun isTailscaleAddress(ifaceName: String, bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val inCgnat = b0 == 100 && b1 in 64..127
        val isTun = ifaceName.startsWith("tun") || ifaceName.startsWith("tailscale")
        return inCgnat && isTun
    }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    internal fun setAuthTokenForTest(token: String) {
        authToken = token
    }

    internal fun setGeminiApiKeyForTest(key: String) {
        val trimmed = key.trim()
        geminiApiKey = trimmed
        _geminiKeyConfigured.value = trimmed.isNotEmpty()
    }

    internal fun setVoiceWebhookUrlForTest(url: String) {
        voiceWebhookUrl = url
    }

    internal fun setProfilesForTest(list: List<AgentProfile>, activeId: String) {
        _profiles.value = list
        _activeProfileId.value = list.firstOrNull { it.id == activeId }?.id ?: list.firstOrNull()?.id.orEmpty()
        syncActiveProfileToVoiceState()
    }

    internal fun selectProfileInMemory(profileId: String): AgentProfile? {
        val target = _profiles.value.firstOrNull { it.id == profileId } ?: return null
        _activeProfileId.value = target.id
        syncActiveProfileToVoiceState()
        return target
    }

    internal fun upsertProfileInMemory(profile: AgentProfile, activate: Boolean = false): Boolean {
        val cleaned = profile.copy(
            name = profile.name.trim().ifEmpty { "Profile" },
            webhookUrl = profile.webhookUrl.trim(),
            webhookAuth = profile.webhookAuth.trim(),
            callUri = profile.callUri.trim()
        )
        var found = false
        _profiles.update { list ->
            val updated = list.map { existing ->
                if (existing.id == cleaned.id) {
                    found = true
                    cleaned
                } else existing
            }
            if (found) updated else updated + cleaned
        }
        val shouldActivate = activate || _activeProfileId.value.isBlank() || _activeProfileId.value == cleaned.id
        if (shouldActivate) {
            _activeProfileId.value = cleaned.id
            syncActiveProfileToVoiceState()
        }
        return shouldActivate
    }

    internal fun deleteProfileInMemory(profileId: String): AgentProfile? {
        val current = _profiles.value
        if (current.size <= 1) return null
        val removed = current.firstOrNull { it.id == profileId } ?: return null
        val remaining = current.filterNot { it.id == profileId }
        _profiles.value = remaining
        if (_activeProfileId.value == profileId) {
            _activeProfileId.value = remaining.first().id
            syncActiveProfileToVoiceState()
        }
        return removed
    }

    internal fun resetForTest() {
        _serverRunning.value = false
        _accessibilityConnected.value = false
        _isPaused.value = false
        _orbState.value = OrbState.IDLE
        _orbVisible.value = true
        _ttsEnabled.value = true
        _subtitlesEnabled.value = true
        _tailscaleOnly.value = false
        _keepAwake.value = false
        _keepScreenOn.value = false
        _yoloMode.value = false
        _autoUpdateCheck.value = true
        _offlineAlertsEnabled.value = true
        _tailscaleOfflineAlertsEnabled.value = true
        tailscaleEverSeen = false
        _serverWantedRunning.value = true
        _onboardingCompleted.value = false
        _profiles.value = emptyList()
        _activeProfileId.value = ""
        _statusPill.value = StatusPillMessage(null, 0L)
        _pendingConfirmation.value = null
        _logs.value = emptyList()
        deviceController = null
        authToken = ""
        voiceWebhookUrl = ""
        voiceWebhookAuth = ""
        activeCallUri = ""
        geminiApiKey = ""
        _geminiKeyConfigured.value = false
        _geminiVoice.value = "Fola"
        _geminiModel.value = DEFAULT_GEMINI_LIVE_MODEL
        _geminiLanguage.value = "auto"
    }
}
