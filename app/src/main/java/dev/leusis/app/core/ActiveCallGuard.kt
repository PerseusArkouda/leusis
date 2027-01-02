package dev.leusis.app.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

object ActiveCallGuard {

    private val lock = Any()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val monitoringOwners = CopyOnWriteArraySet<String>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var audioModeListener: Any? = null

    @Volatile
    private var telephonyCallback: Any? = null

    @Suppress("DEPRECATION")
    @Volatile
    private var legacyPhoneStateListener: PhoneStateListener? = null

    @Volatile
    private var testOverrideActive: Boolean? = null

    private val _isPhoneCallActive = MutableStateFlow(false)
    val isPhoneCallActive: StateFlow<Boolean> = _isPhoneCallActive.asStateFlow()

    internal fun evaluateActivePhoneCall(
        audioMode: Int,
        ownsCommunicationAudio: Boolean,
        telephonyCallState: Int? = null,
        telecomInCall: Boolean? = null
    ): Boolean {
        if (telecomInCall == true) return true
        if (telephonyCallState == TelephonyManager.CALL_STATE_RINGING ||
            telephonyCallState == TelephonyManager.CALL_STATE_OFFHOOK
        ) {
            return true
        }
        return when (audioMode) {
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_RINGTONE,
            AudioManager.MODE_CALL_SCREENING,
            AudioManager.MODE_CALL_REDIRECT -> true

            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_COMMUNICATION_REDIRECT -> !ownsCommunicationAudio

            else -> false
        }
    }

