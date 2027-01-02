package dev.leusis.app.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import dev.leusis.app.R
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.ConfirmationRequest
import dev.leusis.app.core.LeusisState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class LeusisOverlayManager(
    private val context: Context,
    private val onSingleTap: () -> Unit = {},
    private val onLongPress: () -> Unit = {},
    private val onSendEditedText: (String) -> Unit = {}
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: OrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var rippleView: RippleOverlayView? = null
    private var rippleParams: WindowManager.LayoutParams? = null
    private var confirmView: View? = null
    private var pillContainer: View? = null
    private var pillScrollView: ScrollView? = null
    private var pillView: TextView? = null
    private var editorView: View? = null
    private var currentPillText: String = ""
    private var screenReceiverRegistered = false
    private val tempHideCount = AtomicInteger(0)

    private val hidePillRunnable = Runnable { hideStatusPill() }
    private val singleTapRunnable = Runnable { onSingleTap() }
    private var orbMoved = false
    private val longPressRunnable = Runnable {
        if (!orbMoved) {
            mainHandler.removeCallbacks(singleTapRunnable)
            onLongPress()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> orbView?.setScreenOn(true)
                Intent.ACTION_SCREEN_OFF -> orbView?.setScreenOn(false)
            }
        }
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    fun start() {
        mainHandler.post {
            registerScreenReceiver()
            attachRippleOverlay()
            attachOrb()
            observeState()
        }
    }

    fun stop() {
        scope.cancel()
        mainHandler.post {
            unregisterScreenReceiver()
            mainHandler.removeCallbacks(hidePillRunnable)
            mainHandler.removeCallbacks(singleTapRunnable)
            mainHandler.removeCallbacks(longPressRunnable)
            removeViewSafe(orbView)
            removeViewSafe(rippleView)
            removeViewSafe(confirmView)
            removeViewSafe(pillContainer)
            removeViewSafe(editorView)
            orbView = null
            orbParams = null
            rippleView = null
            rippleParams = null
            confirmView = null
            pillContainer = null
            pillScrollView = null
            pillView = null
            editorView = null
            tempHideCount.set(0)
        }
    }

    fun pushOrbHidden() {
        tempHideCount.incrementAndGet()
        mainHandler.post {
            mainHandler.removeCallbacks(hidePillRunnable)
            pillContainer?.alpha = 0f
            pillContainer?.visibility = View.GONE
            hideStatusPillImmediate()
            applyOrbVisibility()
            orbView?.alpha = 0f
        }
    }

    fun popOrbHidden() {
        val next = tempHideCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (next == 0) {
            mainHandler.post {
                orbView?.alpha = 1f
                applyOrbVisibility()
            }
        }
    }

    private fun applyOrbVisibility() {
        val view = orbView
        val visibleSetting = LeusisState.orbVisible.value
        val hiddenTemporarily = tempHideCount.get() > 0
        view?.visibility = when {
            !visibleSetting -> View.GONE
            hiddenTemporarily -> View.INVISIBLE
            else -> View.VISIBLE
        }
        pillContainer?.visibility = if (hiddenTemporarily) View.INVISIBLE else View.VISIBLE
    }

    fun showTapRipple(x: Float, y: Float) {
        mainHandler.post {
            rippleView?.triggerRipple(x, y)
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            ContextCompat.registerReceiver(
                context,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenReceiverRegistered = true
        } catch (e: Exception) {
            LeusisState.log("Screen receiver error: ${e.message}")
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            context.unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        screenReceiverRegistered = false
    }

    private fun observeState() {
        scope.launch {
            LeusisState.orbState.collect { state ->
                orbView?.setOrbState(state)
            }
        }
        scope.launch {
            LeusisState.orbVisible.collect {
                applyOrbVisibility()
            }
        }
        scope.launch {
            LeusisState.pendingConfirmation.collect { req ->
                if (req != null) showConfirmationCard(req) else hideConfirmationCard()
            }
        }
        scope.launch {
            LeusisState.statusPill.collect { msg ->
                val text = msg.text
                if (!text.isNullOrBlank()) showStatusPill(text) else hideStatusPill()
            }
        }
        scope.launch {
            LeusisState.serverRunning.collect { running ->
                orbView?.setMcpRunning(running)
            }
        }
        scope.launch {
            LeusisState.keepScreenOn.collect { enabled ->
                applyKeepAwakeFlag(enabled)
            }
        }
        scope.launch {
            ActiveCallGuard.isPhoneCallActive.collect { active ->
                if (active) {
                    hideStatusPillImmediate()
                    hideTranscriptEditor()
                    hideConfirmationCard()
                }
            }
        }
    }

    private fun applyKeepAwakeFlag(enabled: Boolean) {
        val view = rippleView ?: return
        val params = rippleParams ?: return
        val nextFlags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        if (nextFlags != params.flags) {
            params.flags = nextFlags
            updateViewLayoutSafe(view, params)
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

    private fun handlePillClick() {
        val raw = currentPillText
        if (raw.startsWith("«") && raw.endsWith("»")) {
            val editable = raw.removePrefix("«").removeSuffix("»").trim()
            showTranscriptEditor(editable)
        } else if (raw.startsWith("💬 ")) {
            mainHandler.removeCallbacks(hidePillRunnable)
            hideStatusPill()
        }
    }

    private fun showStatusPill(text: String) {
        if (editorView != null || tempHideCount.get() > 0) return
        mainHandler.removeCallbacks(hidePillRunnable)

        val isTranscript = text.startsWith("«") && text.endsWith("»")
        val isSubtitle = text.startsWith("💬 ")
        val hideDelay = when {
            isSubtitle -> 10_000L
            isTranscript -> 5_500L
            else -> 2_800L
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
            existingBox.visibility = if (tempHideCount.get() > 0) View.INVISIBLE else View.VISIBLE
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
            setOnClickListener { handlePillClick() }
        }

        val maxLines = if (isSubtitle) 6 else 2
        val maxH = (tv.lineHeight * maxLines) + dp(4)
        val sv = MaxHeightScrollView(context, maxH).apply {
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
            setOnClickListener { handlePillClick() }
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

        container.visibility = if (tempHideCount.get() > 0) View.INVISIBLE else View.VISIBLE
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
        currentPillText = ""
    }

    private fun hideStatusPillImmediate() {
        removeViewImmediateSafe(pillContainer)
        pillContainer = null
        pillScrollView = null
        pillView = null
        currentPillText = ""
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
            text = context.getString(R.string.editor_title)
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        }

        val editText = EditText(context).apply {
            setText(initialText)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            hint = context.getString(R.string.editor_hint)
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
            text = context.getString(R.string.btn_close)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#475569"))
            setOnClickListener { hideTranscriptEditor() }
        }

        val sendBtn = Button(context).apply {
            text = context.getString(R.string.btn_send)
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
            @Suppress("DEPRECATION")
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

    private fun clampOrbParams(params: WindowManager.LayoutParams, size: Int) {
        val dm = context.resources.displayMetrics
        val maxX = (dm.widthPixels - size).coerceAtLeast(0)
        val minY = dp(24)
        val maxY = (dm.heightPixels - size - dp(24)).coerceAtLeast(minY)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun updateViewLayoutSafe(view: View, params: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrb() {
        if (orbView != null) return
        val size = dp(68)
        val dm = context.resources.displayMetrics

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - size - dp(12)).coerceAtLeast(0)
            y = dp(240)
        }
        clampOrbParams(params, size)

        val view = OrbView(context)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var lastTapTime = 0L

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    orbMoved = false
                    mainHandler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        orbMoved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    clampOrbParams(params, size)
                    updateViewLayoutSafe(view, params)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    orbMoved = false
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (orbMoved) {
                        val sw = context.resources.displayMetrics.widthPixels
                        params.x = if (params.x + size / 2 < sw / 2) dp(12) else sw - size - dp(12)
                        clampOrbParams(params, size)
                        updateViewLayoutSafe(view, params)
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
            applyOrbVisibility()
        } catch (e: Exception) {
            LeusisState.log("Orb attach error: ${e.message}")
            orbView = null
            orbParams = null
        }
    }

    private fun attachRippleOverlay() {
        if (rippleView != null) return
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val flags = if (LeusisState.keepScreenOn.value) {
            baseFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            baseFlags
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        val view = RippleOverlayView(context)
        rippleParams = params
        rippleView = view
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            LeusisState.log("Ripple overlay error: ${e.message}")
            rippleView = null
            rippleParams = null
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
            text = context.getString(R.string.btn_deny)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DC2626"))
            setOnClickListener { LeusisState.resolveConfirmation(false) }
        }

        val approveBtn = Button(context).apply {
            text = context.getString(R.string.btn_approve)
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
            confirmView = null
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

    private fun removeViewImmediateSafe(view: View?) {
        if (view != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
                removeViewSafe(view)
            }
        }
    }
}
