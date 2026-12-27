package com.passiondrive.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.passiondrive.app.R
import com.passiondrive.app.core.model.PendingConfirmation

/**
 * High-priority native overlay modal card shown whenever SafetyPolicy flags a sensitive
 * or high-risk action. Pauses execution until the user explicitly chooses Approve Once,
 * Deny, or Stop All.
 */
class SafetyConfirmationView(
    context: Context,
    private val onApprove: (String) -> Unit,
    private val onDeny: (String) -> Unit,
    private val onStopAll: () -> Unit
) : FrameLayout(context) {

    private var currentCallId: String? = null

    private val toolChipView: TextView
    private val targetAppView: TextView
    private val summaryTextView: TextView
    private val reasonTextView: TextView

    init {
        setBackgroundColor(Color.parseColor("#B806080D"))
        isClickable = true
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24f)
                setColor(Color.parseColor("#FA141923"))
                setStroke(dpInt(1.5f), Color.parseColor("#88FFB703"))
            }
            elevation = dp(18f)
            setPadding(dpInt(20f), dpInt(20f), dpInt(20f), dpInt(20f))
        }

        // Header row
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val shieldBadge = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2BFFB703"))
                setStroke(dpInt(1f), Color.parseColor("#66FFB703"))
            }
            val icon = ImageView(context).apply {
                setImageResource(R.drawable.ic_overlay_shield)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            addView(
                icon,
                LayoutParams(dpInt(22f), dpInt(22f), Gravity.CENTER)
            )
        }
        headerRow.addView(shieldBadge, LinearLayout.LayoutParams(dpInt(40f), dpInt(40f)))

        val headerTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(12f), 0, 0, 0)
        }
        val titleView = TextView(context).apply {
            text = context.getString(R.string.overlay_confirm_title)
            setTextColor(Color.parseColor("#FFF8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subtitleView = TextView(context).apply {
            text = "Passion Drive paused before acting"
            setTextColor(Color.parseColor("#FFFFB703"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        headerTextCol.addView(titleView)
        headerTextCol.addView(subtitleView)
        headerRow.addView(headerTextCol)
        card.addView(headerRow)

        // Metadata badges row (tool name + target package)
        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpInt(14f), 0, dpInt(10f))
        }
        toolChipView = TextView(context).apply {
            setTextColor(Color.parseColor("#FFF8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dpInt(10f), dpInt(4f), dpInt(10f), dpInt(4f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#33FF4D6D"))
                setStroke(dpInt(1f), Color.parseColor("#66FF4D6D"))
            }
        }
        targetAppView = TextView(context).apply {
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            maxLines = 1
            setPadding(dpInt(10f), dpInt(4f), dpInt(10f), dpInt(4f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f)
                setColor(Color.parseColor("#FF1D2433"))
            }
        }
        metaRow.addView(toolChipView)
        metaRow.addView(
            targetAppView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dpInt(8f)
            }
        )
        card.addView(metaRow)

        // Exact human action summary
        summaryTextView = TextView(context).apply {
            setTextColor(Color.parseColor("#FFF8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setLineSpacing(dp(2f), 1.0f)
            setPadding(0, dpInt(4f), 0, dpInt(12f))
        }
        card.addView(summaryTextView)

        // Reason box
        val reasonBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f)
                setColor(Color.parseColor("#FF1B212E"))
                setStroke(dpInt(1f), Color.parseColor("#FF2B3548"))
            }
            setPadding(dpInt(12f), dpInt(10f), dpInt(12f), dpInt(10f))
        }
        val reasonLabel = TextView(context).apply {
            text = "WHY THIS REQUIRES APPROVAL"
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        reasonTextView = TextView(context).apply {
            setTextColor(Color.parseColor("#FFE2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dpInt(3f), 0, 0)
        }
        reasonBox.addView(reasonLabel)
        reasonBox.addView(reasonTextView)
        card.addView(reasonBox)

        // Primary Approve + Deny buttons row
        val primaryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpInt(16f), 0, dpInt(8f))
        }

        val denyButton = buildActionButton(
            label = context.getString(R.string.overlay_confirm_deny),
            bgColor = Color.parseColor("#FF232B3B"),
            pressedBgColor = Color.parseColor("#FF334155"),
            strokeColor = Color.parseColor("#FF3A4760"),
            textColor = Color.parseColor("#FFF8FAFC")
        ) {
            currentCallId?.let(onDeny)
        }

        val approveButton = buildActionButton(
            label = context.getString(R.string.overlay_confirm_approve),
            bgColor = Color.parseColor("#FF10B981"),
            pressedBgColor = Color.parseColor("#FF059669"),
            strokeColor = Color.parseColor("#FF34D399"),
            textColor = Color.parseColor("#FF052E16")
        ) {
            currentCallId?.let(onApprove)
        }

        primaryRow.addView(
            denyButton,
            LinearLayout.LayoutParams(0, dpInt(48f), 1f).apply {
                marginEnd = dpInt(8f)
            }
        )
        primaryRow.addView(
            approveButton,
            LinearLayout.LayoutParams(0, dpInt(48f), 1.35f)
        )
        card.addView(primaryRow)

        // Full-width Stop All emergency kill button
        val stopAllButton = buildActionButton(
            label = context.getString(R.string.overlay_confirm_stop_all),
            bgColor = Color.parseColor("#33EF4444"),
            pressedBgColor = Color.parseColor("#77DC2626"),
            strokeColor = Color.parseColor("#AAEF4444"),
            textColor = Color.parseColor("#FFFCA5A5")
        ) {
            onStopAll()
        }
        card.addView(
            stopAllButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpInt(48f))
        )

        val maxCardWidth = minOf(
            (resources.displayMetrics.widthPixels * 0.9f).toInt(),
            dpInt(380f)
        )
        addView(
            card,
            LayoutParams(maxCardWidth, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
    }

    fun bind(confirmation: PendingConfirmation) {
        if (currentCallId == confirmation.callId) return
        currentCallId = confirmation.callId
        toolChipView.text = confirmation.toolName
        targetAppView.text = confirmation.targetPackage?.takeIf { it.isNotBlank() } ?: "System UI"
        summaryTextView.text = confirmation.humanSummary
        reasonTextView.text = confirmation.reason
    }

    private fun buildActionButton(
        label: String,
        bgColor: Int,
        pressedBgColor: Int,
        strokeColor: Int,
        textColor: Int,
        onClick: () -> Unit
    ): TextView {
        val normalDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12f)
            setColor(bgColor)
            setStroke(dpInt(1f), strokeColor)
        }
        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12f)
            setColor(pressedBgColor)
            setStroke(dpInt(1.5f), Color.WHITE)
        }
        val selector = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedDrawable)
            addState(intArrayOf(), normalDrawable)
        }

        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            minHeight = dpInt(48f)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = selector
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dpInt(value: Float): Int = dp(value).toInt()
}
