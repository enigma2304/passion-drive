package com.passiondrive.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.contract.OverlayCallbacks
import com.passiondrive.app.core.contract.OverlayController
import com.passiondrive.app.core.model.PendingConfirmation
import com.passiondrive.app.core.model.ScreenAnnotation
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState

/**
 * Thread-safe Android [WindowManager] implementation of [OverlayController].
 *
 * Manages three independent `TYPE_APPLICATION_OVERLAY` windows:
 * 1. [AnnotationCanvasView] — full-screen pass-through Skydive visual highlight layer.
 * 2. [FloatingControlBarView] — compact draggable floating HUD with STOP kill-switch.
 * 3. [SafetyConfirmationView] — high-priority modal confirmation card for sensitive actions.
 *
 * Every WindowManager call executes strictly on the Main Looper, checks
 * [Settings.canDrawOverlays], guards add/update/remove operations against
 * `WindowLeaked` and invalid-token exceptions, and completely detaches ALL overlay
 * windows while [SessionState.PAUSED_PRIVACY] is active so banking/UPI apps never
 * trigger tapjacking (`FLAG_WINDOW_IS_OBSCURED`) blocks.
 */
class AndroidOverlayController(context: Context) : OverlayController {

    private val appContext: Context = context.applicationContext
    private val windowManager: WindowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var callbacks: OverlayCallbacks? = null

    private var annotationView: AnnotationCanvasView? = null
    private var isAnnotationAttached = false

    private var controlBarView: FloatingControlBarView? = null
    private var controlBarParams: WindowManager.LayoutParams? = null
    private var isControlBarAttached = false
    private var isOverlayRequested = false
    private var isSuspendedForPrivacy = false

    private var confirmationView: SafetyConfirmationView? = null
    private var isConfirmationAttached = false
    private var activeConfirmationCallId: String? = null
    private val dismissedCallIds = ArrayDeque<String>()

    private var latestState: SessionUiState = SessionUiState()

    override fun setCallbacks(callbacks: OverlayCallbacks?) {
        this.callbacks = callbacks
    }

    override fun showControlBar() {
        runOnMain {
            isOverlayRequested = true
            if (latestState.sessionState == SessionState.PAUSED_PRIVACY) {
                isSuspendedForPrivacy = true
                removeConfirmationLocked()
                removeControlBarLocked()
                removeAnnotationLayerLocked()
                return@runOnMain
            }
            if (!canDrawOverlays()) {
                Log.w(TAG, "Cannot show control bar: SYSTEM_ALERT_WINDOW not granted")
                return@runOnMain
            }
            isSuspendedForPrivacy = false
            ensureAnnotationLayerAttached()
            ensureControlBarAttached()
            applySettingsToControlBar()
            controlBarView?.renderState(latestState)
        }
    }

    override fun hideControlBar() {
        runOnMain {
            isOverlayRequested = false
            isSuspendedForPrivacy = false
            dismissedCallIds.clear()
            removeConfirmationLocked()
            removeControlBarLocked()
            removeAnnotationLayerLocked()
        }
    }

    override fun updateState(state: SessionUiState) {
        runOnMain {
            latestState = state

            // Detach ALL overlay windows immediately while inside banking/UPI/sensitive apps
            // so Android's tapjacking protection (FLAG_WINDOW_IS_OBSCURED) never blocks payments.
            if (state.sessionState == SessionState.PAUSED_PRIVACY) {
                if (isControlBarAttached || isAnnotationAttached || isConfirmationAttached) {
                    Log.i(TAG, "Privacy pause active; detaching all overlay windows for banking/UPI compatibility")
                }
                isSuspendedForPrivacy = isOverlayRequested
                removeConfirmationLocked()
                removeControlBarLocked()
                removeAnnotationLayerLocked()
                return@runOnMain
            }

            if (isSuspendedForPrivacy && isOverlayRequested &&
                state.sessionState != SessionState.IDLE &&
                state.sessionState != SessionState.ERROR
            ) {
                isSuspendedForPrivacy = false
                if (canDrawOverlays()) {
                    ensureAnnotationLayerAttached()
                    ensureControlBarAttached()
                }
            }

            applySettingsToControlBar()
            controlBarView?.renderState(state)

            val pending = state.pendingConfirmation
            if (pending != null && isControlBarAttached) {
                if (pending.callId !in dismissedCallIds &&
                    (!isConfirmationAttached || activeConfirmationCallId != pending.callId)
                ) {
                    showConfirmationInternal(pending)
                }
            } else if (pending == null) {
                if (isConfirmationAttached) {
                    removeConfirmationLocked()
                }
                activeConfirmationCallId = null
            }
        }
    }

    override fun showAnnotation(annotation: ScreenAnnotation) {
        runOnMain {
            if (latestState.sessionState == SessionState.PAUSED_PRIVACY || isSuspendedForPrivacy) {
                return@runOnMain
            }
            if (!canDrawOverlays()) return@runOnMain
            ensureAnnotationLayerAttached()
            annotationView?.addAnnotation(annotation)
        }
    }

    override fun clearAnnotations() {
        runOnMain {
            annotationView?.clearAll()
        }
    }

    override fun showConfirmation(confirmation: PendingConfirmation) {
        runOnMain {
            if (latestState.sessionState == SessionState.PAUSED_PRIVACY || isSuspendedForPrivacy) {
                return@runOnMain
            }
            if (!canDrawOverlays()) {
                Log.w(TAG, "Cannot show confirmation overlay: SYSTEM_ALERT_WINDOW not granted")
                return@runOnMain
            }
            if (isConfirmationAttached && activeConfirmationCallId == confirmation.callId) {
                return@runOnMain
            }
            dismissedCallIds.remove(confirmation.callId)
            showConfirmationInternal(confirmation)
        }
    }

