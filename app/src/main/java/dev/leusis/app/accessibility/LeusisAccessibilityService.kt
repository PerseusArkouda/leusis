package dev.leusis.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.leusis.app.core.LeusisState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class LeusisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: LeusisAccessibilityService? = null
            private set
    }

    private val nodeMap = ConcurrentHashMap<Int, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        LeusisState.setAccessibilityConnected(true)
        LeusisState.log("AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand tree reading keeps overhead near zero.
    }

    override fun onInterrupt() {
        LeusisState.log("AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        nodeMap.clear()
        LeusisState.setAccessibilityConnected(false)
        LeusisState.log("AccessibilityService disconnected")
    }

    fun getPrunedUiTree(includeBounds: Boolean = true): String {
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
        val isInteractive = node.isClickable || node.isEditable || node.isCheckable || node.isScrollable

        val isMeaningful = text.isNotEmpty() || desc.isNotEmpty() || isInteractive

        if (isMeaningful) {
            val id = counter.getAndIncrement()
            nodeMap[id] = node

            val className = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val flags = buildList {
                if (node.isClickable) add("click")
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

    fun tap(nodeId: Int?, x: Float?, y: Float?): String {
        if (nodeId != null) {
            val node = nodeMap[nodeId] ?: return "ERROR: node_id $nodeId not found. Call get_ui_tree first."
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return "OK: Clicked node [$nodeId]"
            }
            val r = Rect()
            node.getBoundsInScreen(r)
            return dispatchTapGesture(r.centerX().toFloat(), r.centerY().toFloat())
        }
        if (x != null && y != null) {
            return dispatchTapGesture(x, y)
        }
        return "ERROR: Provide either node_id or (x, y)"
    }

    private fun dispatchTapGesture(x: Float, y: Float): String {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        return if (ok) "OK: Tapped ($x, $y)" else "ERROR: Gesture dispatch failed"
    }

    fun typeText(text: String, nodeId: Int?): String {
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
        val code = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return "ERROR: Unknown key action '$action'"
        }
        return if (performGlobalAction(code)) "OK: Pressed $action" else "ERROR: Global action failed"
    }

    fun launchApp(packageName: String): String {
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
}