    internal fun leusisOwnsCommunicationAudio(): Boolean {
        return when (LiveCallBus.state.value.phase) {
            LiveCallPhase.CONNECTING,
            LiveCallPhase.ACTIVE,
            LiveCallPhase.ENDING -> true
            else -> false
        }
    }

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
    }

    fun hasPhoneStatePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startMonitoring(context: Context, owner: String) {
        val ctx = context.applicationContext
        appContext = ctx
        synchronized(lock) {
            monitoringOwners.add(owner)
            registerAudioModeListenerLocked(ctx)
            registerTelephonyListenerLocked(ctx)
        }
        refreshState(ctx)
    }

    fun refreshMonitoring(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        synchronized(lock) {
            if (monitoringOwners.isNotEmpty()) {
                registerAudioModeListenerLocked(ctx)
                registerTelephonyListenerLocked(ctx)
            }
        }
        refreshState(ctx)
    }

    fun stopMonitoring(owner: String) {
        val ctx = appContext
        synchronized(lock) {
            monitoringOwners.remove(owner)
            if (monitoringOwners.isEmpty() && ctx != null) {
                unregisterListenersLocked(ctx)
            }
        }
    }

    fun isExternalCallActive(context: Context? = null): Boolean {
        testOverrideActive?.let { forced ->
            updateState(forced)
            return forced
        }
        val ctx = context?.applicationContext ?: appContext ?: return _isPhoneCallActive.value
        if (appContext == null) {
            appContext = ctx
        }
        return refreshState(ctx)
    }

    fun refreshState(context: Context? = null): Boolean {
        testOverrideActive?.let { forced ->
            updateState(forced)
            return forced
        }
        val ctx = context?.applicationContext ?: appContext ?: return _isPhoneCallActive.value
        val active = querySystemCallActive(ctx)
        updateState(active)
        return active
    }

    private fun querySystemCallActive(ctx: Context): Boolean {
        val audioMode = runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode ?: AudioManager.MODE_NORMAL
        }.getOrDefault(AudioManager.MODE_NORMAL)

        var telephonyState: Int? = null
        var telecomInCall: Boolean? = null

        if (hasPhoneStatePermission(ctx)) {
            telephonyState = runCatching {
                val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                @Suppress("DEPRECATION")
                tm?.callState
            }.getOrNull()

            telecomInCall = runCatching {
                val telecom = ctx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                @SuppressLint("MissingPermission")
                telecom?.isInCall
            }.getOrNull()
        }

        return evaluateActivePhoneCall(
            audioMode = audioMode,
            ownsCommunicationAudio = leusisOwnsCommunicationAudio(),
            telephonyCallState = telephonyState,
            telecomInCall = telecomInCall
        )
    }

    private fun updateState(active: Boolean) {
        val previous = _isPhoneCallActive.value
        if (previous != active) {
            _isPhoneCallActive.value = active
            if (active) {
                LeusisState.log("Active phone call detected — blocking all Leusis actions and calls")
                LeusisState.resolveConfirmation(false)
            } else {
                LeusisState.log("Phone call ended — Leusis actions resumed")
            }
        }
    }

    private fun registerAudioModeListenerLocked(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (audioModeListener != null) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            audioModeListener = Api31Helper.registerAudioModeListener(ctx, am) {
                refreshState(ctx)
            }
        }.onFailure { e ->
            LeusisState.log("Audio mode monitor warning: ${e.message}")
        }
    }

    private fun registerTelephonyListenerLocked(ctx: Context) {
        if (!hasPhoneStatePermission(ctx)) return
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (telephonyCallback != null) return
            runCatching {
                telephonyCallback = Api31Helper.registerTelephonyCallback(ctx, tm) {
                    refreshState(ctx)
                }
            }.onFailure { e ->
                LeusisState.log("Telephony monitor warning: ${e.message}")
            }
        } else {
            if (legacyPhoneStateListener != null) return
            mainHandler.post {
                synchronized(lock) {
                    if (legacyPhoneStateListener != null || monitoringOwners.isEmpty()) return@post
                    runCatching {
                        @Suppress("DEPRECATION")
                        val listener = object : PhoneStateListener() {
                            @Deprecated("Deprecated in Java")
                            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                                refreshState(ctx)
                            }
                        }
                        @Suppress("DEPRECATION")
                        tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                        legacyPhoneStateListener = listener
                    }.onFailure { e ->
                        LeusisState.log("Phone state monitor warning: ${e.message}")
                    }
                }
            }
        }
    }

    private fun unregisterListenersLocked(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioModeListener?.let { listener ->
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    runCatching { Api31Helper.unregisterAudioModeListener(am, listener) }
                }
            }
            audioModeListener = null

            telephonyCallback?.let { cb ->
                val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                if (tm != null) {
                    runCatching { Api31Helper.unregisterTelephonyCallback(tm, cb) }
                }
            }
            telephonyCallback = null
        } else {
            @Suppress("DEPRECATION")
            val listener = legacyPhoneStateListener
            legacyPhoneStateListener = null
            if (listener != null) {
                val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                if (tm != null) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        tm.listen(listener, PhoneStateListener.LISTEN_NONE)
                    }
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31Helper {
        fun registerAudioModeListener(
            ctx: Context,
            am: AudioManager,
            onModeChanged: () -> Unit
        ): AudioManager.OnModeChangedListener {
            val listener = AudioManager.OnModeChangedListener { _ -> onModeChanged() }
            am.addOnModeChangedListener(ctx.mainExecutor, listener)
            return listener
        }

        fun unregisterAudioModeListener(am: AudioManager, listener: Any) {
            (listener as? AudioManager.OnModeChangedListener)?.let {
                am.removeOnModeChangedListener(it)
            }
        }

        fun registerTelephonyCallback(
            ctx: Context,
            tm: TelephonyManager,
            onCallStateChanged: () -> Unit
        ): TelephonyCallback {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    onCallStateChanged()
                }
            }
            tm.registerTelephonyCallback(ctx.mainExecutor, callback)
            return callback
        }

        fun unregisterTelephonyCallback(tm: TelephonyManager, callback: Any) {
            (callback as? TelephonyCallback)?.let {
                tm.unregisterTelephonyCallback(it)
            }
        }
    }

    internal fun setOverrideForTest(active: Boolean?) {
        testOverrideActive = active
        if (active != null) {
            updateState(active)
        } else {
            _isPhoneCallActive.value = false
        }
    }

    internal fun resetForTest() {
        testOverrideActive = null
        appContext = null
        monitoringOwners.clear()
        audioModeListener = null
        telephonyCallback = null
        legacyPhoneStateListener = null
        _isPhoneCallActive.value = false
    }
}
