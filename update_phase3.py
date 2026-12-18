import os

FILES = {
    ".github/workflows/build.yml": r'''name: Build Leusis APK

on:
  push:
    branches: [ main, master ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'

      - name: Restore Persistent Debug Keystore
        if: ${{ secrets.DEBUG_KEYSTORE_B64 != '' }}
        run: |
          mkdir -p ~/.android
          echo "${{ secrets.DEBUG_KEYSTORE_B64 }}" | base64 -d > ~/.android/debug.keystore

      - name: Build Debug APK
        run: gradle assembleDebug

      - name: Upload APK
        uses: actions/upload-artifact@v4
        with:
          name: leusis-debug-apk
          path: app/build/outputs/apk/debug/app-debug.apk
''',

    "app/src/main/AndroidManifest.xml": r'''<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />

    <queries>
        <intent>
            <action android:name="android.speech.RecognitionService" />
        </intent>
    </queries>

    <application
        android:allowBackup="false"
        android:label="@string/app_name"
        android:theme="@style/Theme.Leusis"
        android:usesCleartextTraffic="true">

        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name=".service.LeusisForegroundService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Embedded MCP Server for device automation" />
        </service>

        <service
            android:name=".accessibility.LeusisAccessibilityService"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/accessibility_service_config" />
        </service>
    </application>
</manifest>
''',

    "app/src/main/java/dev/leusis/app/core/LeusisState.kt": r'''package dev.leusis.app.core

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
    IDLE, LISTENING, THINKING, ACTING, CONFIRMING, PAUSED, ERROR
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
    }

    fun saveVoiceConfig(context: Context, url: String, auth: String, tts: Boolean) {
        voiceWebhookUrl = url.trim()
        voiceWebhookAuth = auth.trim()
        _ttsEnabled.value = tts
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WEBHOOK_URL, voiceWebhookUrl)
            .putString(KEY_WEBHOOK_AUTH, voiceWebhookAuth)
            .putBoolean(KEY_TTS_ENABLED, tts)
            .apply()
        log("Voice config saved")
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
''',

    "app/src/main/java/dev/leusis/app/voice/LeusisVoiceManager.kt": r'''package dev.leusis.app.voice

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
''',

    "app/src/main/java/dev/leusis/app/overlay/LeusisOverlayManager.kt": r'''package dev.leusis.app.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.leusis.app.MainActivity
import dev.leusis.app.core.ConfirmationRequest
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import kotlinx.coroutines.*
import kotlin.math.abs

class LeusisOverlayManager(
    private val context: Context,
    private val onSingleTap: () -> Unit = {}
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: OrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var rippleView: RippleOverlayView? = null
    private var confirmView: View? = null

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    fun start() {
        mainHandler.post {
            attachRippleOverlay()
            attachOrb()
            observeState()
        }
    }

    fun stop() {
        scope.cancel()
        mainHandler.post {
            removeViewSafe(orbView)
            removeViewSafe(rippleView)
            removeViewSafe(confirmView)
            orbView = null
            rippleView = null
            confirmView = null
        }
    }

    fun setOrbTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            val shouldShow = !hidden && LeusisState.orbVisible.value
            orbView?.visibility = if (shouldShow) View.VISIBLE else View.INVISIBLE
        }
    }

    fun showTapRipple(x: Float, y: Float) {
        mainHandler.post {
            rippleView?.triggerRipple(x, y)
        }
    }

    private fun observeState() {
        scope.launch {
            LeusisState.orbState.collect { state ->
                orbView?.setOrbState(state)
            }
        }
        scope.launch {
            LeusisState.orbVisible.collect { visible ->
                orbView?.visibility = if (visible) View.VISIBLE else View.GONE
            }
        }
        scope.launch {
            LeusisState.pendingConfirmation.collect { req ->
                if (req != null) showConfirmationCard(req) else hideConfirmationCard()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrb() {
        if (orbView != null) return
        val size = dp(52)
        val screenWidth = context.resources.displayMetrics.widthPixels

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - size - dp(12)
            y = dp(240)
        }

        val view = OrbView(context)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var lastTapTime = 0L

        val singleTapRunnable = Runnable {
            onSingleTap()
        }

        val longPressRunnable = Runnable {
            if (!moved) {
                mainHandler.removeCallbacks(singleTapRunnable)
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    mainHandler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    wm.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (moved) {
                        val sw = context.resources.displayMetrics.widthPixels
                        params.x = if (params.x + size / 2 < sw / 2) dp(12) else sw - size - dp(12)
                        wm.updateViewLayout(view, params)
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 320L) {
                            mainHandler.removeCallbacks(singleTapRunnable)
                            LeusisState.togglePause()
                            lastTapTime = 0L
                        } else {
                            lastTapTime = now
                            mainHandler.postDelayed(singleTapRunnable, 330L)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        orbParams = params
        orbView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            LeusisState.log("Orb attach error: ${e.message}")
        }
    }

    private fun attachRippleOverlay() {
        if (rippleView != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        val view = RippleOverlayView(context)
        rippleView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            LeusisState.log("Ripple overlay error: ${e.message}")
        }
    }

    private fun showConfirmationCard(req: ConfirmationRequest) {
        hideConfirmationCard()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE161B22"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
        }

        val titleTv = TextView(context).apply {
            text = req.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
        }

        val detailsTv = TextView(context).apply {
            text = req.details
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, dp(14))
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val denyBtn = Button(context).apply {
            text = "Deny"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DC2626"))
            setOnClickListener { LeusisState.resolveConfirmation(false) }
        }

        val approveBtn = Button(context).apply {
            text = "Approve"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#16A34A"))
            setOnClickListener { LeusisState.resolveConfirmation(true) }
        }

        val lpBtn = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }

        btnRow.addView(denyBtn)
        btnRow.addView(approveBtn, lpBtn)
        card.addView(titleTv)
        card.addView(detailsTv)
        card.addView(btnRow)

        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.86f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }

        confirmView = card
        try {
            wm.addView(card, params)
        } catch (e: Exception) {
            LeusisState.log("Confirm card error: ${e.message}")
            LeusisState.resolveConfirmation(false)
        }
    }

    private fun hideConfirmationCard() {
        removeViewSafe(confirmView)
        confirmView = null
    }

    private fun removeViewSafe(view: View?) {
        if (view != null) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
    }

    private class OrbView(context: Context) : View(context) {
        private var currentColor = Color.parseColor("#06B6D4")
        private var pulseProgress = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }

        private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                pulseProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }

        fun setOrbState(state: OrbState) {
            currentColor = when (state) {
                OrbState.IDLE -> Color.parseColor("#06B6D4")
                OrbState.LISTENING -> Color.parseColor("#A855F7")
                OrbState.THINKING -> Color.parseColor("#3B82F6")
                OrbState.ACTING -> Color.parseColor("#10B981")
                OrbState.CONFIRMING -> Color.parseColor("#F59E0B")
                OrbState.PAUSED -> Color.parseColor("#EF4444")
                OrbState.ERROR -> Color.parseColor("#EF4444")
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(width, height) / 2f) - 8f

            bgPaint.color = Color.parseColor("#CC0F172A")
            canvas.drawCircle(cx, cy, radius, bgPaint)

            ringPaint.color = currentColor
            ringPaint.alpha = (160 + (95 * pulseProgress)).toInt()
            canvas.drawCircle(cx, cy, radius - 3f, ringPaint)

            corePaint.color = currentColor
            canvas.drawCircle(cx, cy, radius * (0.32f + 0.12f * pulseProgress), corePaint)
        }

        override fun onDetachedFromWindow() {
            pulseAnimator.cancel()
            super.onDetachedFromWindow()
        }
    }

    private class RippleOverlayView(context: Context) : View(context) {
        private var rx = -1f
        private var ry = -1f
        private var progress = 1f
        private var animator: ValueAnimator? = null

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            color = Color.parseColor("#10B981")
        }

        fun triggerRipple(x: Float, y: Float) {
            rx = x
            ry = y
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 400L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (progress >= 1f || rx < 0f) return
            val radius = 20f + 90f * progress
            paint.alpha = ((1f - progress) * 230).toInt()
            canvas.drawCircle(rx, ry, radius, paint)
        }
    }
}
''',

    "app/src/main/java/dev/leusis/app/accessibility/LeusisAccessibilityService.kt": r'''package dev.leusis.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.leusis.app.core.LeusisState
import dev.leusis.app.overlay.LeusisOverlayManager
import dev.leusis.app.voice.LeusisVoiceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

class LeusisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: LeusisAccessibilityService? = null
            private set
    }

    private val nodeMap = ConcurrentHashMap<Int, AccessibilityNodeInfo>()
    private var overlayManager: LeusisOverlayManager? = null
    private var voiceManager: LeusisVoiceManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        LeusisState.setAccessibilityConnected(true)
        voiceManager = LeusisVoiceManager(this)
        overlayManager = LeusisOverlayManager(
            context = this,
            onSingleTap = { voiceManager?.toggleListening() }
        ).apply { start() }
        LeusisState.log("AccessibilityService + Orb + Voice connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        LeusisState.log("AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        overlayManager?.stop()
        overlayManager = null
        voiceManager?.destroy()
        voiceManager = null
        instance = null
        nodeMap.clear()
        LeusisState.setAccessibilityConnected(false)
        LeusisState.log("AccessibilityService disconnected")
    }

    fun speak(text: String): String {
        voiceManager?.speak(text)
        return "OK: Speaking"
    }

    private fun checkReady(): String? {
        if (LeusisState.isPaused.value) return "ERROR: PAUSED_BY_USER"
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return "ERROR: SCREEN_OFF"
        return null
    }

    fun getPrunedUiTree(includeBounds: Boolean = true): String {
        checkReady()?.let { return it }
        val root = rootInActiveWindow ?: return "ERROR: No active window"
        nodeMap.clear()
        val counter = AtomicInteger(1)
        val sb = StringBuilder()
        sb.appendLine("Package: ${root.packageName ?: "unknown"}")
        traverseNode(root, 0, counter, includeBounds, sb)
        return sb.toString()
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        counter: AtomicInteger,
        includeBounds: Boolean,
        sb: StringBuilder
    ) {
        if (node == null || !node.isVisibleToUser) return
        if (node.packageName?.toString() == this.packageName) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val isInteractive = node.isClickable || node.isEditable || node.isCheckable || node.isScrollable

        if (text.isNotEmpty() || desc.isNotEmpty() || isInteractive) {
            val id = counter.getAndIncrement()
            nodeMap[id] = node

            val className = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val flags = buildList {
                if (node.isClickable) add("click")
                if (node.isEditable) add("edit")
                if (node.isScrollable) add("scroll")
                if (node.isChecked) add("checked")
            }.joinToString(",")

            val boundsStr = if (includeBounds) {
                val r = Rect()
                node.getBoundsInScreen(r)
                " (${r.centerX()},${r.centerY()})"
            } else ""

            val label = buildString {
                if (text.isNotEmpty()) append(" \"$text\"")
                if (desc.isNotEmpty() && desc != text) append(" desc=\"$desc\"")
            }

            val indent = " ".repeat((depth.coerceAtMost(6)) * 2)
            val flagPart = if (flags.isNotEmpty()) " [$flags]" else ""
            sb.appendLine("$indent[$id] $className$label$flagPart$boundsStr")
        }

        for (i in 0 until node.childCount) {
            traverseNode(node.getChild(i), depth + 1, counter, includeBounds, sb)
        }
    }

    suspend fun tap(nodeId: Int?, x: Float?, y: Float?): String {
        checkReady()?.let { return it }

        if (nodeId != null) {
            val node = nodeMap[nodeId] ?: return "ERROR: node_id $nodeId not found. Call get_ui_tree first."
            val combinedLabel = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
            val matchedKeyword = LeusisState.sensitiveKeywords.firstOrNull { combinedLabel.contains(it) }
            if (matchedKeyword != null) {
                val approved = LeusisState.requestUserConfirmation(
                    title = "Confirm Sensitive Tap",
                    details = "Agent wants to tap [$nodeId] (${combinedLabel.trim()})"
                )
                if (!approved) return "ERROR: Action denied by user"
            }

            val r = Rect()
            node.getBoundsInScreen(r)
            overlayManager?.showTapRipple(r.centerX().toFloat(), r.centerY().toFloat())

            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return "OK: Clicked node [$nodeId]"
            }
            return dispatchTapGesture(r.centerX().toFloat(), r.centerY().toFloat())
        }
        if (x != null && y != null) {
            overlayManager?.showTapRipple(x, y)
            return dispatchTapGesture(x, y)
        }
        return "ERROR: Provide either node_id or (x, y)"
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): String {
        overlayManager?.setOrbTemporarilyHidden(true)
        delay(20)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 40)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        delay(25)
        overlayManager?.setOrbTemporarilyHidden(false)
        return if (ok) "OK: Tapped ($x, $y)" else "ERROR: Gesture dispatch failed"
    }

    fun typeText(text: String, nodeId: Int?): String {
        checkReady()?.let { return it }
        val target = if (nodeId != null) {
            nodeMap[nodeId]
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return "ERROR: No target input node found"

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) "OK: Typed text" else "ERROR: ACTION_SET_TEXT failed"
    }

    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): String {
        checkReady()?.let { return it }
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(50, 2000))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        return if (ok) "OK: Swiped ($startX,$startY) -> ($endX,$endY)" else "ERROR: Swipe failed"
    }

    fun pressKey(action: String): String {
        checkReady()?.let { return it }
        val code = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return "ERROR: Unknown key action '$action'"
        }
        return if (performGlobalAction(code)) "OK: Pressed $action" else "ERROR: Global action failed"
    }

    fun launchApp(packageName: String): String {
        checkReady()?.let { return it }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return "ERROR: App '$packageName' not found"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return "OK: Launched $packageName"
    }

    fun listApps(query: String?): String {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
            .map { info ->
                val label = info.loadLabel(packageManager).toString()
                val pkg = info.activityInfo.packageName
                "$label -> $pkg"
            }
            .distinct()
            .filter { query.isNullOrBlank() || it.contains(query, ignoreCase = true) }
            .sorted()

        return if (apps.isEmpty()) "No apps found" else apps.joinToString("\n")
    }

    suspend fun takeScreenshotBase64(quality: Int = 55, scale: Float = 0.45f): Result<String> {
        checkReady()?.let { return Result.failure(IllegalStateException(it)) }
        overlayManager?.setOrbTemporarilyHidden(true)
        delay(45)
        return try {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                screenshot.hardwareBuffer.close()
                                if (hwBitmap == null) {
                                    cont.resume(Result.failure(IllegalStateException("ERROR: Failed to wrap screenshot buffer")))
                                    return
                                }
                                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()

                                val clampedScale = scale.coerceIn(0.2f, 1.0f)
                                val targetW = (swBitmap.width * clampedScale).toInt().coerceAtLeast(1)
                                val targetH = (swBitmap.height * clampedScale).toInt().coerceAtLeast(1)
                                val scaled = Bitmap.createScaledBitmap(swBitmap, targetW, targetH, true)
                                if (scaled != swBitmap) swBitmap.recycle()

                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality.coerceIn(10, 95), out)
                                scaled.recycle()

                                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                cont.resume(Result.success(b64))
                            } catch (e: Exception) {
                                cont.resume(Result.failure(e))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val msg = if (errorCode == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                                "ERROR: No accessibility access for screenshot"
                            } else {
                                "ERROR: FLAG_SECURE_PROTECTED or screenshot failed (code=$errorCode)"
                            }
                            cont.resume(Result.failure(IllegalStateException(msg)))
                        }
                    }
                )
            }
        } finally {
            overlayManager?.setOrbTemporarilyHidden(false)
        }
    }
}
''',

    "app/src/main/java/dev/leusis/app/service/LeusisForegroundService.kt": r'''package dev.leusis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import dev.leusis.app.core.LeusisState
import dev.leusis.app.mcp.McpServer

class LeusisForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "leusis_mcp_channel"
        const val NOTIF_ID = 1001
    }

    private var mcpServer: McpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        LeusisState.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        acquireLocks()
        if (mcpServer == null) {
            mcpServer = McpServer(LeusisState.port).apply { start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        mcpServer?.stop()
        mcpServer = null
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Leusis::McpWakeLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Leusis::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            LeusisState.log("Lock warning: ${e.message}")
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Leusis MCP Server",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Leusis MCP Server")
            .setContentText("Low-latency mode on port ${LeusisState.port}")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }
}
''',

    "app/src/main/java/dev/leusis/app/mcp/McpServer.kt": r'''package dev.leusis.app.mcp

import dev.leusis.app.accessibility.LeusisAccessibilityService
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.*

class McpServer(private val port: Int) {

    private var engine: ApplicationEngine? = null
    private val json = Json { ignoreUnknownKeys = true }

    fun start() {
        engine = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            routing {
                get("/health") {
                    call.respondText(
                        """{"status":"ok","service":"leusis","version":"0.3.0"}""",
                        ContentType.Application.Json
                    )
                }

                post("/mcp") {
                    val authHeader = call.request.headers[HttpHeaders.Authorization]
                    val expected = "Bearer ${LeusisState.authToken}"
                    if (authHeader != expected) {
                        LeusisState.log("401 Unauthorized MCP request")
                        call.respondText(
                            """{"error":"Unauthorized"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized
                        )
                        return@post
                    }

                    val rawBody = call.receiveText()
                    val response = handleJsonRpc(rawBody)
                    if (response == null) {
                        call.respondText("", ContentType.Application.Json, HttpStatusCode.Accepted)
                    } else {
                        call.respondText(response, ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }.start(wait = false)
        LeusisState.setServerRunning(true)
        LeusisState.log("MCP Server v0.3 started on port $port")
    }

    fun stop() {
        engine?.stop(500, 1000)
        engine = null
        LeusisState.setServerRunning(false)
        LeusisState.log("MCP Server stopped")
    }

    private suspend fun handleJsonRpc(rawBody: String): String? {
        val req = try {
            json.parseToJsonElement(rawBody).jsonObject
        } catch (e: Exception) {
            return buildError(null, -32700, "Parse error: ${e.message}")
        }

        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.contentOrNull ?: ""
        val params = req["params"]?.jsonObject

        if (method.startsWith("notifications/")) {
            return null
        }

        return when (method) {
            "initialize" -> buildResult(id, buildJsonObject {
                put("protocolVersion", "2024-11-05")
                putJsonObject("capabilities") {
                    putJsonObject("tools") {}
                }
                putJsonObject("serverInfo") {
                    put("name", "leusis-android")
                    put("version", "0.3.0")
                }
            })

            "tools/list" -> buildResult(id, buildJsonObject {
                put("tools", toolsSchema())
            })

            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
                val args = params?.get("arguments")?.jsonObject ?: buildJsonObject {}
                LeusisState.log("MCP tool: $toolName")
                LeusisState.setOrbState(OrbState.ACTING)
                try {
                    val contentArray = executeTool(toolName, args)
                    buildResult(id, buildJsonObject {
                        put("content", contentArray)
                    })
                } finally {
                    LeusisState.setOrbState(OrbState.IDLE)
                }
            }

            else -> buildError(id, -32601, "Method not found: $method")
        }
    }

    private suspend fun executeTool(name: String, args: JsonObject): JsonArray {
        if (name == "request_confirmation") {
            val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "Confirm Action"
            val details = args["details"]?.jsonPrimitive?.contentOrNull ?: ""
            val approved = LeusisState.requestUserConfirmation(title, details)
            return textContent(if (approved) "APPROVED" else "DENIED")
        }

        val svc = LeusisAccessibilityService.instance
            ?: return textContent("ERROR: AccessibilityService is not enabled on the device.")

        return when (name) {
            "get_ui_tree" -> {
                val includeBounds = args["include_bounds"]?.jsonPrimitive?.booleanOrNull ?: true
                textContent(svc.getPrunedUiTree(includeBounds))
            }
            "take_screenshot" -> {
                val quality = args["quality"]?.jsonPrimitive?.intOrNull ?: 55
                val scale = args["scale"]?.jsonPrimitive?.floatOrNull ?: 0.45f
                val res = svc.takeScreenshotBase64(quality, scale)
                res.fold(
                    onSuccess = { b64 ->
                        buildJsonArray {
                            addJsonObject {
                                put("type", "image")
                                put("data", b64)
                                put("mimeType", "image/webp")
                            }
                        }
                    },
                    onFailure = { err -> textContent(err.message ?: "ERROR: Screenshot failed") }
                )
            }
            "tap" -> {
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                val x = args["x"]?.jsonPrimitive?.floatOrNull
                val y = args["y"]?.jsonPrimitive?.floatOrNull
                textContent(svc.tap(nodeId, x, y))
            }
            "type_text" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                textContent(svc.typeText(text, nodeId))
            }
            "swipe" -> {
                val sx = args["start_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val sy = args["start_y"]?.jsonPrimitive?.floatOrNull ?: 1500f
                val ex = args["end_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val ey = args["end_y"]?.jsonPrimitive?.floatOrNull ?: 500f
                val dur = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
                textContent(svc.swipe(sx, sy, ex, ey, dur))
            }
            "press_key" -> {
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "back"
                textContent(svc.pressKey(action))
            }
            "launch_app" -> {
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull ?: ""
                textContent(svc.launchApp(pkg))
            }
            "list_apps" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull
                textContent(svc.listApps(query))
            }
            "speak" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                textContent(svc.speak(text))
            }
            else -> textContent("ERROR: Unknown tool '$name'")
        }
    }

    private fun textContent(text: String): JsonArray = buildJsonArray {
        addJsonObject {
            put("type", "text")
            put("text", text)
        }
    }

    private fun toolsSchema(): JsonArray = buildJsonArray {
        add(toolDef(
            "get_ui_tree",
            "FAST (~50ms, low tokens). ALWAYS call this FIRST to inspect the screen and get node_ids. Only use take_screenshot if get_ui_tree is insufficient.",
            buildJsonObject { putJsonObject("include_bounds") { put("type", "boolean") } }
        ))
        add(toolDef(
            "take_screenshot",
            "SLOW (~500ms+, high tokens). Vision fallback ONLY when get_ui_tree lacks visual info (images, games, canvas). Do NOT call this first.",
            buildJsonObject {
                putJsonObject("quality") { put("type", "integer") }
                putJsonObject("scale") { put("type", "number") }
            }
        ))
        add(toolDef("tap", "Tap a UI element by node_id (preferred) or screen coordinates (x, y).", buildJsonObject {
            putJsonObject("node_id") { put("type", "integer") }
            putJsonObject("x") { put("type", "number") }
            putJsonObject("y") { put("type", "number") }
        }))
        add(toolDef("type_text", "Type text into a node_id or currently focused input.", buildJsonObject {
            putJsonObject("text") { put("type", "string") }
            putJsonObject("node_id") { put("type", "integer") }
        }, listOf("text")))
        add(toolDef("swipe", "Swipe/scroll from (start_x, start_y) to (end_x, end_y).", buildJsonObject {
            putJsonObject("start_x") { put("type", "number") }
            putJsonObject("start_y") { put("type", "number") }
            putJsonObject("end_x") { put("type", "number") }
            putJsonObject("end_y") { put("type", "number") }
            putJsonObject("duration_ms") { put("type", "integer") }
        }))
        add(toolDef("press_key", "Press system key: back, home, recents, notifications.", buildJsonObject {
            putJsonObject("action") { put("type", "string") }
        }, listOf("action")))
        add(toolDef("launch_app", "Launch an installed app directly by package_name (faster than tapping icons).", buildJsonObject {
            putJsonObject("package_name") { put("type", "string") }
        }, listOf("package_name")))
        add(toolDef("list_apps", "List installed launchable apps, optionally filtered by query.", buildJsonObject {
            putJsonObject("query") { put("type", "string") }
        }))
        add(toolDef("request_confirmation", "Show Approve/Deny overlay card to user before sensitive action.", buildJsonObject {
            putJsonObject("title") { put("type", "string") }
            putJsonObject("details") { put("type", "string") }
        }, listOf("title")))
        add(toolDef("speak", "Speak short feedback aloud on the phone using Text-To-Speech.", buildJsonObject {
            putJsonObject("text") { put("type", "string") }
        }, listOf("text")))
    }

    private fun toolDef(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("inputSchema") {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(it) } }
            }
        }
    }

    private fun buildResult(id: JsonElement?, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }.toString()

    private fun buildError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()
}
''',

    "app/src/main/java/dev/leusis/app/MainActivity.kt": r'''package dev.leusis.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.leusis.app.core.LeusisState
import dev.leusis.app.service.LeusisForegroundService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LeusisState.init(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LeusisScreen()
                }
            }
        }
    }
}

@Composable
fun LeusisScreen() {
    val context = LocalContext.current
    val running by LeusisState.serverRunning.collectAsState()
    val a11y by LeusisState.accessibilityConnected.collectAsState()
    val orbState by LeusisState.orbState.collectAsState()
    val orbVisible by LeusisState.orbVisible.collectAsState()
    val ttsEnabled by LeusisState.ttsEnabled.collectAsState()
    val logs by LeusisState.logs.collectAsState()

    var token by remember { mutableStateOf(LeusisState.authToken) }
    var webhookUrl by remember { mutableStateOf(LeusisState.voiceWebhookUrl) }
    var webhookAuth by remember { mutableStateOf(LeusisState.voiceWebhookAuth) }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        LeusisState.log(if (granted) "Mic permission granted" else "Mic permission denied")
    }

    val ips = remember(running) { LeusisState.getDeviceIps() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Leusis MCP v0.3", style = MaterialTheme.typography.headlineSmall)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A11y: ${if (a11y) "ON" else "OFF"} | Orb: $orbState | Mic: ${if (micGranted) "ON" else "OFF"}")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Orb")
                    Switch(checked = orbVisible, onCheckedChange = { LeusisState.setOrbVisible(it) })
                    if (!a11y) {
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) { Text("A11y") }
                    }
                    if (!micGranted) {
                        Button(onClick = {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }) { Text("Mic") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("MCP Server: ${if (running) "RUNNING" else "STOPPED"}")
                ips.forEach { (label, ip) ->
                    Text(
                        "$label: http://$ip:${LeusisState.port}/mcp",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val intent = Intent(context, LeusisForegroundService::class.java)
                        if (running) context.stopService(intent)
                        else context.startForegroundService(intent)
                    }) {
                        Text(if (running) "Stop" else "Start")
                    }
                    OutlinedButton(onClick = {
                        val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                        val text = "URL: http://$primaryIp:${LeusisState.port}/mcp\nBearer: $token"
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Leusis MCP", text))
                        LeusisState.log("Copied endpoint & token")
                    }) { Text("Copy") }
                    OutlinedButton(onClick = {
                        token = LeusisState.regenerateToken(context)
                    }) { Text("New Token") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Voice Webhook (Tap Orb to Speak)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = webhookUrl,
                    onValueChange = { webhookUrl = it },
                    label = { Text("Webhook URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = webhookAuth,
                    onValueChange = { webhookAuth = it },
                    label = { Text("Authorization Header (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("TTS Reply")
                    Switch(
                        checked = ttsEnabled,
                        onCheckedChange = { LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, it) }
                    )
                    Button(onClick = {
                        LeusisState.saveVoiceConfig(context, webhookUrl, webhookAuth, ttsEnabled)
                    }) { Text("Save") }
                }
            }
        }

        Text("Live Logs", style = MaterialTheme.typography.titleSmall)
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(logs) { line ->
                Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
'''
}

for path, content in FILES.items():
    dir_name = os.path.dirname(path)
    if dir_name:
        os.makedirs(dir_name, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)

print(f"Updated {len(FILES)} files for Leusis Phase 3.")