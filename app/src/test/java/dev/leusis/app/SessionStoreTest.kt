package dev.leusis.app

import dev.leusis.app.core.SessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionStoreTest {

    @Before
    fun setUp() {
        SessionStore.resetForTest()
    }

    @Test
    fun sessionLifecycle_searchAndExport() {
        val s = SessionStore.startSession("custom_agent", "CustomAgent", "live_call")
        assertEquals("LIVE_CALL", s.type)
        assertEquals("active", s.status)

        SessionStore.appendEntry(s.id, "user", "Έλεγξε την μπαταρία του κινητού")
        SessionStore.appendEntry(s.id, "assistant", "Η μπαταρία είναι στο 82%")
        SessionStore.attachTask(s.id, "abc12345")
        SessionStore.endSession(s.id, status = "completed")

        val fetched = SessionStore.getSession(s.id)
        assertNotNull(fetched)
        assertEquals("completed", fetched!!.status)
        assertEquals(2, fetched.entries.size)
        assertEquals(listOf("abc12345"), fetched.taskIds)
        assertTrue(fetched.summary.contains("Έλεγξε την μπαταρία"))

        // Accent-insensitive search
        assertEquals(1, SessionStore.listSessions(query = "μπαταρια").size)
        assertEquals(0, SessionStore.listSessions(query = "nonexistent").size)

        val exported = SessionStore.exportJson()
        assertTrue(exported.contains(s.id))
        assertTrue(exported.contains("abc12345"))

        assertTrue(SessionStore.deleteSession(s.id))
        assertEquals(0, SessionStore.listSessions().size)
    }
}
