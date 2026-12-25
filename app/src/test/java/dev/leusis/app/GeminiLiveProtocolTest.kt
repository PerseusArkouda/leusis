package dev.leusis.app

import dev.leusis.app.voice.GeminiLiveProtocol
import dev.leusis.app.voice.LiveServerEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun buildSetupMessage_usesExpectedV1BetaSchema() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            model = "gemini-live-1",
            voiceName = "Fola",
            systemInstruction = "Be concise."
        )
        val root = json.parseToJsonElement(raw).jsonObject
        val setup = root["setup"]!!.jsonObject
        assertEquals("models/gemini-live-1", setup["model"]!!.jsonPrimitive.content)

        val genCfg = setup["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        val voice = genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Fola", voice)
        assertTrue("inputAudioTranscription" in setup)
        assertTrue("outputAudioTranscription" in setup)
        val decls = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertTrue(decls.any { it.jsonObject["name"]!!.jsonPrimitive.content == "dispatch_task" })
        assertTrue(decls.any { it.jsonObject["name"]!!.jsonPrimitive.content == "end_call" })
    }

    @Test
    fun buildSetupMessage_includesSupportedLanguageCode_andOmitsUnsupported() {
        val supported = json.parseToJsonElement(
            GeminiLiveProtocol.buildSetupMessage("gemini-live-1", "Fola", "Hi", languageCode = "en-US")
        ).jsonObject["setup"]!!.jsonObject["generationConfig"]!!.jsonObject["speechConfig"]!!.jsonObject
        assertEquals("en-US", supported["languageCode"]!!.jsonPrimitive.content)

        val unsupported = json.parseToJsonElement(
            GeminiLiveProtocol.buildSetupMessage("gemini-live-1", "Fola", "Hi", languageCode = "el-GR")
        ).jsonObject["setup"]!!.jsonObject["generationConfig"]!!.jsonObject["speechConfig"]!!.jsonObject
        assertFalse("languageCode" in unsupported)
    }

    @Test
    fun buildClientMessages_useRealtimeInputAudioAndToolResponse() {
        val audioRaw = GeminiLiveProtocol.buildRealtimeAudioMessage("AAAA")
        val audioObj = json.parseToJsonElement(audioRaw).jsonObject["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audioObj["mimeType"]!!.jsonPrimitive.content)
        assertEquals("AAAA", audioObj["data"]!!.jsonPrimitive.content)

        val toolRaw = GeminiLiveProtocol.buildToolResponseMessage("c1", "dispatch_task", "OK")
        val resp = json.parseToJsonElement(toolRaw).jsonObject["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("c1", resp["id"]!!.jsonPrimitive.content)
        assertEquals("dispatch_task", resp["name"]!!.jsonPrimitive.content)
        assertEquals("OK", resp["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }

    @Test
    fun parseServerMessage_handlesSetupAudioTranscriptInterruptAndToolCalls() {
        assertEquals(
            listOf(LiveServerEvent.SetupComplete),
            GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}""")
        )

        val contentJson = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": {"text": "Hello"},
                "outputTranscription": {"text": "Hi there"},
                "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "BQYH"}}]},
                "turnComplete": true
              }
            }
        """.trimIndent()
        val parsed = GeminiLiveProtocol.parseServerMessage(contentJson)
        assertTrue(parsed.contains(LiveServerEvent.Interrupted))
        assertTrue(parsed.contains(LiveServerEvent.InputTranscript("Hello")))
        assertTrue(parsed.contains(LiveServerEvent.OutputTranscript("Hi there")))
        assertTrue(parsed.contains(LiveServerEvent.AudioChunk("BQYH")))
        assertTrue(parsed.contains(LiveServerEvent.TurnComplete))

        val toolJson = """
            {"toolCall":{"functionCalls":[{"id":"id42","name":"dispatch_task","args":{"task":"Check git"}}]}}
        """.trimIndent()
        val toolEvents = GeminiLiveProtocol.parseServerMessage(toolJson)
        val req = toolEvents.single() as LiveServerEvent.ToolCallRequest
        assertEquals("id42", req.id)
        assertEquals("dispatch_task", req.name)
        assertEquals("Check git", req.args["task"]!!.jsonPrimitive.content)
    }

    @Test
    fun shouldDiscardLeadingZeroPcm_filtersEmptyOrTinyZeroChunks() {
        assertTrue(GeminiLiveProtocol.shouldDiscardLeadingZeroPcm(byteArrayOf()))
        assertTrue(GeminiLiveProtocol.shouldDiscardLeadingZeroPcm(byteArrayOf(0, 0, 0, 0)))
        assertFalse(GeminiLiveProtocol.shouldDiscardLeadingZeroPcm(byteArrayOf(0, 1, 0, 0)))
        assertFalse(GeminiLiveProtocol.shouldDiscardLeadingZeroPcm(ByteArray(10)))
    }
}
