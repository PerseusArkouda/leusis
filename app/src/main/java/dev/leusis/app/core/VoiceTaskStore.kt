package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class WatcherStatus {
    NEVER_CONNECTED, ONLINE, OFFLINE
}

data class WatcherConnectionState(
    val status: WatcherStatus = WatcherStatus.NEVER_CONNECTED,
    val lastProfile: String = "",
    val lastSeenMs: Long = 0L,
    val offlineSinceMs: Long = 0L,
    val activePollers: Int = 0
)

sealed class WatcherAlertEvent {
    data class WentOffline(val profileLabel: String, val lastSeenMs: Long) : WatcherAlertEvent()
    data class BackOnline(val profileLabel: String, val offlineDurationMs: Long) : WatcherAlertEvent()
}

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
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var storageFile: File? = null
    @Volatile private var initialized = false
    @Volatile internal var offlineGraceMs: Long = 25_000L
    @Volatile internal var inProgressGraceMs: Long = 360_000L
    private var offlineCheckJob: Job? = null

    private val _tasks = MutableStateFlow<List<VoiceTask>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val _watcherState = MutableStateFlow(WatcherConnectionState())
    val watcherState = _watcherState.asStateFlow()

    private val _watcherEvents = MutableSharedFlow<WatcherAlertEvent>(extraBufferCapacity = 16)
    val watcherEvents = _watcherEvents.asSharedFlow()

    private val taskArrived = MutableSharedFlow<VoiceTask>(extraBufferCapacity = 32)
    private val activeLiveWaiters = ConcurrentHashMap<String, CompletableDeferred<VoiceTask>>()
    private val activePollers = CopyOnWriteArrayList<String>()

    private fun resolveWatcherLabel(profileFilter: String?): String {
        val cleaned = profileFilter?.trim().orEmpty()
        if (cleaned.isNotEmpty()) return cleaned
        val prev = _watcherState.value.lastProfile
        if (prev.isNotEmpty()) return prev
        return LeusisState.getActiveProfile()?.name?.takeIf { it.isNotBlank() } ?: "PC Watcher"
    }

    private fun markWatcherOnline(profileFilter: String?) {
        val now = System.currentTimeMillis()
        var backOnlineEvent: WatcherAlertEvent.BackOnline? = null
        synchronized(lock) {
            offlineCheckJob?.cancel()
            offlineCheckJob = null
            val prev = _watcherState.value
            val label = resolveWatcherLabel(profileFilter)
            if (prev.status == WatcherStatus.OFFLINE) {
                val offlineDuration = if (prev.offlineSinceMs > 0L) {
                    (now - prev.offlineSinceMs).coerceAtLeast(0L)
                } else 0L
                backOnlineEvent = WatcherAlertEvent.BackOnline(label, offlineDuration)
            }
            _watcherState.value = WatcherConnectionState(
                status = WatcherStatus.ONLINE,
                lastProfile = label,
                lastSeenMs = now,
                offlineSinceMs = 0L,
                activePollers = activePollers.size
            )
        }
        backOnlineEvent?.let { evt ->
            _watcherEvents.tryEmit(evt)
            LeusisState.log("Watcher back online (${evt.profileLabel})")
        }
    }

    private fun scheduleOfflineCheckIfNeeded() {
        synchronized(lock) {
            val current = _watcherState.value
            _watcherState.value = current.copy(activePollers = activePollers.size)
            if (activePollers.isNotEmpty() || current.status != WatcherStatus.ONLINE) {
                return
            }
            offlineCheckJob?.cancel()
            offlineCheckJob = watcherScope.launch {
                val grace = offlineGraceMs.coerceAtLeast(50L)
                delay(grace)
                while (true) {
                    var waitMoreMs = 0L
                    var wentOfflineEvent: WatcherAlertEvent.WentOffline? = null
                    synchronized(lock) {
                        val state = _watcherState.value
                        if (activePollers.isNotEmpty() || state.status != WatcherStatus.ONLINE) {
                            return@launch
                        }
                        val now = System.currentTimeMillis()
                        val inProgressLimit = inProgressGraceMs.coerceAtLeast(grace)
                        val activeTask = _tasks.value.firstOrNull {
                            it.status == "in_progress" && (now - it.updatedAt) < inProgressLimit
                        }
                        if (activeTask != null) {
                            val remaining = inProgressLimit - (now - activeTask.updatedAt)
                            waitMoreMs = minOf(grace, remaining.coerceAtLeast(50L))
                        } else {
                            val label = state.lastProfile.ifEmpty { "PC Watcher" }
                            _watcherState.value = state.copy(
                                status = WatcherStatus.OFFLINE,
                                offlineSinceMs = now,
                                activePollers = 0
                            )
                            wentOfflineEvent = WatcherAlertEvent.WentOffline(label, state.lastSeenMs)
                            offlineCheckJob = null
                        }
                    }
                    if (wentOfflineEvent != null) {
                        _watcherEvents.tryEmit(wentOfflineEvent!!)
                        LeusisState.log("Watcher offline (${wentOfflineEvent!!.profileLabel})")
                        return@launch
                    }
                    delay(waitMoreMs)
                }
            }
        }
    }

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
        markWatcherOnline(profileFilter)
        claimNextPending(profileFilter)?.let {
            scheduleOfflineCheckIfNeeded()
            return it
        }
        val filterKey = profileFilter?.trim().orEmpty().lowercase(Locale.ROOT)
        activePollers.add(filterKey)
        markWatcherOnline(profileFilter)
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
            scheduleOfflineCheckIfNeeded()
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
            if (_watcherState.value.status != WatcherStatus.NEVER_CONNECTED) {
                markWatcherOnline(updated.profileName)
                scheduleOfflineCheckIfNeeded()
            }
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
            offlineCheckJob?.cancel()
            offlineCheckJob = null
            _tasks.value = emptyList()
            _watcherState.value = WatcherConnectionState()
            storageFile = null
            initialized = false
            offlineGraceMs = 25_000L
            inProgressGraceMs = 360_000L
        }
        activeLiveWaiters.values.forEach { it.cancel() }
        activeLiveWaiters.clear()
        activePollers.clear()
    }
}
