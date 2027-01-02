package dev.leusis.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class TailscaleStatus {
    UNKNOWN, ONLINE, OFFLINE
}

data class TailscaleConnectionState(
    val status: TailscaleStatus = TailscaleStatus.UNKNOWN,
    val ip: String? = null,
    val lastSeenMs: Long = 0L,
    val offlineSinceMs: Long = 0L
)

sealed class TailscaleAlertEvent {
    data class WentOffline(val lastIp: String?, val lastSeenMs: Long) : TailscaleAlertEvent()
    data class BackOnline(val ip: String, val offlineDurationMs: Long) : TailscaleAlertEvent()
}

object TailscaleMonitor {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile internal var offlineGraceMs: Long = 10_000L
    private var offlineCheckJob: Job? = null
    @Volatile private var latestIp: String? = null

    private val _state = MutableStateFlow(TailscaleConnectionState())
    val state = _state.asStateFlow()

    private val _events = MutableSharedFlow<TailscaleAlertEvent>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()

    fun onSample(tailscaleIp: String?, alertIfInitiallyOffline: Boolean = false) {
        val cleanedIp = tailscaleIp?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis()
        var backOnlineEvent: TailscaleAlertEvent.BackOnline? = null
        var logMsg: String? = null

        synchronized(lock) {
            latestIp = cleanedIp
            val prev = _state.value

            if (cleanedIp != null) {
                offlineCheckJob?.cancel()
                offlineCheckJob = null
                if (prev.status == TailscaleStatus.OFFLINE) {
                    val offlineDuration = if (prev.offlineSinceMs > 0L) {
                        (now - prev.offlineSinceMs).coerceAtLeast(0L)
                    } else 0L
                    backOnlineEvent = TailscaleAlertEvent.BackOnline(cleanedIp, offlineDuration)
                    logMsg = "Tailscale back online ($cleanedIp)"
                } else if (prev.status == TailscaleStatus.UNKNOWN) {
                    logMsg = "Tailscale online ($cleanedIp)"
                }
                _state.value = TailscaleConnectionState(
                    status = TailscaleStatus.ONLINE,
                    ip = cleanedIp,
                    lastSeenMs = now,
                    offlineSinceMs = 0L
                )
            } else {
                val shouldSchedule = when (prev.status) {
                    TailscaleStatus.ONLINE -> true
                    TailscaleStatus.UNKNOWN -> alertIfInitiallyOffline
                    TailscaleStatus.OFFLINE -> false
                }
                if (shouldSchedule && offlineCheckJob?.isActive != true) {
                    val lastKnownIp = prev.ip
                    val lastSeen = prev.lastSeenMs
                    var jobRef: Job? = null
                    jobRef = scope.launch {
                        val grace = offlineGraceMs.coerceAtLeast(50L)
                        delay(grace)
                        var wentOfflineEvent: TailscaleAlertEvent.WentOffline? = null
                        synchronized(lock) {
                            if (offlineCheckJob !== jobRef || latestIp != null || _state.value.status == TailscaleStatus.OFFLINE) {
                                return@launch
                            }
                            val offlineAt = System.currentTimeMillis()
                            _state.value = TailscaleConnectionState(
                                status = TailscaleStatus.OFFLINE,
                                ip = null,
                                lastSeenMs = lastSeen,
                                offlineSinceMs = offlineAt
                            )
                            wentOfflineEvent = TailscaleAlertEvent.WentOffline(lastKnownIp, lastSeen)
                            offlineCheckJob = null
                        }
                        wentOfflineEvent?.let {
                            _events.tryEmit(it)
                            LeusisState.log("Tailscale offline")
                        }
                    }
                    offlineCheckJob = jobRef
                }
            }
        }

        logMsg?.let { LeusisState.log(it) }
        backOnlineEvent?.let { _events.tryEmit(it) }
    }

    fun markOfflineNow(emitEvent: Boolean = true) {
        val now = System.currentTimeMillis()
        var wentOfflineEvent: TailscaleAlertEvent.WentOffline? = null
        synchronized(lock) {
            offlineCheckJob?.cancel()
            offlineCheckJob = null
            latestIp = null
            val prev = _state.value
            if (prev.status != TailscaleStatus.OFFLINE) {
                _state.value = TailscaleConnectionState(
                    status = TailscaleStatus.OFFLINE,
                    ip = null,
                    lastSeenMs = prev.lastSeenMs,
                    offlineSinceMs = now
                )
                if (emitEvent) {
                    wentOfflineEvent = TailscaleAlertEvent.WentOffline(prev.ip, prev.lastSeenMs)
                }
            }
        }
        wentOfflineEvent?.let {
            _events.tryEmit(it)
            LeusisState.log("Tailscale offline")
        }
    }

    fun cancelPendingChecks() {
        synchronized(lock) {
            offlineCheckJob?.cancel()
            offlineCheckJob = null
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            offlineCheckJob?.cancel()
            offlineCheckJob = null
            latestIp = null
            offlineGraceMs = 10_000L
            _state.value = TailscaleConnectionState()
        }
    }
}
