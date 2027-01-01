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

sealed class CallRoute {
    data class ExternalUri(val parsed: ParsedCallUri) : CallRoute()
    data object GeminiLive : CallRoute()
    data class InvalidCallUri(val message: String) : CallRoute()
    data object None : CallRoute()
}

object AgentCallRouter {
    /**
     * Resolves how a direct call for the active profile should be placed.
     * A per-profile Call URI (SIP/TEL) always takes precedence over the global Gemini Live API key.
     */
    fun resolve(activeCallUri: String, geminiKeyConfigured: Boolean): CallRoute {
        val trimmed = activeCallUri.trim()
        if (trimmed.isNotEmpty()) {
            return CallUriHelper.normalize(trimmed).fold(
                onSuccess = { CallRoute.ExternalUri(it) },
                onFailure = { CallRoute.InvalidCallUri(it.message ?: "Invalid call URI") }
            )
        }
        return if (geminiKeyConfigured) CallRoute.GeminiLive else CallRoute.None
    }
}

object VoiceCallCommandMatcher {
    private val nonWordRegex = Regex("[^\\p{L}\\p{N}]+")

    private val inboundRingPhrases = setOf(
        "καλεσε με",
        "καλεσε με τωρα",
        "παρε με",
        "παρε με τωρα",
        "παρε με τηλεφωνο",
        "παρε με τηλεφωνο τωρα",
        "παρε με ενα τηλεφωνο",
        "call me",
        "call me now",
        "ring me",
        "ring me now",
        "phone me",
        "phone me now"
    )

