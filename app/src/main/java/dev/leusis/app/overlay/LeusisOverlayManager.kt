package dev.leusis.app.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.leusis.app.MainActivity
import dev.leusis.app.core.ConfirmationRequest
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import kotlinx.coroutines.*
import kotlin.math.abs

class LeusisOverlayManager(
    private val context: Context,
    private val onSingleTap: () -> Unit = {}
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: OrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var rippleView: RippleOverlayView? = null
    private var confirmView: View? = null
    private var pillView: TextView? = null
    private val hidePillRunnable = Runnable { hideStatusPill() }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    fun start() {
        mainHandler.post {
            attachRippleOverlay()
            attachOrb()
            observeState()
        }
    }

    fun stop() {
        scope.cancel()
        mainHandler.post {
            mainHandler.removeCallbacks(hidePillRunnable)
            removeViewSafe(orbView)
            removeViewSafe(rippleView)
            removeViewSafe(confirmView)
            removeViewSafe(pillView)
            orbView = null
            rippleView = null
            confirmView = null
            pillView = null
        }
    }

    fun setOrbTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            val shouldShow = !hidden && LeusisState.orbVisible.value
            orbView?.visibility = if (shouldShow) View.VISIBLE else View.INVISIBLE
        }
    }

    fun showTapRipple(x: Float, y: Float) {
        mainHandler.post {
            rippleView?.triggerRipple(x, y)
        }
    }

    private fun observeState() {
        scope.launch {
            LeusisState.orbState.collect { state ->
                orbView?.setOrbState(state)
            }
        }
        scope.launch {
            LeusisState.orbVisible.collect { visible ->
                orbView?.visibility = if (visible) View.VISIBLE else View.GONE
            }
        }
        scope.launch {
            LeusisState.pendingConfirmation.collect { req ->
                if (req != null) showConfirmationCard(req) else hideConfirmationCard()
            }
        }
        scope.launch {
            LeusisState.statusPill.collect { text ->
                if (!text.isNullOrBlank()) showStatusPill(text) else hideStatusPill()
            }
        }
    }

    private fun showStatusPill(text: String) {
        mainHandler.removeCallbacks(hidePillRunnable)
        hideStatusPill()

        val tv = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DD0F172A"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
        }

        val maxW = (context.resources.displayMetrics.widthPixels * 0.78f).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }
        tv.maxWidth = maxW

        pillView = tv
        try {
            wm.addView(tv, params)
            mainHandler.postDelayed(hidePillRunnable, 2800L)
        } catch (_: Exception) {
        }
    }

    private fun hideStatusPill() {
        removeViewSafe(pillView)
        pillView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrb() {
        if (orbView != null) return
        val size = dp(52)
        val screenWidth = context.resources.displayMetrics.widthPixels

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - size - dp(12)
            y = dp(240)
        }

        val view = OrbView(context)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var lastTapTime = 0L

        val singleTapRunnable = Runnable {
            onSingleTap()
        }

        val longPressRunnable = Runnable {
            if (!moved) {
                mainHandler.removeCallbacks(singleTapRunnable)
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    mainHandler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    wm.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (moved) {
                        val sw = context.resources.displayMetrics.widthPixels
                        params.x = if (params.x + size / 2 < sw / 2) dp(12) else sw - size - dp(12)
                        wm.updateViewLayout(view, params)
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 320L) {
                            mainHandler.removeCallbacks(singleTapRunnable)
                            LeusisState.togglePause()
                            lastTapTime = 0L
                        } else {
                            lastTapTime = now
                            mainHandler.postDelayed(singleTapRunnable, 330L)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        orbParams = params
        orbView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            LeusisState.log("Orb attach error: ${e.message}")
        }
    }

    private fun attachRippleOverlay() {
        if (rippleView != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        val view = RippleOverlayView(context)
        rippleView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            LeusisState.log("Ripple overlay error: ${e.message}")
        }
    }

    private fun showConfirmationCard(req: ConfirmationRequest) {
        hideConfirmationCard()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE161B22"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
        }

        val titleTv = TextView(context).apply {
            text = req.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
        }

        val detailsTv = TextView(context).apply {
            text = req.details
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, dp(14))
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val denyBtn = Button(context).apply {
            text = "Deny"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DC2626"))
            setOnClickListener { LeusisState.resolveConfirmation(false) }
        }

        val approveBtn = Button(context).apply {
            text = "Approve"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#16A34A"))
            setOnClickListener { LeusisState.resolveConfirmation(true) }
        }

        val lpBtn = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }

        btnRow.addView(denyBtn)
        btnRow.addView(approveBtn, lpBtn)
        card.addView(titleTv)
        card.addView(detailsTv)
        card.addView(btnRow)

        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.86f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }

        confirmView = card
        try {
            wm.addView(card, params)
        } catch (e: Exception) {
            LeusisState.log("Confirm card error: ${e.message}")
            LeusisState.resolveConfirmation(false)
        }
    }

    private fun hideConfirmationCard() {
        removeViewSafe(confirmView)
        confirmView = null
    }

    private fun removeViewSafe(view: View?) {
        if (view != null) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
    }

    private class OrbView(context: Context) : View(context) {
        private var currentColor = Color.parseColor("#06B6D4")
        private var pulseProgress = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }

        private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                pulseProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }

        fun setOrbState(state: OrbState) {
            currentColor = when (state) {
                OrbState.IDLE -> Color.parseColor("#06B6D4")
                OrbState.LISTENING -> Color.parseColor("#A855F7")
                OrbState.THINKING -> Color.parseColor("#3B82F6")
                OrbState.ACTING -> Color.parseColor("#10B981")
                OrbState.SPEAKING -> Color.parseColor("#EC4899")
                OrbState.CONFIRMING -> Color.parseColor("#F59E0B")
                OrbState.PAUSED -> Color.parseColor("#EF4444")
                OrbState.ERROR -> Color.parseColor("#EF4444")
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(width, height) / 2f) - 8f

            bgPaint.color = Color.parseColor("#CC0F172A")
            canvas.drawCircle(cx, cy, radius, bgPaint)

            ringPaint.color = currentColor
            ringPaint.alpha = (160 + (95 * pulseProgress)).toInt()
            canvas.drawCircle(cx, cy, radius - 3f, ringPaint)

            corePaint.color = currentColor
            canvas.drawCircle(cx, cy, radius * (0.32f + 0.12f * pulseProgress), corePaint)
        }

        override fun onDetachedFromWindow() {
            pulseAnimator.cancel()
            super.onDetachedFromWindow()
        }
    }

    private class RippleOverlayView(context: Context) : View(context) {
        private var rx = -1f
        private var ry = -1f
        private var progress = 1f
        private var animator: ValueAnimator? = null

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            color = Color.parseColor("#10B981")
        }

        fun triggerRipple(x: Float, y: Float) {
            rx = x
            ry = y
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 400L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (progress >= 1f || rx < 0f) return
            val radius = 20f + 90f * progress
            paint.alpha = ((1f - progress) * 230).toInt()
            canvas.drawCircle(rx, ry, radius, paint)
        }
    }
}