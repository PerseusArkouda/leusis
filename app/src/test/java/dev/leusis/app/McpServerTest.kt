package dev.leusis.app

import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.DeviceController
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallController
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.OrbState
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.ScreenshotCapture
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.mcp.McpServer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class McpServerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeController : DeviceController {
        var failScreenshot: Boolean = true
        var lastTapNormalized: Boolean = false
        override fun getPrunedUiTree(includeBounds: Boolean): String = "Package: com.example"
        override suspend fun takeScreenshotBase64(quality: Int, scale: Float, grid: Boolean): Result<ScreenshotCapture> =
            if (failScreenshot) {
                Result.failure(IllegalStateException("ERROR: FLAG_SECURE_PROTECTED"))
            } else {
                Result.success(
                    ScreenshotCapture(
                        base64Webp = "dGVzdA==",
                        screenWidth = 1220,
                        screenHeight = 2712,
                        imageWidth = 610,
                        imageHeight = 1356,
                        scale = scale,
                        gridOverlay = grid
                    )
                )
            }
        override suspend fun tap(nodeId: Int?, x: Float?, y: Float?, fallbackGesture: Boolean, normalized: Boolean): String {
            lastTapNormalized = normalized
            return "OK: tapped nodeId=$nodeId fallback=$fallbackGesture normalized=$normalized"
        }
        override fun typeText(text: String, nodeId: Int?): String = "OK: typed"
        override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long, normalized: Boolean): String =
            "OK: swiped normalized=$normalized"
        override fun pressKey(action: String): String = "OK: key $action"
        override fun launchApp(packageName: String): String = "OK: launched $packageName"
        override fun listApps(query: String?): String = "Settings -> com.android.settings"
        override fun speak(text: String): String = "OK: Speaking"
        override fun controlVolume(action: String, stream: String, percent: Int?, steps: Int): String =
            "OK: volume"
    }

    private lateinit var controller: FakeController
    private lateinit var server: McpServer
    private var fakePhoneCallActive: Boolean = false

    @Before
    fun setUp() {
        LeusisState.resetForTest()
        ActiveCallGuard.resetForTest()
        MemoryStore.resetForTest()
        SessionStore.resetForTest()
        VoiceTaskStore.resetForTest()
        ScheduledTaskStore.resetForTest()
        LiveCallBus.controller = null
        LiveCallBus.reset()
        LeusisState.setAuthTokenForTest("secret-token")
        fakePhoneCallActive = false
        controller = FakeController()
        server = McpServer(
            port = 0,
            controllerProvider = { controller },
            contactsSearchProvider = { q, _ -> "Gianna: +306900000000 ($q)" },
            phoneCallActiveProvider = { fakePhoneCallActive }
        )
    }

    @Test
    fun isAuthorized_rejectsBlankAndMismatch() {
        assertFalse(McpServer.isAuthorized("Bearer ", ""))
        assertFalse(McpServer.isAuthorized("Bearer secret-token", ""))
        assertFalse(McpServer.isAuthorized(null, "secret-token"))
        assertFalse(McpServer.isAuthorized("Bearer wrong", "secret-token"))
        assertTrue(McpServer.isAuthorized("Bearer secret-token", "secret-token"))
    }

    @Test
    fun initialize_and_toolsList_returnExpectedSchema() = runTest {
        val initResp = server.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
        assertNotNull(initResp)
        val initObj = json.parseToJsonElement(initResp!!).jsonObject
        assertEquals(
            BuildConfig.VERSION_NAME,
            initObj["result"]!!.jsonObject["serverInfo"]!!.jsonObject["version"]!!.jsonPrimitive.content
        )

        val listResp = server.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val tools = json.parseToJsonElement(listResp!!).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(24, tools.size)
    }

    @Test
    fun voiceTaskAndSessionTools_andRingUserValidation() = runTest {
        val task = VoiceTaskStore.enqueue("codex", "Codex", "question", "Check failing test")
        val tasksResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":50,"method":"tools/call","params":{"name":"get_voice_tasks","arguments":{"profile":"codex"}}}""")!!
        ).jsonObject
        val tasksText = tasksResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(tasksText.contains(task.id))
        assertTrue(tasksText.contains("Check failing test"))

        val doneResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":51,"method":"tools/call","params":{"name":"complete_voice_task","arguments":{"id":"${task.id}","reply":"All tests pass"}}}""")!!
        ).jsonObject
        assertNull(doneResp["result"]!!.jsonObject["isError"])
        assertEquals("completed", VoiceTaskStore.listTasks().first().status)

        val s = SessionStore.startSession("codex", "Codex", "LIVE_CALL")
        SessionStore.appendEntry(s.id, "user", "What is the build status?")
        SessionStore.endSession(s.id, "completed")

        val listSess = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":52,"method":"tools/call","params":{"name":"list_sessions","arguments":{"query":"build"}}}""")!!
        ).jsonObject
        val listText = listSess["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(listText.contains(s.id))

        val getSess = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":53,"method":"tools/call","params":{"name":"get_session","arguments":{"id":"${s.id}"}}}""")!!
        ).jsonObject
        val sessText = getSess["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(sessText.contains("USER: What is the build status?"))

        val ringErr = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":54,"method":"tools/call","params":{"name":"ring_user","arguments":{"message":"Done"}}}""")!!
        ).jsonObject
        assertEquals(true, ringErr["result"]!!.jsonObject["isError"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun memoryTools_saveSearchRate_andValidate() = runTest {
        val badSave = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":40,"method":"tools/call","params":{"name":"save_memory","arguments":{"title":"Only title"}}}""")!!
        ).jsonObject
        assertEquals(true, badSave["result"]!!.jsonObject["isError"]?.jsonPrimitive?.booleanOrNull)

        val saveResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":41,"method":"tools/call","params":{"name":"save_memory","arguments":{"title":"Άνοιγμα Μπαταρίας","package_name":"com.android.settings","tags":["battery","μπαταρία"],"steps":["launch com.android.settings","tap Μπαταρία"],"quirks":"Opens com.miui.securitycenter"}}}""")!!
        ).jsonObject
        assertNull(saveResp["result"]!!.jsonObject["isError"])
        val savedId = MemoryStore.playbooks.value.first().id

        val searchResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":42,"method":"tools/call","params":{"name":"search_memory","arguments":{"query":"μπαταρια","package_name":"com.android.settings"}}}""")!!
        ).jsonObject
        val searchText = searchResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(searchText.contains("Άνοιγμα Μπαταρίας"))
        assertTrue(searchText.contains("com.miui.securitycenter"))

        val rateResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":43,"method":"tools/call","params":{"name":"rate_memory","arguments":{"id":"$savedId","outcome":"success"}}}""")!!
        ).jsonObject
        val rateText = rateResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(rateText.contains("ok=2"))
    }

    @Test
    fun initialize_negotiatesStreamableHttpVersion_andPingReturnsEmptyObject() = runTest {
        val init2025 = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":30,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""")!!
        ).jsonObject
        assertEquals(
            "2025-03-26",
            init2025["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content
        )

        val pingResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":31,"method":"ping"}""")!!
        ).jsonObject
        assertTrue(pingResp["result"]!!.jsonObject.isEmpty())
    }

    @Test
    fun notifications_returnNull() = runTest {
        val resp = server.handleJsonRpc("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        assertNull(resp)
    }

    @Test
    fun malformedJson_andInvalidParams_returnJsonRpcErrors() = runTest {
        val parseErr = json.parseToJsonElement(server.handleJsonRpc("{bad")!!).jsonObject
        assertEquals(-32700, parseErr["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val badParams = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":[]}""")!!
        ).jsonObject
        assertEquals(-32602, badParams["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val badArgs = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"tap","arguments":"nope"}}""")!!
        ).jsonObject
        assertEquals(-32602, badArgs["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val nullParams = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":5,"method":"tools/list","params":null}""")!!
        ).jsonObject
        assertNotNull(nullParams["result"])

        val nullArgs = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"list_apps","arguments":null}}""")!!
        ).jsonObject
        assertNull(nullArgs["result"]!!.jsonObject["isError"])
    }

    @Test
    fun toolCall_setsIsErrorFlagCorrectly() = runTest {
        val failResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"take_screenshot","arguments":{}}}""")!!
        ).jsonObject
        assertEquals(true, failResp["result"]!!.jsonObject["isError"]?.jsonPrimitive?.booleanOrNull)

        val unknownResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"does_not_exist","arguments":{}}}""")!!
        ).jsonObject
        assertEquals(true, unknownResp["result"]!!.jsonObject["isError"]?.jsonPrimitive?.booleanOrNull)

        val okResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"tap","arguments":{"node_id":5,"fallback_gesture":true}}}""")!!
        ).jsonObject
        assertNull(okResp["result"]!!.jsonObject["isError"])
        val text = okResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("fallback=true"))
    }

    @Test
    fun pause_blocksAllToolsIncludingContactsSpeakListAppsAndConfirmation() = runTest {
        assertTrue(LeusisState.togglePause())

        for (tool in listOf("search_contacts", "list_apps", "speak", "request_confirmation")) {
            val resp = json.parseToJsonElement(
                server.handleJsonRpc("""{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"$tool","arguments":{}}}""")!!
            ).jsonObject
            val result = resp["result"]!!.jsonObject
            assertEquals("Expected isError=true for $tool", true, result["isError"]?.jsonPrimitive?.booleanOrNull)
            val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertEquals("ERROR: PAUSED_BY_USER", text)
        }
    }

    @Test
    fun silentPollTools_doNotChangeOrbState() = runTest {
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)

        val getResp = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":60,"method":"tools/call","params":{"name":"get_voice_tasks","arguments":{"profile":"codex"}}}"""
        )
        assertNotNull(getResp)
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)

        val waitResp = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":61,"method":"tools/call","params":{"name":"wait_for_voice_task","arguments":{"timeout_sec":1,"profile":"codex"}}}"""
        )
        assertNotNull(waitResp)
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)
    }

    @Test
    fun scheduledTaskTools_scheduleListAndCancel() = runTest {
        val schedResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":70,"method":"tools/call","params":{"name":"schedule_task","arguments":{"delay_sec":120,"action":"ring","message":"Check deploy"}}}""")!!
        ).jsonObject
        assertNull(schedResp["result"]!!.jsonObject["isError"])
        val schedId = ScheduledTaskStore.list().first().id

        val listResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":71,"method":"tools/call","params":{"name":"list_scheduled_tasks","arguments":{}}}""")!!
        ).jsonObject
        val listText = listResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(listText.contains(schedId))
        assertTrue(listText.contains("Check deploy"))

        val cancelResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":72,"method":"tools/call","params":{"name":"cancel_scheduled_task","arguments":{"id":"$schedId"}}}""")!!
        ).jsonObject
        assertNull(cancelResp["result"]!!.jsonObject["isError"])
        assertTrue(ScheduledTaskStore.list().isEmpty())
    }

    @Test
    fun takeScreenshot_returnsImageAndMetadata_andNormalizedTapForwardsFlag() = runTest {
        controller.failScreenshot = false
        val shotResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":80,"method":"tools/call","params":{"name":"take_screenshot","arguments":{"scale":0.5,"grid":true}}}""")!!
        ).jsonObject
        val content = shotResp["result"]!!.jsonObject["content"]!!.jsonArray
        assertEquals(2, content.size)
        assertEquals("image", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        val metaText = content[1].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(metaText.contains("screen=1220x2712"))
        assertTrue(metaText.contains("grid=true"))
        assertTrue(metaText.contains("normalized=true"))

        val tapResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":81,"method":"tools/call","params":{"name":"tap","arguments":{"x":500,"y":500,"normalized":true}}}""")!!
        ).jsonObject
        assertNull(tapResp["result"]!!.jsonObject["isError"])
        assertTrue(controller.lastTapNormalized)
    }

    @Test
    fun activePhoneCall_blocksAllActionsAndCallsWithoutChangingOrbState() = runTest {
        var ringInvoked = false
        LiveCallBus.controller = object : LiveCallController {
            override fun startOutgoingCall(initialPrompt: String?): Result<Unit> = Result.success(Unit)
            override fun triggerIncomingRing(callerName: String, message: String): Result<String> {
                ringInvoked = true
                return Result.success("RINGING")
            }
            override fun acceptIncomingRing() = Unit
            override fun declineIncomingRing() = Unit
            override fun hangUp() = Unit
            override fun toggleMute() = Unit
            override fun toggleSpeaker() = Unit
            override fun sendTextTurn(text: String) = Unit
        }

        val pendingTask = VoiceTaskStore.enqueue("codex", "Codex", "task", "Run checks")
        fakePhoneCallActive = true
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)

        val blockedTools = listOf(
            "get_ui_tree" to "{}",
            "take_screenshot" to "{}",
            "tap" to """{"node_id":1}""",
            "type_text" to """{"text":"hi"}""",
            "swipe" to "{}",
            "press_key" to """{"action":"home"}""",
            "launch_app" to """{"package_name":"com.android.settings"}""",
            "list_apps" to "{}",
            "speak" to """{"text":"hello"}""",
            "set_volume" to """{"action":"up"}""",
            "ring_user" to """{"message":"Callback"}""",
            "request_confirmation" to """{"title":"Confirm"}""",
            "search_contacts" to """{"query":"test"}""",
            "schedule_task" to """{"delay_sec":60,"message":"ping"}"""
        )

        for ((tool, arguments) in blockedTools) {
            val resp = json.parseToJsonElement(
                server.handleJsonRpc("""{"jsonrpc":"2.0","id":90,"method":"tools/call","params":{"name":"$tool","arguments":$arguments}}""")!!
            ).jsonObject
            val result = resp["result"]!!.jsonObject
            assertEquals("Expected isError=true for $tool", true, result["isError"]?.jsonPrimitive?.booleanOrNull)
            val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertTrue("Expected ACTIVE_PHONE_CALL for $tool, got: $text", text.startsWith("ERROR: ACTIVE_PHONE_CALL"))
        }
        assertFalse(ringInvoked)
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)

        // Watcher polling remains allowed so the watcher does not disconnect or busy-loop
        val pollResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":91,"method":"tools/call","params":{"name":"get_voice_tasks","arguments":{"profile":"codex"}}}""")!!
        ).jsonObject
        assertNull(pollResp["result"]!!.jsonObject["isError"])
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)

        // Completing an in-flight task records the reply without ringing the phone during the call
        val completeResp = json.parseToJsonElement(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":92,"method":"tools/call","params":{"name":"complete_voice_task","arguments":{"id":"${pendingTask.id}","reply":"Finished","ring_back":true}}}""")!!
        ).jsonObject
        assertNull(completeResp["result"]!!.jsonObject["isError"])
        val completeText = completeResp["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(completeText.contains("ring_blocked=ACTIVE_PHONE_CALL"))
        assertFalse(ringInvoked)
        assertEquals("completed", VoiceTaskStore.listTasks().first().status)
        assertEquals(OrbState.IDLE, LeusisState.orbState.value)
    }
}
