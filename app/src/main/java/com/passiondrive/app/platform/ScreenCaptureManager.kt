package com.passiondrive.app.platform

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.passiondrive.app.core.contract.ScreenCaptureSource
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * MediaProjection-backed screen capture manager implementing [ScreenCaptureSource].
 *
 * Captures scaled RGBA frames from a [VirtualDisplay] into an [ImageReader], converts
 * them cleanly (accounting for row stride padding) to JPEG frames at a throttled frame rate
 * (0.25..1.0 FPS, max 768px long edge, quality 72), and respects instant privacy pausing and
 * Android 14/15 [MediaProjection.Callback] revocation lifecycle requirements.
 */
class ScreenCaptureManager(context: Context) : ScreenCaptureSource {

    private val appContext: Context = context.applicationContext
    private val lock = Any()

    private val _framesFlow = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val framesFlow: SharedFlow<ByteArray> = _framesFlow.asSharedFlow()

    private val capturing = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val frameIntervalMs = AtomicLong(DEFAULT_FRAME_INTERVAL_MS)
    private val lastFrameEmitMs = AtomicLong(0L)

    @Volatile
    var onProjectionStopped: (() -> Unit)? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var projectionCallback: MediaProjection.Callback? = null

    private var targetWidth: Int = 0
    private var targetHeight: Int = 0
    private var paddedBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private var jpegOutputStream: ByteArrayOutputStream? = null

    override fun startCapture(resultCode: Int, data: Intent, fps: Float) {
        synchronized(lock) {
            if (capturing.get()) {
                stopCaptureLocked(notifyStopCallback = false)
            }

            updateFps(fps)
            paused.set(false)
            lastFrameEmitMs.set(0L)

            val projectionManager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as? MediaProjectionManager
            if (projectionManager == null) {
                Log.e(TAG, "MediaProjectionManager unavailable")
                return
            }

            val projection = try {
                projectionManager.getMediaProjection(resultCode, data)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to obtain MediaProjection token", t)
                return
            }

            if (projection == null) {
                Log.e(TAG, "MediaProjectionManager returned null projection")
                return
            }

            val (rawW, rawH, densityDpi) = readDisplayMetrics()
            val (scaledW, scaledH) = computeScaledDimensions(rawW, rawH)
            targetWidth = scaledW
            targetHeight = scaledH

            val thread = HandlerThread(CAPTURE_THREAD_NAME).apply { start() }
            val handler = Handler(thread.looper)

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by system or user")
                    synchronized(lock) {
                        stopCaptureLocked(notifyStopCallback = false)
                    }
                    onProjectionStopped?.invoke()
                }
            }

            try {
                // Mandatory on Android 14/15: register callback BEFORE creating the VirtualDisplay.
                projection.registerCallback(callback, handler)

                val reader = ImageReader.newInstance(
                    scaledW,
                    scaledH,
                    PixelFormat.RGBA_8888,
                    IMAGE_READER_MAX_IMAGES
                )
                reader.setOnImageAvailableListener(
                    { availableReader -> processAvailableImage(availableReader) },
                    handler
                )

                val display = projection.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    scaledW,
                    scaledH,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )

                if (display == null) {
                    Log.e(TAG, "createVirtualDisplay returned null")
                    reader.close()
                    projection.unregisterCallback(callback)
                    projection.stop()
                    thread.quitSafely()
                    return
                }

                mediaProjection = projection
                projectionCallback = callback
                imageReader = reader
                virtualDisplay = display
                handlerThread = thread
                captureHandler = handler
                jpegOutputStream = ByteArrayOutputStream(INITIAL_JPEG_BUFFER_BYTES)
                capturing.set(true)

