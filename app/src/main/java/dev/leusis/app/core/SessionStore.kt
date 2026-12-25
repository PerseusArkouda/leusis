package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class SessionEntry(
    val role: String,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class VoiceSession(
    val id: String,
    val profileId: String,
    val profileName: String,
    val type: String,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long = 0L,
    val status: String = "active",
    val summary: String = "",
    val entries: List<SessionEntry> = emptyList(),
    val taskIds: List<String> = emptyList()
)

object SessionStore {
    private const val FILE_NAME = "leusis_sessions.json"
    private const val MAX_SESSIONS = 100
    private const val MAX_ENTRIES_PER_SESSION = 200

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val lock = Any()
    @Volatile private var storageFile: File? = null
    @Volatile private var initialized = false

    private val _sessions = MutableStateFlow<List<VoiceSession>>(emptyList())
    val sessions = _sessions.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            storageFile = file
            if (file.exists()) {
                try {
                    val decoded = json.decodeFromString<List<VoiceSession>>(file.readText(Charsets.UTF_8))
                    val cleaned = decoded.take(MAX_SESSIONS).map { s ->
                        if (s.status == "active") {
                            s.copy(
                                status = "completed",
                                endedAt = if (s.endedAt > 0L) s.endedAt else System.currentTimeMillis(),
                                summary = s.summary.ifBlank { buildAutoSummary(s.entries) }
                            )
                        } else s
                    }
                    _sessions.value = cleaned
                    if (cleaned != decoded) persistLocked()
                } catch (_: Exception) {
                    _sessions.value = emptyList()
                }
            }
            initialized = true
        }
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val content = json.encodeToString(_sessions.value)
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun buildAutoSummary(entries: List<SessionEntry>): String {
        val first = entries.firstOrNull { it.role == "user" }
            ?: entries.firstOrNull { it.role == "assistant" }
            ?: entries.firstOrNull()
        val text = first?.text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return if (text.length > 90) text.take(87) + "…" else text
    }

    fun startSession(
        profileId: String,
        profileName: String,
        type: String
    ): VoiceSession {
        val session = VoiceSession(
            id = UUID.randomUUID().toString().replace("-", "").take(8),
            profileId = profileId.trim(),
            profileName = profileName.trim().ifEmpty { "Agent" },
            type = type.trim().uppercase(),
            startedAt = System.currentTimeMillis(),
            status = "active"
        )
        synchronized(lock) {
            _sessions.value = (listOf(session) + _sessions.value).take(MAX_SESSIONS)
            persistLocked()
        }
        return session
    }

    fun appendEntry(sessionId: String, role: String, text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || sessionId.isBlank()) return
        val entry = SessionEntry(
            role = role.trim().lowercase(),
            text = cleaned,
            timestampMs = System.currentTimeMillis()
        )
        synchronized(lock) {
            var updated = false
            _sessions.value = _sessions.value.map { s ->
                if (s.id == sessionId) {
                    updated = true
                    val nextEntries = (s.entries + entry).takeLast(MAX_ENTRIES_PER_SESSION)
                    val nextSummary = s.summary.ifBlank { buildAutoSummary(nextEntries) }
                    s.copy(entries = nextEntries, summary = nextSummary)
                } else s
            }
            if (updated) persistLocked()
        }
    }

    fun attachTask(sessionId: String, taskId: String) {
        if (sessionId.isBlank() || taskId.isBlank()) return
        synchronized(lock) {
            var updated = false
            _sessions.value = _sessions.value.map { s ->
                if (s.id == sessionId && taskId !in s.taskIds) {
                    updated = true
                    s.copy(taskIds = s.taskIds + taskId)
                } else s
            }
            if (updated) persistLocked()
        }
    }

    fun endSession(
        sessionId: String,
        status: String = "completed",
        summary: String? = null
    ) {
        if (sessionId.isBlank()) return
        synchronized(lock) {
            var updated = false
            _sessions.value = _sessions.value.map { s ->
                if (s.id == sessionId) {
                    updated = true
                    val finalSummary = summary?.trim()?.takeIf { it.isNotEmpty() }
                        ?: s.summary.ifBlank { buildAutoSummary(s.entries) }
                    s.copy(
                        status = status,
                        endedAt = System.currentTimeMillis(),
                        summary = finalSummary
                    )
                } else s
            }
            if (updated) persistLocked()
        }
    }

    fun listSessions(limit: Int = 20, query: String? = null): List<VoiceSession> {
        val normQuery = TextUtils.stripAccents(query?.trim().orEmpty())
        return _sessions.value
            .asSequence()
            .filter { s ->
                if (normQuery.isEmpty()) true
                else {
                    TextUtils.stripAccents(s.profileName).contains(normQuery) ||
                        TextUtils.stripAccents(s.summary).contains(normQuery) ||
                        TextUtils.stripAccents(s.type).contains(normQuery) ||
                        s.entries.any { TextUtils.stripAccents(it.text).contains(normQuery) }
                }
            }
            .take(limit.coerceIn(1, 100))
            .toList()
    }

    fun getSession(id: String): VoiceSession? = _sessions.value.firstOrNull { it.id == id.trim() }

    fun deleteSession(id: String): Boolean {
        return synchronized(lock) {
            val before = _sessions.value.size
            _sessions.value = _sessions.value.filterNot { it.id == id }
            val changed = _sessions.value.size != before
            if (changed) persistLocked()
            changed
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _sessions.value = emptyList()
            persistLocked()
        }
    }

    fun exportJson(): String = json.encodeToString(_sessions.value)

    internal fun resetForTest() {
        synchronized(lock) {
            _sessions.value = emptyList()
            storageFile = null
            initialized = false
        }
    }
}
