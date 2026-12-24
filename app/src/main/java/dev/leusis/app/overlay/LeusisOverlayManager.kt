package dev.leusis.app.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.leusis.app.MainActivity
import dev.leusis.app.core.ConfirmationRequest
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.OrbState
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.sin

class LeusisOverlayManager(
    private val context: Context,
    private val onSingleTap: () -> Unit = {},
    private val onSendEditedText: (String) -> Unit = {}
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: OrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var rippleView: RippleOverlayView? = null
    private var confirmView: View? = null
    private var pillContainer: View? = null
    private var pillScrollView: ScrollView? = null
    private var pillView: TextView? = null
    private var editorView: View? = null
    private var currentPillText: String = ""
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
            removeViewSafe(pillContainer)
            removeViewSafe(editorView)
            orbView = null
            rippleView = null
            confirmView = null
            pillContainer = null
            pillScrollView = null
            pillView = null
            editorView = null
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
        scope.launch {
            LeusisState.serverRunning.collect { running ->
                orbView?.setMcpRunning(running)
            }
        }
    }

    private fun scrollPillToBottom(sv: ScrollView, tv: TextView) {
        val scrollAction = Runnable {
            if (pillScrollView === sv && pillView === tv) {
                val targetY = (tv.height - sv.height).coerceAtLeast(0)
                sv.scrollTo(0, targetY)
            }
        }
        sv.post(scrollAction)
        sv.postDelayed(scrollAction, 45L)
    }

    private fun showStatusPill(text: String) {
        if (editorView != null) return
        mainHandler.removeCallbacks(hidePillRunnable)

        val isTranscript = text.startsWith("«") && text.endsWith("»")
        val isSubtitle = text.startsWith("💬 ")
        val hideDelay = when {
            isSubtitle -> 10_000L
            isTranscript -> 5500L
            else -> 2800L
        }
        val strokeHex = when {
            isSubtitle -> "#10B981"
            isTranscript -> "#22D3EE"
            else -> "#38BDF8"
        }
        val wasSubtitle = currentPillText.startsWith("💬 ")
        currentPillText = text

        val existingTv = pillView
        val existingSv = pillScrollView
        val existingBox = pillContainer
        if (existingTv != null && existingSv != null && existingBox != null && wasSubtitle == isSubtitle) {
            (existingBox.background as? GradientDrawable)?.setStroke(dp(1), Color.parseColor(strokeHex))
            existingTv.text = text
            scrollPillToBottom(existingSv, existingTv)
            mainHandler.postDelayed(hidePillRunnable, hideDelay)
            return
        }

        hideStatusPill()

        val maxW = (context.resources.displayMetrics.widthPixels * 0.82f).toInt()
        val innerMaxW = (maxW - dp(28)).coerceAtLeast(dp(120))

        val tv = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxWidth = innerMaxW
            setOnClickListener {
                val raw = currentPillText
                if (raw.startsWith("«") && raw.endsWith("»")) {
                    val editable = raw.removePrefix("«").removeSuffix("»").trim()
                    showTranscriptEditor(editable)
                } else if (raw.startsWith("💬 ")) {
                    mainHandler.removeCallbacks(hidePillRunnable)
                    hideStatusPill()
                }
            }
        }

        val maxLines = if (isSubtitle) 6 else 2
        val twoLinesMaxH = (tv.lineHeight * maxLines) + dp(4)
        val sv = MaxHeightScrollView(context, twoLinesMaxH).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                tv,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        tv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val targetY = (tv.height - sv.height).coerceAtLeast(0)
            if (sv.scrollY != targetY) {
                sv.scrollTo(0, targetY)
            }
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DD0F172A"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor(strokeHex))
            }
            addView(
                sv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            setOnClickListener {
                val raw = currentPillText
                if (raw.startsWith("«") && raw.endsWith("»")) {
                    val editable = raw.removePrefix("«").removeSuffix("»").trim()
                    showTranscriptEditor(editable)
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }

        pillContainer = container
        pillScrollView = sv
        pillView = tv
        try {
            wm.addView(container, params)
            scrollPillToBottom(sv, tv)
            mainHandler.postDelayed(hidePillRunnable, hideDelay)
        } catch (_: Exception) {
            pillContainer = null
            pillScrollView = null
            pillView = null
        }
    }

    private fun hideStatusPill() {
        removeViewSafe(pillContainer)
        pillContainer = null
        pillScrollView = null
        pillView = null
    }

    private fun showTranscriptEditor(initialText: String) {
        mainHandler.removeCallbacks(hidePillRunnable)
        hideStatusPill()
        hideTranscriptEditor()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20F172A"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#22D3EE"))
            }
        }

        val titleTv = TextView(context).apply {
            text = "Επεξεργασία εντολής"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        }

        val editText = EditText(context).apply {
            setText(initialText)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            hint = "Γράψε ή διόρθωσε την εντολή..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            isVerticalScrollBarEnabled = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1E293B"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    hideTranscriptEditor()
                    true
                } else {
                    false
                }
            }
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
        }

        val closeBtn = Button(context).apply {
            text = "Κλείσιμο"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#475569"))
            setOnClickListener { hideTranscriptEditor() }
        }

        val sendBtn = Button(context).apply {
            text = "Αποστολή"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0284C7"))
            setOnClickListener {
                val edited = editText.text?.toString()?.trim().orEmpty()
                hideTranscriptEditor()
                if (edited.isNotEmpty()) {
                    onSendEditedText(edited)
                }
            }
        }

        val lpSend = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }

        btnRow.addView(closeBtn)
        btnRow.addView(sendBtn, lpSend)
        card.addView(titleTv)
        card.addView(
            editText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(btnRow)

        val params = WindowManager.LayoutParams(
            (context.resources.displayMetrics.widthPixels * 0.90f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(74)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        editorView = card
        try {
            wm.addView(card, params)
            editText.requestFocus()
            editText.setSelection(editText.text?.length ?: 0)
            mainHandler.postDelayed({
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
            }, 120L)
        } catch (e: Exception) {
            LeusisState.log("Transcript editor error: ${e.message}")
            editorView = null
        }
    }

    private fun hideTranscriptEditor() {
        val current = editorView ?: return
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(current.windowToken, 0)
        } catch (_: Exception) {
        }
        removeViewSafe(current)
        editorView = null
    }

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capped)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrb() {
        if (orbView != null) return
        val size = dp(68)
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
        private var currentState = OrbState.IDLE
        private var mcpRunning = LeusisState.serverRunning.value
        private var accentColor = Color.parseColor("#22D3EE")
        private val secondaryColor = Color.parseColor("#0EA5E9")
        private var coreColor = Color.parseColor("#0F172A")
        private var phase = 0f

        private val d = context.resources.displayMetrics.density
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val voiceOnlyRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * d
            color = Color.parseColor("#F59E0B")
            pathEffect = DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
        }
        private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FCA5A5")
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * d
            strokeCap = Paint.Cap.ROUND
        }
        private val swirlMatrix = Matrix()
        private val arcRect = RectF()
        private val eyeRect = RectF()
        private val specRect = RectF()

        private var lastTimeNs = System.nanoTime()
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
            start()
        }

        private fun withAlpha(color: Int, alpha: Int): Int {
            return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        }

        fun setMcpRunning(running: Boolean) {
            mcpRunning = running
            invalidate()
        }

        fun setOrbState(state: OrbState) {
            currentState = state
            when (state) {
                OrbState.IDLE -> {
                    accentColor = Color.parseColor("#22D3EE")
                    coreColor = Color.parseColor("#0F172A")
                }
                OrbState.LISTENING -> {
                    accentColor = Color.parseColor("#22D3EE")
                    coreColor = Color.parseColor("#083344")
                }
                OrbState.THINKING -> {
                    accentColor = Color.parseColor("#A855F7")
                    coreColor = Color.parseColor("#2E1065")
                }
                OrbState.ACTING -> {
                    accentColor = Color.parseColor("#38BDF8")
                    coreColor = Color.parseColor("#0C4A6E")
                }
                OrbState.SPEAKING -> {
                    accentColor = Color.parseColor("#C084FC")
                    coreColor = Color.parseColor("#2E1065")
                }
                OrbState.CONFIRMING -> {
                    accentColor = Color.parseColor("#F59E0B")
                    coreColor = Color.parseColor("#451A03")
                }
                OrbState.PAUSED, OrbState.ERROR -> {
                    accentColor = Color.parseColor("#EF4444")
                    coreColor = Color.parseColor("#450A0A")
                }
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - (10f * d)
            val breath = 0.5f + 0.5f * sin(phase * 1.4f)

            // 1. Outer breathing glow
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
                        val alpha = (210 - i * 75)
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
                        ringPaint.color = withAlpha(secondaryColor, 210)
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

            // 3. Multi-layered procedural glass orb (RadialGradient)
            fillPaint.shader = RadialGradient(
                cx - r * 0.28f,
                cy - r * 0.30f,
                r * 1.3f,
                intArrayOf(
                    withAlpha(accentColor, 240),
                    withAlpha(secondaryColor, 210),
                    withAlpha(coreColor, 245)
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, fillPaint)

            // 4. Rotating iridescent swirl (SweepGradient)
            val sweep = SweepGradient(
                cx,
                cy,
                intArrayOf(
                    withAlpha(accentColor, 90),
                    Color.argb(20, 255, 255, 255),
                    withAlpha(accentColor, 90)
                ),
                floatArrayOf(0f, 0.5f, 1f)
            )
            swirlMatrix.setRotate((phase * 60f) % 360f, cx, cy)
            sweep.setLocalMatrix(swirlMatrix)
            fillPaint.shader = sweep
            canvas.drawCircle(cx, cy, (r - 2.5f * d).coerceAtLeast(1f), fillPaint)

            // 5. Inner dark core
            fillPaint.shader = null
            val innerR = r * (0.44f + 0.05f * breath) + 2f * d
            fillPaint.color = Color.argb(165, 8, 15, 32)
            canvas.drawCircle(cx, cy, innerR, fillPaint)

            // 6. Expressive companion eyes or crisp X when paused/error
            if (currentState == OrbState.PAUSED || currentState == OrbState.ERROR) {
                val xOff = r * 0.22f
                canvas.drawLine(cx - xOff, cy - xOff, cx + xOff, cy + xOff, xPaint)
                canvas.drawLine(cx - xOff, cy + xOff, cx + xOff, cy - xOff, xPaint)
            } else {
                val eyeDx = r * 0.21f
                val eyeDy = sin(phase * 1.8f) * 1.2f * d
                val eyeH = if (currentState == OrbState.THINKING) 2.2f * d else r * 0.17f
                val eyeW = r * 0.12f
                val corner = 2f * d

                if (currentState == OrbState.ACTING) {
                    fillPaint.color = Color.argb(95, 250, 204, 21)
                    val glowRx = eyeW * 1.35f
                    val glowRy = maxOf(eyeH, eyeW) * 1.1f
                    canvas.drawOval(cx - eyeDx - glowRx, cy + eyeDy - glowRy, cx - eyeDx + glowRx, cy + eyeDy + glowRy, fillPaint)
                    canvas.drawOval(cx + eyeDx - glowRx, cy + eyeDy - glowRy, cx + eyeDx + glowRx, cy + eyeDy + glowRy, fillPaint)
                    fillPaint.color = Color.parseColor("#FDE047")
                } else {
                    fillPaint.color = Color.parseColor("#F8FAFC")
                }

                eyeRect.set(cx - eyeDx - eyeW / 2f, cy - eyeH / 2f + eyeDy, cx - eyeDx + eyeW / 2f, cy + eyeH / 2f + eyeDy)
                canvas.drawRoundRect(eyeRect, corner, corner, fillPaint)
                eyeRect.set(cx + eyeDx - eyeW / 2f, cy - eyeH / 2f + eyeDy, cx + eyeDx + eyeW / 2f, cy + eyeH / 2f + eyeDy)
                canvas.drawRoundRect(eyeRect, corner, corner, fillPaint)
            }

            // 7. Top glass specular reflection
            fillPaint.shader = LinearGradient(
                cx, cy - r, cx, cy,
                Color.argb(115, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP
            )
            specRect.set(cx - r * 0.62f, cy - r * 0.86f, cx + r * 0.62f, cy - r * 0.30f)
            canvas.drawOval(specRect, fillPaint)

            // 8. Voice-only indicator (MCP server stopped)
            if (!mcpRunning && currentState != OrbState.PAUSED && currentState != OrbState.ERROR) {
                canvas.drawCircle(cx, cy, r + 3.2f * d, voiceOnlyRingPaint)
                val dotX = cx + r * 0.68f
                val dotY = cy + r * 0.68f
                fillPaint.shader = null
                fillPaint.color = Color.parseColor("#0F172A")
                canvas.drawCircle(dotX, dotY, 5.4f * d, fillPaint)
                fillPaint.color = Color.parseColor("#F59E0B")
                canvas.drawCircle(dotX, dotY, 3.8f * d, fillPaint)
            }
        }

        override fun onDetachedFromWindow() {
            frameAnimator.cancel()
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