                Log.i(
                    TAG,
                    "Screen capture started (${rawW}x${rawH} -> ${scaledW}x${scaledH}, interval=${frameIntervalMs.get()}ms)"
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Error initializing MediaProjection virtual display", t)
                runCatching { projection.unregisterCallback(callback) }
                runCatching { projection.stop() }
                runCatching { thread.quitSafely() }
                stopCaptureLocked(notifyStopCallback = false)
            }
        }
    }

    /**
     * Dynamically adjusts frame emission cadence while capturing.
     */
    fun updateFps(fps: Float) {
        val clamped = fps.coerceIn(MIN_FPS, MAX_FPS)
        frameIntervalMs.set((1000f / clamped).roundToInt().toLong().coerceAtLeast(1000L))
    }

    override fun stopCapture() {
        synchronized(lock) {
            stopCaptureLocked(notifyStopCallback = false)
        }
    }

    override fun setPaused(paused: Boolean) {
        val changed = this.paused.getAndSet(paused) != paused
        if (changed) {
            Log.i(TAG, if (paused) "Screen capture paused for privacy" else "Screen capture resumed")
            if (!paused) {
                // Allow the next available frame after resume to emit immediately.
                requestImmediateFrame()
            }
        }
    }

    /**
     * Resets the frame throttle timestamp so the next frame produced by [ImageReader]
     * is encoded and emitted immediately instead of waiting for the normal FPS interval.
     */
    fun requestImmediateFrame() {
        lastFrameEmitMs.set(0L)
    }

    override fun isCapturing(): Boolean = capturing.get()

    private fun stopCaptureLocked(notifyStopCallback: Boolean) {
        val wasCapturing = capturing.getAndSet(false)
        paused.set(false)

        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.close() }
        imageReader = null

        val proj = mediaProjection
        val cb = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (proj != null) {
            if (cb != null) {
                runCatching { proj.unregisterCallback(cb) }
            }
            runCatching { proj.stop() }
        }

        captureHandler?.removeCallbacksAndMessages(null)
        captureHandler = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null

        recycleBitmapsLocked()
        jpegOutputStream = null
        targetWidth = 0
        targetHeight = 0

        if (wasCapturing) {
            Log.i(TAG, "Screen capture stopped")
        }
        if (notifyStopCallback) {
            onProjectionStopped?.invoke()
        }
    }

    private fun recycleBitmapsLocked() {
        runCatching {
            if (croppedBitmap != null && croppedBitmap !== paddedBitmap && croppedBitmap?.isRecycled == false) {
                croppedBitmap?.recycle()
            }
        }
        croppedBitmap = null

        runCatching {
            if (paddedBitmap?.isRecycled == false) {
                paddedBitmap?.recycle()
            }
        }
        paddedBitmap = null
    }

    private fun processAvailableImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to acquire image from ImageReader", t)
            null
        } ?: return

        try {
            if (!capturing.get() || paused.get()) {
                return
            }

            val now = SystemClock.elapsedRealtime()
            val lastEmit = lastFrameEmitMs.get()
            if (lastEmit != 0L && (now - lastEmit) < frameIntervalMs.get()) {
                return
            }

            val jpegBytes = synchronized(lock) {
                if (!capturing.get() || paused.get()) {
                    return@synchronized null
                }

                val width = targetWidth
                val height = targetHeight
                if (width <= 0 || height <= 0) {
                    return@synchronized null
                }

                val planes = image.planes
                if (planes.isEmpty()) {
                    return@synchronized null
                }

                val plane = planes[0]
                val buffer = plane.buffer ?: return@synchronized null
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0 || rowStride <= 0) {
                    return@synchronized null
                }

                val rowPaddingBytes = (rowStride - pixelStride * width).coerceAtLeast(0)
                val paddedWidth = width + (rowPaddingBytes / pixelStride)
                val expectedPaddedBytes = paddedWidth * height * pixelStride
                buffer.rewind()

                val bitmapToCompress = if (rowPaddingBytes == 0) {
                    val exactBitmap = ensurePaddedBitmapLocked(width, height)
                    exactBitmap.copyPixelsFromBuffer(buffer)
                    exactBitmap
                } else if (buffer.remaining() >= expectedPaddedBytes) {
                    val fullBitmap = ensurePaddedBitmapLocked(paddedWidth, height)
                    fullBitmap.copyPixelsFromBuffer(buffer)
                    val exactBitmap = ensureCroppedBitmapLocked(width, height)
                    val canvas = Canvas(exactBitmap)
                    canvas.drawBitmap(
                        fullBitmap,
                        Rect(0, 0, width, height),
                        Rect(0, 0, width, height),
                        null
                    )
                    exactBitmap
                } else {
                    // Fallback for GPUs whose final row omits trailing rowStride padding.
                    val tightRowBytes = width * pixelStride
                    val tightBuffer = ByteArray(tightRowBytes * height)
                    val rowScratch = ByteArray(tightRowBytes)
                    for (row in 0 until height) {
                        val rowOffset = row * rowStride
                        if (rowOffset + tightRowBytes > buffer.limit()) break
                        buffer.position(rowOffset)
                        buffer.get(rowScratch, 0, tightRowBytes)
                        System.arraycopy(rowScratch, 0, tightBuffer, row * tightRowBytes, tightRowBytes)
                    }
                    val exactBitmap = ensureCroppedBitmapLocked(width, height)
                    exactBitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(tightBuffer))
                    exactBitmap
                }

                val baos = jpegOutputStream ?: ByteArrayOutputStream(INITIAL_JPEG_BUFFER_BYTES).also {
                    jpegOutputStream = it
                }
                baos.reset()
                if (!bitmapToCompress.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)) {
                    return@synchronized null
                }
                baos.toByteArray()
            } ?: return

            lastFrameEmitMs.set(now)
            _framesFlow.tryEmit(jpegBytes)
        } catch (t: Throwable) {
            Log.w(TAG, "Error encoding captured screen frame", t)
        } finally {
            runCatching { image.close() }
        }
    }

    private fun ensurePaddedBitmapLocked(width: Int, height: Int): Bitmap {
        val existing = paddedBitmap
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        runCatching { if (existing?.isRecycled == false) existing.recycle() }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            paddedBitmap = it
        }
    }

    private fun ensureCroppedBitmapLocked(width: Int, height: Int): Bitmap {
        val existing = croppedBitmap
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        runCatching { if (existing?.isRecycled == false) existing.recycle() }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            croppedBitmap = it
        }
    }

    private fun readDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val densityDpi = appContext.resources.displayMetrics.densityDpi.coerceAtLeast(160)

        if (wm == null) {
            return Triple(DEFAULT_WIDTH_PX, DEFAULT_HEIGHT_PX, densityDpi)
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            val w = bounds.width().takeIf { it > 0 } ?: DEFAULT_WIDTH_PX
            val h = bounds.height().takeIf { it > 0 } ?: DEFAULT_HEIGHT_PX
            Triple(w, h, densityDpi)
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay?.getRealMetrics(metrics)
            val w = metrics.widthPixels.takeIf { it > 0 } ?: DEFAULT_WIDTH_PX
            val h = metrics.heightPixels.takeIf { it > 0 } ?: DEFAULT_HEIGHT_PX
            val dpi = metrics.densityDpi.takeIf { it > 0 } ?: densityDpi
            Triple(w, h, dpi)
        }
    }

    private fun computeScaledDimensions(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
        val longestEdge = max(rawWidth, rawHeight).coerceAtLeast(1)
        val scale = if (longestEdge > MAX_LONG_EDGE_PX) {
            MAX_LONG_EDGE_PX.toFloat() / longestEdge.toFloat()
        } else {
            1f
        }
        val scaledW = makeEvenAtLeastTwo((rawWidth * scale).roundToInt())
        val scaledH = makeEvenAtLeastTwo((rawHeight * scale).roundToInt())
        return scaledW to scaledH
    }

    private fun makeEvenAtLeastTwo(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else (clamped - 1).coerceAtLeast(2)
    }

    companion object {
        private const val TAG = "ScreenCaptureManager"
        private const val CAPTURE_THREAD_NAME = "PassionScreenCapture"
        private const val VIRTUAL_DISPLAY_NAME = "PassionDriveVirtualDisplay"
        private const val IMAGE_READER_MAX_IMAGES = 2
        private const val MAX_LONG_EDGE_PX = 768
        private const val JPEG_QUALITY = 72
        private const val MIN_FPS = 0.25f
        private const val MAX_FPS = 1.0f
        private const val DEFAULT_FRAME_INTERVAL_MS = 1000L
        private const val DEFAULT_WIDTH_PX = 1080
        private const val DEFAULT_HEIGHT_PX = 2400
        private const val INITIAL_JPEG_BUFFER_BYTES = 48 * 1024
    }
}
