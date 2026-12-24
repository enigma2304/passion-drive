package com.passiondrive.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.passiondrive.app.R
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * Compact, draggable dark-glass floating control bar displayed above all apps during a
 * live Passion Drive session.
 *
 * Features:
 * - Drag handle + live status indicator dot + animated 5-bar voice level meter
 * - Mic mute toggle, Screen-share pause/resume toggle, Keyboard quick-command toggle
 * - Unmistakable high-contrast crimson STOP emergency kill-switch button
 * - Optional single-line rolling live caption / privacy pause banner
 * - Expandable inline text command input that temporarily requests focus only while typing
 */
class FloatingControlBarView(
    context: Context,
    private val onDragDelta: (dx: Int, dy: Int) -> Unit,
    private val onToggleMute: () -> Unit,
    private val onToggleScreenPause: () -> Unit,
    private val onStopClicked: () -> Unit,
    private val onSendCommand: (String) -> Unit,
    private val onKeyboardFocusChanged: (Boolean) -> Unit
) : FrameLayout(context) {

    private val containerCard: LinearLayout
    private val containerBg: GradientDrawable
    private val statusDot: View
    private val statusDotBg: GradientDrawable
    private val waveformView: MiniWaveformView
    private val micButton: ImageView
    private val micButtonBg: GradientDrawable
    private val screenButton: ImageView
    private val screenButtonBg: GradientDrawable
    private val keyboardButton: ImageView
    private val keyboardButtonBg: GradientDrawable
    private val captionText: TextView
    private val commandRow: LinearLayout
    private val commandInput: EditText

    private var accentColorInt: Int = Color.parseColor("#FF4D6D")
    private var showCaptions: Boolean = true
    private var isCommandExpanded: Boolean = false

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var isDragging = false

    init {
        containerBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24f)
            setColor(Color.parseColor("#F011151E"))
            setStroke(dpInt(1.2f), Color.parseColor("#4794A3B8"))
        }

        containerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = containerBg
            elevation = dp(12f)
            setPadding(dpInt(10f), dpInt(8f), dpInt(10f), dpInt(8f))
        }

        // Main compact pill row
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Drag handle + status dot + waveform zone
        val dragCluster = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(4f), dpInt(4f), dpInt(8f), dpInt(4f))
        }

        statusDotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#FF10B981"))
        }
        statusDot = View(context).apply {
            background = statusDotBg
        }
        dragCluster.addView(statusDot, LinearLayout.LayoutParams(dpInt(9f), dpInt(9f)))

        waveformView = MiniWaveformView(context).apply {
            setAccentColor(accentColorInt)
        }
        dragCluster.addView(
            waveformView,
            LinearLayout.LayoutParams(dpInt(34f), dpInt(20f)).apply {
                marginStart = dpInt(8f)
            }
        )

        attachDragListener(dragCluster)
        topRow.addView(dragCluster)

        // Mic Mute Toggle
        micButtonBg = circleButtonBg(Color.parseColor("#FF1D2433"), Color.parseColor("#3394A3B8"))
        micButton = createIconButton(R.drawable.ic_overlay_mic, micButtonBg, "Toggle Microphone") {
            onToggleMute()
        }
        topRow.addView(micButton, buttonLayoutParams())

        // Screen Pause/Resume Toggle
        screenButtonBg = circleButtonBg(Color.parseColor("#FF1D2433"), Color.parseColor("#3394A3B8"))
        screenButton = createIconButton(R.drawable.ic_overlay_screen, screenButtonBg, "Pause or Resume Screen Share") {
            onToggleScreenPause()
        }
        topRow.addView(screenButton, buttonLayoutParams())

        // Keyboard Quick Command Toggle
        keyboardButtonBg = circleButtonBg(Color.parseColor("#FF1D2433"), Color.parseColor("#3394A3B8"))
        keyboardButton = createIconButton(R.drawable.ic_overlay_keyboard, keyboardButtonBg, "Type Command") {
            setCommandInputExpanded(!isCommandExpanded)
        }
        topRow.addView(keyboardButton, buttonLayoutParams())

        // High-Contrast Emergency STOP Pill
        val stopPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#FFDC2626"))
                setStroke(dpInt(1f), Color.parseColor("#66FFFFFF"))
            }
            setPadding(dpInt(11f), dpInt(6f), dpInt(12f), dpInt(6f))
            isClickable = true
            isFocusable = true
            contentDescription = "Emergency Stop Passion Drive"
            setOnClickListener {
                setCommandInputExpanded(false)
                onStopClicked()
            }
        }
        val stopIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_overlay_stop)
            setColorFilter(Color.WHITE)
        }
        val stopLabel = TextView(context).apply {
            text = context.getString(R.string.overlay_stop)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dpInt(4f), 0, 0, 0)
        }
        stopPill.addView(stopIcon, LinearLayout.LayoutParams(dpInt(13f), dpInt(13f)))
        stopPill.addView(stopLabel)

        topRow.addView(
            stopPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dpInt(34f)
            ).apply {
                marginStart = dpInt(6f)
            }
        )

        containerCard.addView(topRow)

        // Rolling single-line caption / status banner
        captionText = TextView(context).apply {
            setTextColor(Color.parseColor("#FFE2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dpInt(6f), dpInt(5f), dpInt(6f), dpInt(1f))
            visibility = View.GONE
        }
        attachDragListener(captionText)
        containerCard.addView(
            captionText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        // Expandable inline quick text-command input row
        commandRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(2f), dpInt(8f), dpInt(2f), dpInt(2f))
            visibility = View.GONE
        }

        commandInput = EditText(context).apply {
            hint = context.getString(R.string.overlay_command_hint)
            setHintTextColor(Color.parseColor("#FF64748B"))
            setTextColor(Color.parseColor("#FFF8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12f)
                setColor(Color.parseColor("#FF1B212E"))
                setStroke(dpInt(1f), Color.parseColor("#FF334155"))
            }
            setPadding(dpInt(10f), dpInt(7f), dpInt(10f), dpInt(7f))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    submitCommand()
                    true
                } else {
                    false
                }
            }
        }

        val sendBtn = createIconButton(
            R.drawable.ic_overlay_send,
            circleButtonBg(Color.parseColor("#FFFF4D6D"), Color.parseColor("#66FFFFFF")),
            "Send Command"
        ) {
            submitCommand()
        }

        val closeBtn = createIconButton(
            R.drawable.ic_overlay_close,
            circleButtonBg(Color.parseColor("#FF232B3B"), Color.parseColor("#3394A3B8")),
            "Close Command Input"
        ) {
            setCommandInputExpanded(false)
        }

        commandRow.addView(
            commandInput,
            LinearLayout.LayoutParams(0, dpInt(36f), 1f).apply {
                marginEnd = dpInt(6f)
            }
        )
        commandRow.addView(sendBtn, LinearLayout.LayoutParams(dpInt(34f), dpInt(34f)).apply { marginEnd = dpInt(4f) })
        commandRow.addView(closeBtn, LinearLayout.LayoutParams(dpInt(34f), dpInt(34f)))

        containerCard.addView(commandRow)

        addView(
            containerCard,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
    }

    fun updateStyle(accentHex: String?, showFloatingCaptions: Boolean) {
        accentColorInt = try {
            if (accentHex.isNullOrBlank()) Color.parseColor("#FF4D6D")
            else Color.parseColor(accentHex.trim())
        } catch (_: IllegalArgumentException) {
            Color.parseColor("#FF4D6D")
        }
        showCaptions = showFloatingCaptions
        waveformView.setAccentColor(accentColorInt)
    }

    fun renderState(state: SessionUiState) {
        val statusColor = when (state.sessionState) {
            SessionState.LIVE, SessionState.LISTENING -> Color.parseColor("#FF10B981")
            SessionState.ACTING -> accentColorInt
            SessionState.CONNECTING, SessionState.THINKING, SessionState.AWAITING_CONFIRMATION ->
                Color.parseColor("#FFFFB703")
            SessionState.PAUSED_PRIVACY -> Color.parseColor("#FF8B5CF6")
            SessionState.ERROR -> Color.parseColor("#FFEF4444")
            SessionState.IDLE -> Color.parseColor("#FF64748B")
        }
        statusDotBg.setColor(statusColor)

        val borderColor = when (state.sessionState) {
            SessionState.PAUSED_PRIVACY -> Color.parseColor("#AA8B5CF6")
            SessionState.AWAITING_CONFIRMATION -> Color.parseColor("#AAFFB703")
            SessionState.ACTING -> withAlpha(accentColorInt, 180)
            else -> Color.parseColor("#4794A3B8")
        }
        containerBg.setStroke(dpInt(1.2f), borderColor)

        val isWaveActive = !state.isMicMuted && (
            state.sessionState == SessionState.LIVE ||
                state.sessionState == SessionState.LISTENING ||
                state.sessionState == SessionState.ACTING
            )
        waveformView.updateLevel(if (isWaveActive) state.micLevel else 0f, isWaveActive)

        // Update Mic toggle visual state
        if (state.isMicMuted) {
            micButton.setImageResource(R.drawable.ic_overlay_mic_off)
            micButton.setColorFilter(Color.parseColor("#FFFCA5A5"))
            micButtonBg.setColor(Color.parseColor("#44EF4444"))
            micButtonBg.setStroke(dpInt(1f), Color.parseColor("#88EF4444"))
        } else {
            micButton.setImageResource(R.drawable.ic_overlay_mic)
            micButton.setColorFilter(Color.parseColor("#FFF8FAFC"))
            micButtonBg.setColor(Color.parseColor("#FF1D2433"))
            micButtonBg.setStroke(dpInt(1f), Color.parseColor("#3394A3B8"))
        }

        // Update Screen Share pause visual state
        val pausedForPrivacy = state.sessionState == SessionState.PAUSED_PRIVACY
        if (state.isScreenPaused || pausedForPrivacy) {
            screenButton.setImageResource(R.drawable.ic_overlay_screen_paused)
            val tint = if (pausedForPrivacy) Color.parseColor("#FFC4B5FD") else Color.parseColor("#FFFDE68A")
            val bg = if (pausedForPrivacy) Color.parseColor("#448B5CF6") else Color.parseColor("#38FFB703")
            val stroke = if (pausedForPrivacy) Color.parseColor("#998B5CF6") else Color.parseColor("#88FFB703")
            screenButton.setColorFilter(tint)
            screenButtonBg.setColor(bg)
            screenButtonBg.setStroke(dpInt(1f), stroke)
        } else {
            screenButton.setImageResource(R.drawable.ic_overlay_screen)
            screenButton.setColorFilter(Color.parseColor("#FFF8FAFC"))
            screenButtonBg.setColor(Color.parseColor("#FF1D2433"))
            screenButtonBg.setStroke(dpInt(1f), Color.parseColor("#3394A3B8"))
        }

        // Caption / privacy banner
        val displayCaption = when {
            pausedForPrivacy -> "Privacy Pause: ${state.privacyPauseReason ?: "Sensitive app detected"}"
            state.sessionState == SessionState.AWAITING_CONFIRMATION -> "Awaiting safety confirmation…"
            showCaptions && state.latestCaption.isNotBlank() -> state.latestCaption
            showCaptions && state.statusMessage.isNotBlank() -> state.statusMessage
            else -> ""
        }

        if (displayCaption.isNotBlank()) {
            captionText.text = displayCaption
            captionText.setTextColor(
                if (pausedForPrivacy) Color.parseColor("#FFC4B5FD")
                else Color.parseColor("#FFCBD5E1")
            )
            captionText.visibility = View.VISIBLE
        } else {
            captionText.visibility = View.GONE
        }
    }

    fun collapseCommandInput() {
        if (isCommandExpanded) {
            setCommandInputExpanded(false)
        }
    }

    private fun setCommandInputExpanded(expanded: Boolean) {
        isCommandExpanded = expanded
        commandRow.visibility = if (expanded) View.VISIBLE else View.GONE

        if (expanded) {
            keyboardButtonBg.setColor(withAlpha(accentColorInt, 72))
            keyboardButtonBg.setStroke(dpInt(1f), withAlpha(accentColorInt, 180))
            onKeyboardFocusChanged(true)
            commandInput.post {
                commandInput.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(commandInput, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            keyboardButtonBg.setColor(Color.parseColor("#FF1D2433"))
            keyboardButtonBg.setStroke(dpInt(1f), Color.parseColor("#3394A3B8"))
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(commandInput.windowToken, 0)
            commandInput.clearFocus()
            onKeyboardFocusChanged(false)
        }
    }

    private fun submitCommand() {
        val text = commandInput.text?.toString()?.trim().orEmpty()
        commandInput.setText("")
        setCommandInputExpanded(false)
        if (text.isNotEmpty()) {
            onSendCommand(text)
        }
    }

    private fun attachDragListener(target: View) {
        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDx = event.rawX - downRawX
                    val totalDy = event.rawY - downRawY
                    if (!isDragging && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val stepDx = (event.rawX - lastRawX).toInt()
                        val stepDy = (event.rawY - lastRawY).toInt()
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                        if (stepDx != 0 || stepDy != 0) {
                            onDragDelta(stepDx, stepDy)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isDragging) {
                        v.performClick()
                    }
                    isDragging = false
                    true
                }

                else -> false
            }
        }
    }

    private fun createIconButton(
        iconRes: Int,
        bg: GradientDrawable,
        desc: String,
        onClick: () -> Unit
    ): ImageView {
        return ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Color.parseColor("#FFF8FAFC"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = bg
            setPadding(dpInt(8f), dpInt(8f), dpInt(8f), dpInt(8f))
            contentDescription = desc
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buttonLayoutParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(dpInt(34f), dpInt(34f)).apply {
            marginStart = dpInt(5f)
        }
    }

    private fun circleButtonBg(fillColor: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke(dpInt(1f), strokeColor)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dpInt(value: Float): Int = dp(value).toInt()

    /**
     * Lightweight 5-bar micro equalizer reflecting real-time microphone RMS level.
     */
    private class MiniWaveformView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#FF4D6D")
        }
        private val barRect = RectF()
        private var targetLevel = 0f
        private var smoothedLevel = 0f
        private var active = false
        private var phase = 0f

        fun setAccentColor(color: Int) {
            barPaint.color = color
            invalidate()
        }

        fun updateLevel(level: Float, isActive: Boolean) {
            targetLevel = level.coerceIn(0f, 1f)
            active = isActive
            phase += 0.35f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            smoothedLevel += (targetLevel - smoothedLevel) * 0.45f
            val barCount = 5
            val gap = w * 0.09f
            val barW = (w - gap * (barCount - 1)) / barCount
            val minH = h * 0.22f
            val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.8f, 0.5f)

            for (i in 0 until barCount) {
                val left = i * (barW + gap)
                val wave = if (active) {
                    val jitter = 0.2f + 0.8f * abs(sin(phase + i * 0.9f))
                    max(0.18f, smoothedLevel) * weights[i] * jitter
                } else {
                    0.08f
                }
                val barH = (minH + (h - minH) * wave).coerceIn(minH, h)
                val top = (h - barH) * 0.5f
                barRect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, barPaint)
            }
        }
    }
}
