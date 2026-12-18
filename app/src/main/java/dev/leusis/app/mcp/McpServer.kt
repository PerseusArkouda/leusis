package dev.leusis.app.mcp

import dev.leusis.app.accessibility.LeusisAccessibilityService
import dev.leusis.app.core.LeusisState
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
import kotlinx.serialization.json.*

class McpServer(private val port: Int) {

    private var engine: ApplicationEngine? = null
    private val json = Json { ignoreUnknownKeys = true }

    fun start() {
        engine = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            routing {
                get("/health") {
                    call.respondText(
                        """{"status":"ok","service":"leusis"}""",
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
        LeusisState.log("MCP Server started on port $port")
    }

    fun stop() {
        engine?.stop(500, 1000)
        engine = null
        LeusisState.setServerRunning(false)
        LeusisState.log("MCP Server stopped")
    }

    private fun handleJsonRpc(rawBody: String): String? {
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
                    put("version", "0.1.0")
                }
            })

            "tools/list" -> buildResult(id, buildJsonObject {
                put("tools", toolsSchema())
            })

            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
                val args = params?.get("arguments")?.jsonObject ?: buildJsonObject {}
                LeusisState.log("MCP tool: $toolName")
                val output = executeTool(toolName, args)
                buildResult(id, buildJsonObject {
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", output)
                        }
                    }
                })
            }

            else -> buildError(id, -32601, "Method not found: $method")
        }
    }

    private fun executeTool(name: String, args: JsonObject): String {
        val svc = LeusisAccessibilityService.instance
            ?: return "ERROR: AccessibilityService is not enabled on the device."

        return when (name) {
            "get_ui_tree" -> {
                val includeBounds = args["include_bounds"]?.jsonPrimitive?.booleanOrNull ?: true
                svc.getPrunedUiTree(includeBounds)
            }
            "tap" -> {
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                val x = args["x"]?.jsonPrimitive?.floatOrNull
                val y = args["y"]?.jsonPrimitive?.floatOrNull
                svc.tap(nodeId, x, y)
            }
            "type_text" -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull ?: ""
                val nodeId = args["node_id"]?.jsonPrimitive?.intOrNull
                svc.typeText(text, nodeId)
            }
            "swipe" -> {
                val sx = args["start_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val sy = args["start_y"]?.jsonPrimitive?.floatOrNull ?: 1500f
                val ex = args["end_x"]?.jsonPrimitive?.floatOrNull ?: 500f
                val ey = args["end_y"]?.jsonPrimitive?.floatOrNull ?: 500f
                val dur = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
                svc.swipe(sx, sy, ex, ey, dur)
            }
            "press_key" -> {
                val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "back"
                svc.pressKey(action)
            }
            "launch_app" -> {
                val pkg = args["package_name"]?.jsonPrimitive?.contentOrNull ?: ""
                svc.launchApp(pkg)
            }
            "list_apps" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull
                svc.listApps(query)
            }
            else -> "ERROR: Unknown tool '$name'"
        }
    }

    private fun toolsSchema(): JsonArray = buildJsonArray {
        add(toolDef("get_ui_tree", "Read pruned UI tree of the active screen with node IDs.", buildJsonObject {
            putJsonObject("include_bounds") { put("type", "boolean") }
        }))
        add(toolDef("tap", "Tap a UI element by node_id or screen coordinates (x, y).", buildJsonObject {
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
        add(toolDef("press_key", "Press system key: back, home, recents, notifications.", buildJsonObject {
            putJsonObject("action") { put("type", "string") }
        }, listOf("action")))
        add(toolDef("launch_app", "Launch an installed app by package_name.", buildJsonObject {
            putJsonObject("package_name") { put("type", "string") }
        }, listOf("package_name")))
        add(toolDef("list_apps", "List installed launchable apps, optionally filtered by query.", buildJsonObject {
            putJsonObject("query") { put("type", "string") }
        }))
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
