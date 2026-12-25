package dev.leusis.app

import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.VoiceScheduleMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScheduledTaskStoreTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
        ScheduledTaskStore.resetForTest()
    }

    @Test
    fun voiceScheduleMatcher_parsesGreekAndEnglishCallbacks() {
        val g1 = VoiceScheduleMatcher.parse("πάρε με τηλέφωνο σε 1 λεπτό")
        assertNotNull(g1)
        assertEquals(60L, g1!!.delaySec)
        assertEquals("ring", g1.action)
        assertTrue(g1.isGreek)

        val g2 = VoiceScheduleMatcher.parse("κάλεσέ με σε 30 δευτερόλεπτα")
        assertNotNull(g2)
        assertEquals(30L, g2!!.delaySec)

        val g3 = VoiceScheduleMatcher.parse("θύμισέ μου σε πέντε λεπτά να στείλω email")
        assertNotNull(g3)
        assertEquals(300L, g3!!.delaySec)
        assertEquals("στείλω email", g3.message)

        val e1 = VoiceScheduleMatcher.parse("call me in 2 minutes")
        assertNotNull(e1)
        assertEquals(120L, e1!!.delaySec)
        assertFalse(e1.isGreek)

        val e2 = VoiceScheduleMatcher.parse("ring me in 45 seconds")
        assertNotNull(e2)
        assertEquals(45L, e2!!.delaySec)

        val e3 = VoiceScheduleMatcher.parse("remind me in 1 minute to check build")
        assertNotNull(e3)
        assertEquals(60L, e3!!.delaySec)
        assertEquals("check build", e3.message)

        assertNull(VoiceScheduleMatcher.parse("πάρε με τηλέφωνο"))
        assertNull(VoiceScheduleMatcher.parse("call me now"))
        assertNull(VoiceScheduleMatcher.parse("τι ώρα είναι"))
    }

    @Test
    fun store_scheduleListAndCancel() {
        val t = ScheduledTaskStore.schedule(
            delaySec = 300L,
            action = "ring",
            message = "Test callback",
            profileId = "antigravity",
            profileName = "Antigravity"
        )
        assertEquals(1, ScheduledTaskStore.list().size)
        assertEquals(t.id, ScheduledTaskStore.list().first().id)

        assertTrue(ScheduledTaskStore.cancel(t.id))
        assertTrue(ScheduledTaskStore.list(includeHistory = false).isEmpty())
        assertEquals("cancelled", ScheduledTaskStore.list(includeHistory = true).first().status)
    }
}
