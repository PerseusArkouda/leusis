package dev.leusis.app

import android.media.AudioManager
import android.telephony.TelephonyManager
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallPhase
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActiveCallGuardTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
        LiveCallBus.reset()
        ActiveCallGuard.resetForTest()
    }

    @After
    fun tearDown() {
        ActiveCallGuard.resetForTest()
        LiveCallBus.reset()
    }

    @Test
    fun evaluateActivePhoneCall_detectsCellularRingingAndOffhookRegardlessOfOwnership() {
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_IN_CALL,
                ownsCommunicationAudio = false
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_IN_CALL,
                ownsCommunicationAudio = true
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_RINGTONE,
                ownsCommunicationAudio = true
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_CALL_SCREENING,
                ownsCommunicationAudio = true
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_CALL_REDIRECT,
                ownsCommunicationAudio = true
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_NORMAL,
                ownsCommunicationAudio = true,
                telephonyCallState = TelephonyManager.CALL_STATE_RINGING
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_NORMAL,
                ownsCommunicationAudio = true,
                telephonyCallState = TelephonyManager.CALL_STATE_OFFHOOK
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_NORMAL,
                ownsCommunicationAudio = true,
                telecomInCall = true
            )
        )
    }

    @Test
    fun evaluateActivePhoneCall_distinguishesExternalVoipFromLeusisLiveCall() {
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                ownsCommunicationAudio = false
            )
        )
        assertTrue(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_COMMUNICATION_REDIRECT,
                ownsCommunicationAudio = false
            )
        )
        assertFalse(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_IN_COMMUNICATION,
                ownsCommunicationAudio = true
            )
        )
        assertFalse(
            ActiveCallGuard.evaluateActivePhoneCall(
                audioMode = AudioManager.MODE_NORMAL,
                ownsCommunicationAudio = false,
                telephonyCallState = TelephonyManager.CALL_STATE_IDLE,
                telecomInCall = false
            )
        )
    }

    @Test
    fun leusisOwnsCommunicationAudio_onlyDuringConnectingActiveEnding() {
        LiveCallBus.update { it.copy(phase = LiveCallPhase.IDLE) }
        assertFalse(ActiveCallGuard.leusisOwnsCommunicationAudio())

        LiveCallBus.update { it.copy(phase = LiveCallPhase.RINGING_INBOUND) }
        assertFalse(ActiveCallGuard.leusisOwnsCommunicationAudio())

        LiveCallBus.update { it.copy(phase = LiveCallPhase.ERROR) }
        assertFalse(ActiveCallGuard.leusisOwnsCommunicationAudio())

        LiveCallBus.update { it.copy(phase = LiveCallPhase.CONNECTING) }
        assertTrue(ActiveCallGuard.leusisOwnsCommunicationAudio())

        LiveCallBus.update { it.copy(phase = LiveCallPhase.ACTIVE) }
        assertTrue(ActiveCallGuard.leusisOwnsCommunicationAudio())

        LiveCallBus.update { it.copy(phase = LiveCallPhase.ENDING) }
        assertTrue(ActiveCallGuard.leusisOwnsCommunicationAudio())
    }

    @Test
    fun activePhoneCall_blocksNewConfirmationsAndDismissesPendingOnes() = runTest {
        ActiveCallGuard.setOverrideForTest(true)
        assertFalse(LeusisState.requestUserConfirmation("Send SMS", "Hello"))

        ActiveCallGuard.setOverrideForTest(false)
        val pending = async {
            LeusisState.requestUserConfirmation("Confirm", "Details", timeoutMs = 5_000L)
        }
        testScheduler.runCurrent()
        assertTrue(LeusisState.pendingConfirmation.value != null)

        ActiveCallGuard.setOverrideForTest(true)
        assertFalse(pending.await())
    }
}
