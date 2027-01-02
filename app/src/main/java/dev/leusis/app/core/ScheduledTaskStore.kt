package dev.leusis.app.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class ScheduledTask(
    val id: String,
    val profileId: String,
    val profileName: String,
    val action: String, // "ring" | "task"
    val message: String,
    val triggerAtMs: Long,
    val status: String = "scheduled", // "scheduled" | "fired" | "cancelled"
    val createdAt: Long = System.currentTimeMillis()
)

data class ParsedScheduleCommand(
    val delaySec: Long,
    val action: String,
    val message: String,
    val isGreek: Boolean
)

object VoiceScheduleMatcher {
    private val greekRegex = Regex(
        """(παρε με|καλεσε με|παρε με τηλεφωνο|καλεσε με τηλεφωνο|θυμισε μου).*?σε\s+(ενα|εναν|μια|δυο|τρεις|τρια|πεντε|δεκα|\d+)\s*(δευτερολεπτ\w*|λεπτ\w*|ωρ\w*)"""
    )
    private val englishRegex = Regex(
        """(call me|ring me|phone me|remind me).*?in\s+(a|an|one|two|three|five|ten|\d+)\s*(sec\w*|min\w*|hour\w*|hr\w*)"""
    )

    private val numberWords = mapOf(
        "ενα" to 1L,
        "εναν" to 1L,
        "μια" to 1L,
        "a" to 1L,
        "an" to 1L,
        "one" to 1L,
        "δυο" to 2L,
        "two" to 2L,
        "τρεις" to 3L,
        "τρια" to 3L,
        "three" to 3L,
        "πεντε" to 5L,
        "five" to 5L,
        "δεκα" to 10L,
        "ten" to 10L
    )

    fun parse(transcript: String): ParsedScheduleCommand? {
        val raw = transcript.trim()
        if (raw.isEmpty()) return null
        val norm = TextUtils.stripAccents(raw)
            .replace('ς', 'σ')
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}\s]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val greekMatch = greekRegex.find(norm)
        if (greekMatch != null) {
            val amount = parseAmount(greekMatch.groupValues[2]) ?: return null
            val unit = greekMatch.groupValues[3]
            val mult = when {
                unit.startsWith("δευτερολεπτ") -> 1L
                unit.startsWith("λεπτ") -> 60L
                unit.startsWith("ωρ") -> 3600L
                else -> return null
            }
            val delaySec = (amount * mult).coerceIn(5L, 86_400L)
            val msg = extractGreekTail(raw) ?: "Προγραμματισμένη κλήση"
            return ParsedScheduleCommand(delaySec = delaySec, action = "ring", message = msg, isGreek = true)
        }

        val engMatch = englishRegex.find(norm)
        if (engMatch != null) {
            val amount = parseAmount(engMatch.groupValues[2]) ?: return null
            val unit = engMatch.groupValues[3]
            val mult = when {
                unit.startsWith("sec") -> 1L
                unit.startsWith("min") -> 60L
                unit.startsWith("hour") || unit.startsWith("hr") -> 3600L
                else -> return null
            }
            val delaySec = (amount * mult).coerceIn(5L, 86_400L)
            val msg = extractEnglishTail(raw) ?: "Scheduled callback"
            return ParsedScheduleCommand(delaySec = delaySec, action = "ring", message = msg, isGreek = false)
        }

        return null
    }

    private fun parseAmount(token: String): Long? {
        token.toLongOrNull()?.let { return it }
        return numberWords[token]
    }

    private fun extractGreekTail(raw: String): String? {
        val m = Regex("""(?i)(?:^|\s)να\s+(.+)$""").find(raw) ?: return null
        return m.groupValues[1].trim().trimEnd('.', '!', '?').takeIf { it.isNotEmpty() }
    }

    private fun extractEnglishTail(raw: String): String? {
        val m = Regex("""(?i)\bto\s+(.+)$""").find(raw) ?: return null
        return m.groupValues[1].trim().trimEnd('.', '!', '?').takeIf { it.isNotEmpty() }
    }
}

object ScheduledTaskStore {
    private const val FILE_NAME = "leusis_schedules.json"
    private const val MAX_ITEMS = 50
    private const val OVERDUE_GRACE_MS = 120_000L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private var storageFile: File? = null
    private var appContext: Context? = null
    private var initialized = false
    internal var phoneCallActiveChecker: () -> Boolean = {
        ActiveCallGuard.isExternalCallActive(appContext)
    }

    private val _tasks = MutableStateFlow<List<ScheduledTask>>(emptyList())
    val tasks: StateFlow<List<ScheduledTask>> = _tasks.asStateFlow()

