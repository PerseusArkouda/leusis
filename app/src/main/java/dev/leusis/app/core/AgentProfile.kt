package dev.leusis.app.core

import kotlinx.serialization.Serializable

@Serializable
enum class ProfileClientType(
    val displayLabel: String,
    val configTarget: String
) {
    ANTIGRAVITY("Antigravity", "~/.gemini/config/mcp_config.json"),
    CODEX("Codex", "~/.codex/config.toml"),
    CLAUDE_CODE("Claude Code", "claude mcp add CLI"),
    CURSOR("Cursor", "~/.cursor/mcp.json"),
    GENERIC_HTTP("HTTP", "JSON mcpServers")
}

enum class SetupPlatform(val label: String) {
    WINDOWS("Win"),
    UNIX("Mac/Linux")
}

@Serializable
data class AgentProfile(
    val id: String,
    val name: String,
    val clientType: ProfileClientType = ProfileClientType.GENERIC_HTTP,
    val webhookUrl: String = "",
    val webhookAuth: String = "",
    val ttsEnabled: Boolean = true,
    val subtitlesEnabled: Boolean = true,
    val callUri: String = ""
)

enum class CallScheme(val badge: String) {
    SIP("SIP"),
    TEL("TEL")
}

data class ParsedCallUri(
    val normalizedUri: String,
    val scheme: CallScheme,
    val displayTarget: String
)

object CallUriHelper {
    private val phoneStripRegex = Regex("""[\s\-().]""")
    private val phoneValidRegex = Regex("""^\+?[0-9*#]+$""")

    fun normalize(raw: String): Result<ParsedCallUri> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a SIP address or phone number"))
        }
        if (trimmed.any { it == '\r' || it == '\n' || it == '\t' }) {
            return Result.failure(IllegalArgumentException("Call address cannot contain line breaks"))
        }

        val lower = trimmed.lowercase()
        if (lower.startsWith("sip:") || lower.startsWith("sips:")) {
            val colonIdx = trimmed.indexOf(':')
            val scheme = trimmed.substring(0, colonIdx).lowercase()
            val target = trimmed.substring(colonIdx + 1).trim()
            if (target.isEmpty() || target.any { it.isWhitespace() } || target.none { it.isLetterOrDigit() }) {
                return Result.failure(IllegalArgumentException("Invalid SIP URI (expected sip:user@host)"))
            }
            return Result.success(ParsedCallUri("$scheme:$target", CallScheme.SIP, target))
        }

        if (lower.startsWith("tel:")) {
            val rawNumber = trimmed.substring(4).trim()
            val cleaned = rawNumber.replace(phoneStripRegex, "")
            val digitCount = cleaned.count { it.isDigit() }
            if (!phoneValidRegex.matches(cleaned) || digitCount < 3) {
                return Result.failure(IllegalArgumentException("Invalid phone number"))
            }
            return Result.success(ParsedCallUri("tel:$cleaned", CallScheme.TEL, cleaned))
        }

        val colonIdx = trimmed.indexOf(':')
        val atIdx = trimmed.indexOf('@')
        if (trimmed.contains("://") || (colonIdx >= 0 && (atIdx < 0 || colonIdx < atIdx))) {
            return Result.failure(IllegalArgumentException("Only sip:, sips:, or phone numbers (tel:) are supported"))
        }

        if (atIdx >= 0 && trimmed.none { it.isWhitespace() }) {
            val user = trimmed.substring(0, atIdx)
            val host = trimmed.substring(atIdx + 1)
            if (user.isNotBlank() && host.isNotBlank() && host.any { it.isLetterOrDigit() }) {
                return Result.success(ParsedCallUri("sip:$trimmed", CallScheme.SIP, trimmed))
            }
            return Result.failure(IllegalArgumentException("Invalid SIP address (expected user@host)"))
        }

        val cleaned = trimmed.replace(phoneStripRegex, "")
        val digitCount = cleaned.count { it.isDigit() }
        if (phoneValidRegex.matches(cleaned) && digitCount >= 3) {
            return Result.success(ParsedCallUri("tel:$cleaned", CallScheme.TEL, cleaned))
        }

        return Result.failure(IllegalArgumentException("Use sip:user@host or a phone number (e.g. +30...)"))
    }
}

enum class VoiceCallCommandKind {
    INBOUND_RING,
    OUTGOING_CALL
}

object VoiceCallCommandMatcher {
    private val nonWordRegex = Regex("[^\\p{L}\\p{N}]+")

