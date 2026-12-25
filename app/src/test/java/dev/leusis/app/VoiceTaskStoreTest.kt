package dev.leusis.app

import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.VoiceTaskStore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoiceTaskStoreTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
        VoiceTaskStore.resetForTest()
    }

    @Test
    fun enqueueListCompleteAndClear_workCorrectly() {
        val t1 = VoiceTaskStore.enqueue("codex", "Codex", "question", "Check auth bug")
        val t2 = VoiceTaskStore.enqueue("claude_code", "Claude Code", "task", "Run tests")

        assertEquals(2, VoiceTaskStore.listTasks().size)
        assertEquals(1, VoiceTaskStore.listTasks(profileFilter = "codex").size)

        val done = VoiceTaskStore.completeTask(t1.id, "Auth bug fixed in Login.kt")
        assertNotNull(done)
        assertEquals("completed", done!!.status)
        assertEquals("Auth bug fixed in Login.kt", done.reply)

        assertEquals(1, VoiceTaskStore.listTasks(statusFilter = "pending").size)
        assertEquals(1, VoiceTaskStore.clearCompleted())
        assertEquals(listOf(t2.id), VoiceTaskStore.listTasks().map { it.id })
    }

    @Test
    fun waitForNextTask_claimsPendingImmediately() = runTest {
        val t = VoiceTaskStore.enqueue("codex", "Codex", "task", "Inspect README")
        val claimed = VoiceTaskStore.waitForNextTask(profileFilter = "codex", timeoutMs = 500L)
        assertNotNull(claimed)
        assertEquals(t.id, claimed!!.id)
        assertEquals("in_progress", claimed.status)
        assertNull(VoiceTaskStore.waitForNextTask(profileFilter = "codex", timeoutMs = 50L))
    }

    @Test
    fun awaitCompletion_returnsWhenCompleted() = runTest {
        val t = VoiceTaskStore.enqueue("antigravity", "Antigravity", "question", "Build status?")
        val waiter = async { VoiceTaskStore.awaitCompletion(t.id, timeoutMs = 2_000L) }
        delay(30L)
        assertTrue(VoiceTaskStore.isAwaitingLiveCompletion(t.id))
        VoiceTaskStore.completeTask(t.id, "Build is green!")
        val result = waiter.await()
        assertNotNull(result)
        assertEquals("Build is green!", result!!.reply)
    }

    @Test
    fun isAwaitingLiveCompletion_clearsImmediatelyAfterTimeout() = runTest {
        val t = VoiceTaskStore.enqueue("codex", "Codex", "task", "Slow task")
        assertTrue(!VoiceTaskStore.isAwaitingLiveCompletion(t.id))
        val timedOut = VoiceTaskStore.awaitCompletion(t.id, timeoutMs = 40L)
        assertNull(timedOut)
        assertTrue(!VoiceTaskStore.isAwaitingLiveCompletion(t.id))
    }

    @Test
    fun activePollers_tracksLiveWaitForNextTask() = runTest {
        assertTrue(!VoiceTaskStore.hasActivePoller("antigravity", "Antigravity"))
        val waiter = async { VoiceTaskStore.waitForNextTask(profileFilter = "antigravity", timeoutMs = 1_000L) }
        delay(30L)
        assertTrue(VoiceTaskStore.hasActivePoller("antigravity", "Antigravity"))
        assertTrue(!VoiceTaskStore.hasActivePoller("codex", "Codex"))

        val t = VoiceTaskStore.enqueue("antigravity", "Antigravity", "question", "Live question?")
        val claimed = waiter.await()
        assertNotNull(claimed)
        assertEquals(t.id, claimed!!.id)
        assertTrue(!VoiceTaskStore.hasActivePoller("antigravity", "Antigravity"))
    }
}
