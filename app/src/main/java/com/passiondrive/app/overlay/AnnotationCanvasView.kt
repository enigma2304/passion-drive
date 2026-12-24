package com.passiondrive.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import com.passiondrive.app.core.model.AnnotationShape
import com.passiondrive.app.core.model.ScreenAnnotation
import com.passiondrive.app.core.util.CoordinateMapper
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen transparent, non-touchable overlay canvas rendering Skydive-style animated
 * visual highlights (circles, boxes, arrows, touch ripples, and floating callout pills).
 *
 * Driven by [postInvalidateOnAnimation] strictly while active annotations exist so CPU/GPU
 * usage drops to zero when idle.
 */
class AnnotationCanvasView(context: Context) : View(context) {

    private data class ActiveAnnotation(
        val data: ScreenAnnotation,
        val addedElapsedMs: Long,
        val parsedColor: Int
    )

    private val lock = Any()
    private val activeAnnotations = mutableListOf<ActiveAnnotation>()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EC11151E")
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF8FAFC")
        textSize = sp(13f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val reusableRect = RectF()
    private val arrowPath = Path()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun addAnnotation(annotation: ScreenAnnotation) {
        val now = SystemClock.uptimeMillis()
        val colorInt = parseColorSafe(annotation.colorHex)
        synchronized(lock) {
            activeAnnotations.removeAll { it.data.id == annotation.id }
            activeAnnotations.add(
                ActiveAnnotation(
                    data = annotation,
                    addedElapsedMs = now,
                    parsedColor = colorInt
                )
            )
            // Keep bounded so a rapid burst never overloads drawing
            if (activeAnnotations.size > 16) {
                activeAnnotations.removeAt(0)
            }
        }
        postInvalidateOnAnimation()
    }

    fun clearAll() {
        synchronized(lock) {
            activeAnnotations.clear()
        }
        postInvalidate()
    }

    fun hasActiveAnnotations(): Boolean = synchronized(lock) {
        activeAnnotations.isNotEmpty()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val viewW = width
        val viewH = height
        if (viewW <= 0 || viewH <= 0) return

        val now = SystemClock.uptimeMillis()
        val snapshot: List<ActiveAnnotation>
        val stillRunning: Boolean

        synchronized(lock) {
            val iterator = activeAnnotations.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                val duration = item.data.durationMs.coerceAtLeast(350L)
                if (now - item.addedElapsedMs >= duration) {
                    iterator.remove()
                }
            }
            snapshot = activeAnnotations.toList()
            stillRunning = activeAnnotations.isNotEmpty()
        }

        for (item in snapshot) {
            drawAnnotation(canvas, item, now, viewW, viewH)
        }

        if (stillRunning) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawAnnotation(
        canvas: Canvas,
        item: ActiveAnnotation,
        nowMs: Long,
        viewW: Int,
        viewH: Int
    ) {
        val ann = item.data
        val duration = ann.durationMs.coerceAtLeast(350L)
        val elapsed = (nowMs - item.addedElapsedMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

        // Smooth fade-in (180ms) and fade-out (last 450ms)
        val fadeIn = (elapsed / 180f).coerceIn(0f, 1f)
        val remaining = (duration - elapsed).coerceAtLeast(0L)
        val fadeWindow = min(450f, duration * 0.35f)
        val fadeOut = if (fadeWindow > 0f) (remaining / fadeWindow).coerceIn(0f, 1f) else 1f
        val alphaFactor = fadeIn * fadeOut
        if (alphaFactor <= 0.01f) return

        val pulse = 0.5f + 0.5f * sin((elapsed / 260.0) * PI).toFloat()
        val color = item.parsedColor

        when (ann.shape) {
            AnnotationShape.CIRCLE -> drawCircleAnnotation(canvas, ann, color, alphaFactor, pulse, viewW, viewH)
            AnnotationShape.BOX -> drawBoxAnnotation(canvas, ann, color, alphaFactor, pulse, viewW, viewH)
            AnnotationShape.ARROW -> drawArrowAnnotation(canvas, ann, color, alphaFactor, progress, pulse, viewW, viewH)
            AnnotationShape.RIPPLE -> drawRippleAnnotation(canvas, ann, color, alphaFactor, progress, viewW, viewH)
            AnnotationShape.LABEL -> drawLabelOnlyAnnotation(canvas, ann, color, alphaFactor, viewW, viewH)
        }
    }

    private fun drawCircleAnnotation(
        canvas: Canvas,
        ann: ScreenAnnotation,
        color: Int,
        alphaFactor: Float,
        pulse: Float,
        viewW: Int,
        viewH: Int
    ) {
        val center = CoordinateMapper.normalizedToPixel(ann.x, ann.y, viewW, viewH)
        val rawRadius = CoordinateMapper.normalizedLengthToPixel(ann.width, min(viewW, viewH)) * 0.5f
        val baseRadius = rawRadius.coerceIn(dp(22f), min(viewW, viewH) * 0.42f)
        val animatedRadius = baseRadius * (0.94f + 0.12f * pulse)

        // Soft tinted interior fill
        fillPaint.color = withAlpha(color, (34 * alphaFactor).toInt())
        canvas.drawCircle(center.x, center.y, animatedRadius, fillPaint)

        // Outer halo glow
        glowPaint.color = withAlpha(color, (68 * alphaFactor).toInt())
        glowPaint.strokeWidth = dp(12f)
        glowPaint.pathEffect = null
        canvas.drawCircle(center.x, center.y, animatedRadius, glowPaint)

        // Primary crisp ring
        strokePaint.color = withAlpha(color, (245 * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(3.2f)
        strokePaint.pathEffect = null
        canvas.drawCircle(center.x, center.y, animatedRadius, strokePaint)

        // Expanding outer pulse ring
        val haloRadius = baseRadius * (1.08f + 0.28f * pulse)
        strokePaint.color = withAlpha(color, (110 * (1f - pulse) * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(1.8f)
        canvas.drawCircle(center.x, center.y, haloRadius, strokePaint)

        if (!ann.label.isNullOrBlank()) {
            val anchorY = if (center.y - animatedRadius - dp(44f) > dp(40f)) {
                center.y - animatedRadius - dp(14f)
            } else {
                center.y + animatedRadius + dp(34f)
            }
            drawCalloutPill(canvas, ann.label, center.x, anchorY, color, alphaFactor, viewW, viewH)
        }
    }

    private fun drawBoxAnnotation(
        canvas: Canvas,
        ann: ScreenAnnotation,
        color: Int,
        alphaFactor: Float,
        pulse: Float,
        viewW: Int,
        viewH: Int
    ) {
        val center = CoordinateMapper.normalizedToPixel(ann.x, ann.y, viewW, viewH)
        val boxW = CoordinateMapper.normalizedLengthToPixel(ann.width, viewW).coerceIn(dp(44f), viewW * 0.94f)
        val boxH = CoordinateMapper.normalizedLengthToPixel(ann.height, viewH).coerceIn(dp(36f), viewH * 0.85f)

        val expand = dp(3f) * pulse
        val left = (center.x - boxW / 2f - expand).coerceAtLeast(dp(6f))
        val top = (center.y - boxH / 2f - expand).coerceAtLeast(dp(6f))
        val right = (center.x + boxW / 2f + expand).coerceAtMost(viewW - dp(6f))
        val bottom = (center.y + boxH / 2f + expand).coerceAtMost(viewH - dp(6f))
        val cornerRadius = dp(16f)

        reusableRect.set(left, top, right, bottom)

        // Soft fill tint
        fillPaint.color = withAlpha(color, (26 * alphaFactor).toInt())
        canvas.drawRoundRect(reusableRect, cornerRadius, cornerRadius, fillPaint)

        // Outer glow border
        glowPaint.color = withAlpha(color, (66 * alphaFactor).toInt())
        glowPaint.strokeWidth = dp(10f)
        glowPaint.pathEffect = null
        canvas.drawRoundRect(reusableRect, cornerRadius, cornerRadius, glowPaint)

        // Main crisp border
        strokePaint.color = withAlpha(color, (240 * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(2.8f)
        strokePaint.pathEffect = null
        canvas.drawRoundRect(reusableRect, cornerRadius, cornerRadius, strokePaint)

        // Corner accent ticks (Skydive targeting reticle feel)
        val tickLen = min(dp(16f), min(reusableRect.width(), reusableRect.height()) * 0.25f)
        strokePaint.color = withAlpha(Color.WHITE, (220 * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(2.4f)
        val inset = dp(4f)
        // Top-left tick
        canvas.drawLine(left + inset, top + inset + tickLen, left + inset, top + inset, strokePaint)
        canvas.drawLine(left + inset, top + inset, left + inset + tickLen, top + inset, strokePaint)
        // Top-right tick
        canvas.drawLine(right - inset - tickLen, top + inset, right - inset, top + inset, strokePaint)
        canvas.drawLine(right - inset, top + inset, right - inset, top + inset + tickLen, strokePaint)
        // Bottom-left tick
        canvas.drawLine(left + inset, bottom - inset - tickLen, left + inset, bottom - inset, strokePaint)
        canvas.drawLine(left + inset, bottom - inset, left + inset + tickLen, bottom - inset, strokePaint)
        // Bottom-right tick
        canvas.drawLine(right - inset - tickLen, bottom - inset, right - inset, bottom - inset, strokePaint)
        canvas.drawLine(right - inset, bottom - inset, right - inset, bottom - inset - tickLen, strokePaint)

        if (!ann.label.isNullOrBlank()) {
            val anchorY = if (top - dp(38f) > dp(36f)) {
                top - dp(12f)
            } else {
                bottom + dp(34f)
            }
            drawCalloutPill(canvas, ann.label, reusableRect.centerX(), anchorY, color, alphaFactor, viewW, viewH)
        }
    }

    private fun drawArrowAnnotation(
        canvas: Canvas,
        ann: ScreenAnnotation,
        color: Int,
        alphaFactor: Float,
        progress: Float,
        pulse: Float,
        viewW: Int,
        viewH: Int
    ) {
        val start = CoordinateMapper.normalizedToPixel(ann.x, ann.y, viewW, viewH)
        val endNormX = ann.endX ?: (ann.x + 120).coerceAtMost(1000)
        val endNormY = ann.endY ?: (ann.y + 120).coerceAtMost(1000)
        val end = CoordinateMapper.normalizedToPixel(endNormX, endNormY, viewW, viewH)

        val dx = end.x - start.x
        val dy = end.y - start.y
        val angle = atan2(dy.toDouble(), dx.toDouble())
        val drawProgress = (progress * 3.5f).coerceIn(0.15f, 1f)
        val tipX = start.x + dx * drawProgress
        val tipY = start.y + dy * drawProgress

        // Outer glow line
        glowPaint.color = withAlpha(color, (72 * alphaFactor).toInt())
        glowPaint.strokeWidth = dp(12f)
        glowPaint.pathEffect = null
        canvas.drawLine(start.x, start.y, tipX, tipY, glowPaint)

        // Crisp main shaft
        strokePaint.color = withAlpha(color, (245 * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(3.8f)
        strokePaint.pathEffect = null
        canvas.drawLine(start.x, start.y, tipX, tipY, strokePaint)

        // Subtle animated dashed highlight overlay
        strokePaint.color = withAlpha(Color.WHITE, (170 * alphaFactor).toInt())
        strokePaint.strokeWidth = dp(1.8f)
        strokePaint.pathEffect = DashPathEffect(floatArrayOf(dp(10f), dp(12f)), -progress * dp(180f))
        canvas.drawLine(start.x, start.y, tipX, tipY, strokePaint)
        strokePaint.pathEffect = null

        // Origin beacon dot
        fillPaint.color = withAlpha(color, (235 * alphaFactor).toInt())
        canvas.drawCircle(start.x, start.y, dp(5.5f), fillPaint)

        // Filled triangular arrowhead
        val headLen = dp(18f) * (0.95f + 0.1f * pulse)
        val spread = 0.46
        val leftX = (tipX - headLen * cos(angle - spread)).toFloat()
        val leftY = (tipY - headLen * sin(angle - spread)).toFloat()
        val rightX = (tipX - headLen * cos(angle + spread)).toFloat()
        val rightY = (tipY - headLen * sin(angle + spread)).toFloat()

        arrowPath.reset()
        arrowPath.moveTo(tipX, tipY)
        arrowPath.lineTo(leftX, leftY)
        arrowPath.lineTo(rightX, rightY)
        arrowPath.close()

        fillPaint.color = withAlpha(color, (250 * alphaFactor).toInt())
        canvas.drawPath(arrowPath, fillPaint)

        if (!ann.label.isNullOrBlank()) {
            val midX = (start.x + end.x) * 0.5f
            val midY = (start.y + end.y) * 0.5f - dp(22f)
            drawCalloutPill(canvas, ann.label, midX, midY, color, alphaFactor, viewW, viewH)
        }
    }

    private fun drawRippleAnnotation(
        canvas: Canvas,
        ann: ScreenAnnotation,
        color: Int,
        alphaFactor: Float,
        progress: Float,
        viewW: Int,
        viewH: Int
    ) {
        val center = CoordinateMapper.normalizedToPixel(ann.x, ann.y, viewW, viewH)
        val maxRadius = max(
            dp(42f),
            CoordinateMapper.normalizedLengthToPixel(ann.width, min(viewW, viewH)) * 0.55f
        )

        // Expanding primary ring
        val eased = 1f - (1f - progress) * (1f - progress)
        val r1 = dp(10f) + (maxRadius - dp(10f)) * eased
        val a1 = ((1f - progress) * 245f * alphaFactor).toInt().coerceIn(0, 255)

        glowPaint.color = withAlpha(color, (a1 * 0.35f).toInt())
        glowPaint.strokeWidth = dp(10f)
        glowPaint.pathEffect = null
        canvas.drawCircle(center.x, center.y, r1, glowPaint)

        strokePaint.color = withAlpha(color, a1)
        strokePaint.strokeWidth = dp(3.2f)
        strokePaint.pathEffect = null
        canvas.drawCircle(center.x, center.y, r1, strokePaint)

        // Secondary trailing ripple
        val p2 = ((progress - 0.16f) / 0.84f).coerceIn(0f, 1f)
        if (p2 > 0f) {
            val r2 = dp(8f) + (maxRadius * 0.78f) * p2
            val a2 = ((1f - p2) * 190f * alphaFactor).toInt().coerceIn(0, 255)
            strokePaint.color = withAlpha(Color.WHITE, a2)
            strokePaint.strokeWidth = dp(2f)
            canvas.drawCircle(center.x, center.y, r2, strokePaint)
        }

        // Crisp tap point core
        val dotAlpha = ((1f - progress * 0.7f) * 240f * alphaFactor).toInt().coerceIn(0, 255)
        fillPaint.color = withAlpha(color, dotAlpha)
        canvas.drawCircle(center.x, center.y, dp(6.5f) * (1f - progress * 0.35f), fillPaint)

        if (!ann.label.isNullOrBlank()) {
            drawCalloutPill(canvas, ann.label, center.x, center.y - dp(32f), color, alphaFactor, viewW, viewH)
        }
    }

    private fun drawLabelOnlyAnnotation(
        canvas: Canvas,
        ann: ScreenAnnotation,
        color: Int,
        alphaFactor: Float,
        viewW: Int,
        viewH: Int
    ) {
        val text = ann.label?.takeIf { it.isNotBlank() } ?: return
        val point = CoordinateMapper.normalizedToPixel(ann.x, ann.y, viewW, viewH)
        drawCalloutPill(canvas, text, point.x, point.y, color, alphaFactor, viewW, viewH)
    }

    private fun drawCalloutPill(
        canvas: Canvas,
        rawText: String,
        anchorX: Float,
        anchorY: Float,
        accentColor: Int,
        alphaFactor: Float,
        viewW: Int,
        viewH: Int
    ) {
        val text = if (rawText.length > 48) rawText.take(45) + "…" else rawText
        val hPad = dp(12f)
        val vPad = dp(7f)
        val textWidth = labelTextPaint.measureText(text)
        val fm = labelTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        val pillW = textWidth + hPad * 2f + dp(10f)
        val pillH = textHeight + vPad * 2f
        val margin = dp(12f)

        val left = (anchorX - pillW / 2f).coerceIn(margin, (viewW - pillW - margin).coerceAtLeast(margin))
        val top = (anchorY - pillH).coerceIn(dp(36f), (viewH - pillH - margin).coerceAtLeast(dp(36f)))

        reusableRect.set(left, top, left + pillW, top + pillH)
        val radius = pillH / 2f

        labelBgPaint.alpha = (236 * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(reusableRect, radius, radius, labelBgPaint)

        labelBorderPaint.color = withAlpha(accentColor, (220 * alphaFactor).toInt())
        canvas.drawRoundRect(reusableRect, radius, radius, labelBorderPaint)

        // Accent dot inside pill
        fillPaint.color = withAlpha(accentColor, (255 * alphaFactor).toInt())
        canvas.drawCircle(left + hPad + dp(2f), reusableRect.centerY(), dp(3.5f), fillPaint)

        labelTextPaint.alpha = (255 * alphaFactor).toInt().coerceIn(0, 255)
        val textBaseline = reusableRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, left + hPad + dp(10f), textBaseline, labelTextPaint)
    }

    private fun parseColorSafe(hex: String?): Int {
        if (hex.isNullOrBlank()) return Color.parseColor("#FF4D6D")
        return try {
            Color.parseColor(hex.trim())
        } catch (_: IllegalArgumentException) {
            Color.parseColor("#FF4D6D")
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