    private val outgoingCallPhrases = setOf(
        "καλεσε τον agent",
        "καλεσε τον βοηθο",
        "καλεσε τη βοηθο",
        "καλεσε την βοηθο",
        "κανε κληση",
        "κανε μια κληση",
        "πραγματοποιησε κληση",
        "πραγματοποιησε μια κληση",
        "θελω να κανω κληση",
        "θελω κληση",
        "στειλε κληση",
        "παρε κληση",
        "ξεκινα κληση",
        "ανοιξε κληση",
        "κληση agent",
        "κληση στον agent",
        "στειλε κληση στον agent",
        "κανε κληση στον agent",
        "κανε κληση στον βοηθο",
        "κανε κληση στη βοηθο",
        "κανε κληση στην βοηθο",
        "στειλε κληση στον βοηθο",
        "στειλε κληση στη βοηθο",
        "στειλε κληση στην βοηθο",
        "παρε τηλεφωνο τον agent",
        "παρε τον agent τηλεφωνο",
        "παρε τηλεφωνο τον βοηθο",
        "παρε τον βοηθο τηλεφωνο",
        "παρε τη βοηθο τηλεφωνο",
        "παρε την βοηθο τηλεφωνο",
        "call agent",
        "call my agent",
        "call the agent",
        "call assistant",
        "call my assistant",
        "call the assistant",
        "dial agent",
        "dial my agent",
        "phone agent",
        "phone my agent",
        "start call",
        "start a call",
        "make a call",
        "place a call",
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

    private val greekCallPrepositions = listOf(
        "με την ", "με τη ", "με τον ", "με το ", "με ",
        "στην ", "στη ", "στον ", "στο "
    )

    private val greekArticles = listOf("την ", "τη ", "τον ", "το ")

    private val greekCallVerbPrefixes = listOf(
        "πραγματοποιησε μια κληση ",
        "πραγματοποιησε κληση ",
        "κανε μια κληση ",
        "κανε κληση ",
        "στειλε κληση ",
        "ξεκινα κληση ",
        "ανοιξε κληση ",
        "κληση "
    )

    private val englishCallPrefixes = listOf(
        "start a call with ",
        "start call with ",
        "make a call to ",
        "place a call to ",
        "send a call to ",
        "call ",
        "dial ",
        "phone ",
        "ring "
    )

    private fun normalizePhrase(raw: String): String {
        return TextUtils.stripAccents(raw)
            .replace('ς', 'σ')
            .split(nonWordRegex)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }

    private fun stripTrailingNow(phrase: String): String {
        return when {
            phrase.endsWith(" τωρα") -> phrase.removeSuffix(" τωρα").trim()
            phrase.endsWith(" now") -> phrase.removeSuffix(" now").trim()
            else -> phrase
        }
    }

    internal fun phoneticKey(raw: String): String {
        val compact = normalizePhrase(raw).replace(" ", "")
        if (compact.isEmpty()) return ""
        val sb = StringBuilder(compact.length)
        var i = 0
        while (i < compact.length) {
            val c = compact[i]
            val next = if (i + 1 < compact.length) compact[i + 1] else '\u0000'
            val pair = if (next != '\u0000') "$c$next" else ""
            val digraph = when (pair) {
                // Greek digraphs
                "αι" -> "e"
                "ει", "οι", "υι" -> "i"
                "ου" -> "u"
                "αυ" -> "av"
                "ευ" -> "ev"
                "μπ" -> "b"
                "ντ" -> "d"
                "γκ", "γγ" -> "g"
                "τζ" -> "tz"
                "τσ" -> "ts"
                // Latin digraphs
                "ae" -> "e"
                "ph" -> "f"
                "th" -> "th"
                "ch" -> "h"
                "sh" -> "s"
                "ck" -> "k"
                "nt" -> "d"
                "ee", "ea", "ie", "ei" -> "i"
                "ou", "oo" -> "u"
                "au" -> "av"
                "eu" -> "ev"
                else -> null
            }
            if (digraph != null) {
                sb.append(digraph)
                i += 2
                continue
            }
            val single = when (c) {
                // Greek letters
                'α' -> "a"
                'β' -> "v"
                'γ' -> "g"
                'δ' -> "d"
                'ε' -> "e"
                'ζ' -> "z"
                'η', 'ι', 'υ' -> "i"
                'θ' -> "th"
                'κ' -> "k"
                'λ' -> "l"
                'μ' -> "m"
                'ν' -> "n"
                'ξ' -> "ks"
                'ο', 'ω' -> "o"
                'π' -> "p"
                'ρ' -> "r"
                'σ' -> "s"
                'τ' -> "t"
                'φ' -> "f"
                'χ' -> "h"
                'ψ' -> "ps"
                // Latin letters
                'c', 'q' -> "k"
                'x' -> "ks"
                'y' -> "i"
                'w' -> "v"
                'j' -> "tz"
                else -> c.toString()
            }
            sb.append(single)
            i += 1
        }
        val collapsed = StringBuilder(sb.length)
        for (ch in sb) {
            if (collapsed.isEmpty() || collapsed[collapsed.length - 1] != ch) {
                collapsed.append(ch)
            }
        }
        return collapsed.toString()
    }

    private fun stripOptionalPrefix(text: String, prefixes: List<String>): String {
        for (p in prefixes) {
            if (text.startsWith(p)) return text.removePrefix(p).trim()
        }
        return text.trim()
    }

    private fun extractProfileCallTarget(normalized: String): String? {
        for (prefix in greekCallVerbPrefixes) {
            if (normalized.startsWith(prefix)) {
                val rest = normalized.removePrefix(prefix).trim()
                val target = stripOptionalPrefix(rest, greekCallPrepositions)
                if (target.isNotEmpty()) return target
            }
        }
        val greekPhonePrefixes = listOf("παρε ενα τηλεφωνο ", "παρε τηλεφωνο ")
        for (prefix in greekPhonePrefixes) {
            if (normalized.startsWith(prefix)) {
                val rest = normalized.removePrefix(prefix).trim()
                val target = stripOptionalPrefix(rest, greekArticles)
                if (target.isNotEmpty()) return target
            }
        }
        if (normalized.startsWith("καλεσε ")) {
            val rest = normalized.removePrefix("καλεσε ").trim()
            val noTrail = rest.removeSuffix(" τηλεφωνο").trim()
            val target = stripOptionalPrefix(noTrail, greekArticles)
            if (target.isNotEmpty()) return target
        }
        if (normalized.startsWith("παρε ")) {
            val rest = normalized.removePrefix("παρε ").trim()
            val noTrail = rest.removeSuffix(" τηλεφωνο").trim()
            val target = stripOptionalPrefix(noTrail, greekArticles)
            if (target.isNotEmpty()) return target
        }
        for (prefix in englishCallPrefixes) {
            if (normalized.startsWith(prefix)) {
                val rest = normalized.removePrefix(prefix).trim()
                val target = stripOptionalPrefix(rest, listOf("the ", "my "))
                if (target.isNotEmpty()) return target
            }
        }
        return null
    }

    fun matchCommand(transcript: String, activeProfileName: String = ""): VoiceCallCommandKind? {
        val normalized = normalizePhrase(transcript)
        if (normalized.isEmpty()) return null
        if (normalized in inboundRingPhrases) return VoiceCallCommandKind.INBOUND_RING
        val withoutNow = stripTrailingNow(normalized)
        if (normalized in outgoingCallPhrases || withoutNow in outgoingCallPhrases) {
            return VoiceCallCommandKind.OUTGOING_CALL
        }

        val normName = normalizePhrase(activeProfileName)
        if (normName.isNotEmpty()) {
            val target = extractProfileCallTarget(withoutNow) ?: return null
            val targetCollapsed = target.replace(" ", "")
            val profileCollapsed = normName.replace(" ", "")

            val exactVariants = buildSet {
                add(normName)
                add(profileCollapsed)
                if (profileCollapsed == "antigravity") {
                    addAll(antigravityAliases)
                }
            }
            if (target in exactVariants || targetCollapsed in exactVariants) {
                return VoiceCallCommandKind.OUTGOING_CALL
            }

            val profilePhonetic = phoneticKey(normName)
            if (profilePhonetic.length >= 3 && phoneticKey(target) == profilePhonetic) {
                return VoiceCallCommandKind.OUTGOING_CALL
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
