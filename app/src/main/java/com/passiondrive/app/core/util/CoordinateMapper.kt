package com.passiondrive.app.core.util

import com.passiondrive.app.core.model.NormalizedRect
import kotlin.math.roundToInt

/**
 * Pure Kotlin coordinate converter between Passion Drive's normalized `[0..1000]` space
 * and device screen pixel coordinates. Safe clamping guarantees out-of-range coordinates
 * never dispatch gestures outside display bounds.
 */
object CoordinateMapper {

    const val NORM_MIN: Int = 0
    const val NORM_MAX: Int = 1000

    data class PixelPoint(val x: Float, val y: Float)

    data class NormalizedPoint(val x: Int, val y: Int)

    data class PixelRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
    }

    /**
     * Clamps a normalized coordinate into `[NORM_MIN, NORM_MAX]`.
     */
    fun clampNormalized(value: Int): Int = value.coerceIn(NORM_MIN, NORM_MAX)

    /**
     * Converts a normalized `(xNorm, yNorm)` pair in `[0..1000]` to device pixel coordinates.
     * Returns `(0f, 0f)` if display dimensions are non-positive.
     */
    fun normalizedToPixel(
        xNorm: Int,
        yNorm: Int,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): PixelPoint {
        if (screenWidthPx <= 0 || screenHeightPx <= 0) {
            return PixelPoint(0f, 0f)
        }
        val clampedX = clampNormalized(xNorm)
        val clampedY = clampNormalized(yNorm)
        val maxX = (screenWidthPx - 1).coerceAtLeast(0).toFloat()
        val maxY = (screenHeightPx - 1).coerceAtLeast(0).toFloat()
        val px = (clampedX / NORM_MAX.toFloat()) * maxX
        val py = (clampedY / NORM_MAX.toFloat()) * maxY
        return PixelPoint(
            x = px.coerceIn(0f, maxX),
            y = py.coerceIn(0f, maxY)
        )
    }

    /**
     * Converts device pixel coordinates `(xPx, yPx)` into normalized `[0..1000]` coordinates.
     * Returns `(0, 0)` if display dimensions are non-positive.
     */
    fun pixelToNormalized(
        xPx: Float,
        yPx: Float,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): NormalizedPoint {
        if (screenWidthPx <= 0 || screenHeightPx <= 0) {
            return NormalizedPoint(0, 0)
        }
        val maxX = (screenWidthPx - 1).coerceAtLeast(1).toFloat()
        val maxY = (screenHeightPx - 1).coerceAtLeast(1).toFloat()
        val clampedPx = xPx.coerceIn(0f, maxX)
        val clampedPy = yPx.coerceIn(0f, maxY)
        val nx = ((clampedPx / maxX) * NORM_MAX).roundToInt()
        val ny = ((clampedPy / maxY) * NORM_MAX).roundToInt()
        return NormalizedPoint(
            x = clampNormalized(nx),
            y = clampNormalized(ny)
        )
    }

    /**
     * Converts a [NormalizedRect] in `[0..1000]` space to device pixel bounds.
     */
    fun normalizedRectToPixel(
        rect: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): PixelRect {
        val topLeft = normalizedToPixel(rect.left, rect.top, screenWidthPx, screenHeightPx)
        val bottomRight = normalizedToPixel(rect.right, rect.bottom, screenWidthPx, screenHeightPx)
        return PixelRect(
            left = minOf(topLeft.x, bottomRight.x),
            top = minOf(topLeft.y, bottomRight.y),
            right = maxOf(topLeft.x, bottomRight.x),
            bottom = maxOf(topLeft.y, bottomRight.y)
        )
    }

    /**
     * Converts device pixel bounds into a safely clamped [NormalizedRect] in `[0..1000]` space.
     */
    fun pixelRectToNormalized(
        leftPx: Float,
        topPx: Float,
        rightPx: Float,
        bottomPx: Float,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): NormalizedRect {
        val topLeft = pixelToNormalized(leftPx, topPx, screenWidthPx, screenHeightPx)
        val bottomRight = pixelToNormalized(rightPx, bottomPx, screenWidthPx, screenHeightPx)
        return NormalizedRect(
            left = minOf(topLeft.x, bottomRight.x),
            top = minOf(topLeft.y, bottomRight.y),
            right = maxOf(topLeft.x, bottomRight.x),
            bottom = maxOf(topLeft.y, bottomRight.y)
        )
    }

    /**
     * Scales a normalized length (such as annotation width/height) to pixels along an axis.
     */
    fun normalizedLengthToPixel(normLength: Int, axisSizePx: Int): Float {
        if (axisSizePx <= 0) return 0f
        return (clampNormalized(normLength) / NORM_MAX.toFloat()) * axisSizePx.toFloat()
    }
}
