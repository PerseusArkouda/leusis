package dev.leusis.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import kotlin.math.sin

internal class OrbView(context: Context) : View(context) {

    private val colorCyan = Color.parseColor("#22D3EE")
    private val colorSecondary = Color.parseColor("#0EA5E9")
    private val colorPurple = Color.parseColor("#A855F7")
    private val colorLightPurple = Color.parseColor("#C084FC")
    private val colorBlue = Color.parseColor("#38BDF8")
    private val colorAmber = Color.parseColor("#F59E0B")
    private val colorRed = Color.parseColor("#EF4444")
    private val colorCoreIdle = Color.parseColor("#0F172A")
    private val colorCoreListen = Color.parseColor("#083344")
    private val colorCoreThink = Color.parseColor("#2E1065")
    private val colorCoreAct = Color.parseColor("#0C4A6E")
    private val colorCoreConfirm = Color.parseColor("#451A03")
    private val colorCoreError = Color.parseColor("#450A0A")
    private val colorX = Color.parseColor("#FCA5A5")
    private val colorEyeAct = Color.parseColor("#FDE047")
    private val colorEyeDefault = Color.parseColor("#F8FAFC")
    private val colorEyeGlow = Color.argb(95, 250, 204, 21)
    private val colorInnerCore = Color.argb(165, 8, 15, 32)
    private val colorSpecStart = Color.argb(115, 255, 255, 255)
    private val colorSpecEnd = Color.argb(0, 255, 255, 255)
    private val colorSwirlMid = Color.argb(20, 255, 255, 255)

    private var currentState = OrbState.IDLE
    private var mcpRunning = LeusisState.serverRunning.value
    private var accentColor = colorCyan
    private var coreColor = colorCoreIdle
    private var phase = 0f
    private var screenOn = true
    private var lastTimeNs = System.nanoTime()

