package dev.leusis.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.leusis.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class UpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    READY_TO_INSTALL,
    ERROR
}

data class AppUpdateInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val isNewer: Boolean
)

data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val available: AppUpdateInfo? = null,
    val downloadProgress: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val needsInstallPermission: Boolean = false,
    val errorMessage: String? = null,
    val lastCheckedMs: Long = 0L
)

object AppUpdater {
    const val DEFAULT_REPO = "PerseusArkouda/leusis"
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$DEFAULT_REPO/releases/latest"
    private const val RELEASES_PAGE_URL = "https://github.com/$DEFAULT_REPO/releases"
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val PREFS_NAME = "leusis_updater_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val UPDATES_DIR = "updates"

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val checkClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    fun parseVersion(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        val parts = cleaned.split('.')
        val parsed = mutableListOf<Int>()
        for (part in parts) {
            val num = part.trim().toIntOrNull() ?: return emptyList()
            if (num < 0) return emptyList()
            parsed.add(num)
        }
        return parsed
    }

    fun isNewerVersion(latestTag: String, currentVersion: String): Boolean {
        val latest = parseVersion(latestTag)
        val current = parseVersion(currentVersion)
        if (latest.isEmpty() || current.isEmpty()) return false
        val maxLen = maxOf(latest.size, current.size)
        for (i in 0 until maxLen) {
            val l = latest.getOrElse(i) { 0 }
            val c = current.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    fun parseReleaseJson(jsonBody: String, currentVersion: String): AppUpdateInfo? {
        val obj = try {
            json.parseToJsonElement(jsonBody).jsonObject
        } catch (_: Exception) {
            return null
        }
        val isDraft = obj["draft"]?.jsonPrimitive?.booleanOrNull ?: false
        val isPrerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull ?: false
        if (isDraft || isPrerelease) return null

        val tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tagName.isEmpty() || parseVersion(tagName).isEmpty()) return null

        val assets = try {
            obj["assets"]?.jsonArray
        } catch (_: Exception) {
            null
        } ?: return null

        val apkAsset = assets.firstNotNullOfOrNull { el ->
            val asset = try {
                el.jsonObject
            } catch (_: Exception) {
                return@firstNotNullOfOrNull null
            }
            val name = asset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L
            if (name.lowercase(Locale.ROOT).endsWith(".apk") && url.isNotBlank()) {
                Triple(name, url, size)
            } else {
                null
            }
        } ?: return null

        val title = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: tagName
        val body = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() } ?: RELEASES_PAGE_URL
        val versionName = tagName.removePrefix("v").removePrefix("V")

        return AppUpdateInfo(
            tagName = tagName,
            versionName = versionName,
            title = title,
            releaseNotes = body,
            htmlUrl = htmlUrl,
            apkName = apkAsset.first,
            apkDownloadUrl = apkAsset.second,
            apkSizeBytes = apkAsset.third,
            isNewer = isNewerVersion(tagName, currentVersion)
        )
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        }
    }

    fun cleanupStaleApks(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val dir = File(appCtx.cacheDir, UPDATES_DIR)
                if (!dir.exists()) return@runCatching
                val files = dir.listFiles() ?: return@runCatching
                for (f in files) {
                    if (f.name.endsWith(".part")) {
                        f.delete()
                        continue
                    }
                    if (!f.name.endsWith(".apk")) continue
                    val tag = f.name.removePrefix("leusis-").removeSuffix(".apk")
                    if (!isNewerVersion(tag, BuildConfig.VERSION_NAME)) {
                        f.delete()
                    }
                }
            }
        }
    }

    fun checkForUpdates(context: Context, manual: Boolean = false) {
        val currentPhase = _state.value.phase
        if (currentPhase == UpdatePhase.CHECKING || currentPhase == UpdatePhase.DOWNLOADING) return

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheckMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L)

        if (!manual) {
            if (!LeusisState.autoUpdateCheck.value) return
            if (System.currentTimeMillis() - lastCheckMs < AUTO_CHECK_INTERVAL_MS) return
        }

        _state.update {
            it.copy(
                phase = UpdatePhase.CHECKING,
                errorMessage = null,
                lastCheckedMs = lastCheckMs
            )
        }

        scope.launch {
            try {
                val req = Request.Builder()
                    .url(LATEST_RELEASE_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "Leusis-Android/${BuildConfig.VERSION_NAME}")
                    .build()

                val body = checkClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("GitHub API HTTP ${resp.code}")
                    }
                    resp.body?.string().orEmpty()
                }

                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()

                val info = parseReleaseJson(body, BuildConfig.VERSION_NAME)
                if (info != null && info.isNewer) {
                    val cachedApk = File(File(appCtx.cacheDir, UPDATES_DIR), "leusis-${info.tagName}.apk")
                    val isAlreadyDownloaded = cachedApk.exists() && isValidApkFile(cachedApk, info.apkSizeBytes)
                    _state.update {
                        it.copy(
                            phase = if (isAlreadyDownloaded) UpdatePhase.READY_TO_INSTALL else UpdatePhase.AVAILABLE,
                            available = info,
                            downloadedApkPath = if (isAlreadyDownloaded) cachedApk.absolutePath else null,
                            downloadProgress = if (isAlreadyDownloaded) 100 else 0,
                            downloadedBytes = if (isAlreadyDownloaded) cachedApk.length() else 0L,
                            totalBytes = info.apkSizeBytes,
                            errorMessage = null,
                            lastCheckedMs = now
                        )
                    }
                    LeusisState.log("Update available: ${info.tagName} (${formatBytes(info.apkSizeBytes)})")
                } else {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.UP_TO_DATE,
                            available = null,
                            downloadedApkPath = null,
                            errorMessage = null,
                            lastCheckedMs = now
                        )
                    }
                    if (manual) {
                        LeusisState.log("App is up to date (v${BuildConfig.VERSION_NAME})")
                    }
                }
            } catch (e: Exception) {
                if (manual) {
                    val msg = e.message?.take(120) ?: "Could not check GitHub Releases"
                    _state.update { it.copy(phase = UpdatePhase.ERROR, errorMessage = msg) }
                    LeusisState.log("Update check failed: $msg")
                } else {
                    _state.update { it.copy(phase = UpdatePhase.IDLE) }
                }
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        val info = _state.value.available ?: return
        if (_state.value.phase == UpdatePhase.DOWNLOADING) return

        val appCtx = context.applicationContext
        val updatesDir = File(appCtx.cacheDir, UPDATES_DIR)
        val finalFile = File(updatesDir, "leusis-${info.tagName}.apk")
        val partFile = File(updatesDir, "leusis-${info.tagName}.apk.part")

        _state.update {
            it.copy(
                phase = UpdatePhase.DOWNLOADING,
                downloadProgress = 0,
                downloadedBytes = 0L,
                totalBytes = info.apkSizeBytes,
                errorMessage = null,
                needsInstallPermission = false
            )
        }

        scope.launch {
            try {
                updatesDir.mkdirs()
                updatesDir.listFiles()?.forEach { f ->
                    if (f.name != partFile.name && f.name != finalFile.name) {
                        f.delete()
                    }
                }
                if (finalFile.exists() && isValidApkFile(finalFile, info.apkSizeBytes)) {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.READY_TO_INSTALL,
                            downloadProgress = 100,
                            downloadedBytes = finalFile.length(),
                            totalBytes = finalFile.length(),
                            downloadedApkPath = finalFile.absolutePath
                        )
                    }
                    withContext(Dispatchers.Main) {
                        installDownloadedApk(appCtx)
                    }
                    return@launch
                }
                if (partFile.exists()) partFile.delete()

                val req = Request.Builder()
                    .url(info.apkDownloadUrl)
                    .header("Accept", "application/octet-stream")
                    .header("User-Agent", "Leusis-Android/${BuildConfig.VERSION_NAME}")
                    .build()

                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Download failed (HTTP ${resp.code})")
                    }
                    val respBody = resp.body ?: throw IllegalStateException("Empty download response")
                    val contentLength = respBody.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes

                    respBody.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var totalRead = 0L
                            var lastEmitMs = 0L
                            var lastPct = -1
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                totalRead += read
                                val pct = if (contentLength > 0L) {
                                    ((totalRead * 100L) / contentLength).toInt().coerceIn(0, 100)
                                } else {
                                    0
                                }
                                val now = System.currentTimeMillis()
                                if (pct != lastPct || now - lastEmitMs >= 150L) {
                                    lastPct = pct
                                    lastEmitMs = now
                                    _state.update {
                                        it.copy(
                                            downloadProgress = pct,
                                            downloadedBytes = totalRead,
                                            totalBytes = contentLength
                                        )
                                    }
                                }
                            }
                            output.flush()
                        }
                    }

                    if (!isValidApkFile(partFile, contentLength)) {
                        throw IllegalStateException("Downloaded file is incomplete or invalid")
                    }
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                }

                _state.update {
                    it.copy(
                        phase = UpdatePhase.READY_TO_INSTALL,
                        downloadProgress = 100,
                        downloadedBytes = finalFile.length(),
                        totalBytes = finalFile.length(),
                        downloadedApkPath = finalFile.absolutePath,
                        errorMessage = null
                    )
                }
                LeusisState.log("Downloaded update ${info.tagName} (${formatBytes(finalFile.length())})")
                withContext(Dispatchers.Main) {
                    installDownloadedApk(appCtx)
                }
            } catch (e: Exception) {
                if (partFile.exists()) partFile.delete()
                val msg = e.message?.take(120) ?: "Download failed"
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        errorMessage = msg
                    )
                }
                LeusisState.log("Update download failed: $msg")
            }
        }
    }

    fun installDownloadedApk(context: Context): Boolean {
        val path = _state.value.downloadedApkPath ?: return false
        val apkFile = File(path)
        if (!apkFile.exists()) {
            _state.update {
                it.copy(
                    phase = if (it.available != null) UpdatePhase.AVAILABLE else UpdatePhase.IDLE,
                    downloadedApkPath = null,
                    errorMessage = "Cached APK not found"
                )
            }
            return false
        }

        val appCtx = context.applicationContext
        if (!appCtx.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(needsInstallPermission = true) }
            LeusisState.log("Install permission required — opening unknown app sources settings")
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${appCtx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appCtx.startActivity(intent)
            }
            return false
        }

        _state.update { it.copy(needsInstallPermission = false) }
        return try {
            val uri = FileProvider.getUriForFile(
                appCtx,
                "${appCtx.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(intent)
            true
        } catch (e: Exception) {
            val msg = e.message?.take(120) ?: "Could not launch installer"
            _state.update { it.copy(phase = UpdatePhase.ERROR, errorMessage = msg) }
            LeusisState.log("Install launch failed: $msg")
            false
        }
    }

    fun openReleasePage(context: Context) {
        val url = _state.value.available?.htmlUrl ?: RELEASES_PAGE_URL
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun isValidApkFile(file: File, expectedSize: Long): Boolean {
        if (!file.exists()) return false
        val len = file.length()
        if (len <= 1024L) return false
        if (expectedSize > 0L && len != expectedSize) return false
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(2)
                fis.read(header) == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }
}