    fun init(context: Context) {
        val toSchedule = mutableListOf<ScheduledTask>()
        val toFireNow = mutableListOf<ScheduledTask>()
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext
            val file = File(context.filesDir, FILE_NAME)
            storageFile = file
            val loaded = if (file.exists()) {
                try {
                    json.decodeFromString<List<ScheduledTask>>(file.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val now = System.currentTimeMillis()
            var dirty = false
            val reconciled = loaded.take(MAX_ITEMS).map { task ->
                if (task.status == "scheduled") {
                    when {
                        task.triggerAtMs > now -> {
                            toSchedule.add(task)
                            task
                        }
                        now - task.triggerAtMs <= OVERDUE_GRACE_MS -> {
                            toFireNow.add(task)
                            task
                        }
                        else -> {
                            dirty = true
                            task.copy(status = "cancelled")
                        }
                    }
                } else {
                    task
                }
            }
            _tasks.value = reconciled
            if (dirty) persistLocked()
            initialized = true
        }
        toSchedule.forEach { launchTimer(it) }
        toFireNow.forEach { fireTask(it.id) }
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

    fun schedule(
        delaySec: Long,
        action: String = "ring",
        message: String,
        profileId: String = "",
        profileName: String = ""
    ): ScheduledTask {
        val clampedSec = delaySec.coerceIn(5L, 86_400L)
        val normalizedAction = if (action.trim().lowercase(Locale.ROOT) == "task") "task" else "ring"
        val active = LeusisState.getActiveProfile()
        val resolvedId = profileId.trim().ifEmpty { active?.id.orEmpty() }
        val resolvedName = profileName.trim().ifEmpty { active?.name ?: "Agent" }
        val now = System.currentTimeMillis()
        val task = ScheduledTask(
            id = UUID.randomUUID().toString().replace("-", "").take(8),
            profileId = resolvedId,
            profileName = resolvedName,
            action = normalizedAction,
            message = message.trim().ifEmpty {
                if (normalizedAction == "ring") "Scheduled callback" else "Scheduled task"
            },
            triggerAtMs = now + clampedSec * 1000L,
            status = "scheduled",
            createdAt = now
        )
        synchronized(lock) {
            _tasks.value = (listOf(task) + _tasks.value).take(MAX_ITEMS)
            persistLocked()
        }
        launchTimer(task)
        LeusisState.log("Scheduled [${task.id}] ${task.action} in ${clampedSec}s for ${task.profileName}")
        return task
    }

    private fun launchTimer(task: ScheduledTask) {
        activeJobs.remove(task.id)?.cancel()
        val job = scope.launch {
            val waitMs = (task.triggerAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            fireTask(task.id)
        }
        activeJobs[task.id] = job
    }

    internal fun fireTask(id: String) {
        activeJobs.remove(id)
        val blockedByCall = phoneCallActiveChecker()
        val fired: ScheduledTask = synchronized(lock) {
            val current = _tasks.value.firstOrNull { it.id == id && it.status == "scheduled" } ?: return
            val nextStatus = if (blockedByCall) "blocked" else "fired"
            val updated = current.copy(status = nextStatus)
            _tasks.value = _tasks.value.map { if (it.id == id) updated else it }
            persistLocked()
            updated
        }
        if (blockedByCall) {
            LeusisState.log("Scheduled task blocked (active phone call) [${fired.id}] ${fired.action}: ${fired.message}")
            return
        }
        LeusisState.log("Scheduled task fired [${fired.id}] ${fired.action}: ${fired.message}")
        if (fired.action == "ring") {
            LiveCallBus.controller?.triggerIncomingRing(fired.profileName, fired.message)
        } else {
            VoiceTaskStore.enqueue(
                profileId = fired.profileId,
                profileName = fired.profileName,
                kind = "task",
                message = fired.message
            )
        }
    }

    fun list(includeHistory: Boolean = false): List<ScheduledTask> = synchronized(lock) {
        if (includeHistory) _tasks.value else _tasks.value.filter { it.status == "scheduled" }
    }

    fun cancel(id: String): Boolean {
        val cleaned = id.trim()
        activeJobs.remove(cleaned)?.cancel()
        synchronized(lock) {
            var found = false
            _tasks.value = _tasks.value.map {
                if (it.id == cleaned && it.status == "scheduled") {
                    found = true
                    it.copy(status = "cancelled")
                } else it
            }
            if (found) {
                persistLocked()
                LeusisState.log("Scheduled task cancelled [$cleaned]")
            }
            return found
        }
    }

    fun delete(id: String): Boolean {
        val cleaned = id.trim()
        activeJobs.remove(cleaned)?.cancel()
        synchronized(lock) {
            val next = _tasks.value.filterNot { it.id == cleaned }
            val removed = next.size != _tasks.value.size
            if (removed) {
                _tasks.value = next
                persistLocked()
            }
            return removed
        }
    }

    fun clearFinished(): Int = synchronized(lock) {
        val next = _tasks.value.filter { it.status == "scheduled" }
        val removed = _tasks.value.size - next.size
        if (removed > 0) {
            _tasks.value = next
            persistLocked()
        }
        removed
    }

    fun formatDelayHuman(delaySec: Long, greek: Boolean = false): String {
        val sec = delaySec.coerceAtLeast(1L)
        return when {
            sec % 3600L == 0L -> {
                val h = sec / 3600L
                if (greek) if (h == 1L) "1 ώρα" else "$h ώρες" else "${h}h"
            }
            sec % 60L == 0L -> {
                val m = sec / 60L
                if (greek) if (m == 1L) "1 λεπτό" else "$m λεπτά" else "${m}m"
            }
            else -> {
                if (greek) if (sec == 1L) "1 δευτερόλεπτο" else "$sec δευτερόλεπτα" else "${sec}s"
            }
        }
    }

    fun resetForTest() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        synchronized(lock) {
            _tasks.value = emptyList()
            storageFile = null
            appContext = null
            initialized = false
            phoneCallActiveChecker = { ActiveCallGuard.isExternalCallActive(appContext) }
        }
    }
}
