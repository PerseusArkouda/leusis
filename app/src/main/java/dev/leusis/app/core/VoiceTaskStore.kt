package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@Serializable
data class VoiceTask(
    val id: String,
    val profileId: String,
    val profileName: String,
    val kind: String = "task",
    val message: String,
    val context: String = "",
    val status: String = "pending",
    val reply: String = "",
    val sessionId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

object VoiceTaskStore {
    private const val FILE_NAME = "leusis_tasks.json"
    private const val MAX_TASKS = 100

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val lock = Any()
    @Volatile private var storageFile: File? = null
    @Volatile private var initialized = false

    private val _tasks = MutableStateFlow<List<VoiceTask>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val taskArrived = MutableSharedFlow<VoiceTask>(extraBufferCapacity = 32)
    private val activeLiveWaiters = ConcurrentHashMap<String, CompletableDeferred<VoiceTask>>()
    private val activePollers = CopyOnWriteArrayList<String>()

    fun hasActivePoller(profileId: String, profileName: String): Boolean {
        val normId = profileId.trim().lowercase(Locale.ROOT)
        val normName = profileName.trim().lowercase(Locale.ROOT)
        return activePollers.any { filter ->
            filter.isEmpty() || normId.contains(filter) || normName.contains(filter)
        }
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            storageFile = file
            if (file.exists()) {
                try {
                    val decoded = json.decodeFromString<List<VoiceTask>>(file.readText(Charsets.UTF_8))
                    _tasks.value = decoded.take(MAX_TASKS)
                } catch (_: Exception) {
                    _tasks.value = emptyList()
                }
            }
            initialized = true
        }
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(_tasks.value), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(_tasks.value), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun matchesProfile(task: VoiceTask, profileFilter: String?): Boolean {
        val filter = profileFilter?.trim().orEmpty().lowercase(Locale.ROOT)
        if (filter.isEmpty()) return true
        return task.profileName.lowercase(Locale.ROOT).contains(filter) ||
            task.profileId.lowercase(Locale.ROOT).contains(filter)
    }

    fun enqueue(
        profileId: String,
        profileName: String,
        kind: String = "task",
        message: String,
        context: String = "",
        sessionId: String = ""
    ): VoiceTask {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString().replace("-", "").take(8)
        val task = VoiceTask(
            id = id,
            profileId = profileId.trim(),
            profileName = profileName.trim().ifEmpty { "Agent" },
            kind = kind.trim().lowercase(Locale.ROOT).ifEmpty { "task" },
            message = message.trim(),
            context = context.trim(),
            status = "pending",
            reply = "",
            sessionId = sessionId,
            createdAt = now,
            updatedAt = now
        )
        synchronized(lock) {
            _tasks.value = (listOf(task) + _tasks.value).take(MAX_TASKS)
            persistLocked()
        }
        taskArrived.tryEmit(task)
        LeusisState.log("Voice task queued [$id] for ${task.profileName}")
        return task
    }

    private fun claimNextPending(profileFilter: String?): VoiceTask? {
        synchronized(lock) {
            val candidate = _tasks.value
                .filter { it.status == "pending" && matchesProfile(it, profileFilter) }
                .minByOrNull { it.createdAt } ?: return null
            val claimed = candidate.copy(status = "in_progress", updatedAt = System.currentTimeMillis())
            _tasks.value = _tasks.value.map { if (it.id == claimed.id) claimed else it }
            persistLocked()
            return claimed
        }
    }

    suspend fun waitForNextTask(
        profileFilter: String? = null,
        timeoutMs: Long = 30_000L
    ): VoiceTask? {
        claimNextPending(profileFilter)?.let { return it }
        val filterKey = profileFilter?.trim().orEmpty().lowercase(Locale.ROOT)
        activePollers.add(filterKey)
        return try {
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    taskArrived.first { matchesProfile(it, profileFilter) }
                    claimNextPending(profileFilter)?.let { return@withTimeoutOrNull it }
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
        } finally {
            activePollers.remove(filterKey)
        }
    }

    suspend fun awaitCompletion(taskId: String, timeoutMs: Long = 9_000L): VoiceTask? {
        val current = _tasks.value.firstOrNull { it.id == taskId }
        if (current != null && (current.status == "completed" || current.status == "failed")) {
            return current
        }
        val waiter = activeLiveWaiters.computeIfAbsent(taskId) { CompletableDeferred() }
        return try {
            withTimeoutOrNull(timeoutMs) {
                waiter.await()
            }
        } finally {
            activeLiveWaiters.remove(taskId, waiter)
        }
    }

    fun isAwaitingLiveCompletion(taskId: String): Boolean {
        val waiter = activeLiveWaiters[taskId] ?: return false
        return !waiter.isCompleted
    }

    fun completeTask(id: String, reply: String, failed: Boolean = false): VoiceTask? {
        val trimmedId = id.trim()
        val updated: VoiceTask? = synchronized(lock) {
            var found: VoiceTask? = null
            _tasks.value = _tasks.value.map { existing ->
                if (existing.id == trimmedId) {
                    val next = existing.copy(
                        status = if (failed) "failed" else "completed",
                        reply = reply.trim(),
                        updatedAt = System.currentTimeMillis()
                    )
                    found = next
                    next
                } else existing
            }
            if (found != null) persistLocked()
            found
        }
        if (updated != null) {
            activeLiveWaiters.remove(trimmedId)?.complete(updated)
            LeusisState.log("Voice task [$trimmedId] ${updated.status}")
        }
        return updated
    }

    fun listTasks(
        statusFilter: String? = null,
        profileFilter: String? = null,
        limit: Int = 20
    ): List<VoiceTask> {
        val normStatus = statusFilter?.trim().orEmpty().lowercase(Locale.ROOT)
        return _tasks.value
            .asSequence()
            .filter { normStatus.isEmpty() || it.status.lowercase(Locale.ROOT) == normStatus }
            .filter { matchesProfile(it, profileFilter) }
            .take(limit.coerceIn(1, 50))
            .toList()
    }

    fun deleteTask(id: String): Boolean {
        val removed = synchronized(lock) {
            val before = _tasks.value.size
            _tasks.value = _tasks.value.filterNot { it.id == id }
            val changed = _tasks.value.size != before
            if (changed) persistLocked()
            changed
        }
        if (removed) {
            activeLiveWaiters.remove(id)?.cancel()
        }
        return removed
    }

    fun clearCompleted(): Int {
        return synchronized(lock) {
            val before = _tasks.value.size
            _tasks.value = _tasks.value.filterNot { it.status == "completed" || it.status == "failed" }
            val count = before - _tasks.value.size
            if (count > 0) persistLocked()
            count
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            _tasks.value = emptyList()
            storageFile = null
            initialized = false
        }
        activeLiveWaiters.values.forEach { it.cancel() }
        activeLiveWaiters.clear()
        activePollers.clear()
    }
}