    override fun dismissConfirmation() {
        runOnMain {
            recordDismissedCallId(activeConfirmationCallId)
            removeConfirmationLocked()
        }
    }

    private fun ensureAnnotationLayerAttached() {
        if (isAnnotationAttached) return
        val view = annotationView ?: AnnotationCanvasView(appContext).also { annotationView = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        try {
            windowManager.addView(view, params)
            isAnnotationAttached = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach AnnotationCanvasView", e)
        }
    }

    private fun removeAnnotationLayerLocked() {
        val view = annotationView ?: return
        view.clearAll()
        if (isAnnotationAttached) {
            if (view.isAttachedToWindow) {
                try {
                    windowManager.removeViewImmediate(view)
                } catch (e: Exception) {
                    Log.w(TAG, "Error removing AnnotationCanvasView", e)
                }
            }
            isAnnotationAttached = false
        }
    }

    private fun ensureControlBarAttached() {
        if (isControlBarAttached) return
        val metrics = appContext.resources.displayMetrics
        val defaultY = (metrics.heightPixels * 0.10f).toInt().coerceAtLeast(80)
        val defaultX = (metrics.widthPixels * 0.04f).toInt().coerceAtLeast(16)

        val view = controlBarView ?: FloatingControlBarView(
            context = appContext,
            onDragDelta = { dx, dy -> handleControlBarDrag(dx, dy) },
            onToggleMute = { callbacks?.onToggleMute() },
            onToggleScreenPause = { callbacks?.onToggleScreenPause() },
            onStopClicked = { callbacks?.onStopClicked() },
            onSendCommand = { text -> callbacks?.onSendTextCommand(text) },
            onKeyboardFocusChanged = { focusable -> updateControlBarFocusability(focusable) }
        ).also { controlBarView = it }

        val params = controlBarParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultX
            y = defaultY
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }.also { controlBarParams = it }

        try {
            windowManager.addView(view, params)
            isControlBarAttached = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach FloatingControlBarView", e)
        }
    }

    private fun removeControlBarLocked() {
        val view = controlBarView ?: return
        view.collapseCommandInput()
        if (isControlBarAttached) {
            if (view.isAttachedToWindow) {
                try {
                    windowManager.removeViewImmediate(view)
                } catch (e: Exception) {
                    Log.w(TAG, "Error removing FloatingControlBarView", e)
                }
            }
            isControlBarAttached = false
        }
    }

    private fun handleControlBarDrag(dx: Int, dy: Int) {
        val view = controlBarView ?: return
        val params = controlBarParams ?: return
        if (!isControlBarAttached) return

        val metrics = appContext.resources.displayMetrics
        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)

        params.x = (params.x + dx).coerceIn(0, maxX)
        params.y = (params.y + dy).coerceIn(0, maxY)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Error updating FloatingControlBarView layout on drag", e)
        }
    }

    private fun updateControlBarFocusability(needsFocus: Boolean) {
        val view = controlBarView ?: return
        val params = controlBarParams ?: return
        if (!isControlBarAttached) return

        if (needsFocus) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
        }

        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Error toggling FloatingControlBarView focusability", e)
        }
    }

    private fun showConfirmationInternal(confirmation: PendingConfirmation) {
        controlBarView?.collapseCommandInput()

        val view = confirmationView ?: SafetyConfirmationView(
            context = appContext,
            onApprove = { callId ->
                recordDismissedCallId(callId)
                removeConfirmationLocked()
                callbacks?.onConfirmAction(callId)
            },
            onDeny = { callId ->
                recordDismissedCallId(callId)
                removeConfirmationLocked()
                callbacks?.onDenyAction(callId)
            },
            onStopAll = {
                recordDismissedCallId(activeConfirmationCallId)
                removeConfirmationLocked()
                callbacks?.onStopClicked()
            }
        ).also { confirmationView = it }

        view.bind(confirmation)
        activeConfirmationCallId = confirmation.callId

        if (!isConfirmationAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                dimAmount = 0.45f
            }
            try {
                windowManager.addView(view, params)
                isConfirmationAttached = true
            } catch (e: Exception) {
                activeConfirmationCallId = null
                Log.e(TAG, "Failed to attach SafetyConfirmationView", e)
            }
        }
    }

    private fun removeConfirmationLocked() {
        activeConfirmationCallId = null
        val view = confirmationView ?: return
        if (isConfirmationAttached) {
            if (view.isAttachedToWindow) {
                try {
                    windowManager.removeViewImmediate(view)
                } catch (e: Exception) {
                    Log.w(TAG, "Error removing SafetyConfirmationView", e)
                }
            }
            isConfirmationAttached = false
        }
    }

    private fun recordDismissedCallId(callId: String?) {
        if (callId.isNullOrBlank()) return
        if (callId !in dismissedCallIds) {
            dismissedCallIds.addLast(callId)
            while (dismissedCallIds.size > MAX_DISMISSED_CALL_IDS) {
                dismissedCallIds.removeFirst()
            }
        }
    }

    private fun applySettingsToControlBar() {
        if (!ServiceLocator.isInitialized) return
        val settings = ServiceLocator.settingsStore.settingsFlow.value
        controlBarView?.updateStyle(
            accentHex = settings.overlayAccentHex,
            showFloatingCaptions = settings.showFloatingCaptions
        )
    }

    private fun canDrawOverlays(): Boolean {
        return try {
            Settings.canDrawOverlays(appContext)
        } catch (_: Exception) {
            false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "AndroidOverlayCtrl"
        private const val MAX_DISMISSED_CALL_IDS = 32
    }
}
