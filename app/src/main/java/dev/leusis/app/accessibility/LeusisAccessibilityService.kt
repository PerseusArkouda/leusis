package dev.leusis.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.leusis.app.core.LeusisState
import dev.leusis.app.overlay.LeusisOverlayManager
import dev.leusis.app.voice.LeusisVoiceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.roundToInt

class LeusisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: LeusisAccessibilityService? = null
            private set
    }

    private val nodeMap = ConcurrentHashMap<Int, AccessibilityNodeInfo>()
    private var overlayManager: LeusisOverlayManager? = null
    private var voiceManager: LeusisVoiceManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        LeusisState.init(this)
        instance = this
        LeusisState.setAccessibilityConnected(true)
        voiceManager?.destroy()
        overlayManager?.stop()
        voiceManager = LeusisVoiceManager(this)
        overlayManager = LeusisOverlayManager(
            context = this,
            onSingleTap = { voiceManager?.toggleListening() },
            onSendEditedText = { edited -> voiceManager?.submitEditedTranscript(edited) }
        ).apply { start() }
        LeusisState.log("AccessibilityService + Orb + Voice connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        overlayManager?.stop()
        overlayManager = null
        voiceManager?.destroy()
        voiceManager = null
        instance = null
        nodeMap.clear()
        LeusisState.setAccessibilityConnected(false)
        LeusisState.log("AccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        LeusisState.log("AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        overlayManager?.stop()
        overlayManager = null
        voiceManager?.destroy()
        voiceManager = null
        instance = null
        nodeMap.clear()
        LeusisState.setAccessibilityConnected(false)
        LeusisState.log("AccessibilityService disconnected")
    }

    fun speak(text: String): String {
        voiceManager?.speak(text)
        return "OK: Speaking"
    }

    private fun checkReady(): String? {
        if (LeusisState.isPaused.value) return "ERROR: PAUSED_BY_USER"
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return "ERROR: SCREEN_OFF"
        return null
    }

    fun getPrunedUiTree(includeBounds: Boolean = true): String {
        checkReady()?.let { return it }
        val root = rootInActiveWindow ?: return "ERROR: No active window"
        nodeMap.clear()
        val counter = AtomicInteger(1)
        val sb = StringBuilder()
        sb.appendLine("Package: ${root.packageName ?: "unknown"}")
        traverseNode(root, 0, counter, includeBounds, sb)
        return sb.toString()
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        counter: AtomicInteger,
        includeBounds: Boolean,
        sb: StringBuilder
    ) {
        if (node == null || !node.isVisibleToUser) return
        if (node.packageName?.toString() == this.packageName) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hasClickAction = node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        val isInteractive = hasClickAction || node.isEditable || node.isCheckable || node.isScrollable

        if (text.isNotEmpty() || desc.isNotEmpty() || isInteractive) {
            val id = counter.getAndIncrement()
            nodeMap[id] = node

            val className = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val flags = buildList {
                if (hasClickAction) add("click")
                if (node.isEditable) add("edit")
                if (node.isScrollable) add("scroll")
                if (node.isChecked) add("checked")
            }.joinToString(",")

            val boundsStr = if (includeBounds) {
                val r = Rect()
                node.getBoundsInScreen(r)
                " (${r.centerX()},${r.centerY()})"
            } else ""

            val label = buildString {
                if (text.isNotEmpty()) append(" \"$text\"")
                if (desc.isNotEmpty() && desc != text) append(" desc=\"$desc\"")
            }

            val indent = " ".repeat((depth.coerceAtMost(6)) * 2)
            val flagPart = if (flags.isNotEmpty()) " [$flags]" else ""
            sb.appendLine("$indent[$id] $className$label$flagPart$boundsStr")
        }

        for (i in 0 until node.childCount) {
            traverseNode(node.getChild(i), depth + 1, counter, includeBounds, sb)
        }
    }

    private fun hasClickCapability(node: AccessibilityNodeInfo): Boolean {
        return node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
    }

    private fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (hasClickCapability(node)) return node
        val maxH = (resources.displayMetrics.heightPixels * 0.42f).toInt().coerceAtLeast(1)
        var cur = node.parent
        var depth = 0
        while (cur != null && depth < 4) {
            if (hasClickCapability(cur)) {
                val pr = Rect()
                cur.getBoundsInScreen(pr)
                if (!pr.isEmpty && pr.height() in 1..maxH) {
                    return cur
                }
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun captureScreenSignature(): Pair<String, String> {
        val root = rootInActiveWindow ?: return Pair("pkg=none", "none")
        val pkg = root.packageName?.toString() ?: "unknown"
        var urlText = ""
        val sb = StringBuilder()
        var visited = 0

        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || visited >= 90 || !n.isVisibleToUser) return
            if (n.packageName?.toString() == this.packageName) return
            visited++
            val resId = n.viewIdResourceName?.lowercase().orEmpty()
            val txt = n.text?.toString()?.trim().orEmpty()
            if (urlText.isEmpty() && txt.isNotEmpty() && (
                    resId.contains("url_bar") || resId.contains("location_bar") || resId.contains("omnibox")
                )
            ) {
                urlText = txt
            }
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (txt.isNotEmpty() || desc.isNotEmpty() || n.isChecked || n.isFocused) {
                sb.append(txt.take(40)).append('|').append(desc.take(30))
                    .append('|').append(if (n.isChecked) '1' else '0')
                    .append(if (n.isFocused) '1' else '0').append(';')
            }
            for (i in 0 until n.childCount) {
                if (visited >= 90) break
                walk(n.getChild(i))
            }
        }

        walk(root)
        val summary = if (urlText.isNotEmpty()) "pkg=$pkg, url=$urlText" else "pkg=$pkg"
        val fingerprint = "$pkg|$urlText|${sb.toString().hashCode()}"
        return Pair(summary, fingerprint)
    }

    suspend fun tap(nodeId: Int?, x: Float?, y: Float?): String {
        checkReady()?.let { return it }
        val before = captureScreenSignature()

        if (nodeId != null) {
            val node = nodeMap[nodeId] ?: return "ERROR: node_id $nodeId not found. Call get_ui_tree first."
            val combinedLabel = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
            val matchedKeyword = LeusisState.sensitiveKeywords.firstOrNull { combinedLabel.contains(it) }
            if (matchedKeyword != null) {
                val approved = LeusisState.requestUserConfirmation(
                    title = "Confirm Sensitive Tap",
                    details = "Agent wants to tap [$nodeId] (${combinedLabel.trim()})"
                )
                if (!approved) return "ERROR: Action denied by user"
            }

            val refreshed = node.refresh()
            val clickable = findClickableTarget(node)
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty && clickable != null) {
                clickable.getBoundsInScreen(r)
            }
            val hasValidBounds = !r.isEmpty && r.width() > 0 && r.height() > 0 && r.centerX() > 0 && r.centerY() > 0
            val cx = r.centerX().toFloat()
            val cy = r.centerY().toFloat()
            if (hasValidBounds) {
                overlayManager?.showTapRipple(cx, cy)
            }

            if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                delay(650)
                val afterClick = captureScreenSignature()
                if (afterClick.second != before.second) {
                    return "OK: Clicked node [$nodeId] (VERIFIED: UI changed; ${afterClick.first})"
                }
            }

            if (!hasValidBounds) {
                return "WARNING: UNVERIFIED_NO_CHANGE — Node [$nodeId] has invalid/off-screen bounds (refreshed=$refreshed). Call get_ui_tree again."
            }

            val gestOk = dispatchTapGesture(cx, cy)
            if (!gestOk) return "ERROR: Gesture dispatch failed at ($cx,$cy)"
            delay(700)
            val afterTap = captureScreenSignature()
            return if (afterTap.second != before.second) {
                "OK: Tapped node [$nodeId] at ($cx,$cy) (VERIFIED: UI changed; ${afterTap.first})"
            } else {
                "WARNING: UNVERIFIED_NO_CHANGE — Tapped node [$nodeId] at ($cx, $cy) but screen/URL did NOT change (${afterTap.first}). Do NOT claim success; call get_ui_tree or take_screenshot and try another element."
            }
        }
        if (x != null && y != null) {
            overlayManager?.showTapRipple(x, y)
            val gestOk = dispatchTapGesture(x, y)
            if (!gestOk) return "ERROR: Gesture dispatch failed at ($x,$y)"
            delay(700)
            val afterTap = captureScreenSignature()
            return if (afterTap.second != before.second) {
                "OK: Tapped ($x,$y) (VERIFIED: UI changed; ${afterTap.first})"
            } else {
                "WARNING: UNVERIFIED_NO_CHANGE — Tapped ($x, $y) but screen/URL did NOT change (${afterTap.first}). Do NOT claim success; inspect screen and retry."
            }
        }
        return "ERROR: Provide either node_id or (x, y)"
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        overlayManager?.setOrbTemporarilyHidden(true)
        delay(30)
        return try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 85)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val completed = withTimeoutOrNull(1_500L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val accepted = dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }
                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null
                    )
                    if (!accepted && cont.isActive) cont.resume(false)
                }
            }
            completed == true
        } finally {
            delay(20)
            overlayManager?.setOrbTemporarilyHidden(false)
        }
    }

    fun typeText(text: String, nodeId: Int?): String {
        checkReady()?.let { return it }
        val target = if (nodeId != null) {
            nodeMap[nodeId]
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return "ERROR: No target input node found"

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) "OK: Typed text" else "ERROR: ACTION_SET_TEXT failed"
    }

    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): String {
        checkReady()?.let { return it }
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(50, 2000))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        return if (ok) "OK: Swiped ($startX,$startY) -> ($endX,$endY)" else "ERROR: Swipe failed"
    }

    fun pressKey(action: String): String {
        checkReady()?.let { return it }
        if (action.equals("enter", ignoreCase = true) || action.equals("search", ignoreCase = true)) {
            val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                if (focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                    return "OK: Pressed Enter"
                }
            }
            return "ERROR: No focused input for enter"
        }
        when (action.lowercase()) {
            "volume_up", "vol_up" -> return controlVolume("up", "media", null, 1)
            "volume_down", "vol_down" -> return controlVolume("down", "media", null, 1)
            "volume_mute", "mute" -> return controlVolume("mute", "media", null, 1)
        }
        val code = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return "ERROR: Unknown key action '$action'"
        }
        return if (performGlobalAction(code)) "OK: Pressed $action" else "ERROR: Global action failed"
    }

    fun controlVolume(
        action: String,
        stream: String = "media",
        percent: Int? = null,
        steps: Int = 1
    ): String {
        checkReady()?.let { return it }
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val normalizedStream = stream.trim().lowercase().ifEmpty { "media" }
        val streamType = when (normalizedStream) {
            "media", "music", "video" -> AudioManager.STREAM_MUSIC
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm", "alarms" -> AudioManager.STREAM_ALARM
            "call", "voice", "voice_call" -> AudioManager.STREAM_VOICE_CALL
            "notification", "notifications" -> AudioManager.STREAM_NOTIFICATION
            else -> return "ERROR: Unknown stream '$stream'. Use: media, ring, alarm, call, notification"
        }

        val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val act = action.trim().lowercase().ifEmpty { if (percent != null) "set" else "get" }
        val repeatSteps = steps.coerceIn(1, 5)

        try {
            when (act) {
                "get", "status" -> {
                    val cur = am.getStreamVolume(streamType)
                    val pct = ((cur * 100.0) / maxVol).roundToInt()
                    return "OK: $normalizedStream volume is $pct% ($cur/$maxVol)"
                }
                "up", "raise", "increase" -> {
                    for (i in 0 until repeatSteps) {
                        val flags = if (i == repeatSteps - 1) AudioManager.FLAG_SHOW_UI else 0
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_RAISE, flags)
                    }
                }
                "down", "lower", "decrease" -> {
                    for (i in 0 until repeatSteps) {
                        val flags = if (i == repeatSteps - 1) AudioManager.FLAG_SHOW_UI else 0
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_LOWER, flags)
                    }
                }
                "set" -> {
                    val p = percent ?: return "ERROR: 'percent' (0-100) is required when action='set'"
                    val clamped = p.coerceIn(0, 100)
                    val target = ((clamped / 100.0) * maxVol).roundToInt().coerceIn(0, maxVol)
                    am.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
                }
                "mute" -> {
                    am.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                "unmute" -> {
                    am.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                }
                else -> return "ERROR: Unknown action '$action'. Use: get, up, down, set, mute, unmute"
            }
        } catch (e: SecurityException) {
            return "ERROR: System Do Not Disturb policy blocked changing '$normalizedStream' volume"
        }

        val after = am.getStreamVolume(streamType)
        val afterPct = ((after * 100.0) / maxVol).roundToInt()
        return "OK: $normalizedStream volume -> $afterPct% ($after/$maxVol)"
    }

    fun launchApp(packageName: String): String {
        checkReady()?.let { return it }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return "ERROR: App '$packageName' not found"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return "OK: Launched $packageName"
    }

    fun listApps(query: String?): String {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
            .map { info ->
                val label = info.loadLabel(packageManager).toString()
                val pkg = info.activityInfo.packageName
                "$label -> $pkg"
            }
            .distinct()
            .filter { query.isNullOrBlank() || it.contains(query, ignoreCase = true) }
            .sorted()

        return if (apps.isEmpty()) "No apps found" else apps.joinToString("\n")
    }

    suspend fun takeScreenshotBase64(quality: Int = 55, scale: Float = 0.45f): Result<String> {
        checkReady()?.let { return Result.failure(IllegalStateException(it)) }
        overlayManager?.setOrbTemporarilyHidden(true)
        delay(45)
        return try {
            suspendCancellableCoroutine { cont ->
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                screenshot.hardwareBuffer.close()
                                if (hwBitmap == null) {
                                    cont.resume(Result.failure(IllegalStateException("ERROR: Failed to wrap screenshot buffer")))
                                    return
                                }
                                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()

                                val clampedScale = scale.coerceIn(0.2f, 1.0f)
                                val targetW = (swBitmap.width * clampedScale).toInt().coerceAtLeast(1)
                                val targetH = (swBitmap.height * clampedScale).toInt().coerceAtLeast(1)
                                val scaled = Bitmap.createScaledBitmap(swBitmap, targetW, targetH, true)
                                if (scaled != swBitmap) swBitmap.recycle()

                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality.coerceIn(10, 95), out)
                                scaled.recycle()

                                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                cont.resume(Result.success(b64))
                            } catch (e: Exception) {
                                cont.resume(Result.failure(e))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val msg = if (errorCode == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                                "ERROR: No accessibility access for screenshot"
                            } else {
                                "ERROR: FLAG_SECURE_PROTECTED or screenshot failed (code=$errorCode)"
                            }
                            cont.resume(Result.failure(IllegalStateException(msg)))
                        }
                    }
                )
            }
        } finally {
            overlayManager?.setOrbTemporarilyHidden(false)
        }
    }
}
