package dev.leusis.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.media.AudioManager
import android.os.Bundle
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.leusis.app.MainActivity
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.DeviceController
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.SafetyGuardrails
import dev.leusis.app.core.ScreenshotCapture
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.TextUtils
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.overlay.LeusisOverlayManager
import dev.leusis.app.voice.GeminiLiveCallManager
import dev.leusis.app.voice.LeusisVoiceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.roundToInt

class LeusisAccessibilityService : AccessibilityService(), DeviceController {

    private companion object {
        const val MAX_TREE_NODES = 400
        const val MAX_SIGNATURE_NODES = 250
        const val SCREENSHOT_TIMEOUT_MS = 5_000L
        const val MIN_SYSTEM_WINDOW_SIZE_PX = 80
    }

    @Volatile
    private var nodeMap: Map<Int, AccessibilityNodeInfo> = emptyMap()

    @Volatile
    private var nodeBoundsMap: Map<Int, Pair<Rect, String>> = emptyMap()

    private val lastEventSeq = AtomicLong(0L)
    private var overlayManager: LeusisOverlayManager? = null
    private var voiceManager: LeusisVoiceManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        LeusisState.init(this)
        MemoryStore.init(this)
        SessionStore.init(this)
        VoiceTaskStore.init(this)
        GeminiLiveCallManager.ensureInitialized(this)
        ActiveCallGuard.startMonitoring(this, "accessibility")
        LeusisState.deviceController = this
        LeusisState.setAccessibilityConnected(true)
        voiceManager?.destroy()
        overlayManager?.stop()
        voiceManager = LeusisVoiceManager(this)
        overlayManager = LeusisOverlayManager(
            context = this,
            onSingleTap = { voiceManager?.toggleListening() },
            onLongPress = {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
                try {
                    startActivity(intent)
                } catch (e: Exception) {
                    LeusisState.log("Open activity error: ${e.message}")
                }
            },
            onSendEditedText = { edited -> voiceManager?.submitEditedTranscript(edited) }
        ).apply { start() }
        LeusisState.log("AccessibilityService + Orb + Voice connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        LeusisState.log("AccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.packageName?.toString() != this.packageName) {
            lastEventSeq.incrementAndGet()
        }
    }

    override fun onInterrupt() {
        LeusisState.log("AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        teardown()
        LeusisState.log("AccessibilityService disconnected")
    }

    private fun teardown() {
        ActiveCallGuard.stopMonitoring("accessibility")
        overlayManager?.stop()
        overlayManager = null
        voiceManager?.destroy()
        voiceManager = null
        if (LeusisState.deviceController === this) {
            LeusisState.deviceController = null
        }
        nodeMap = emptyMap()
        nodeBoundsMap = emptyMap()
        LeusisState.setAccessibilityConnected(false)
    }

    override fun speak(text: String): String {
        if (LeusisState.isPaused.value) return "ERROR: PAUSED_BY_USER"
        if (ActiveCallGuard.isExternalCallActive(this)) return SafetyGuardrails.activePhoneCallErrorMessage()
        voiceManager?.speak(text)
        return "OK: Speaking"
    }

    private fun checkReady(): String? {
        if (LeusisState.isPaused.value) return "ERROR: PAUSED_BY_USER"
        if (ActiveCallGuard.isExternalCallActive(this)) return SafetyGuardrails.activePhoneCallErrorMessage()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return "ERROR: SCREEN_OFF"
        return null
    }

    private fun checkProtectedForegroundApp(): String? {
        if (LeusisState.yoloMode.value) return null
        val pkg = rootInActiveWindow?.packageName?.toString()
        if (SafetyGuardrails.isProtectedPackage(pkg)) {
            return SafetyGuardrails.blockedErrorMessage(pkg!!)
        }
        return null
    }

    override fun getPrunedUiTree(includeBounds: Boolean): String {
        checkReady()?.let { return it }
        checkProtectedForegroundApp()?.let { return it }
        val activeRoot = rootInActiveWindow ?: return "ERROR: No active window"
        val newNodeMap = HashMap<Int, AccessibilityNodeInfo>()
        val newBoundsMap = HashMap<Int, Pair<Rect, String>>()
        val counter = AtomicInteger(1)
        val sb = StringBuilder()
        var truncated = false

        val activePkg = activeRoot.packageName?.toString() ?: "unknown"
        sb.appendLine("Package: $activePkg")
        val memCount = MemoryStore.countForPackage(activePkg)
        if (memCount > 0) {
            sb.appendLine("[Memory: $memCount saved playbook(s) for $activePkg — call search_memory(package_name=\"$activePkg\")]")
        }
        truncated = traverseNode(activeRoot, 0, counter, includeBounds, sb, newNodeMap, newBoundsMap) || truncated

        if (!truncated) {
            val activeWindowId = activeRoot.windowId
            val extraWindows = try {
                windows?.filter { win ->
                    (win.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                        win.type == AccessibilityWindowInfo.TYPE_SYSTEM) &&
                        win.id != activeWindowId
                }.orEmpty()
            } catch (_: Exception) {
                emptyList()
            }

            for (win in extraWindows) {
                if (counter.get() > MAX_TREE_NODES) {
                    truncated = true
                    break
                }
                val root = win.root ?: continue
                val pkg = root.packageName?.toString() ?: continue
                if (pkg == this.packageName) continue
                val winBounds = Rect()
                win.getBoundsInScreen(winBounds)
                if (win.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                    (winBounds.width() < MIN_SYSTEM_WINDOW_SIZE_PX || winBounds.height() < MIN_SYSTEM_WINDOW_SIZE_PX)
                ) {
                    continue
                }
                val winSb = StringBuilder()
                val beforeNodes = counter.get()
                truncated = traverseNode(root, 0, counter, includeBounds, winSb, newNodeMap, newBoundsMap) || truncated
                if (counter.get() > beforeNodes) {
                    sb.appendLine("--- Window: $pkg ---")
                    sb.append(winSb)
                }
            }
        }

        if (truncated) {
            sb.appendLine("... [truncated at $MAX_TREE_NODES nodes]")
        }

        nodeMap = newNodeMap
        nodeBoundsMap = newBoundsMap
        return sb.toString()
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo?,
        depth: Int,
        counter: AtomicInteger,
        includeBounds: Boolean,
        sb: StringBuilder,
        outNodeMap: MutableMap<Int, AccessibilityNodeInfo>,
        outBoundsMap: MutableMap<Int, Pair<Rect, String>>
    ): Boolean {
        if (node == null || !node.isVisibleToUser) return false
        if (node.packageName?.toString() == this.packageName) return false
        if (counter.get() > MAX_TREE_NODES) return true

        val rawText = node.text?.toString()?.trim().orEmpty()
        val text = if (!LeusisState.yoloMode.value && node.isPassword && rawText.isNotEmpty()) {
            "[REDACTED_PASSWORD]"
        } else {
            rawText
        }
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hasClickAction = node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        val isInteractive = hasClickAction || node.isEditable || node.isCheckable || node.isScrollable

        if (text.isNotEmpty() || desc.isNotEmpty() || isInteractive) {
            val id = counter.getAndIncrement()
            if (id > MAX_TREE_NODES) return true
            outNodeMap[id] = node

            val r = Rect()
            node.getBoundsInScreen(r)
            val combinedLabel = "$text $desc".trim()
            if (!r.isEmpty && combinedLabel.isNotEmpty()) {
                outBoundsMap[id] = Pair(r, combinedLabel)
            }

            val className = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val flags = buildList {
                if (hasClickAction) add("click")
                if (node.isEditable) add("edit")
                if (node.isScrollable) add("scroll")
                if (node.isChecked) add("checked")
            }.joinToString(",")

            val boundsStr = if (includeBounds) " (${r.centerX()},${r.centerY()})" else ""

            val label = buildString {
                if (text.isNotEmpty()) append(" \"$text\"")
                if (desc.isNotEmpty() && desc != text) append(" desc=\"$desc\"")
            }

            val indent = " ".repeat((depth.coerceAtMost(6)) * 2)
            val flagPart = if (flags.isNotEmpty()) " [$flags]" else ""
            sb.appendLine("$indent[$id] $className$label$flagPart$boundsStr")
        }

        for (i in 0 until node.childCount) {
            if (traverseNode(node.getChild(i), depth + 1, counter, includeBounds, sb, outNodeMap, outBoundsMap)) {
                return true
            }
        }
        return false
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

    private fun findSensitiveNodeAt(x: Int, y: Int): Pair<Int, String>? {
        var bestMatch: Pair<Int, String>? = null
        var bestArea = Long.MAX_VALUE
        for ((id, entry) in nodeBoundsMap) {
            val (rect, label) = entry
            if (!rect.contains(x, y)) continue
            if (TextUtils.matchesSensitiveKeyword(label) != null) {
                val area = rect.width().toLong() * rect.height().toLong()
                if (area in 1 until bestArea) {
                    bestArea = area
                    bestMatch = Pair(id, label)
                }
            }
        }
        return bestMatch
    }

    private fun captureScreenSignature(): Pair<String, String> {
        val root = rootInActiveWindow ?: return Pair("pkg=none", "none|${lastEventSeq.get()}")
        val pkg = root.packageName?.toString() ?: "unknown"
        var urlText = ""
        val sb = StringBuilder()
        var visited = 0

        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || visited >= MAX_SIGNATURE_NODES || !n.isVisibleToUser) return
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
                if (visited >= MAX_SIGNATURE_NODES) break
                walk(n.getChild(i))
            }
        }

        walk(root)
        val summary = if (urlText.isNotEmpty()) "pkg=$pkg, url=$urlText" else "pkg=$pkg"
        val fingerprint = "$pkg|$urlText|${sb.toString().hashCode()}|${lastEventSeq.get()}"
        return Pair(summary, fingerprint)
    }

    private fun fullScreenBounds(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val b = wm.maximumWindowMetrics.bounds
        return Pair(b.width().coerceAtLeast(1), b.height().coerceAtLeast(1))
    }

    private fun resolveCoord(x: Float, y: Float, normalized: Boolean): Pair<Float, Float> {
        if (!normalized) return Pair(x, y)
        val (w, h) = fullScreenBounds()
        val nx = (x.coerceIn(0f, 1000f) / 1000f) * w.toFloat()
        val ny = (y.coerceIn(0f, 1000f) / 1000f) * h.toFloat()
        return Pair(nx, ny)
    }

    private fun drawNormalizedGrid(src: Bitmap): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 34, 211, 238) // translucent cyan
            strokeWidth = 1.2f
            style = Paint.Style.STROKE
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 4, 15, 25)
            style = Paint.Style.FILL
        }
        val textSize = (minOf(w, h) * 0.022f).coerceIn(10f, 22f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 103, 232, 249)
            this.textSize = textSize
            isFakeBoldText = true
        }
        val pad = 4f
        for (tick in 100..900 step 100) {
            val label = tick.toString()
            val tw = textPaint.measureText(label)
            val fm = textPaint.fontMetrics
            val th = fm.descent - fm.ascent

            val gx = (tick / 1000f) * w
            canvas.drawLine(gx, 0f, gx, h, linePaint)
            val topRect = RectF(
                (gx - tw / 2f - pad).coerceAtLeast(0f),
                2f,
                (gx + tw / 2f + pad).coerceAtMost(w),
                th + pad * 2f + 2f
            )
            canvas.drawRoundRect(topRect, 4f, 4f, bgPaint)
            canvas.drawText(label, topRect.left + pad, topRect.bottom - pad - fm.descent, textPaint)

            val gy = (tick / 1000f) * h
            canvas.drawLine(0f, gy, w, gy, linePaint)
            val leftRect = RectF(
                2f,
                (gy - th / 2f - pad).coerceAtLeast(0f),
                tw + pad * 2f + 2f,
                (gy + th / 2f + pad).coerceAtMost(h)
            )
            canvas.drawRoundRect(leftRect, 4f, 4f, bgPaint)
            canvas.drawText(label, leftRect.left + pad, leftRect.bottom - pad - fm.descent, textPaint)
        }
        return out
    }

    private fun isValidScreenCoordinate(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        val (w, h) = fullScreenBounds()
        return x >= 0f && y >= 0f && x <= w.toFloat() && y <= h.toFloat()
    }

    override suspend fun tap(
        nodeId: Int?,
        x: Float?,
        y: Float?,
        fallbackGesture: Boolean,
        normalized: Boolean
    ): String {
        checkReady()?.let { return it }
        checkProtectedForegroundApp()?.let { return it }
        val before = captureScreenSignature()
        val beforeEventSeq = lastEventSeq.get()

        if (nodeId != null) {
            val node = nodeMap[nodeId] ?: return "ERROR: node_id $nodeId not found. Call get_ui_tree first."
            val combinedLabel = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim()
            if (!LeusisState.yoloMode.value) {
                val matchedKeyword = TextUtils.matchesSensitiveKeyword(combinedLabel)
                if (matchedKeyword != null) {
                    val approved = LeusisState.requestUserConfirmation(
                        title = "Confirm Sensitive Tap",
                        details = "Agent wants to tap [$nodeId] ($combinedLabel)"
                    )
                    if (!approved) return "ERROR: Action denied by user"
                }
            }

            val refreshed = node.refresh()
            val clickable = findClickableTarget(node)
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty && clickable != null) {
                clickable.getBoundsInScreen(r)
            }
            val hasValidBounds = !r.isEmpty && r.width() > 0 && r.height() > 0 && r.centerX() >= 0 && r.centerY() >= 0
            val cx = r.centerX().toFloat()
            val cy = r.centerY().toFloat()
            if (hasValidBounds) {
                overlayManager?.showTapRipple(cx, cy)
            }

            if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                delay(450)
                val afterClick = captureScreenSignature()
                val changed = afterClick.second != before.second || lastEventSeq.get() != beforeEventSeq
                if (changed) {
                    return "OK: Clicked node [$nodeId] (VERIFIED: UI changed; ${afterClick.first})"
                }
                if (!fallbackGesture) {
                    return "OK: Clicked node [$nodeId] via ACTION_CLICK (UNVERIFIED_NO_CHANGE; ${afterClick.first}). Call get_ui_tree before retrying, or tap with fallback_gesture=true if needed."
                }
            }

            if (!hasValidBounds) {
                return "WARNING: UNVERIFIED_NO_CHANGE — Node [$nodeId] has invalid/off-screen bounds (refreshed=$refreshed). Call get_ui_tree again."
            }

            val gestOk = dispatchTapGesture(cx, cy)
            if (!gestOk) return "ERROR: Gesture dispatch failed at ($cx,$cy)"
            delay(650)
            val afterTap = captureScreenSignature()
            val changed = afterTap.second != before.second || lastEventSeq.get() != beforeEventSeq
            return if (changed) {
                "OK: Tapped node [$nodeId] at ($cx,$cy) (VERIFIED: UI changed; ${afterTap.first})"
            } else {
                "WARNING: UNVERIFIED_NO_CHANGE — Tapped node [$nodeId] at ($cx, $cy) but screen/URL did NOT change (${afterTap.first}). Do NOT claim success; call get_ui_tree or take_screenshot and try another element."
            }
        }

        if (x != null && y != null) {
            if (!x.isFinite() || !y.isFinite()) {
                return "ERROR: Coordinates ($x, $y) are invalid."
            }
            val (rx, ry) = resolveCoord(x, y, normalized)
            if (!isValidScreenCoordinate(rx, ry)) {
                return "ERROR: Coordinates ($rx, $ry) are out of screen bounds."
            }
            if (!LeusisState.yoloMode.value) {
                val sensitiveHit = findSensitiveNodeAt(rx.roundToInt(), ry.roundToInt())
                if (sensitiveHit != null) {
                    val approved = LeusisState.requestUserConfirmation(
                        title = "Confirm Sensitive Tap",
                        details = "Agent wants to tap (${rx.roundToInt()}, ${ry.roundToInt()}) over [${sensitiveHit.first}] (${sensitiveHit.second})"
                    )
                    if (!approved) return "ERROR: Action denied by user"
                }
            }

            overlayManager?.showTapRipple(rx, ry)
            val gestOk = dispatchTapGesture(rx, ry)
            if (!gestOk) return "ERROR: Gesture dispatch failed at ($rx,$ry)"
            delay(650)
            val afterTap = captureScreenSignature()
            val changed = afterTap.second != before.second || lastEventSeq.get() != beforeEventSeq
            val normNote = if (normalized) " [norm ${x.roundToInt()},${y.roundToInt()}]" else ""
            return if (changed) {
                "OK: Tapped (${rx.roundToInt()},${ry.roundToInt()})$normNote (VERIFIED: UI changed; ${afterTap.first})"
            } else {
                "WARNING: UNVERIFIED_NO_CHANGE — Tapped (${rx.roundToInt()}, ${ry.roundToInt()})$normNote but screen/URL did NOT change (${afterTap.first}). Do NOT claim success; inspect screen and retry."
            }
        }

        return "ERROR: Provide either node_id or (x, y)"
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        overlayManager?.pushOrbHidden()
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
        } catch (_: Exception) {
            false
        } finally {
            delay(20)
            overlayManager?.popOrbHidden()
        }
    }

    override fun typeText(text: String, nodeId: Int?): String {
        checkReady()?.let { return it }
        checkProtectedForegroundApp()?.let { return it }
        val target = if (nodeId != null) {
            nodeMap[nodeId]
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return "ERROR: No target input node found"

        target.refresh()
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) "OK: Typed text" else "ERROR: ACTION_SET_TEXT failed"
    }

    override suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        normalized: Boolean
    ): String {
        checkReady()?.let { return it }
        checkProtectedForegroundApp()?.let { return it }
        val (rsx, rsy) = resolveCoord(startX, startY, normalized)
        val (rex, rey) = resolveCoord(endX, endY, normalized)
        if (!isValidScreenCoordinate(rsx, rsy) || !isValidScreenCoordinate(rex, rey)) {
            return "ERROR: Swipe coordinates out of bounds: ($rsx,$rsy) -> ($rex,$rey)"
        }
        val safeDuration = durationMs.coerceIn(50L, 2_000L)
        overlayManager?.pushOrbHidden()
        delay(25)
        return try {
            val path = Path().apply {
                moveTo(rsx, rsy)
                lineTo(rex, rey)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, safeDuration)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val completed = withTimeoutOrNull(safeDuration + 1_500L) {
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
            if (completed == true) {
                "OK: Swiped ($startX,$startY) -> ($endX,$endY)"
            } else {
                "ERROR: Swipe failed or timed out"
            }
        } catch (e: Exception) {
            "ERROR: Swipe failed: ${e.message}"
        } finally {
            delay(20)
            overlayManager?.popOrbHidden()
        }
    }

    override fun pressKey(action: String): String {
        checkReady()?.let { return it }
        if (action.equals("enter", ignoreCase = true) || action.equals("search", ignoreCase = true)) {
            val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null &&
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ) {
                return "OK: Pressed Enter"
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

    override fun controlVolume(
        action: String,
        stream: String,
        percent: Int?,
        steps: Int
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
        } catch (_: SecurityException) {
            return "ERROR: System Do Not Disturb policy blocked changing '$normalizedStream' volume"
        }

        val after = am.getStreamVolume(streamType)
        val afterPct = ((after * 100.0) / maxVol).roundToInt()
        return "OK: $normalizedStream volume -> $afterPct% ($after/$maxVol)"
    }

    override fun launchApp(packageName: String): String {
        checkReady()?.let { return it }
        if (!LeusisState.yoloMode.value && SafetyGuardrails.isProtectedPackage(packageName)) {
            return SafetyGuardrails.blockedErrorMessage(packageName)
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return "ERROR: App '$packageName' not found"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            "OK: Launched $packageName"
        } catch (e: Exception) {
            "ERROR: Failed to launch '$packageName': ${e.message}"
        }
    }

    override fun listApps(query: String?): String {
        if (LeusisState.isPaused.value) return "ERROR: PAUSED_BY_USER"
        if (ActiveCallGuard.isExternalCallActive(this)) return SafetyGuardrails.activePhoneCallErrorMessage()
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

    override suspend fun takeScreenshotBase64(quality: Int, scale: Float, grid: Boolean): Result<ScreenshotCapture> {
        checkReady()?.let { return Result.failure(IllegalStateException(it)) }
        checkProtectedForegroundApp()?.let { return Result.failure(IllegalStateException(it)) }
        overlayManager?.pushOrbHidden()
        delay(220)
        return try {
            val result = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
                suspendCancellableCoroutine<Result<ScreenshotCapture>> { cont ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                try {
                                    val hwBitmap = try {
                                        Bitmap.wrapHardwareBuffer(
                                            screenshot.hardwareBuffer,
                                            screenshot.colorSpace
                                        )
                                    } finally {
                                        screenshot.hardwareBuffer.close()
                                    }
                                    if (hwBitmap == null) {
                                        if (cont.isActive) {
                                            cont.resume(Result.failure(IllegalStateException("ERROR: Failed to wrap screenshot buffer")))
                                        }
                                        return
                                    }
                                    val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBitmap.recycle()

                                    val screenW = swBitmap.width
                                    val screenH = swBitmap.height
                                    val clampedScale = scale.coerceIn(0.2f, 1.0f)
                                    val targetW = (screenW * clampedScale).toInt().coerceAtLeast(1)
                                    val targetH = (screenH * clampedScale).toInt().coerceAtLeast(1)
                                    val scaled = Bitmap.createScaledBitmap(swBitmap, targetW, targetH, true)
                                    if (scaled != swBitmap) swBitmap.recycle()

                                    val finalBmp = if (grid) {
                                        drawNormalizedGrid(scaled).also {
                                            if (it != scaled) scaled.recycle()
                                        }
                                    } else {
                                        scaled
                                    }

                                    val out = ByteArrayOutputStream()
                                    finalBmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality.coerceIn(10, 95), out)
                                    finalBmp.recycle()

                                    val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                    val capture = ScreenshotCapture(
                                        base64Webp = b64,
                                        screenWidth = screenW,
                                        screenHeight = screenH,
                                        imageWidth = targetW,
                                        imageHeight = targetH,
                                        scale = clampedScale,
                                        gridOverlay = grid
                                    )
                                    if (cont.isActive) cont.resume(Result.success(capture))
                                } catch (e: Exception) {
                                    if (cont.isActive) cont.resume(Result.failure(e))
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                val msg = if (errorCode == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                                    "ERROR: No accessibility access for screenshot"
                                } else {
                                    "ERROR: FLAG_SECURE_PROTECTED or screenshot failed (code=$errorCode)"
                                }
                                if (cont.isActive) cont.resume(Result.failure(IllegalStateException(msg)))
                            }
                        }
                    )
                }
            }
            result ?: Result.failure(IllegalStateException("ERROR: Screenshot timed out after ${SCREENSHOT_TIMEOUT_MS}ms"))
        } finally {
            overlayManager?.popOrbHidden()
        }
    }
}