    private val inboundRingPhrases = setOf(
        "καλεσε με",
        "καλεσε με τωρα",
        "παρε με",
        "παρε με τηλεφωνο",
        "παρε με ενα τηλεφωνο",
        "call me",
        "call me now",
        "ring me",
        "phone me"
    )

    private val outgoingCallPhrases = setOf(
        "καλεσε τον agent",
        "καλεσε τον βοηθο",
        "καλεσε τη βοηθο",
        "κανε κληση",
        "στειλε κληση",
        "παρε κληση",
        "ξεκινα κληση",
        "ανοιξε κληση",
        "κληση agent",
        "κληση στον agent",
        "στειλε κληση στον agent",
        "κανε κληση στον agent",
        "call agent",
        "call my agent",
        "call the agent",
        "call assistant",
        "call my assistant",
        "start call",
        "make a call",
        "send a call"
    )

    private val antigravityAliases = listOf(
        "antigravity",
        "anti gravity",
        "αντιγκραβιτι",
        "αντιγραβιτι",
        "αντι γκραβιτι",
        "αντι γραβιτι",
        "αντιγκραβιτυ",
        "αντιγραβιτυ"
    )

    private fun normalizePhrase(raw: String): String {
        return TextUtils.stripAccents(raw)
            .replace('ς', 'σ')
            .split(nonWordRegex)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }

    fun matchCommand(transcript: String, activeProfileName: String = ""): VoiceCallCommandKind? {
        val normalized = normalizePhrase(transcript)
        if (normalized.isEmpty()) return null
        if (normalized in inboundRingPhrases) return VoiceCallCommandKind.INBOUND_RING
        if (normalized in outgoingCallPhrases) return VoiceCallCommandKind.OUTGOING_CALL

        val normName = normalizePhrase(activeProfileName)
        if (normName.isNotEmpty()) {
            val nameVariants = buildSet {
                add(normName)
                val collapsed = normName.replace(" ", "")
                add(collapsed)
                if (collapsed == "antigravity") {
                    addAll(antigravityAliases)
                }
            }
            for (v in nameVariants) {
                val profilePhrases = setOf(
                    "call $v",
                    "καλεσε $v",
                    "καλεσε την $v",
                    "καλεσε τον $v",
                    "καλεσε το $v",
                    "παρε $v",
                    "παρε την $v",
                    "παρε τον $v",
                    "παρε το $v",
                    "παρε τηλεφωνο $v",
                    "παρε τηλεφωνο την $v",
                    "παρε τηλεφωνο τον $v",
                    "στειλε κληση $v",
                    "στειλε κληση στην $v",
                    "στειλε κληση στον $v",
                    "στειλε κληση στο $v",
                    "κανε κληση $v",
                    "κανε κληση στην $v",
                    "κανε κληση στον $v",
                    "κανε κληση στο $v",
                    "κληση $v",
                    "κληση στην $v",
                    "κληση στον $v",
                    "κληση στο $v"
                )
                if (normalized in profilePhrases) return VoiceCallCommandKind.OUTGOING_CALL
            }
        }
        return null
    }

    fun isDirectCallCommand(transcript: String, activeProfileName: String = ""): Boolean {
        return matchCommand(transcript, activeProfileName) != null
    }
}

object ProfileConfigFormatter {
    fun supportsOneLinePlatformToggle(type: ProfileClientType): Boolean {
        return type == ProfileClientType.ANTIGRAVITY ||
            type == ProfileClientType.CODEX ||
            type == ProfileClientType.CURSOR
    }

    fun formatMcpConfig(profile: AgentProfile, endpointUrl: String, token: String): String {
        return when (profile.clientType) {
            ProfileClientType.CODEX -> """
                [mcp_servers.leusis]
                url = "$endpointUrl"
                http_headers = { Authorization = "Bearer $token" }
            """.trimIndent()

            ProfileClientType.CLAUDE_CODE ->
                """claude mcp add --transport http leusis $endpointUrl --header "Authorization: Bearer $token""""

            ProfileClientType.ANTIGRAVITY,
            ProfileClientType.CURSOR,
            ProfileClientType.GENERIC_HTTP -> """
                {
                  "mcpServers": {
                    "leusis": {
                      "url": "$endpointUrl",
                      "headers": {
                        "Authorization": "Bearer $token"
                      }
                    }
                  }
                }
            """.trimIndent()
        }
    }

