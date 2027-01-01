package dev.leusis.app

import android.content.Intent
import dev.leusis.app.core.AgentCallLauncher
import dev.leusis.app.core.AgentCallRouter
import dev.leusis.app.core.AgentProfile
import dev.leusis.app.core.CallRoute
import dev.leusis.app.core.CallScheme
import dev.leusis.app.core.CallUriHelper
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.ProfileClientType
import dev.leusis.app.core.ProfileConfigFormatter
import dev.leusis.app.core.SetupPlatform
import dev.leusis.app.core.VoiceCallCommandKind
import dev.leusis.app.core.VoiceCallCommandMatcher
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentProfileTest {

    @Before
    fun setUp() {
        LeusisState.resetForTest()
    }

    @Test
    fun formatter_outputsExpectedConfigPerClientType() {
        val url = "http://100.64.0.10:8080/mcp"
        val tok = "abc123"

        val agy = ProfileConfigFormatter.formatMcpConfig(
            AgentProfile("agy", "Antigravity", ProfileClientType.ANTIGRAVITY),
            url,
            tok
        )
        assertTrue(agy.contains("\"mcpServers\""))
        assertTrue(agy.contains("\"url\": \"$url\""))
        assertTrue(agy.contains("\"Authorization\": \"Bearer $tok\""))

        val codex = ProfileConfigFormatter.formatMcpConfig(
            AgentProfile("codex", "Codex", ProfileClientType.CODEX),
            url,
            tok
        )
        assertTrue(codex.contains("[mcp_servers.leusis]"))
        assertTrue(codex.contains("url = \"$url\""))

        val claude = ProfileConfigFormatter.formatMcpConfig(
            AgentProfile("claude", "Claude Code", ProfileClientType.CLAUDE_CODE),
            url,
            tok
        )
        assertEquals(
            """claude mcp add --transport http leusis $url --header "Authorization: Bearer $tok"""",
            claude
        )

        val generic = ProfileConfigFormatter.formatMcpConfig(
            AgentProfile("gen", "CustomAgent", ProfileClientType.GENERIC_HTTP),
            url,
            tok
        )
        assertTrue(generic.contains("\"mcpServers\""))

        val cursor = ProfileConfigFormatter.formatMcpConfig(
            AgentProfile("cur", "Cursor", ProfileClientType.CURSOR),
            url,
            tok
        )
        assertTrue(cursor.contains("\"mcpServers\""))
    }

    @Test
    fun oneLineSetup_generatesPlatformSpecificSafeMergeCommands() {
        val url = "http://100.64.0.10:8080/mcp"
        val tok = "abc123"

        val agyWin = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("agy", "Antigravity", ProfileClientType.ANTIGRAVITY),
            url, tok, SetupPlatform.WINDOWS
        )
        assertTrue(agyWin.contains("mcp_config.json"))
        assertTrue(agyWin.contains("ConvertFrom-Json"))
        assertTrue(agyWin.contains(url))

        val agyUnix = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("agy", "Antigravity", ProfileClientType.ANTIGRAVITY),
            url, tok, SetupPlatform.UNIX
        )
        assertTrue(agyUnix.contains("~/.gemini/config/mcp_config.json"))
        assertTrue(agyUnix.contains("python3 -c"))

        val cursorWin = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("cur", "Cursor", ProfileClientType.CURSOR),
            url, tok, SetupPlatform.WINDOWS
        )
        assertTrue(cursorWin.contains(".cursor\\mcp.json"))

        val codexWin = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("codex", "Codex", ProfileClientType.CODEX),
            url, tok, SetupPlatform.WINDOWS
        )
        assertTrue(codexWin.contains("config.toml"))
        assertTrue(codexWin.contains("[mcp_servers.leusis]"))

        val codexUnix = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("codex", "Codex", ProfileClientType.CODEX),
            url, tok, SetupPlatform.UNIX
        )
        assertTrue(codexUnix.contains("~/.codex/config.toml"))
        assertTrue(codexUnix.contains("re.sub"))

        val claude = ProfileConfigFormatter.formatOneLineSetup(
            AgentProfile("claude", "Claude Code", ProfileClientType.CLAUDE_CODE),
            url, tok, SetupPlatform.WINDOWS
        )
        assertEquals(
            """claude mcp add --transport http leusis $url --header "Authorization: Bearer $tok"""",
            claude
        )
    }

    @Test
    fun defaults_keepScreenOnFalse_andAutoStartTrue() {
        assertFalse(LeusisState.keepScreenOn.value)
        assertTrue(LeusisState.serverWantedRunning.value)
    }

    @Test
    fun switchingProfile_syncsVoiceConfigAndBumpsVersion() {
        val customAgent = AgentProfile(
            id = "custom_agent",
            name = "CustomAgent",
            clientType = ProfileClientType.GENERIC_HTTP,
            webhookUrl = "https://example.com/api/voice/webhook",
            webhookAuth = "Bearer tok1",
            ttsEnabled = true,
            subtitlesEnabled = false
        )
        val antigravity = AgentProfile(
            id = "antigravity",
            name = "Antigravity",
            clientType = ProfileClientType.ANTIGRAVITY,
            webhookUrl = "",
            webhookAuth = "",
            ttsEnabled = false,
            subtitlesEnabled = true
        )
        LeusisState.setProfilesForTest(listOf(customAgent, antigravity), activeId = "custom_agent")
        val v1 = LeusisState.voiceConfigVersion.value
        assertEquals("https://example.com/api/voice/webhook", LeusisState.voiceWebhookUrl)
        assertEquals("Bearer tok1", LeusisState.voiceWebhookAuth)
        assertTrue(LeusisState.ttsEnabled.value)
        assertFalse(LeusisState.subtitlesEnabled.value)

        LeusisState.selectProfileInMemory("antigravity")
        val v2 = LeusisState.voiceConfigVersion.value
        assertTrue(v2 > v1)
        assertEquals("", LeusisState.voiceWebhookUrl)
        assertEquals("", LeusisState.voiceWebhookAuth)
        assertFalse(LeusisState.ttsEnabled.value)
        assertTrue(LeusisState.subtitlesEnabled.value)
    }

    @Test
    fun upsertAndDelete_preventsDeletingLastProfile() {
        val p1 = AgentProfile(id = "one", name = "One", clientType = ProfileClientType.ANTIGRAVITY)
        LeusisState.upsertProfileInMemory(p1, activate = true)
        assertEquals(1, LeusisState.profiles.value.size)
        assertNull(LeusisState.deleteProfileInMemory("one"))
        assertEquals(1, LeusisState.profiles.value.size)

        val p2 = AgentProfile(id = "two", name = "Two", clientType = ProfileClientType.CODEX)
        LeusisState.upsertProfileInMemory(p2, activate = true)
        assertEquals(2, LeusisState.profiles.value.size)
        assertEquals("two", LeusisState.activeProfileId.value)

        val removed = LeusisState.deleteProfileInMemory("two")
        assertNotNull(removed)
        assertEquals(1, LeusisState.profiles.value.size)
        assertEquals("one", LeusisState.activeProfileId.value)
    }

    @Test
    fun callUriHelper_normalizesSipAndTel_andRejectsUnsafeSchemes() {
        val sip = CallUriHelper.normalize("sip:agent@100.64.0.10").getOrThrow()
        assertEquals(CallScheme.SIP, sip.scheme)
        assertEquals("sip:agent@100.64.0.10", sip.normalizedUri)
        assertEquals("agent@100.64.0.10", sip.displayTarget)

        val sips = CallUriHelper.normalize("SIPS:Agent@host.local:5061").getOrThrow()
        assertEquals(CallScheme.SIP, sips.scheme)
        assertEquals("sips:Agent@host.local:5061", sips.normalizedUri)

        val bareSip = CallUriHelper.normalize("agent@100.64.0.10").getOrThrow()
        assertEquals(CallScheme.SIP, bareSip.scheme)
        assertEquals("sip:agent@100.64.0.10", bareSip.normalizedUri)

        val telPrefixed = CallUriHelper.normalize("tel:+30 210-123 4567").getOrThrow()
        assertEquals(CallScheme.TEL, telPrefixed.scheme)
        assertEquals("tel:+302101234567", telPrefixed.normalizedUri)
        assertEquals("+302101234567", telPrefixed.displayTarget)

        val bareTel = CallUriHelper.normalize("+30 210 123 4567").getOrThrow()
        assertEquals(CallScheme.TEL, bareTel.scheme)
        assertEquals("tel:+302101234567", bareTel.normalizedUri)

        val invalidInputs = listOf(
            "",
            "   ",
            "http://evil.example",
            "https://evil.example/call",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "content://contacts/1",
            "sip:bad host",
            "sip:   ",
            "12",
            "agent@host\nline2"
        )
        for (bad in invalidInputs) {
            assertTrue("Expected failure for '$bad'", CallUriHelper.normalize(bad).isFailure)
        }
    }

    @Test
    fun profileJson_withoutCallUri_deserializesCleanly_andSyncsActiveCallUri() {
        val legacyJson = """{"id":"legacy","name":"Legacy","clientType":"GENERIC_HTTP"}"""
        val parser = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = parser.decodeFromString<AgentProfile>(legacyJson)
        assertEquals("", decoded.callUri)

        val withCall = AgentProfile(
            id = "custom_agent",
            name = "CustomAgent",
            clientType = ProfileClientType.GENERIC_HTTP,
            callUri = "sip:custom_agent@100.64.0.10"
        )
        val noCall = AgentProfile(
            id = "antigravity",
            name = "Antigravity",
            clientType = ProfileClientType.ANTIGRAVITY
        )
        LeusisState.setProfilesForTest(listOf(withCall, noCall), activeId = "custom_agent")
        assertEquals("sip:custom_agent@100.64.0.10", LeusisState.activeCallUri)

        LeusisState.selectProfileInMemory("antigravity")
        assertEquals("", LeusisState.activeCallUri)
    }

    @Test
    fun voiceCallCommandMatcher_matchesDirectPhrases_andRejectsOthers() {
        val positives = listOf(
            "Κάλεσέ με",
            "καλεσε με!",
            "Πάρε με τηλέφωνο",
            "Κάλεσε τον agent",
            "Κάλεσε τον CustomAgent",
            "Call me",
            "call my agent",
            "Call CustomAgent",
            "ring me"
        )
        for (phrase in positives) {
            assertTrue(
                "Expected match for '$phrase'",
                VoiceCallCommandMatcher.isDirectCallCommand(phrase, activeProfileName = "CustomAgent")
            )
        }

        val negatives = listOf(
            "Κάλεσέ με αύριο στις 9",
            "Κάλεσε τον Γιάννη",
            "call mom",
            "send a message",
            ""
        )
        for (phrase in negatives) {
            assertFalse(
                "Expected NO match for '$phrase'",
                VoiceCallCommandMatcher.isDirectCallCommand(phrase, activeProfileName = "CustomAgent")
            )
        }
    }

    @Test
    fun voiceCallCommandMatcher_distinguishesInboundRingFromOutgoingCall() {
        val inboundPhrases = listOf(
            "Κάλεσέ με",
            "καλεσε με!",
            "Πάρε με τηλέφωνο",
            "Call me",
            "ring me"
        )
        for (phrase in inboundPhrases) {
            assertEquals(
                "Expected INBOUND_RING for '$phrase'",
                VoiceCallCommandKind.INBOUND_RING,
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = "CustomAgent")
            )
        }

        val outgoingPhrases = listOf(
            "Κάλεσε τον agent",
            "Κάλεσε τον CustomAgent",
            "στείλε κλήση",
            "κάνε κλήση στον CustomAgent",
            "call my agent",
            "Call CustomAgent"
        )
        for (phrase in outgoingPhrases) {
            assertEquals(
                "Expected OUTGOING_CALL for '$phrase'",
                VoiceCallCommandKind.OUTGOING_CALL,
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = "CustomAgent")
            )
        }

        val antigravityVariants = listOf(
            "Κάλεσε anti gravity",
            "στείλε κλήση στην Antigravity",
            "κάλεσε την αντιγκράβιτι",
            "κλήση στον αντιγράβιτι"
        )
        for (phrase in antigravityVariants) {
            assertEquals(
                "Expected OUTGOING_CALL for '$phrase'",
                VoiceCallCommandKind.OUTGOING_CALL,
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = "Antigravity")
            )
        }

        assertNull(VoiceCallCommandMatcher.matchCommand("Κάλεσέ με αύριο στις 9", activeProfileName = "CustomAgent"))
        assertNull(VoiceCallCommandMatcher.matchCommand("Κάλεσε τον Γιάννη", activeProfileName = "CustomAgent"))
    }

    @Test
    fun agentCallRouter_prefersProfileCallUriOverGlobalGeminiKey() {
        val sipRoute = AgentCallRouter.resolve("sip:agent@sip.example.com", geminiKeyConfigured = true)
        assertTrue(sipRoute is CallRoute.ExternalUri)
        assertEquals(CallScheme.SIP, (sipRoute as CallRoute.ExternalUri).parsed.scheme)
        assertEquals("sip:agent@sip.example.com", sipRoute.parsed.normalizedUri)

        val telRoute = AgentCallRouter.resolve("+30 210 000 0000", geminiKeyConfigured = true)
        assertTrue(telRoute is CallRoute.ExternalUri)
        assertEquals(CallScheme.TEL, (telRoute as CallRoute.ExternalUri).parsed.scheme)

        assertEquals(CallRoute.GeminiLive, AgentCallRouter.resolve("", geminiKeyConfigured = true))
        assertEquals(CallRoute.None, AgentCallRouter.resolve("", geminiKeyConfigured = false))

        val invalidRoute = AgentCallRouter.resolve("https://evil.example/call", geminiKeyConfigured = true)
        assertTrue(invalidRoute is CallRoute.InvalidCallUri)
    }

    @Test
    fun agentCallLauncher_buildsSipFallbackCandidatesIncludingActionCallAndLinphone() {
        val withoutLinphone = AgentCallLauncher.buildSipLaunchCandidates(linphoneInstalled = false)
        assertEquals(
            listOf(Intent.ACTION_VIEW, Intent.ACTION_DIAL, Intent.ACTION_CALL),
            withoutLinphone.map { it.action }
        )
        assertTrue(withoutLinphone.all { it.packageName == null })

        val withLinphone = AgentCallLauncher.buildSipLaunchCandidates(linphoneInstalled = true)
        assertEquals(6, withLinphone.size)
        assertEquals(
            listOf(
                Intent.ACTION_VIEW to null,
                Intent.ACTION_VIEW to AgentCallLauncher.LINPHONE_PACKAGE,
                Intent.ACTION_DIAL to AgentCallLauncher.LINPHONE_PACKAGE,
                Intent.ACTION_CALL to AgentCallLauncher.LINPHONE_PACKAGE,
                Intent.ACTION_DIAL to null,
                Intent.ACTION_CALL to null
            ),
            withLinphone.map { it.action to it.packageName }
        )
    }

    @Test
    fun voiceCallCommandMatcher_matchesCrossScriptPhoneticNamesAndNaturalGreekPhrases() {
        val crossScriptCases = listOf(
            "Κάλεσε τη Νόβα" to "Nova",
            "Πάρε τη Νόβα τηλέφωνο" to "Nova",
            "Κάνε κλήση στη Νόβα" to "Nova",
            "Ξεκίνα κλήση με τη Νόβα" to "Nova",
            "Κάλεσε τη Νόβα τώρα" to "Nova",
            "Κάλεσε τον Κόντεξ" to "Codex",
            "Στείλε κλήση στον Κόντεξ" to "Codex",
            "Πάρε την Άλφα τηλέφωνο" to "Alpha",
            "Κάνε μια κλήση στην Άλφα" to "Alpha",
            "Κάλεσε τη Φαίδρα" to "Phaedra",
            "Πάρε τη Φαίδρα τηλέφωνο" to "Phaedra",
            "Κάλεσε το Ζέφυρ" to "Zephyr",
            "Call Zephyr now" to "Zephyr",
            "Dial Nova" to "Nova"
        )
        for ((phrase, profile) in crossScriptCases) {
            assertEquals(
                "Expected OUTGOING_CALL for '$phrase' with profile '$profile'",
                VoiceCallCommandKind.OUTGOING_CALL,
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = profile)
            )
        }

        val genericOutgoing = listOf(
            "Κάνε μια κλήση",
            "Πραγματοποίησε κλήση",
            "Κάνε κλήση τώρα",
            "Κάλεσε τον agent τώρα",
            "Κάνε κλήση στη βοηθό",
            "Start a call",
            "Place a call"
        )
        for (phrase in genericOutgoing) {
            assertEquals(
                "Expected OUTGOING_CALL for '$phrase'",
                VoiceCallCommandKind.OUTGOING_CALL,
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = "Nova")
            )
        }

        val mustNotMatch = listOf(
            "Πάρε τηλέφωνο τον Γιάννη και πες του χρόνια πολλά",
            "Κάλεσε τη Μαρία",
            "Κάλεσε τη Νόβα και ρώτησέ την για τον καιρό",
            "Κάλεσέ με αύριο στις 9"
        )
        for (phrase in mustNotMatch) {
            assertNull(
                "Expected NO match for '$phrase'",
                VoiceCallCommandMatcher.matchCommand(phrase, activeProfileName = "Nova")
            )
        }
    }
}