    private val d = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val voiceOnlyRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * d
        color = colorAmber
        pathEffect = DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
    }
    private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorX
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * d
        strokeCap = Paint.Cap.ROUND
    }

    private val swirlMatrix = Matrix()
    private val arcRect = RectF()
    private val eyeRect = RectF()
    private val specRect = RectF()

    private var radialShader: RadialGradient? = null
    private var sweepShader: SweepGradient? = null
    private var specularShader: LinearGradient? = null

    private val frameAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val now = System.nanoTime()
            val dt = ((now - lastTimeNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastTimeNs = now
            phase += dt * 3.2f
            invalidate()
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun rebuildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            radialShader = null
            sweepShader = null
            specularShader = null
            return
        }
        val cx = w / 2f
        val cy = h / 2f
        val r = ((minOf(w, h) / 2f) - (10f * d)).coerceAtLeast(1f)
        radialShader = RadialGradient(
            cx - r * 0.28f,
            cy - r * 0.30f,
            r * 1.3f,
            intArrayOf(
                withAlpha(accentColor, 240),
                withAlpha(colorSecondary, 210),
                withAlpha(coreColor, 245)
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        sweepShader = SweepGradient(
            cx,
            cy,
            intArrayOf(
                withAlpha(accentColor, 90),
                colorSwirlMid,
                withAlpha(accentColor, 90)
            ),
            floatArrayOf(0f, 0.5f, 1f)
        )
        specularShader = LinearGradient(
            cx, cy - r, cx, cy,
            colorSpecStart,
            colorSpecEnd,
            Shader.TileMode.CLAMP
        )
    }

    private fun shouldAnimate(): Boolean {
        return isAttachedToWindow &&
            visibility == VISIBLE &&
            screenOn &&
            currentState != OrbState.IDLE &&
            currentState != OrbState.PAUSED
    }

    private fun updateAnimatorState() {
        if (shouldAnimate()) {
            if (!frameAnimator.isStarted) {
                lastTimeNs = System.nanoTime()
                frameAnimator.start()
            } else if (frameAnimator.isPaused) {
                lastTimeNs = System.nanoTime()
                frameAnimator.resume()
            }
        } else {
            if (frameAnimator.isStarted && !frameAnimator.isPaused) {
                frameAnimator.pause()
            }
            if (currentState == OrbState.IDLE || currentState == OrbState.PAUSED) {
                phase = 0f
                invalidate()
            }
        }
    }

    fun setScreenOn(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        updateAnimatorState()
    }

    fun setMcpRunning(running: Boolean) {
        if (mcpRunning == running) return
        mcpRunning = running
        invalidate()
    }

    fun setOrbState(state: OrbState) {
        currentState = state
        when (state) {
            OrbState.IDLE -> {
                accentColor = colorCyan
                coreColor = colorCoreIdle
            }
            OrbState.LISTENING -> {
                accentColor = colorCyan
                coreColor = colorCoreListen
            }
            OrbState.THINKING -> {
                accentColor = colorPurple
                coreColor = colorCoreThink
            }
            OrbState.ACTING -> {
                accentColor = colorBlue
                coreColor = colorCoreAct
            }
            OrbState.SPEAKING -> {
                accentColor = colorLightPurple
                coreColor = colorCoreThink
            }
            OrbState.CONFIRMING -> {
                accentColor = colorAmber
                coreColor = colorCoreConfirm
            }
            OrbState.PAUSED, OrbState.ERROR -> {
                accentColor = colorRed
                coreColor = colorCoreError
            }
        }
        rebuildShaders(width, height)
        updateAnimatorState()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimatorState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimatorState()
    }

    override fun onDetachedFromWindow() {
        frameAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = ((minOf(width, height) / 2f) - (10f * d)).coerceAtLeast(1f)
        val breath = if (shouldAnimate()) 0.5f + 0.5f * sin(phase * 1.4f) else 0.5f

        // 1. Outer glow
        fillPaint.shader = null
        fillPaint.color = withAlpha(accentColor, (38 + 42 * breath).toInt())
        canvas.drawCircle(cx, cy, r + 4f * d, fillPaint)

        // 2. Animated orbital halo / reactive voice waveform rings
        when (currentState) {
            OrbState.LISTENING, OrbState.SPEAKING -> {
                val speed = if (currentState == OrbState.SPEAKING) 4.2f else 3.2f
                for (i in 0..1) {
                    val wave = 0.5f + 0.5f * sin(phase * speed - i * 1.4f)
                    val pad = (2.5f + i * 3.8f + 3.5f * wave) * d
                    val alpha = 210 - i * 75
                    ringPaint.color = withAlpha(accentColor, alpha)
                    ringPaint.strokeWidth = (2.2f - i * 0.5f) * d
                    canvas.drawCircle(cx, cy, r + pad, ringPaint)
                }
            }
            OrbState.THINKING, OrbState.ACTING -> {
                val startDeg = (phase * 155f) % 360f
                val span = if (currentState == OrbState.THINKING) 85f else 115f
                val pad = 2.5f * d
                arcRect.set(cx - r - pad, cy - r - pad, cx + r + pad, cy + r + pad)
                ringPaint.color = withAlpha(accentColor, 235)
                ringPaint.strokeWidth = 2.4f * d
                canvas.drawArc(arcRect, startDeg, span, false, ringPaint)
                if (currentState == OrbState.THINKING) {
                    ringPaint.color = withAlpha(colorSecondary, 210)
                    ringPaint.strokeWidth = 2.0f * d
                    canvas.drawArc(arcRect, (startDeg + 180f) % 360f, 85f, false, ringPaint)
                }
            }
            else -> {
                ringPaint.color = withAlpha(accentColor, (145 + 75 * breath).toInt())
                ringPaint.strokeWidth = 1.8f * d
                canvas.drawCircle(cx, cy, r + 1.8f * d, ringPaint)
            }
        }

        // 3. Cached procedural glass orb (RadialGradient)
        radialShader?.let {
            fillPaint.shader = it
            canvas.drawCircle(cx, cy, r, fillPaint)
        }

        // 4. Cached iridescent swirl (SweepGradient)
        sweepShader?.let { sweep ->
            swirlMatrix.setRotate((phase * 60f) % 360f, cx, cy)
            sweep.setLocalMatrix(swirlMatrix)
            fillPaint.shader = sweep
            canvas.drawCircle(cx, cy, (r - 2.5f * d).coerceAtLeast(1f), fillPaint)
        }

        // 5. Inner dark core
        fillPaint.shader = null
        val innerR = r * (0.44f + 0.05f * breath) + 2f * d
        fillPaint.color = colorInnerCore
        canvas.drawCircle(cx, cy, innerR, fillPaint)

        // 6. Expressive companion eyes or crisp X when paused/error
        if (currentState == OrbState.PAUSED || currentState == OrbState.ERROR) {
            val xOff = r * 0.22f
            canvas.drawLine(cx - xOff, cy - xOff, cx + xOff, cy + xOff, xPaint)
            canvas.drawLine(cx - xOff, cy + xOff, cx + xOff, cy - xOff, xPaint)
        } else {
            val eyeDx = r * 0.21f
            val eyeDy = if (shouldAnimate()) sin(phase * 1.8f) * 1.2f * d else 0f
            val eyeH = if (currentState == OrbState.THINKING) 2.2f * d else r * 0.17f
            val eyeW = r * 0.12f
            val corner = 2f * d

            if (currentState == OrbState.ACTING) {
                fillPaint.color = colorEyeGlow
                val glowRx = eyeW * 1.35f
                val glowRy = maxOf(eyeH, eyeW) * 1.1f
                canvas.drawOval(cx - eyeDx - glowRx, cy + eyeDy - glowRy, cx - eyeDx + glowRx, cy + eyeDy + glowRy, fillPaint)
                canvas.drawOval(cx + eyeDx - glowRx, cy + eyeDy - glowRy, cx + eyeDx + glowRx, cy + eyeDy + glowRy, fillPaint)
                fillPaint.color = colorEyeAct
            } else {
                fillPaint.color = colorEyeDefault
            }

            eyeRect.set(cx - eyeDx - eyeW / 2f, cy - eyeH / 2f + eyeDy, cx - eyeDx + eyeW / 2f, cy + eyeH / 2f + eyeDy)
            canvas.drawRoundRect(eyeRect, corner, corner, fillPaint)
            eyeRect.set(cx + eyeDx - eyeW / 2f, cy - eyeH / 2f + eyeDy, cx + eyeDx + eyeW / 2f, cy + eyeH / 2f + eyeDy)
            canvas.drawRoundRect(eyeRect, corner, corner, fillPaint)
        }

        // 7. Cached top glass specular reflection
        specularShader?.let {
            fillPaint.shader = it
            specRect.set(cx - r * 0.62f, cy - r * 0.86f, cx + r * 0.62f, cy - r * 0.30f)
            canvas.drawOval(specRect, fillPaint)
        }

        // 8. Voice-only indicator (MCP server stopped)
        if (!mcpRunning && currentState != OrbState.PAUSED && currentState != OrbState.ERROR) {
            canvas.drawCircle(cx, cy, r + 3.2f * d, voiceOnlyRingPaint)
            val dotX = cx + r * 0.68f
            val dotY = cy + r * 0.68f
            fillPaint.shader = null
            fillPaint.color = colorCoreIdle
            canvas.drawCircle(dotX, dotY, 5.4f * d, fillPaint)
            fillPaint.color = colorAmber
            canvas.drawCircle(dotX, dotY, 3.8f * d, fillPaint)
        }
    }
}
