package dev.leusis.app.core

data class ScreenshotCapture(
    val base64Webp: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    val scale: Float,
    val gridOverlay: Boolean
)

interface DeviceController {
    fun getPrunedUiTree(includeBounds: Boolean = true): String
    suspend fun takeScreenshotBase64(quality: Int = 55, scale: Float = 0.45f, grid: Boolean = false): Result<ScreenshotCapture>
    suspend fun tap(nodeId: Int?, x: Float?, y: Float?, fallbackGesture: Boolean = false, normalized: Boolean = false): String
    fun typeText(text: String, nodeId: Int?): String
    suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long, normalized: Boolean = false): String
    fun pressKey(action: String): String
    fun launchApp(packageName: String): String
    fun listApps(query: String?): String
    fun speak(text: String): String
    fun controlVolume(action: String, stream: String = "media", percent: Int? = null, steps: Int = 1): String
}
