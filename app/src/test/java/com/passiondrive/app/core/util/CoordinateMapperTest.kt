package com.passiondrive.app.core.util

import com.passiondrive.app.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CoordinateMapperTest {

    @Test
    fun clampNormalized_clampsOutOfRangeValues() {
        assertEquals(0, CoordinateMapper.clampNormalized(Int.MIN_VALUE))
        assertEquals(0, CoordinateMapper.clampNormalized(-250))
        assertEquals(0, CoordinateMapper.clampNormalized(-1))
        assertEquals(0, CoordinateMapper.clampNormalized(0))
        assertEquals(500, CoordinateMapper.clampNormalized(500))
        assertEquals(1000, CoordinateMapper.clampNormalized(1000))
        assertEquals(1000, CoordinateMapper.clampNormalized(1001))
        assertEquals(1000, CoordinateMapper.clampNormalized(9999))
        assertEquals(1000, CoordinateMapper.clampNormalized(Int.MAX_VALUE))
    }

    @Test
    fun normalizedToPixel_portraitDisplayMapsAccurately() {
        val width = 1080
        val height = 2400

        val topLeft = CoordinateMapper.normalizedToPixel(0, 0, width, height)
        assertEquals(0f, topLeft.x, 0.001f)
        assertEquals(0f, topLeft.y, 0.001f)

        val center = CoordinateMapper.normalizedToPixel(500, 500, width, height)
        assertEquals(539.5f, center.x, 0.01f)
        assertEquals(1199.5f, center.y, 0.01f)

        val bottomRight = CoordinateMapper.normalizedToPixel(1000, 1000, width, height)
        assertEquals(1079f, bottomRight.x, 0.001f)
        assertEquals(2399f, bottomRight.y, 0.001f)
    }

    @Test
    fun normalizedToPixel_landscapeDisplayMapsAccurately() {
        val width = 2400
        val height = 1080

        val point = CoordinateMapper.normalizedToPixel(250, 750, width, height)
        assertEquals(0.25f * 2399f, point.x, 0.01f)
        assertEquals(0.75f * 1079f, point.y, 0.01f)

        val bottomRight = CoordinateMapper.normalizedToPixel(1000, 1000, width, height)
        assertEquals(2399f, bottomRight.x, 0.001f)
        assertEquals(1079f, bottomRight.y, 0.001f)
    }

    @Test
    fun normalizedToPixel_clampsOutOfBoundsCoordinates() {
        val clampedLow = CoordinateMapper.normalizedToPixel(-100, -50, 1080, 2400)
        assertEquals(0f, clampedLow.x, 0.001f)
        assertEquals(0f, clampedLow.y, 0.001f)

        val clampedHigh = CoordinateMapper.normalizedToPixel(1500, 2000, 1080, 2400)
        assertEquals(1079f, clampedHigh.x, 0.001f)
        assertEquals(2399f, clampedHigh.y, 0.001f)
    }

    @Test
    fun pixelToNormalized_clampsAndMapsPortraitAndLandscape() {
        val portraitCenter = CoordinateMapper.pixelToNormalized(539.5f, 1199.5f, 1080, 2400)
        assertEquals(500, portraitCenter.x)
        assertEquals(500, portraitCenter.y)

        val landscapeMax = CoordinateMapper.pixelToNormalized(2399f, 1079f, 2400, 1080)
        assertEquals(1000, landscapeMax.x)
        assertEquals(1000, landscapeMax.y)

        val clampedNegative = CoordinateMapper.pixelToNormalized(-40f, -10f, 1080, 2400)
        assertEquals(0, clampedNegative.x)
        assertEquals(0, clampedNegative.y)

        val clampedOvershoot = CoordinateMapper.pixelToNormalized(5000f, 9000f, 1080, 2400)
        assertEquals(1000, clampedOvershoot.x)
        assertEquals(1000, clampedOvershoot.y)
    }

    @Test
    fun roundTrip_normalizedToPixelAndBack_accurateInPortraitAndLandscape() {
        val displays = listOf(1080 to 2400, 2400 to 1080, 1440 to 3120, 720 to 1280)
        for ((w, h) in displays) {
            for (nx in 0..1000 step 50) {
                for (ny in 0..1000 step 50) {
                    val px = CoordinateMapper.normalizedToPixel(nx, ny, w, h)
                    val roundTripped = CoordinateMapper.pixelToNormalized(px.x, px.y, w, h)
                    assertTrue(
                        "X round-trip drifted for ($nx,$ny) on ${w}x${h}: got ${roundTripped.x}",
                        abs(roundTripped.x - nx) <= 1
                    )
                    assertTrue(
                        "Y round-trip drifted for ($nx,$ny) on ${w}x${h}: got ${roundTripped.y}",
                        abs(roundTripped.y - ny) <= 1
                    )
                }
            }
        }
    }

    @Test
    fun invalidOrZeroDisplayDimensions_handledSafelyWithoutNaN() {
        val invalidPairs = listOf(0 to 0, 0 to 1920, 1080 to 0, -1080 to 2400, 1080 to -2400)
        for ((w, h) in invalidPairs) {
            val px = CoordinateMapper.normalizedToPixel(500, 500, w, h)
            assertEquals(0f, px.x, 0.001f)
            assertEquals(0f, px.y, 0.001f)
            assertFalse(px.x.isNaN())
            assertFalse(px.y.isNaN())

            val norm = CoordinateMapper.pixelToNormalized(500f, 500f, w, h)
            assertEquals(0, norm.x)
            assertEquals(0, norm.y)
        }

        // Single-pixel degenerate display should not divide by zero
        val onePx = CoordinateMapper.normalizedToPixel(500, 500, 1, 1)
        assertEquals(0f, onePx.x, 0.001f)
        assertEquals(0f, onePx.y, 0.001f)

        val oneNorm = CoordinateMapper.pixelToNormalized(0f, 0f, 1, 1)
        assertEquals(0, oneNorm.x)
        assertEquals(0, oneNorm.y)
    }

    @Test
    fun rectConversions_orderInvertedBoundsAndComputeMetrics() {
        val invertedNorm = NormalizedRect(left = 800, top = 700, right = 200, bottom = 300)
        val pixelRect = CoordinateMapper.normalizedRectToPixel(invertedNorm, 1001, 1001)
        assertEquals(200f, pixelRect.left, 0.01f)
        assertEquals(300f, pixelRect.top, 0.01f)
        assertEquals(800f, pixelRect.right, 0.01f)
        assertEquals(700f, pixelRect.bottom, 0.01f)
        assertEquals(600f, pixelRect.width, 0.01f)
        assertEquals(400f, pixelRect.height, 0.01f)
        assertEquals(500f, pixelRect.centerX, 0.01f)
        assertEquals(500f, pixelRect.centerY, 0.01f)

        val normRect = CoordinateMapper.pixelRectToNormalized(
            leftPx = 800f,
            topPx = 700f,
            rightPx = 200f,
            bottomPx = 300f,
            screenWidthPx = 1001,
            screenHeightPx = 1001
        )
        assertEquals(NormalizedRect(200, 300, 800, 700), normRect)
        assertEquals(500, normRect.centerX)
        assertEquals(500, normRect.centerY)
        assertEquals(600, normRect.width)
        assertEquals(400, normRect.height)
    }

    @Test
    fun normalizedLengthToPixel_scalesAndClampsSafely() {
        assertEquals(540f, CoordinateMapper.normalizedLengthToPixel(500, 1080), 0.01f)
        assertEquals(0f, CoordinateMapper.normalizedLengthToPixel(-50, 1080), 0.01f)
        assertEquals(1080f, CoordinateMapper.normalizedLengthToPixel(1500, 1080), 0.01f)
        assertEquals(0f, CoordinateMapper.normalizedLengthToPixel(500, 0), 0.01f)
        assertEquals(0f, CoordinateMapper.normalizedLengthToPixel(500, -100), 0.01f)
    }
}
