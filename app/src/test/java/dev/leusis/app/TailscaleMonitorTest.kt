package dev.leusis.app

import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.TailscaleAlertEvent
import dev.leusis.app.core.TailscaleMonitor
import dev.leusis.app.core.TailscaleStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class TailscaleMonitorTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
        TailscaleMonitor.resetForTest()
    }

    @Test
    fun tailscaleMonitor_detectsOfflineAndBackOnlineEvents() = runBlocking {
        TailscaleMonitor.offlineGraceMs = 70L
        assertEquals(TailscaleStatus.UNKNOWN, TailscaleMonitor.state.value.status)

        TailscaleMonitor.onSample("100.64.0.10")
        assertEquals(TailscaleStatus.ONLINE, TailscaleMonitor.state.value.status)
        assertEquals("100.64.0.10", TailscaleMonitor.state.value.ip)

        val offlineEvent = async(Dispatchers.Default) {
            withTimeout(1_500L) {
                TailscaleMonitor.events.first { it is TailscaleAlertEvent.WentOffline } as TailscaleAlertEvent.WentOffline
            }
        }
        delay(20L)

        TailscaleMonitor.onSample(null)
        val wentOffline = offlineEvent.await()
        assertEquals("100.64.0.10", wentOffline.lastIp)
        assertEquals(TailscaleStatus.OFFLINE, TailscaleMonitor.state.value.status)
        assertNull(TailscaleMonitor.state.value.ip)

        val backOnlineEvent = async(Dispatchers.Default) {
            withTimeout(1_500L) {
                TailscaleMonitor.events.first { it is TailscaleAlertEvent.BackOnline } as TailscaleAlertEvent.BackOnline
            }
        }
        delay(20L)

        TailscaleMonitor.onSample("100.64.0.10")
        val backOnline = backOnlineEvent.await()
        assertEquals("100.64.0.10", backOnline.ip)
        assertEquals(TailscaleStatus.ONLINE, TailscaleMonitor.state.value.status)
    }

    @Test
    fun tailscaleMonitor_ignoresBriefDisconnectWithinGracePeriod() = runBlocking {
        TailscaleMonitor.offlineGraceMs = 150L
        TailscaleMonitor.onSample("100.64.0.22")
        TailscaleMonitor.onSample(null)

        withContext(Dispatchers.Default) { delay(50L) }
        TailscaleMonitor.onSample("100.64.0.22")

        withContext(Dispatchers.Default) { delay(180L) }
        assertEquals(TailscaleStatus.ONLINE, TailscaleMonitor.state.value.status)
    }

    @Test
    fun tailscaleMonitor_alertsWhenInitiallyOfflineOnlyIfRequested() = runBlocking {
        TailscaleMonitor.offlineGraceMs = 60L

        TailscaleMonitor.onSample(null, alertIfInitiallyOffline = false)
        withContext(Dispatchers.Default) { delay(120L) }
        assertEquals(TailscaleStatus.UNKNOWN, TailscaleMonitor.state.value.status)

        val offlineEvent = async(Dispatchers.Default) {
            withTimeout(1_500L) {
                TailscaleMonitor.events.first { it is TailscaleAlertEvent.WentOffline } as TailscaleAlertEvent.WentOffline
            }
        }
        delay(20L)

        TailscaleMonitor.onSample(null, alertIfInitiallyOffline = true)
        val wentOffline = offlineEvent.await()
        assertNull(wentOffline.lastIp)
        assertEquals(TailscaleStatus.OFFLINE, TailscaleMonitor.state.value.status)
    }
}
