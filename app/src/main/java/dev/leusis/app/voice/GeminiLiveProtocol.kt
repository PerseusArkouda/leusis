package dev.leusis.app.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

sealed class LiveServerEvent {
    data object SetupComplete : LiveServerEvent()
    data class AudioChunk(val base64Pcm: String) : LiveServerEvent()
    data class InputTranscript(val text: String) : LiveServerEvent()
    data class OutputTranscript(val text: String) : LiveServerEvent()
    data object Interrupted : LiveServerEvent()
    data object TurnComplete : LiveServerEvent()
    data class ToolCallRequest(val id: String, val name: String, val args: JsonObject) : LiveServerEvent()
    data class GoAway(val timeLeft: String?) : LiveServerEvent()
    data class ServerError(val message: String) : LiveServerEvent()
}

object GeminiLiveProtocol {
    const val WS_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    const val INPUT_SAMPLE_RATE_HZ = 16_000
    const val OUTPUT_SAMPLE_RATE_HZ = 24_000

    val SUPPORTED_SPEECH_LANGUAGE_CODES = setOf(
        "de-DE", "en-AU", "en-GB", "en-IN", "en-US", "es-US", "fr-FR", "hi-IN",
        "pt-BR", "ar-XA", "es-ES", "fr-CA", "id-ID", "it-IT", "ja-JP", "tr-TR",
        "vi-VN", "bn-IN", "gu-IN", "kn-IN", "ml-IN", "mr-IN", "ta-IN", "te-IN",
        "nl-NL", "ko-KR", "cmn-CN", "pl-PL", "ru-RU", "th-TH"
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun buildSetupMessage(
        model: String,
        voiceName: String,
        systemInstruction: String,
        functionDeclarations: JsonArray = buildLiveToolDeclarations(),
        languageCode: String? = null
    ): String {
        val matchedLanguageCode = languageCode?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            SUPPORTED_SPEECH_LANGUAGE_CODES.firstOrNull { it.equals(raw, ignoreCase = true) }
        }
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        return buildJsonObject {
            putJsonObject("setup") {
                put("model", modelPath)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add("AUDIO") }
                    putJsonObject("speechConfig") {
                        if (matchedLanguageCode != null) {
                            put("languageCode", matchedLanguageCode)
                        }
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") {
                                put("voiceName", voiceName.ifBlank { "Fola" })
                            }
                        }
                    }
                }
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        addJsonObject {
                            put("text", systemInstruction)
                        }
                    }
                }
                if (functionDeclarations.isNotEmpty()) {
                    putJsonArray("tools") {
                        addJsonObject {
                            put("functionDeclarations", functionDeclarations)
                        }
                    }
                }
            }
        }.toString()
    }

    fun buildRealtimeAudioMessage(pcmBase64: String, sampleRateHz: Int = INPUT_SAMPLE_RATE_HZ): String {
        return buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", "audio/pcm;rate=$sampleRateHz")
                    put("data", pcmBase64)
                }
            }
        }.toString()
    }

    fun buildAudioStreamEndMessage(): String {
        return buildJsonObject {
            putJsonObject("realtimeInput") {
                put("audioStreamEnd", true)
            }
        }.toString()
    }

    fun buildRealtimeTextMessage(text: String): String {
        return buildJsonObject {
            putJsonObject("realtimeInput") {
                put("text", text)
            }
        }.toString()
    }

    fun buildToolResponseMessage(id: String, name: String, resultText: String): String {
        return buildJsonObject {
            putJsonObject("toolResponse") {
                putJsonArray("functionResponses") {
                    addJsonObject {
                        put("id", id)
                        put("name", name)
                        putJsonObject("response") {
                            put("result", resultText)
                        }
                    }
                }
            }
        }.toString()
    }

    fun shouldDiscardLeadingZeroPcm(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        return bytes.size <= 4 && bytes.all { it == 0.toByte() }
    }

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val root = try {
            json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            return emptyList()
        }

        val events = mutableListOf<LiveServerEvent>()

        if ("setupComplete" in root) {
            events.add(LiveServerEvent.SetupComplete)
        }

        root["error"]?.let { errEl ->
            val msg = (errEl as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                ?: errEl.toString()
            events.add(LiveServerEvent.ServerError(msg))
        }

        root["goAway"]?.let { goAwayEl ->
            val timeLeft = (goAwayEl as? JsonObject)?.get("timeLeft")?.jsonPrimitive?.contentOrNull
            events.add(LiveServerEvent.GoAway(timeLeft))
        }

        (root["serverContent"] as? JsonObject)?.let { sc ->
            if (sc["interrupted"]?.jsonPrimitive?.booleanOrNull == true) {
                events.add(LiveServerEvent.Interrupted)
            }

            (sc["inputTranscription"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { events.add(LiveServerEvent.InputTranscript(it)) }

            (sc["outputTranscription"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { events.add(LiveServerEvent.OutputTranscript(it)) }

            (sc["modelTurn"] as? JsonObject)?.get("parts")?.let { partsEl ->
                runCatching { partsEl.jsonArray }.getOrNull()?.forEach { part ->
                    val inlineData = (part as? JsonObject)?.get("inlineData") as? JsonObject
                    val data = inlineData?.get("data")?.jsonPrimitive?.contentOrNull
                    if (!data.isNullOrEmpty()) {
                        events.add(LiveServerEvent.AudioChunk(data))
                    }
                }
            }

            if (sc["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
                events.add(LiveServerEvent.TurnComplete)
            }
        }

        (root["toolCall"] as? JsonObject)?.get("functionCalls")?.let { callsEl ->
            runCatching { callsEl.jsonArray }.getOrNull()?.forEach { callEl ->
                val callObj = callEl as? JsonObject ?: return@forEach
                val id = callObj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = callObj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val args = callObj["args"] as? JsonObject ?: buildJsonObject {}
                events.add(LiveServerEvent.ToolCallRequest(id, name, args))
            }
        }

        return events
    }

    fun buildLiveToolDeclarations(): JsonArray = buildJsonArray {
        add(
            fnDecl(
                "end_call",
                "End and hang up the current phone call cleanly when the user wraps up or says goodbye (e.g. 'ok thanks', 'bye', 'οκ ευχαριστώ', 'τα λέμε', 'κλείσε').",
                buildJsonObject {
                    putJsonObject("reason") {
                        put("type", "string")
                        put("description", "Optional brief reason for ending the call.")
                    }
                }
            )
        )
        add(
            fnDecl(
                "dispatch_task",
                "Delegate a question or coding/workspace task to the active PC/server agent profile (e.g. Antigravity, Codex, Claude Code, Cursor, or custom HTTP webhook). Always use this when the user asks about PC files, repositories, server state, or assigns a background task.",
                buildJsonObject {
                    putJsonObject("task") {
                        put("type", "string")
                        put("description", "Clear task or question for the active agent.")
                    }
                    putJsonObject("kind") {
                        put("type", "string")
                        put("description", "Either 'question' or 'task'.")
                    }
                    putJsonObject("context") {
                        put("type", "string")
                        put("description", "Optional extra context from the conversation.")
                    }
                },
                listOf("task")
            )
        )
        add(
            fnDecl(
                "schedule_task",
                "Schedule a timed callback ring ('ring') or deferred PC agent task ('task') after delay_sec seconds (5-86400). Use when the user says 'call me in 1 minute', 'πάρε με σε 1 λεπτό', 'remind me in 5 minutes', or 'run X later'.",
                buildJsonObject {
                    putJsonObject("delay_sec") {
                        put("type", "integer")
                        put("description", "Delay in seconds from now (5 to 86400).")
                    }
                    putJsonObject("action") {
                        put("type", "string")
                        put("description", "Either 'ring' (callback/reminder ring) or 'task' (queue a task for the PC agent later).")
                    }
                    putJsonObject("message") {
                        put("type", "string")
                        put("description", "Reminder message or task description.")
                    }
                },
                listOf("delay_sec", "message")
            )
        )
        add(
            fnDecl(
                "list_scheduled_tasks",
                "List upcoming scheduled callbacks and deferred tasks.",
                buildJsonObject {}
            )
        )
        add(
            fnDecl(
                "cancel_scheduled_task",
                "Cancel a scheduled callback or deferred task by its id.",
                buildJsonObject {
                    putJsonObject("id") {
                        put("type", "string")
                        put("description", "ID of the scheduled task to cancel.")
                    }
                },
                listOf("id")
            )
        )
        add(
            fnDecl(
                "get_ui_tree",
                "Inspect the current Android phone screen hierarchy and get node_ids.",
                buildJsonObject {
                    putJsonObject("include_bounds") { put("type", "boolean") }
                }
            )
        )
        add(
            fnDecl(
                "tap",
                "Tap a UI element on the phone by node_id (preferred) or screen coordinates (x, y). Set normalized=true for 0..1000 coordinates.",
                buildJsonObject {
                    putJsonObject("node_id") { put("type", "integer") }
                    putJsonObject("x") { put("type", "number") }
                    putJsonObject("y") { put("type", "number") }
                    putJsonObject("fallback_gesture") { put("type", "boolean") }
                    putJsonObject("normalized") { put("type", "boolean") }
                }
            )
        )
        add(
            fnDecl(
                "type_text",
                "Type text into a node_id or the currently focused Android input.",
                buildJsonObject {
                    putJsonObject("text") { put("type", "string") }
                    putJsonObject("node_id") { put("type", "integer") }
                },
                listOf("text")
            )
        )
        add(
            fnDecl(
                "swipe",
                "Swipe or scroll on the phone screen from (start_x, start_y) to (end_x, end_y). Set normalized=true for 0..1000 coordinates.",
                buildJsonObject {
                    putJsonObject("start_x") { put("type", "number") }
                    putJsonObject("start_y") { put("type", "number") }
                    putJsonObject("end_x") { put("type", "number") }
                    putJsonObject("end_y") { put("type", "number") }
                    putJsonObject("duration_ms") { put("type", "integer") }
                    putJsonObject("normalized") { put("type", "boolean") }
                }
            )
        )
        add(
            fnDecl(
                "press_key",
                "Press an Android system key: back, home, recents, notifications, enter, search, volume_up, volume_down, volume_mute.",
                buildJsonObject {
                    putJsonObject("action") { put("type", "string") }
                },
                listOf("action")
            )
        )
        add(
            fnDecl(
                "launch_app",
                "Launch an installed Android app by package_name.",
                buildJsonObject {
                    putJsonObject("package_name") { put("type", "string") }
                },
                listOf("package_name")
            )
        )
        add(
            fnDecl(
                "list_apps",
                "List installed Android apps, optionally filtered by query.",
                buildJsonObject {
                    putJsonObject("query") { put("type", "string") }
                }
            )
        )
        add(
            fnDecl(
                "search_contacts",
                "Search Android contacts by name (accent-insensitive) or phone digits.",
                buildJsonObject {
                    putJsonObject("query") { put("type", "string") }
                    putJsonObject("limit") { put("type", "integer") }
                },
                listOf("query")
            )
        )
        add(
            fnDecl(
                "set_volume",
                "Get or control Android device volume. Actions: get, up, down, set (percent 0-100), mute, unmute. Streams: media, ring, alarm, call, notification.",
                buildJsonObject {
                    putJsonObject("action") { put("type", "string") }
                    putJsonObject("stream") { put("type", "string") }
                    putJsonObject("percent") { put("type", "integer") }
                    putJsonObject("steps") { put("type", "integer") }
                }
            )
        )
        add(
            fnDecl(
                "search_memory",
                "Search saved on-device procedural playbooks and app quirks.",
                buildJsonObject {
                    putJsonObject("query") { put("type", "string") }
                    putJsonObject("package_name") { put("type", "string") }
                    putJsonObject("limit") { put("type", "integer") }
                }
            )
        )
        add(
            fnDecl(
                "save_memory",
                "Save a reusable device navigation playbook so future sessions succeed faster.",
                buildJsonObject {
                    putJsonObject("title") { put("type", "string") }
                    putJsonObject("steps") {
                        put("type", "array")
                        putJsonObject("items") { put("type", "string") }
                    }
                    putJsonObject("package_name") { put("type", "string") }
                    putJsonObject("quirks") { put("type", "string") }
                },
                listOf("title", "steps")
            )
        )
        add(
            fnDecl(
                "rate_memory",
                "Report whether a saved playbook worked ('success') or failed ('failure').",
                buildJsonObject {
                    putJsonObject("id") { put("type", "string") }
                    putJsonObject("outcome") { put("type", "string") }
                    putJsonObject("note") { put("type", "string") }
                },
                listOf("id", "outcome")
            )
        )
    }

    private fun fnDecl(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("parameters") {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(it) } }
            }
        }
    }
}
