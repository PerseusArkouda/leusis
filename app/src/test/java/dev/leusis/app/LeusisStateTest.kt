package dev.leusis.app

import dev.leusis.app.core.LeusisState
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LeusisStateTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
    }

    @Test
    fun voiceUrls_deriveOnlyWhenEndingWithWebhook() {
        LeusisState.setVoiceWebhookUrlForTest("http://100.64.0.1:9000/webhook")
        assertEquals(
            "http://100.64.0.1:9000/events?session_id=leusis_voice",
            LeusisState.getVoiceEventsUrl()
        )
        assertEquals(
            "http://100.64.0.1:9000/cancel",
            LeusisState.getVoiceCancelUrl()
        )

        LeusisState.setVoiceWebhookUrlForTest("http://100.64.0.1:9000/webhook/")
        assertEquals(
            "http://100.64.0.1:9000/events?session_id=abc",
            LeusisState.getVoiceEventsUrl("abc")
        )
        assertEquals(
            "http://100.64.0.1:9000/cancel",
            LeusisState.getVoiceCancelUrl()
        )

        LeusisState.setVoiceWebhookUrlForTest("http://example.com/custom-endpoint")
        assertNull(LeusisState.getVoiceEventsUrl())
        assertNull(LeusisState.getVoiceCancelUrl())
    }

    @Test
    fun statusPill_incrementsSequenceForRepeatedText() {
        LeusisState.showStatusPill("MCP: tap")
        val first = LeusisState.statusPill.value
        LeusisState.showStatusPill("MCP: tap")
        val second = LeusisState.statusPill.value

        assertEquals("MCP: tap", first.text)
        assertEquals("MCP: tap", second.text)
        assertNotEquals(first.seq, second.seq)
        assertTrue(second.seq > first.seq)
    }

    @Test
    fun requestUserConfirmation_serializesConcurrentCalls() = runTest {
        val first = async { LeusisState.requestUserConfirmation("First", "d1", timeoutMs = 5_000L) }
        delay(50)
        assertEquals("First", LeusisState.pendingConfirmation.value?.title)

        val second = async { LeusisState.requestUserConfirmation("Second", "d2", timeoutMs = 5_000L) }
        delay(50)
        assertEquals("First", LeusisState.pendingConfirmation.value?.title)

        LeusisState.resolveConfirmation(true)
        assertTrue(first.await())

        delay(50)
        assertEquals("Second", LeusisState.pendingConfirmation.value?.title)
        LeusisState.resolveConfirmation(false)
        assertFalse(second.await())
        assertNull(LeusisState.pendingConfirmation.value)
    }

    @Test
    fun togglePause_deniesPendingAndBlocksNewConfirmations() = runTest {
        val pending = async { LeusisState.requestUserConfirmation("Delete", "file", timeoutMs = 5_000L) }
        delay(50)
        assertTrue(LeusisState.togglePause())
        assertFalse(pending.await())
        assertFalse(LeusisState.requestUserConfirmation("Send", "msg", timeoutMs = 5_000L))
    }

    @Test
    fun validateCustomToken_enforcesLengthAndNoWhitespace() {
        assertTrue(LeusisState.validateCustomToken("short").isFailure)
        assertTrue(LeusisState.validateCustomToken("has spaces in token 12345").isFailure)
        val ok = LeusisState.validateCustomToken("  valid_custom_token_123456  ")
        assertTrue(ok.isSuccess)
        assertEquals("valid_custom_token_123456", ok.getOrNull())
        assertFalse(LeusisState.onboardingCompleted.value)
    }
}
