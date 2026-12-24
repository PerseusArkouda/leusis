package dev.leusis.app.mcp

import android.Manifest
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import dev.leusis.app.accessibility.LeusisAccessibilityService
import java.text.Normalizer
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicInteger

class McpServer(private val port: Int) {

    private var engine: ApplicationEngine? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val mcpScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeCalls = AtomicInteger(0)
    @Volatile
    private var idleResetJob: Job? = null
    private val idleCooldownMs = 12_000L

    fun start() {
        engine = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            routing {
                get("/health") {
                    call.respondText(
                        """{"status":"ok","service":"leusis","version":"0.3.0"}""",
                        ContentType.Application.Json
                    )
                }

                post("/mcp") {
                    val authHeader = call.request.headers[HttpHeaders.Authorization]
                    val expected = "Bearer ${LeusisState.authToken}"
                    if (authHeader != expected) {
                        LeusisState.log("401 Unauthorized MCP request")
                        call.respondText(
                            """{"error":"Unauthorized"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized
                        )
                        return@post
                    }

                    val rawBody = call.receiveText()
                    val response = handleJsonRpc(rawBody)
                    if (response == null) {
                        call.respondText("", ContentType.Application.Json, HttpStatusCode.Accepted)
                    } else {
                        call.respondText(response, ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }.start(wait = false)
        LeusisState.setServerRunning(true)
        LeusisState.log("MCP Server v0.3 started on port $port")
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

    private suspend fun handleJsonRpc(rawBody: String): String? {
        val req = try {
            json.parseToJsonElement(rawBody).jsonObject
        } catch (e: Exception) {
            return buildError(null, -32700, "Parse error: ${e.message}")
        }

        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.contentOrNull ?: ""
        val params = req["params"]?.jsonObject

        if (method.startsWith("notifications/")) {
            return null
        }

        return when (method) {
            "initialize" -> buildResult(id, buildJsonObject {
                put("protocolVersion", "2024-11-05")
                putJsonObject("capabilities") {
                    putJsonObject("tools") {}
                }
                putJsonObject("serverInfo") {
                    put("name", "leusis-android")
                    put("version", "0.3.0")
                }
            })

            "tools/list" -> buildResult(id, buildJsonObject {
                put("tools", toolsSchema())
            })

            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
                val args = params?.get("arguments")?.jsonObject ?: buildJsonObject {}
                LeusisState.log("MCP tool: $toolName")
                idleResetJob?.cancel()
                idleResetJob = null
                activeCalls.incrementAndGet()
                LeusisState.setOrbState(OrbState.ACTING)
                LeusisState.showStatusPill("MCP: $toolName")
                try {
                    val contentArray = executeTool(toolName, args)
                    buildResult(id, buildJsonObject {
                        put("content", contentArray)
                    })
                } finally {
                    val remaining = activeCalls.decrementAndGet()
                    if (remaining <= 0) {
                        activeCalls.set(0)
                        if (LeusisState.orbState.value == OrbState.ACTING) {
                            LeusisState.setOrbState(OrbState.THINKING)
                        }
                        LeusisState.showStatusPill("MCP: $toolName ✓ (αναμονή…)")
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

            else -> buildError(id, -32601, "Method not found: $method")
        }
    }

    private suspend fun executeTool(name: String, args: JsonObject): JsonArray {
        if (name == "request_confirmation") {
            val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "Confirm Action"
            val details = args["details"]?.jsonPrimitive?.contentOrNull ?: ""
            val approved = LeusisState.requestUserConfirmation(title, details)
            return textContent(if (approved) "APPROVED" else "DENIED")
        }

        if (name == "search_contacts") {
            val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim() ?: ""
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
            val ctx = LeusisAccessibilityService.instance
                ?: return textContent("ERROR: AccessibilityService is not enabled on the device.")
            return textContent(searchContacts(ctx, query, limit))
        }

        val svc = LeusisAccessibilityService.instance
            ?: return textContent("ERROR: AccessibilityService is not enabled on the device.")

        return when (name) {
            "get_ui_tree" -> {
                val includeBounds = args["include_bounds"]?.jsonPrimitive?.booleanOrNull ?: true
                textContent(svc.getPrunedUiTree(includeBounds))
            }
            "take_screenshot" -> {
                val quality = args["quality"]?.jsonPrimitive?.intOrNull ?: 55
                val scale = args["scale"]?.jsonPrimitive?.floatOrNull ?: 0.45f
                val res = svc.takeScreenshotBase64(quality, scale)
                res.fold(
                    onSuccess = { b64 ->
                        buildJsonArray {
                            addJsonObject {
                                put("type", "image")
                                put("data", b64)
                                put("mimeType", "image/webp")
                            }
                        }
                    },
                    onFailure = { err -> textContent(err.message ?: "ERROR: Screenshot failed") }
                )
            }
            "tap" -> {
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                val x = args["x"]?.jsonPrimitive?.floatOrNull
                val y = args["y"]?.jsonPrimitive?.floatOrNull
                textContent(svc.tap(nodeId, x, y))
            }
            "type_text" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                textContent(svc.typeText(text, nodeId))
            }
            "swipe" -> {
                val sx = args["start_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val sy = args["start_y"]?.jsonPrimitive?.floatOrNull ?: 1500f
                val ex = args["end_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val ey = args["end_y"]?.jsonPrimitive?.floatOrNull ?: 500f
                val dur = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
                textContent(svc.swipe(sx, sy, ex, ey, dur))
            }
            "press_key" -> {
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "back"
                textContent(svc.pressKey(action))
            }
            "launch_app" -> {
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull ?: ""
                textContent(svc.launchApp(pkg))
            }
            "list_apps" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull
                textContent(svc.listApps(query))
            }
            "speak" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                textContent(svc.speak(text))
            }
            "set_volume" -> {
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                val action = args["action"]?.jsonPrimitive?.contentOrNull
                    ?: if (percent != null) "set" else "get"
                val stream = args["stream"]?.jsonPrimitive?.contentOrNull ?: "media"
                val steps = args["steps"]?.jsonPrimitive?.intOrNull ?: 1
                textContent(svc.controlVolume(action, stream, percent, steps))
            }
            else -> textContent("ERROR: Unknown tool '$name'")
        }
    }

    private fun stripAccents(value: String): String {
        val norm = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        return norm.replace(Regex("\\p{M}+"), "")
    }

    private fun searchContacts(ctx: android.content.Context, query: String, limit: Int): String {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "ERROR: READ_CONTACTS permission is not granted. Enable Contacts permission for Leusis in Android Settings -> Apps -> Leusis -> Permissions."
        }
        val needle = stripAccents(query)
        val seen = linkedSetOf<String>()
        val results = mutableListOf<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && results.size < limit) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                val num = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                if (num.isBlank()) continue
                if (needle.isNotEmpty() && !stripAccents(name).contains(needle)) continue
                val key = "$name|${num.replace(Regex("[\\s\\-\\(\\)]+"), "")}"
                if (seen.add(key)) {
                    results.add("$name: $num")
                }
            }
        }
        return if (results.isEmpty()) {
            "No contacts matched '$query'."
        } else {
            results.joinToString("\n")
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
            "SLOW (~500ms+, high tokens). Vision fallback ONLY when get_ui_tree lacks visual info (images, games, canvas). Do NOT call this first.",
            buildJsonObject {
                putJsonObject("quality") { put("type", "integer") }
                putJsonObject("scale") { put("type", "number") }
            }
        ))
        add(toolDef("tap", "Tap a UI element by node_id (preferred) or screen coordinates (x, y).", buildJsonObject {
            putJsonObject("node_id") { put("type", "integer") }
            putJsonObject("x") { put("type", "number") }
            putJsonObject("y") { put("type", "number") }
        }))
        add(toolDef("type_text", "Type text into a node_id or currently focused input.", buildJsonObject {
            putJsonObject("text") { put("type", "string") }
            putJsonObject("node_id") { put("type", "integer") }
        }, listOf("text")))
        add(toolDef("swipe", "Swipe/scroll from (start_x, start_y) to (end_x, end_y).", buildJsonObject {
            putJsonObject("start_x") { put("type", "number") }
            putJsonObject("start_y") { put("type", "number") }
            putJsonObject("end_x") { put("type", "number") }
            putJsonObject("end_y") { put("type", "number") }
            putJsonObject("duration_ms") { put("type", "integer") }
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
            "Search Android contacts by name (accent-insensitive, works for Greek e.g. 'γιαννα' -> 'Γιάννα') and return matching names and phone numbers.",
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
