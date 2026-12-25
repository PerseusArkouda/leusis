package dev.leusis.app.core

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class DevicePlaybook(
    val id: String,
    val title: String,
    val appPackage: String = "*",
    val appVersion: String = "",
    val tags: List<String> = emptyList(),
    val steps: List<String>,
    val quirks: String = "",
    val successCount: Int = 1,
    val failCount: Int = 0,
    val createdAtMs: Long = 0L,
    val lastUsedAtMs: Long = 0L
)

object MemoryStore {
    const val FILE_NAME = "leusis_memory.json"
    const val MAX_PLAYBOOKS = 200
    private const val MAX_QUIRKS_LEN = 400
    private val tokenSplitRegex = Regex("[^\\p{L}\\p{N}._]+")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _playbooks = MutableStateFlow<List<DevicePlaybook>>(emptyList())
    val playbooks = _playbooks.asStateFlow()

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists()) {
            try {
                val raw = file.readText(Charsets.UTF_8)
                val loaded = json.decodeFromString<List<DevicePlaybook>>(raw)
                _playbooks.value = loaded.take(MAX_PLAYBOOKS)
            } catch (e: Exception) {
                LeusisState.log("Memory load error: ${e.message}")
            }
        }
        initialized = true
    }

    fun countForPackage(packageName: String): Int {
        if (packageName.isBlank()) return 0
        return _playbooks.value.count { it.appPackage == packageName }
    }

    fun search(
        query: String = "",
        packageName: String? = null,
        limit: Int = 5
    ): List<DevicePlaybook> {
        val pkgFilter = packageName?.trim().orEmpty()
        val queryTokens = TextUtils.stripAccents(query)
            .split(tokenSplitRegex)
            .filter { it.isNotEmpty() }

        val candidates = _playbooks.value.filter { pb ->
            if (pkgFilter.isEmpty()) true
            else {
                pb.appPackage == pkgFilter ||
                    pb.appPackage == "*" ||
                    pb.quirks.contains(pkgFilter, ignoreCase = true) ||
                    pb.steps.any { it.contains(pkgFilter, ignoreCase = true) }
            }
        }

        val scored = candidates.mapNotNull { pb ->
            val reliability = (pb.successCount + 1.0) / (pb.successCount + pb.failCount + 2.0)
            val exactPkgMatch = pkgFilter.isNotEmpty() && pb.appPackage == pkgFilter
            if (queryTokens.isEmpty()) {
                val base = if (exactPkgMatch) 10.0 else 1.0
                Pair(pb, base * reliability)
            } else {
                val normTitle = TextUtils.stripAccents(pb.title)
                val normTags = pb.tags.map { TextUtils.stripAccents(it) }
                val normQuirks = TextUtils.stripAccents(pb.quirks)
                val normSteps = pb.steps.joinToString(" ") { TextUtils.stripAccents(it) }
                val normPkg = TextUtils.stripAccents(pb.appPackage)

                var matchScore = 0.0
                for (tok in queryTokens) {
                    if (normTitle.contains(tok)) matchScore += 5.0
                    if (normTags.any { it.contains(tok) }) matchScore += 4.0
                    if (normPkg.contains(tok)) matchScore += 3.0
                    if (normQuirks.contains(tok)) matchScore += 2.0
                    if (normSteps.contains(tok)) matchScore += 1.0
                }
                if (matchScore <= 0.0 && !exactPkgMatch) return@mapNotNull null
                val pkgBoost = if (exactPkgMatch) 10.0 else 0.0
                Pair(pb, (matchScore + pkgBoost) * reliability)
            }
        }

        return scored
            .sortedWith(compareByDescending<Pair<DevicePlaybook, Double>> { it.second }
                .thenByDescending { it.first.lastUsedAtMs })
            .take(limit.coerceIn(1, 20))
            .map { it.first }
    }

    @Synchronized
    fun save(
        context: Context?,
        title: String,
        steps: List<String>,
        packageName: String? = null,
        tags: List<String> = emptyList(),
        quirks: String = "",
        id: String? = null
    ): DevicePlaybook {
        val now = System.currentTimeMillis()
        val cleanTitle = title.trim()
        val cleanSteps = steps.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanPkg = packageName?.trim()?.ifEmpty { "*" } ?: "*"
        val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanQuirks = quirks.trim().take(MAX_QUIRKS_LEN)
        val version = getInstalledVersion(context, cleanPkg).orEmpty()
        val normTitle = TextUtils.stripAccents(cleanTitle)

        val current = _playbooks.value.toMutableList()
        val existingIdx = current.indexOfFirst { pb ->
            (!id.isNullOrBlank() && pb.id == id) ||
                (TextUtils.stripAccents(pb.title) == normTitle && pb.appPackage == cleanPkg)
        }

        val saved = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            val updated = prev.copy(
                title = cleanTitle,
                appPackage = cleanPkg,
                appVersion = version.ifEmpty { prev.appVersion },
                tags = if (cleanTags.isNotEmpty()) cleanTags else prev.tags,
                steps = cleanSteps,
                quirks = cleanQuirks.ifEmpty { prev.quirks },
                successCount = prev.successCount + 1,
                lastUsedAtMs = now
            )
            current[existingIdx] = updated
            updated
        } else {
            val newId = id?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString().take(8)
            val created = DevicePlaybook(
                id = newId,
                title = cleanTitle,
                appPackage = cleanPkg,
                appVersion = version,
                tags = cleanTags,
                steps = cleanSteps,
                quirks = cleanQuirks,
                successCount = 1,
                failCount = 0,
                createdAtMs = now,
                lastUsedAtMs = now
            )
            current.add(0, created)
            trimToLimit(current)
            created
        }

        _playbooks.value = current
        persist(context, current)
        return saved
    }

    @Synchronized
    fun rate(
        context: Context?,
        id: String,
        success: Boolean,
        note: String? = null
    ): DevicePlaybook? {
        val current = _playbooks.value.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val prev = current[idx]
        val trimmedNote = note?.trim().orEmpty()
        val updatedQuirks = if (trimmedNote.isNotEmpty()) {
            val combined = if (prev.quirks.isBlank()) trimmedNote else "${prev.quirks}; $trimmedNote"
            combined.take(MAX_QUIRKS_LEN)
        } else {
            prev.quirks
        }
        val updated = prev.copy(
            successCount = if (success) prev.successCount + 1 else prev.successCount,
            failCount = if (!success) prev.failCount + 1 else prev.failCount,
            quirks = updatedQuirks,
            lastUsedAtMs = System.currentTimeMillis()
        )
        current[idx] = updated
        _playbooks.value = current
        persist(context, current)
        return updated
    }

    @Synchronized
    fun delete(context: Context?, id: String): Boolean {
        val current = _playbooks.value
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        _playbooks.value = next
        persist(context, next)
        return true
    }

    @Synchronized
    fun clearAll(context: Context?) {
        _playbooks.value = emptyList()
        persist(context, emptyList())
    }

    fun exportJson(): String = json.encodeToString(_playbooks.value)

    @Synchronized
    fun importJson(context: Context?, rawJson: String): Result<Int> {
        return try {
            val incoming = json.decodeFromString<List<DevicePlaybook>>(rawJson.trim())
            val merged = LinkedHashMap<String, DevicePlaybook>()
            _playbooks.value.forEach { merged[it.id] = it }
            var count = 0
            for (pb in incoming) {
                if (pb.id.isBlank() || pb.title.isBlank() || pb.steps.isEmpty()) continue
                merged[pb.id] = pb
                count++
            }
            val finalList = merged.values.toMutableList()
            trimToLimit(finalList)
            _playbooks.value = finalList
            persist(context, finalList)
            Result.success(count)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun formatForMcp(
        list: List<DevicePlaybook>,
        currentVersionProvider: (String) -> String? = { null }
    ): String {
        if (list.isEmpty()) return "No matching playbooks in memory."
        val sb = StringBuilder()
        list.forEachIndexed { index, pb ->
            if (index > 0) sb.appendLine()
            sb.append("[${pb.id}] ${pb.title} (pkg=${pb.appPackage}, ok=${pb.successCount}, fail=${pb.failCount})")
            if (pb.appVersion.isNotBlank() && pb.appPackage != "*") {
                val installed = currentVersionProvider(pb.appPackage)
                if (!installed.isNullOrBlank() && installed != pb.appVersion) {
                    sb.append(" [STALE: app updated ${pb.appVersion} -> $installed]")
                }
            }
            sb.appendLine()
            pb.steps.forEachIndexed { stepIdx, step ->
                sb.appendLine("  ${stepIdx + 1}. $step")
            }
            if (pb.quirks.isNotBlank()) {
                sb.appendLine("  Quirks: ${pb.quirks}")
            }
            if (pb.tags.isNotEmpty()) {
                sb.appendLine("  Tags: ${pb.tags.joinToString(", ")}")
            }
        }
        return sb.toString().trimEnd()
    }

    fun getInstalledVersion(context: Context?, packageName: String): String? {
        if (context == null || packageName.isBlank() || packageName == "*") return null
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName
        } catch (_: Exception) {
            null
        }
    }

    private fun trimToLimit(list: MutableList<DevicePlaybook>) {
        if (list.size <= MAX_PLAYBOOKS) return
        list.sortWith(compareByDescending<DevicePlaybook> {
            (it.successCount + 1.0) / (it.successCount + it.failCount + 2.0)
        }.thenByDescending { it.lastUsedAtMs })
        while (list.size > MAX_PLAYBOOKS) {
            list.removeAt(list.lastIndex)
        }
    }

    private fun persist(context: Context?, list: List<DevicePlaybook>) {
        if (context == null) return
        try {
            val target = File(context.filesDir, FILE_NAME)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(list), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            LeusisState.log("Memory save error: ${e.message}")
        }
    }

    internal fun resetForTest() {
        _playbooks.value = emptyList()
        initialized = false
    }
}
