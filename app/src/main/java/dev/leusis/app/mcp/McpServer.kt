package dev.leusis.app.mcp

import android.content.Context
import dev.leusis.app.BuildConfig
import dev.leusis.app.R
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.ContactsHelper
import dev.leusis.app.core.DeviceController
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.OrbState
import dev.leusis.app.core.SafetyGuardrails
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.VoiceTaskStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class McpServer(
    private val port: Int,
    private val host: String = "0.0.0.0",
    private val appContext: Context? = null,
    private val controllerProvider: () -> DeviceController? = { LeusisState.deviceController },
    private val contactsSearchProvider: (String, Int) -> String = { query, limit ->
        val ctx = appContext
        if (ctx == null) "ERROR: Service context unavailable."
        else ContactsHelper.searchContacts(ctx, query, limit)
    },
    private val phoneCallActiveProvider: () -> Boolean = {
        ActiveCallGuard.isExternalCallActive(appContext)
    }
) {

    internal companion object {
        const val MAX_BODY_BYTES = 1_048_576
        const val AUTH_WINDOW_MS = 60_000L
        const val AUTH_LOCKOUT_MS = 30_000L
        const val MAX_AUTH_FAILURES = 10
        const val MAX_TRACKED_HOSTS = 256
        private val SILENT_POLL_TOOLS = setOf("wait_for_voice_task", "get_voice_tasks")
        private val CALL_SAFE_TOOLS = setOf("wait_for_voice_task", "get_voice_tasks", "complete_voice_task")

        internal fun isAuthorized(authHeader: String?, expectedToken: String): Boolean {
            if (expectedToken.isBlank() || authHeader.isNullOrBlank()) return false
            val expected = "Bearer $expectedToken"
            return MessageDigest.isEqual(
                authHeader.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
        }
    }

    private data class AuthFailureState(
        val windowStartMs: Long,
        val count: Int,
        val blockedUntilMs: Long = 0L
    )

    private data class ToolCallResult(
        val content: JsonArray,
        val isError: Boolean
    )

    private var engine: ApplicationEngine? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val mcpScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeCalls = AtomicInteger(0)
    private val authFailures = ConcurrentHashMap<String, AuthFailureState>()

    @Volatile
    private var idleResetJob: Job? = null
    private val idleCooldownMs = 12_000L

    fun start() {
        val version = BuildConfig.VERSION_NAME
        val newEngine = embeddedServer(CIO, port = port, host = host) {
            routing {
                get("/health") {
                    call.respondText(
                        """{"status":"ok","service":"leusis","version":"$version"}""",
                        ContentType.Application.Json
                    )
                }

                post("/mcp") {
                    val remoteHost = call.request.origin.remoteHost
                    val now = System.currentTimeMillis()
                    if (isRateLimited(remoteHost, now)) {
                        call.respondText(
                            """{"error":"Too Many Requests"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.TooManyRequests
                        )
                        return@post
                    }

                    val authHeader = call.request.headers[HttpHeaders.Authorization]
                    if (!isAuthorized(authHeader, LeusisState.authToken)) {
                        recordAuthFailure(remoteHost, now)
                        LeusisState.log("401 Unauthorized MCP request ($remoteHost)")
                        call.respondText(
                            """{"error":"Unauthorized"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized
                        )
                        return@post
                    }
                    authFailures.remove(remoteHost)

                    val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (contentLength != null && contentLength > MAX_BODY_BYTES) {
                        call.respondText(
                            """{"error":"Payload Too Large"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.PayloadTooLarge
                        )
                        return@post
                    }

                    val rawBody = readBodyLimited(call.receiveChannel(), MAX_BODY_BYTES)
                    if (rawBody == null) {
                        call.respondText(
                            """{"error":"Payload Too Large"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.PayloadTooLarge
                        )
                        return@post
                    }

                    val response = handleJsonRpc(rawBody)
                    if (response == null) {
                        call.respond(HttpStatusCode.Accepted)
                    } else {
                        call.respondText(response, ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }

                delete("/mcp") {
                    val remoteHost = call.request.origin.remoteHost
                    val now = System.currentTimeMillis()
                    if (isRateLimited(remoteHost, now)) {
                        call.respondText(
                            """{"error":"Too Many Requests"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.TooManyRequests
                        )
                        return@delete
                    }
                    val authHeader = call.request.headers[HttpHeaders.Authorization]
                    if (!isAuthorized(authHeader, LeusisState.authToken)) {
                        recordAuthFailure(remoteHost, now)
                        LeusisState.log("401 Unauthorized MCP DELETE ($remoteHost)")
                        call.respondText(
                            """{"error":"Unauthorized"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized
                        )
                        return@delete
                    }
                    authFailures.remove(remoteHost)
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        try {
            newEngine.start(wait = false)
            engine = newEngine
            LeusisState.setServerRunning(true)
            LeusisState.log("MCP Server v$version started on $host:$port")
        } catch (e: Exception) {
            try {
                newEngine.stop(100, 200)
            } catch (_: Exception) {
            }
            LeusisState.setServerRunning(false)
            LeusisState.log("MCP Server start failed: ${e.message}")
            throw e
        }
    }

    fun stop() {
        idleResetJob?.cancel()
        idleResetJob = null
        mcpScope.cancel()
        engine?.stop(500, 1000)
        engine = null
        LeusisState.setServerRunning(false)
        LeusisState.log("MCP Server stopped")
    }

    private fun isRateLimited(host: String, nowMs: Long): Boolean {
        val state = authFailures[host] ?: return false
        return nowMs < state.blockedUntilMs
    }

    private fun recordAuthFailure(host: String, nowMs: Long) {
        if (authFailures.size >= MAX_TRACKED_HOSTS && !authFailures.containsKey(host)) {
            authFailures.entries.removeIf { (_, s) ->
                nowMs - s.windowStartMs > AUTH_WINDOW_MS && nowMs >= s.blockedUntilMs
            }
            if (authFailures.size >= MAX_TRACKED_HOSTS) {
                return
            }
        }
        authFailures.compute(host) { _, prev ->
            if (prev == null || nowMs - prev.windowStartMs > AUTH_WINDOW_MS) {
                AuthFailureState(windowStartMs = nowMs, count = 1)
            } else {
                val nextCount = prev.count + 1
                val blockedUntil = if (nextCount >= MAX_AUTH_FAILURES) nowMs + AUTH_LOCKOUT_MS else prev.blockedUntilMs
                AuthFailureState(windowStartMs = prev.windowStartMs, count = nextCount, blockedUntilMs = blockedUntil)
            }
        }
    }

    private suspend fun readBodyLimited(channel: ByteReadChannel, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(buf, 0, buf.size)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal suspend fun handleJsonRpc(rawBody: String): String? {
        val parsed = try {
            json.parseToJsonElement(rawBody)
        } catch (e: Exception) {
            return buildError(null, -32700, "Parse error: ${e.message}")
        }
        val req = parsed as? JsonObject
            ?: return buildError(null, -32600, "Invalid Request: expected JSON object")

        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.contentOrNull
            ?: return buildError(id, -32600, "Invalid Request: missing method")

        if (method.startsWith("notifications/")) {
            return null
        }

        val paramsElement = req["params"]
        val params = when (paramsElement) {
            null, is JsonNull -> null
            is JsonObject -> paramsElement
            else -> return buildError(id, -32602, "Invalid params: expected JSON object")
        }

        return when (method) {
            "ping" -> buildResult(id, buildJsonObject {})

            "initialize" -> {
                val requestedVersion = params?.get("protocolVersion")?.jsonPrimitive?.contentOrNull
                val negotiatedVersion = if (requestedVersion == "2025-03-26") "2025-03-26" else "2024-11-05"
                buildResult(id, buildJsonObject {
                    put("protocolVersion", negotiatedVersion)
                    putJsonObject("capabilities") {
                        putJsonObject("tools") {}
                    }
                    putJsonObject("serverInfo") {
                        put("name", "leusis-android")
                        put("version", BuildConfig.VERSION_NAME)
                    }
                })
            }

            "tools/list" -> buildResult(id, buildJsonObject {
                put("tools", toolsSchema())
            })

            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.contentOrNull
                    ?: return buildError(id, -32602, "Invalid params: missing tool name")
                val argsElement = params["arguments"]
                val args = when (argsElement) {
                    null, is JsonNull -> buildJsonObject {}
                    is JsonObject -> argsElement
                    else -> return buildError(id, -32602, "Invalid params: arguments must be a JSON object")
                }

                val callActive = phoneCallActiveProvider()
                if (callActive && toolName !in CALL_SAFE_TOOLS) {
                    LeusisState.log("MCP blocked (active phone call): $toolName")
                    return buildResult(id, buildJsonObject {
                        put("content", textContent(SafetyGuardrails.activePhoneCallErrorMessage()))
                        put("isError", true)
                    })
                }

                val isSilentPoll = toolName in SILENT_POLL_TOOLS || (callActive && toolName == "complete_voice_task")
                if (!isSilentPoll) {
                    LeusisState.log("MCP tool: $toolName")
                    idleResetJob?.cancel()
                    idleResetJob = null
                    activeCalls.incrementAndGet()
                    LeusisState.setOrbState(OrbState.ACTING)
                    if (toolName != "take_screenshot") {
                        LeusisState.showStatusPill("MCP: $toolName")
                    }
                }
                try {
                    val toolResult = try {
                        executeTool(toolName, args)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ToolCallResult(textContent("ERROR: ${e.message ?: "Tool execution failed"}"), isError = true)
                    }
                    buildResult(id, buildJsonObject {
                        put("content", toolResult.content)
                        if (toolResult.isError) {
                            put("isError", true)
                        }
                    })
                } finally {
                    if (!isSilentPoll) {
                        val remaining = activeCalls.decrementAndGet()
                        if (remaining <= 0) {
                            activeCalls.set(0)
                            if (LeusisState.orbState.value == OrbState.ACTING) {
                                LeusisState.setOrbState(OrbState.THINKING)
                            }
                            val waitingText = appContext?.getString(R.string.pill_mcp_waiting, toolName)
                                ?: "MCP: $toolName ✓ (waiting…)"
                            LeusisState.showStatusPill(waitingText)
                            idleResetJob = mcpScope.launch {
                                delay(idleCooldownMs)
                                if (activeCalls.get() == 0 && LeusisState.orbState.value == OrbState.THINKING) {
                                    LeusisState.setOrbState(OrbState.IDLE)
                                    LeusisState.showStatusPill(null)
                                }
                            }
                        }
                    }
                }
            }

            else -> buildError(id, -32601, "Method not found: $method")
        }
    }

    private fun textResult(text: String): ToolCallResult =
        ToolCallResult(textContent(text), isError = text.startsWith("ERROR:"))

    private suspend fun executeTool(name: String, args: JsonObject): ToolCallResult {
        if (LeusisState.isPaused.value) {
            return textResult("ERROR: PAUSED_BY_USER")
        }
        val callActive = phoneCallActiveProvider()
        if (callActive && name !in CALL_SAFE_TOOLS) {
            return textResult(SafetyGuardrails.activePhoneCallErrorMessage())
        }

        if (name == "request_confirmation") {
            val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "Confirm Action"
            val details = args["details"]?.jsonPrimitive?.contentOrNull ?: ""
            val approved = LeusisState.requestUserConfirmation(title, details)
            return textResult(if (approved) "APPROVED" else "DENIED")
        }

        if (name == "search_contacts") {
            val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim() ?: ""
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
            return textResult(contactsSearchProvider(query, limit))
        }

        when (name) {
            "search_memory" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull ?: ""
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 5).coerceIn(1, 20)
                val matches = MemoryStore.search(query, pkg, limit)
                val formatted = MemoryStore.formatForMcp(matches) { p ->
                    MemoryStore.getInstalledVersion(appContext, p)
                }
                return textResult(formatted)
            }
            "save_memory" -> {
                val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isEmpty()) {
                    return textResult("ERROR: 'title' is required.")
                }
                val stepsArr = args["steps"] as? JsonArray
                    ?: return textResult("ERROR: 'steps' array of strings is required.")
                val steps = stepsArr.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (steps.isEmpty()) {
                    return textResult("ERROR: 'steps' must contain at least one non-empty step.")
                }
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull
                val tags = (args["tags"] as? JsonArray)
                    ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                val quirks = args["quirks"]?.jsonPrimitive?.contentOrNull ?: ""
                val id = args["id"]?.jsonPrimitive?.contentOrNull
                val saved = MemoryStore.save(appContext, title, steps, pkg, tags, quirks, id)
                return textResult("OK: Saved memory [${saved.id}] '${saved.title}' (pkg=${saved.appPackage}, ok=${saved.successCount})")
            }
            "rate_memory" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val outcome = args["outcome"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                if (id.isEmpty()) {
                    return textResult("ERROR: 'id' is required.")
                }
                val success = when (outcome) {
                    "success", "ok", "worked" -> true
                    "failure", "fail", "failed", "broken" -> false
                    else -> return textResult("ERROR: 'outcome' must be 'success' or 'failure'.")
                }
                val note = args["note"]?.jsonPrimitive?.contentOrNull
                val updated = MemoryStore.rate(appContext, id, success, note)
                    ?: return textResult("ERROR: Memory id '$id' not found.")
                return textResult("OK: Rated [${updated.id}] -> ok=${updated.successCount}, fail=${updated.failCount}")
            }
            "get_voice_tasks" -> {
                val status = args["status"]?.jsonPrimitive?.contentOrNull
                val profile = args["profile"]?.jsonPrimitive?.contentOrNull
                val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 20
                val list = VoiceTaskStore.listTasks(status, profile, limit)
                if (list.isEmpty()) return textResult("No voice tasks found.")
                val formatted = list.joinToString("\n") { t ->
                    val replyPart = if (t.reply.isNotBlank()) " | reply: ${t.reply}" else ""
                    val ctxPart = if (t.context.isNotBlank()) " | ctx: ${t.context}" else ""
                    "[${t.id}] [${t.status}] (${t.profileName}, ${t.kind}): ${t.message}$ctxPart$replyPart"
                }
                return textResult(formatted)
            }
            "wait_for_voice_task" -> {
                val timeoutSec = (args["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(5, 55)
                val profile = args["profile"]?.jsonPrimitive?.contentOrNull
                val task = VoiceTaskStore.waitForNextTask(profile, timeoutSec * 1000L)
                    ?: return textResult("NO_PENDING_TASKS (timeout after ${timeoutSec}s)")
                val ctxPart = if (task.context.isNotBlank()) "\nContext: ${task.context}" else ""
                val sessionPart = if (task.sessionId.isNotBlank()) "\nSession: ${task.sessionId}" else ""
                return textResult(
                    "TASK_RECEIVED id=${task.id} profile=${task.profileName} kind=${task.kind}\nMessage: ${task.message}$ctxPart$sessionPart\n(Call complete_voice_task with id='${task.id}' and your reply when finished.)"
                )
            }
            "complete_voice_task" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val reply = args["reply"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty() || reply.isEmpty()) {
                    return textResult("ERROR: 'id' and 'reply' are required.")
                }
                val failed = args["failed"]?.jsonPrimitive?.booleanOrNull ?: false
                val ringBack = args["ring_back"]?.jsonPrimitive?.booleanOrNull ?: false
                val wasAwaitingLive = VoiceTaskStore.isAwaitingLiveCompletion(id)
                val updated = VoiceTaskStore.completeTask(id, reply, failed)
                    ?: return textResult("ERROR: Voice task id '$id' not found.")
                if (ringBack && !wasAwaitingLive) {
                    if (phoneCallActiveProvider()) {
                        LeusisState.log("Ring-back blocked (active phone call) for task [${updated.id}]")
                        return textResult("OK: Task [${updated.id}] ${updated.status} | ring_blocked=ACTIVE_PHONE_CALL")
                    }
                    val ringRes = LiveCallBus.controller?.triggerIncomingRing(updated.profileName, reply)
                    val ringStatus = ringRes?.fold(
                        onSuccess = { " | ring=$it" },
                        onFailure = { " | ring_error=${it.message}" }
                    ) ?: " | ring_error=unavailable"
                    return textResult("OK: Task [${updated.id}] ${updated.status}$ringStatus")
                }
                return textResult("OK: Task [${updated.id}] ${updated.status}")
            }
            "ring_user" -> {
                val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (message.isEmpty()) {
                    return textResult("ERROR: 'message' is required.")
                }
                val caller = args["caller_name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: LeusisState.getActiveProfile()?.name
                    ?: "Agent"
                val ctrl = LiveCallBus.controller
                    ?: return textResult("ERROR: Live Call controller unavailable on device.")
                return ctrl.triggerIncomingRing(caller, message).fold(
                    onSuccess = { status -> textResult("OK: $status (caller=$caller)") },
                    onFailure = { err -> textResult("ERROR: ${err.message}") }
                )
            }
            "list_sessions" -> {
                val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 20
                val query = args["query"]?.jsonPrimitive?.contentOrNull
                val list = SessionStore.listSessions(limit, query)
                if (list.isEmpty()) return textResult("No recorded sessions found.")
                val formatted = list.joinToString("\n") { s ->
                    val durSec = if (s.endedAt > s.startedAt) ((s.endedAt - s.startedAt) / 1000L) else 0L
                    val summary = s.summary.ifBlank { "(empty)" }
                    "[${s.id}] [${s.type}/${s.status}] (${s.profileName}, ${durSec}s, ${s.entries.size} msgs): $summary"
                }
                return textResult(formatted)
            }
            "get_session" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty()) return textResult("ERROR: 'id' is required.")
                val s = SessionStore.getSession(id)
                    ?: return textResult("ERROR: Session id '$id' not found.")
                val header = "Session [${s.id}] | Profile: ${s.profileName} | Type: ${s.type} | Status: ${s.status}" +
                    (if (s.taskIds.isNotEmpty()) " | Tasks: ${s.taskIds.joinToString(", ")}" else "")
                val body = if (s.entries.isEmpty()) "(no messages)" else s.entries.joinToString("\n") { e ->
                    "${e.role.uppercase()}: ${e.text}"
                }
                return textResult("$header\n---\n$body")
            }
            "schedule_task" -> {
                val delaySec = args["delay_sec"]?.jsonPrimitive?.longOrNull
                    ?: return textResult("ERROR: 'delay_sec' integer is required.")
                val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (message.isEmpty()) return textResult("ERROR: 'message' is required.")
                val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "ring" }
                val profileName = args["profile"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val t = ScheduledTaskStore.schedule(
                    delaySec = delaySec,
                    action = action,
                    message = message,
                    profileName = profileName
                )
                return textResult("OK: Scheduled [${t.id}] action=${t.action} in ${delaySec.coerceIn(5L, 86_400L)}s for ${t.profileName}: ${t.message}")
            }
            "list_scheduled_tasks" -> {
                val includeHistory = args["include_history"]?.jsonPrimitive?.booleanOrNull ?: false
                val list = ScheduledTaskStore.list(includeHistory)
                if (list.isEmpty()) return textResult("No scheduled tasks.")
                val now = System.currentTimeMillis()
                val formatted = list.joinToString("\n") { t ->
                    val remSec = ((t.triggerAtMs - now) / 1000L).coerceAtLeast(0L)
                    val timing = if (t.status == "scheduled") "in ${remSec}s" else t.status
                    "[${t.id}] [${t.action.uppercase()}/$timing] (${t.profileName}): ${t.message}"
                }
                return textResult(formatted)
            }
            "cancel_scheduled_task" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty()) return textResult("ERROR: 'id' is required.")
                return if (ScheduledTaskStore.cancel(id)) {
                    textResult("OK: Cancelled scheduled task [$id]")
                } else {
                    textResult("ERROR: Scheduled task '$id' not found or already finished.")
                }
            }
        }

        val svc = controllerProvider()
            ?: return textResult("ERROR: AccessibilityService is not enabled on the device.")

        return when (name) {
            "get_ui_tree" -> {
                val includeBounds = args["include_bounds"]?.jsonPrimitive?.booleanOrNull ?: true
                textResult(svc.getPrunedUiTree(includeBounds))
            }
            "take_screenshot" -> {
                val quality = args["quality"]?.jsonPrimitive?.intOrNull ?: 55
                val scale = args["scale"]?.jsonPrimitive?.floatOrNull ?: 0.45f
                val grid = args["grid"]?.jsonPrimitive?.booleanOrNull ?: false
                val res = svc.takeScreenshotBase64(quality, scale, grid)
                res.fold(
                    onSuccess = { cap ->
                        val meta = "screen=${cap.screenWidth}x${cap.screenHeight} image=${cap.imageWidth}x${cap.imageHeight} scale=${cap.scale} grid=${cap.gridOverlay} | For tap/swipe: use normalized=true with 0..1000 coords (best with grid=true), or raw screen pixels 0..${cap.screenWidth} x 0..${cap.screenHeight}."
                        ToolCallResult(
                            content = buildJsonArray {
                                addJsonObject {
                                    put("type", "image")
                                    put("data", cap.base64Webp)
                                    put("mimeType", "image/webp")
                                }
                                addJsonObject {
                                    put("type", "text")
                                    put("text", meta)
                                }
                            },
                            isError = false
                        )
                    },
                    onFailure = { err ->
                        ToolCallResult(
                            content = textContent(err.message ?: "ERROR: Screenshot failed"),
                            isError = true
                        )
                    }
                )
            }
            "tap" -> {
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                val x = args["x"]?.jsonPrimitive?.floatOrNull
                val y = args["y"]?.jsonPrimitive?.floatOrNull
                val fallbackGesture = args["fallback_gesture"]?.jsonPrimitive?.booleanOrNull ?: false
                val normalized = args["normalized"]?.jsonPrimitive?.booleanOrNull ?: false
                textResult(svc.tap(nodeId, x, y, fallbackGesture, normalized))
            }
            "type_text" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                textResult(svc.typeText(text, nodeId))
            }
            "swipe" -> {
                val sx = args["start_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val sy = args["start_y"]?.jsonPrimitive?.floatOrNull ?: 1500f
                val ex = args["end_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val ey = args["end_y"]?.jsonPrimitive?.floatOrNull ?: 500f
                val dur = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
                val normalized = args["normalized"]?.jsonPrimitive?.booleanOrNull ?: false
                textResult(svc.swipe(sx, sy, ex, ey, dur, normalized))
            }
            "press_key" -> {
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "back"
                textResult(svc.pressKey(action))
            }
            "launch_app" -> {
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull ?: ""
                textResult(svc.launchApp(pkg))
            }
            "list_apps" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull
                textResult(svc.listApps(query))
            }
            "speak" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                textResult(svc.speak(text))
            }
            "set_volume" -> {
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                val action = args["action"]?.jsonPrimitive?.contentOrNull
                    ?: if (percent != null) "set" else "get"
                val stream = args["stream"]?.jsonPrimitive?.contentOrNull ?: "media"
                val steps = args["steps"]?.jsonPrimitive?.intOrNull ?: 1
                textResult(svc.controlVolume(action, stream, percent, steps))
            }
            else -> textResult("ERROR: Unknown tool '$name'")
        }
    }

    private fun textContent(text: String): JsonArray = buildJsonArray {
        addJsonObject {
            put("type", "text")
            put("text", text)
        }
    }

    private fun toolsSchema(): JsonArray = buildJsonArray {
        add(toolDef(
            "get_ui_tree",
            "FAST (~50ms, low tokens). ALWAYS call this FIRST to inspect the screen and get node_ids. Only use take_screenshot if get_ui_tree is insufficient.",
            buildJsonObject { putJsonObject("include_bounds") { put("type", "boolean") } }
        ))
        add(toolDef(
            "take_screenshot",
            "SLOW (~500ms+, high tokens). Vision fallback ONLY when get_ui_tree lacks visual info (images, games, canvas). Returns WebP image plus screen/image/scale metadata. Set grid=true to overlay a 0..1000 coordinate grid for accurate tap/swipe with normalized=true.",
            buildJsonObject {
                putJsonObject("quality") { put("type", "integer") }
                putJsonObject("scale") { put("type", "number") }
                putJsonObject("grid") { put("type", "boolean") }
            }
        ))
        add(toolDef("tap", "Tap a UI element by node_id (preferred) or screen coordinates (x, y). Set normalized=true to pass 0..1000 coordinates (matches take_screenshot grid=true). Set fallback_gesture=true to force coordinate gesture after unverified ACTION_CLICK.", buildJsonObject {
            putJsonObject("node_id") { put("type", "integer") }
            putJsonObject("x") { put("type", "number") }
            putJsonObject("y") { put("type", "number") }
            putJsonObject("fallback_gesture") { put("type", "boolean") }
            putJsonObject("normalized") { put("type", "boolean") }
        }))
        add(toolDef("type_text", "Type text into a node_id or currently focused input.", buildJsonObject {
            putJsonObject("text") { put("type", "string") }
            putJsonObject("node_id") { put("type", "integer") }
        }, listOf("text")))
        add(toolDef("swipe", "Swipe/scroll from (start_x, start_y) to (end_x, end_y). Set normalized=true for 0..1000 coordinates.", buildJsonObject {
            putJsonObject("start_x") { put("type", "number") }
            putJsonObject("start_y") { put("type", "number") }
            putJsonObject("end_x") { put("type", "number") }
            putJsonObject("end_y") { put("type", "number") }
            putJsonObject("duration_ms") { put("type", "integer") }
            putJsonObject("normalized") { put("type", "boolean") }
        }))
        add(toolDef("press_key", "Press system key: back, home, recents, notifications, enter, search, volume_up, volume_down, volume_mute.", buildJsonObject {
            putJsonObject("action") { put("type", "string") }
        }, listOf("action")))
        add(toolDef("launch_app", "Launch an installed app directly by package_name (faster than tapping icons).", buildJsonObject {
            putJsonObject("package_name") { put("type", "string") }
        }, listOf("package_name")))
        add(toolDef("list_apps", "List installed launchable apps, optionally filtered by query.", buildJsonObject {
            putJsonObject("query") { put("type", "string") }
        }))
        add(toolDef("request_confirmation", "Show Approve/Deny overlay card to user before sensitive action.", buildJsonObject {
            putJsonObject("title") { put("type", "string") }
            putJsonObject("details") { put("type", "string") }
        }, listOf("title")))
        add(toolDef("speak", "Speak short feedback aloud on the phone using Text-To-Speech.", buildJsonObject {
            putJsonObject("text") { put("type", "string") }
        }, listOf("text")))
        add(toolDef(
            "search_contacts",
            "Search Android contacts by name (accent-insensitive, works for Greek e.g. 'γιαννα' -> 'Γιάννα') or phone digits and return matching names and phone numbers.",
            buildJsonObject {
                putJsonObject("query") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
            },
            listOf("query")
        ))
        add(toolDef(
            "set_volume",
            "Get or control Android device volume. Actions: get, up, down, set (with percent 0-100), mute, unmute. Streams: media (default), ring, alarm, call, notification.",
            buildJsonObject {
                putJsonObject("action") { put("type", "string") }
                putJsonObject("stream") { put("type", "string") }
                putJsonObject("percent") { put("type", "integer") }
                putJsonObject("steps") { put("type", "integer") }
            }
        ))
        add(toolDef(
            "search_memory",
            "Search on-device procedural playbooks (how-to navigation recipes & app quirks learned on this phone). Accent-insensitive for Greek & English. Always check when get_ui_tree prints a [Memory: ...] hint.",
            buildJsonObject {
                putJsonObject("query") { put("type", "string") }
                putJsonObject("package_name") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
            }
        ))
        add(toolDef(
            "save_memory",
            "Save or update a reusable device playbook after solving a tricky task so future agents succeed on the first try. Use semantic labels (not raw x,y) and placeholders (<recipient>, <text>). NEVER store passwords, OTPs, tokens, or private messages.",
            buildJsonObject {
                putJsonObject("title") { put("type", "string") }
                putJsonObject("steps") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("package_name") { put("type", "string") }
                putJsonObject("tags") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("quirks") { put("type", "string") }
                putJsonObject("id") { put("type", "string") }
            },
            listOf("title", "steps")
        ))
        add(toolDef(
            "rate_memory",
            "Report whether a saved playbook worked ('success') or failed ('failure'), optionally adding a short note about what changed or a UI quirk.",
            buildJsonObject {
                putJsonObject("id") { put("type", "string") }
                putJsonObject("outcome") { put("type", "string") }
                putJsonObject("note") { put("type", "string") }
            },
            listOf("id", "outcome")
        ))
        add(toolDef(
            "get_voice_tasks",
            "List tasks and questions delegated from the user's in-app Live Call (Voice Task Queue).",
            buildJsonObject {
                putJsonObject("status") { put("type", "string") }
                putJsonObject("profile") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer") }
            }
        ))
        add(toolDef(
            "wait_for_voice_task",
            "Long-poll for the next pending voice task/question from the user's Live Call (returns immediately if one is already pending, or waits up to timeout_sec 5-55). Claims the task as in_progress.",
            buildJsonObject {
                putJsonObject("timeout_sec") { put("type", "integer") }
                putJsonObject("profile") { put("type", "string") }
            }
        ))
        add(toolDef(
            "complete_voice_task",
            "Complete a voice task with your concise spoken-friendly reply. If ring_back=true and the user is no longer waiting live, Leusis rings the user's phone to deliver your answer.",
            buildJsonObject {
                putJsonObject("id") { put("type", "string") }
                putJsonObject("reply") { put("type", "string") }
                putJsonObject("failed") { put("type", "boolean") }
                putJsonObject("ring_back") { put("type", "boolean") }
            },
            listOf("id", "reply")
        ))
        add(toolDef(
            "ring_user",
            "Ring the user's phone inside Leusis (in-app Gemini Live incoming call) to deliver an update or ask a follow-up question. Requires BYOK Gemini API key in Leusis Settings.",
            buildJsonObject {
                putJsonObject("message") { put("type", "string") }
                putJsonObject("caller_name") { put("type", "string") }
            },
            listOf("message")
        ))
        add(toolDef(
            "list_sessions",
            "List recorded voice & call sessions stored on the phone (accent-insensitive search).",
            buildJsonObject {
                putJsonObject("limit") { put("type", "integer") }
                putJsonObject("query") { put("type", "string") }
            }
        ))
        add(toolDef(
            "get_session",
            "Fetch the full transcript and linked task IDs of a recorded voice/call session.",
            buildJsonObject {
                putJsonObject("id") { put("type", "string") }
            },
            listOf("id")
        ))
        add(toolDef(
            "schedule_task",
            "Schedule a timed callback ring ('ring') or deferred PC agent task ('task') after delay_sec seconds (5 to 86400). Runs locally on the phone with 0 tokens while waiting.",
            buildJsonObject {
                putJsonObject("delay_sec") { put("type", "integer") }
                putJsonObject("action") { put("type", "string") }
                putJsonObject("message") { put("type", "string") }
                putJsonObject("profile") { put("type", "string") }
            },
            listOf("delay_sec", "message")
        ))
        add(toolDef(
            "list_scheduled_tasks",
            "List scheduled callback rings and deferred tasks on the phone.",
            buildJsonObject {
                putJsonObject("include_history") { put("type", "boolean") }
            }
        ))
        add(toolDef(
            "cancel_scheduled_task",
            "Cancel a pending scheduled task or callback by id.",
            buildJsonObject {
                putJsonObject("id") { put("type", "string") }
            },
            listOf("id")
        ))
    }

    private fun toolDef(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("inputSchema") {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(it) } }
            }
        }
    }

    private fun buildResult(id: JsonElement?, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }.toString()

    private fun buildError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }.toString()
}
