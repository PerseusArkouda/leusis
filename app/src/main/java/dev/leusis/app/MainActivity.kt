package dev.leusis.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallPhase
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.service.LeusisForegroundService
import dev.leusis.app.ui.LeusisDashboard
import dev.leusis.app.ui.LeusisTheme
import dev.leusis.app.voice.GeminiLiveCallManager

class MainActivity : ComponentActivity() {
    private val returnToBackCallback: () -> Unit = {
        runOnUiThread { moveTaskToBack(true) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        LeusisState.init(this)
        MemoryStore.init(this)
        SessionStore.init(this)
        VoiceTaskStore.init(this)
        ScheduledTaskStore.init(this)
        ActiveCallGuard.init(this)
        GeminiLiveCallManager.ensureInitialized(this)
        LiveCallBus.onReturnToPreviousApp = returnToBackCallback
        applyLockscreenWakeIfRinging()
        handleCallIntent(intent)
        if (LeusisState.serverWantedRunning.value && !LeusisState.serverRunning.value) {
            try {
                startForegroundService(Intent(this, LeusisForegroundService::class.java))
            } catch (e: Exception) {
                LeusisState.log("Auto-start skipped: ${e.message}")
            }
        }
        setContent {
            LeusisTheme {
                LeusisDashboard()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        LiveCallBus.isActivityForeground = true
        ActiveCallGuard.refreshMonitoring(this)
    }

    override fun onPause() {
        LiveCallBus.isActivityForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        if (LiveCallBus.onReturnToPreviousApp === returnToBackCallback) {
            LiveCallBus.onReturnToPreviousApp = null
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockscreenWakeIfRinging()
        handleCallIntent(intent)
    }

    private fun applyLockscreenWakeIfRinging() {
        if (LiveCallBus.state.value.phase == LiveCallPhase.RINGING_INBOUND) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    private fun handleCallIntent(intent: Intent?) {
        when (intent?.getStringExtra("leusis_call_action")) {
            "answer" -> LiveCallBus.controller?.acceptIncomingRing()
            "decline" -> LiveCallBus.controller?.declineIncomingRing()
        }
    }
}