    fun formatOneLineSetup(
        profile: AgentProfile,
        endpointUrl: String,
        token: String,
        platform: SetupPlatform
    ): String {
        return when (profile.clientType) {
            ProfileClientType.CLAUDE_CODE ->
                """claude mcp add --transport http leusis $endpointUrl --header "Authorization: Bearer $token""""

            ProfileClientType.ANTIGRAVITY -> formatJsonMergeOneLiner(
                label = "Antigravity",
                winRelPath = """\.gemini\config\mcp_config.json""",
                unixPath = "~/.gemini/config/mcp_config.json",
                endpointUrl = endpointUrl,
                token = token,
                platform = platform
            )

            ProfileClientType.CURSOR -> formatJsonMergeOneLiner(
                label = "Cursor",
                winRelPath = """\.cursor\mcp.json""",
                unixPath = "~/.cursor/mcp.json",
                endpointUrl = endpointUrl,
                token = token,
                platform = platform
            )

            ProfileClientType.CODEX -> formatCodexOneLiner(
                endpointUrl = endpointUrl,
                token = token,
                platform = platform
            )

            ProfileClientType.GENERIC_HTTP -> formatMcpConfig(profile, endpointUrl, token)
        }
    }

    private fun formatJsonMergeOneLiner(
        label: String,
        winRelPath: String,
        unixPath: String,
        endpointUrl: String,
        token: String,
        platform: SetupPlatform
    ): String {
        return when (platform) {
            SetupPlatform.WINDOWS ->
                """${'$'}p="${'$'}env:USERPROFILE$winRelPath"; New-Item -ItemType Directory -Force -Path (Split-Path ${'$'}p)|Out-Null; ${'$'}c=if(Test-Path ${'$'}p){Get-Content ${'$'}p -Raw|ConvertFrom-Json}else{[pscustomobject]@{}}; if(-not ${'$'}c.mcpServers){${'$'}c|Add-Member -NotePropertyName mcpServers -NotePropertyValue ([pscustomobject]@{})}; ${'$'}c.mcpServers|Add-Member -Force -NotePropertyName leusis -NotePropertyValue ([pscustomobject]@{url="$endpointUrl";headers=[pscustomobject]@{Authorization="Bearer $token"}}); ${'$'}c|ConvertTo-Json -Depth 10|Set-Content ${'$'}p -Encoding UTF8; Write-Host "Leusis configured for $label!""""

            SetupPlatform.UNIX ->
                """python3 -c 'import json,os; p=os.path.expanduser("$unixPath"); os.makedirs(os.path.dirname(p),exist_ok=True); d=json.load(open(p)) if os.path.exists(p) else {}; d.setdefault("mcpServers",{})["leusis"]={"url":"$endpointUrl","headers":{"Authorization":"Bearer $token"}}; json.dump(d,open(p,"w"),indent=2); print("Leusis configured for $label!")'"""
        }
    }

    private fun formatCodexOneLiner(
        endpointUrl: String,
        token: String,
        platform: SetupPlatform
    ): String {
        return when (platform) {
            SetupPlatform.WINDOWS ->
                """${'$'}p="${'$'}env:USERPROFILE\.codex\config.toml"; New-Item -ItemType Directory -Force -Path (Split-Path ${'$'}p)|Out-Null; ${'$'}t=if(Test-Path ${'$'}p){Get-Content ${'$'}p -Raw}else{""}; ${'$'}t=(${'$'}t -replace '(?ms)^\[mcp_servers\.leusis\].*?(?=^\[|\z)','').TrimEnd(); ${'$'}b="`n`n[mcp_servers.leusis]`nurl = `"$endpointUrl`"`nhttp_headers = { Authorization = `"Bearer $token`" }`n"; Set-Content ${'$'}p (${'$'}t+${'$'}b).TrimStart() -Encoding UTF8; Write-Host "Leusis configured for Codex!""""

            SetupPlatform.UNIX ->
                """python3 -c 'import os,re; p=os.path.expanduser("~/.codex/config.toml"); os.makedirs(os.path.dirname(p),exist_ok=True); t=open(p).read() if os.path.exists(p) else ""; t=re.sub(r"(?ms)^\[mcp_servers\.leusis\].*?(?=^\[|\Z)","",t).rstrip(); b="\n\n[mcp_servers.leusis]\nurl = \"$endpointUrl\"\nhttp_headers = { Authorization = \"Bearer $token\" }\n"; open(p,"w").write((t+b).lstrip()); print("Leusis configured for Codex!")'"""
        }
    }
}
