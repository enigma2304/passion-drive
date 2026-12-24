package com.passiondrive.app.platform

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.passiondrive.app.core.contract.DeviceController
import com.passiondrive.app.core.model.ToolExecutionResult
import com.passiondrive.app.core.model.UiNodeInfo
import com.passiondrive.app.core.util.CoordinateMapper
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Native Android AccessibilityService powering Passion Drive's device inspection,
 * normalized touch gesture injection, text input, global navigation, active foreground
 * package tracking, and hardware Volume Down double-press emergency kill switch.
 */
class PassionAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastVolumeDownPressMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef.set(WeakReference(this))
        seedActivePackageFromRoot()
        Log.i(TAG, "PassionAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()?.trim()
                val cls = event.className?.toString().orEmpty()
                if (!pkg.isNullOrEmpty() && !isTransientOverlayClass(cls)) {
                    _activePackage.value = pkg
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (_activePackage.value.isNullOrEmpty()) {
                    val pkg = event.packageName?.toString()?.trim()
                    if (!pkg.isNullOrEmpty()) {
                        _activePackage.value = pkg
                    }
                }
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false

        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            val now = SystemClock.elapsedRealtime()
            val previous = lastVolumeDownPressMs
            if (previous > 0L && (now - previous) <= EMERGENCY_DOUBLE_PRESS_WINDOW_MS) {
                lastVolumeDownPressMs = 0L
                Log.w(TAG, "Hardware emergency stop triggered via Volume Down double-press")
                _emergencyStop.tryEmit(Unit)
            } else {
                lastVolumeDownPressMs = now
            }
        }

        // Never swallow normal hardware volume button behavior.
        return false
    }

    override fun onInterrupt() {
        Log.w(TAG, "PassionAccessibilityService interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearInstanceIfMatching()
        Log.i(TAG, "PassionAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstanceIfMatching()
        Log.i(TAG, "PassionAccessibilityService destroyed")
        super.onDestroy()
    }

    private fun clearInstanceIfMatching() {
        val current = instanceRef.get()?.get()
        if (current === this || current == null) {
            instanceRef.set(null)
            _activePackage.value = null
        }
    }

    private fun seedActivePackageFromRoot() {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        try {
            val pkg = root.packageName?.toString()?.trim()
            if (!pkg.isNullOrEmpty()) {
                _activePackage.value = pkg
            }
        } finally {
            root.safeRecycle()
        }
    }

    private fun isTransientOverlayClass(className: String): Boolean {
        if (className.isEmpty()) return false
        return className.contains("Toast", ignoreCase = true) ||
            className.contains("InputMethod", ignoreCase = true) ||
            className.contains("SoftInputWindow", ignoreCase = true) ||
            className.contains("com.passiondrive.app.overlay.", ignoreCase = true) ||
            className.contains("FloatingControlBarView", ignoreCase = true) ||
            className.contains("SafetyConfirmationView", ignoreCase = true) ||
            className.contains("AnnotationCanvasView", ignoreCase = true)
    }

    internal fun getRealDisplaySizePx(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return DEFAULT_DISPLAY_WIDTH_PX to DEFAULT_DISPLAY_HEIGHT_PX

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            val width = bounds.width().takeIf { it > 0 } ?: DEFAULT_DISPLAY_WIDTH_PX
            val height = bounds.height().takeIf { it > 0 } ?: DEFAULT_DISPLAY_HEIGHT_PX
            width to height
        } else {
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay?.getRealMetrics(metrics)
            val width = metrics.widthPixels.takeIf { it > 0 } ?: DEFAULT_DISPLAY_WIDTH_PX
            val height = metrics.heightPixels.takeIf { it > 0 } ?: DEFAULT_DISPLAY_HEIGHT_PX
            width to height
        }
    }

    internal suspend fun dispatchGestureSuspend(
        gesture: GestureDescription,
        description: String,
        timeoutMs: Long = GESTURE_TIMEOUT_MS
    ): ToolExecutionResult {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<ToolExecutionResult> { continuation ->
                val resumed = AtomicBoolean(false)

                fun completeOnce(outcome: ToolExecutionResult) {
                    if (resumed.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resume(outcome)
                    }
                }

                val callback = object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completeOnce(
                            ToolExecutionResult(
                                success = true,
                                message = "$description completed"
                            )
                        )
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        completeOnce(
                            ToolExecutionResult(
                                success = false,
                                message = "$description was cancelled"
                            )
                        )
                    }
                }

                val dispatched = runCatching {
                    dispatchGesture(gesture, callback, mainHandler)
                }.getOrDefault(false)

                if (!dispatched) {
                    completeOnce(
                        ToolExecutionResult(
                            success = false,
                            message = "Failed to dispatch $description"
                        )
                    )
                }
            }
        }

        return result ?: ToolExecutionResult(
            success = false,
            message = "$description timed out after ${timeoutMs}ms"
        )
    }

    internal fun performTypeText(
        text: String,
        replaceExisting: Boolean,
        pressEnter: Boolean
    ): ToolExecutionResult {
        val root = runCatching { rootInActiveWindow }.getOrNull()
            ?: return ToolExecutionResult(
                success = false,
                message = "No active window available for text input"
            )

        var targetNode: AccessibilityNodeInfo? = null
        try {
            targetNode = findTargetEditableNode(root)
            if (targetNode == null) {
                return ToolExecutionResult(
                    success = false,
                    message = "No focused or editable text field found on screen"
                )
            }

            if (!targetNode.isFocused) {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }

            val finalText = buildTextToInsert(targetNode, text, replaceExisting)

            val setTextArgs = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    finalText
                )
            }
            var inputSucceeded = targetNode.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                setTextArgs
            )
            var methodUsed = "ACTION_SET_TEXT"

            if (!inputSucceeded) {
                inputSucceeded = pasteTextViaClipboard(targetNode, finalText, replaceExisting)
                methodUsed = "CLIPBOARD_PASTE"
            }

            if (!inputSucceeded) {
                return ToolExecutionResult(
                    success = false,
                    message = "Failed to enter text into editable field"
                )
            }

            var submitted = false
            if (pressEnter) {
                submitted = performSubmit(root, targetNode)
            }

            return ToolExecutionResult(
                success = true,
                message = if (pressEnter) {
                    if (submitted) "Entered text and submitted" else "Entered text (submit button not triggered)"
                } else {
                    "Entered text"
                },
                data = mapOf(
                    "method" to methodUsed,
                    "submitted" to submitted.toString()
                )
            )
        } finally {
            if (targetNode != null && targetNode !== root) {
                targetNode.safeRecycle()
            }
            root.safeRecycle()
        }
    }

    private fun buildTextToInsert(
        node: AccessibilityNodeInfo,
        incomingText: String,
        replaceExisting: Boolean
    ): String {
        if (replaceExisting || node.isPassword) {
            return incomingText
        }
        val showingHint = node.isShowingHintText
        val existing = if (showingHint) "" else node.text?.toString().orEmpty()
        return if (existing.isEmpty()) incomingText else existing + incomingText
    }

    private fun pasteTextViaClipboard(
        node: AccessibilityNodeInfo,
        text: String,
        replaceExisting: Boolean
    ): Boolean {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false

        val previousClip = runCatching { clipboard.primaryClip }.getOrNull()
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_LABEL, text))

            if (replaceExisting) {
                val existingLen = if (node.isShowingHintText) 0 else node.text?.length ?: 0
                if (existingLen > 0) {
                    val selectArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectArgs)
                }
            }

            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (t: Throwable) {
            Log.w(TAG, "Clipboard fallback failed", t)
            false
        } finally {
            if (previousClip != null) {
                mainHandler.postDelayed(
                    { runCatching { clipboard.setPrimaryClip(previousClip) } },
                    CLIPBOARD_RESTORE_DELAY_MS
                )
            }
        }
    }

    private fun performSubmit(
        root: AccessibilityNodeInfo,
        targetNode: AccessibilityNodeInfo
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val imeEnterSucceeded = runCatching {
                targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
            if (imeEnterSucceeded) {
                return true
            }
        }

        val submitNode = findSubmitButtonNode(root) ?: return false
        return try {
            submitNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally {
            if (submitNode !== root) {
                submitNode.safeRecycle()
            }
        }
    }

    private fun findTargetEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = runCatching {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull()
        if (focused != null) {
            if (focused.isEditable || supportsSetText(focused)) {
                return focused
            }
            if (focused !== root) {
                focused.safeRecycle()
            }
        }

        var firstEditable: AccessibilityNodeInfo? = null
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_SEARCH_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++

            val isCandidate = node.isVisibleToUser && (node.isEditable || supportsSetText(node))
            if (isCandidate) {
                if (node.isFocused) {
                    recycleQueueRemaining(queue, root)
                    if (firstEditable != null && firstEditable !== root) {
                        firstEditable.safeRecycle()
                    }
                    return node
                }
                if (firstEditable == null) {
                    firstEditable = node
                }
            }

            if (depth < MAX_TREE_DEPTH) {
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    queue.add(child to (depth + 1))
                }
            }

            if (node !== root && node !== firstEditable) {
                node.safeRecycle()
            }
        }

        recycleQueueRemaining(queue, root)
        return firstEditable
    }

    private fun findSubmitButtonNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_SEARCH_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++

            if (node.isVisibleToUser && node.isClickable) {
                val label = (node.text?.toString() ?: node.contentDescription?.toString())
                    ?.trim()
                    ?.lowercase(Locale.US)
                if (label != null && label in SUBMIT_ACTION_LABELS) {
                    recycleQueueRemaining(queue, root)
                    return node
                }
            }

            if (depth < MAX_TREE_DEPTH) {
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    queue.add(child to (depth + 1))
                }
            }

            if (node !== root) {
                node.safeRecycle()
            }
        }

        return null
    }

    private fun supportsSetText(node: AccessibilityNodeInfo): Boolean {
        return node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
    }

    internal fun dumpScreenElements(maxNodes: Int): List<UiNodeInfo> {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return emptyList()
        val limit = maxNodes.coerceIn(1, MAX_DUMP_NODES_HARD_CAP)
        val (screenW, screenH) = getRealDisplaySizePx()
        val results = ArrayList<UiNodeInfo>(minOf(limit, 80))
        val rect = Rect()

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        try {
            while (queue.isNotEmpty() && results.size < limit && visited < MAX_TRAVERSAL_NODES) {
                val (node, depth) = queue.removeFirst()
                visited++

                try {
                    if (node.isVisibleToUser) {
                        node.getBoundsInScreen(rect)
                        val validBounds = rect.width() > 0 &&
                            rect.height() > 0 &&
                            rect.right > 0 &&
                            rect.bottom > 0 &&
                            rect.left < screenW &&
                            rect.top < screenH

                        if (validBounds) {
                            val isPassword = node.isPassword
                            val rawText = if (isPassword) {
                                null
                            } else {
                                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                                    ?.take(MAX_TEXT_LENGTH)
                            }
                            val rawDesc = node.contentDescription?.toString()?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.take(MAX_TEXT_LENGTH)

                            val isInteractive = node.isClickable || node.isEditable || node.isScrollable
                            val hasContent = rawText != null || rawDesc != null

                            if (isInteractive || hasContent) {
                                val normBounds = CoordinateMapper.pixelRectToNormalized(
                                    leftPx = rect.left.toFloat(),
                                    topPx = rect.top.toFloat(),
                                    rightPx = rect.right.toFloat(),
                                    bottomPx = rect.bottom.toFloat(),
                                    screenWidthPx = screenW,
                                    screenHeightPx = screenH
                                )
                                results.add(
                                    UiNodeInfo(
                                        text = rawText,
                                        contentDesc = rawDesc,
                                        viewId = node.viewIdResourceName,
                                        className = node.className?.toString(),
                                        packageName = node.packageName?.toString(),
                                        isClickable = node.isClickable,
                                        isEditable = node.isEditable,
                                        isScrollable = node.isScrollable,
                                        isPassword = isPassword,
                                        boundsNorm = normBounds
                                    )
                                )
                            }
                        }
                    }

                    if (depth < MAX_TREE_DEPTH && results.size < limit) {
                        val childCount = node.childCount
                        for (i in 0 until childCount) {
                            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                            queue.add(child to (depth + 1))
                        }
                    }
                } finally {
                    if (node !== root) {
                        node.safeRecycle()
                    }
                }
            }
        } finally {
            recycleQueueRemaining(queue, root)
            root.safeRecycle()
        }

        return results
    }

    private fun recycleQueueRemaining(
        queue: ArrayDeque<Pair<AccessibilityNodeInfo, Int>>,
        root: AccessibilityNodeInfo
    ) {
        while (queue.isNotEmpty()) {
            val (node, _) = queue.removeFirst()
            if (node !== root) {
                node.safeRecycle()
            }
        }
    }

    companion object {
        private const val TAG = "PassionAccessibility"
        private const val EMERGENCY_DOUBLE_PRESS_WINDOW_MS = 600L
        private const val GESTURE_TIMEOUT_MS = 6_000L
        private const val MAX_TREE_DEPTH = 16
        private const val MAX_DUMP_NODES_HARD_CAP = 120
        private const val MAX_TRAVERSAL_NODES = 600
        private const val MAX_SEARCH_NODES = 350
        private const val MAX_TEXT_LENGTH = 200
        private const val DEFAULT_DISPLAY_WIDTH_PX = 1080
        private const val DEFAULT_DISPLAY_HEIGHT_PX = 2400
        private const val CLIPBOARD_LABEL = "passion_drive_input"
        private const val CLIPBOARD_RESTORE_DELAY_MS = 750L

        private val SUBMIT_ACTION_LABELS = setOf(
            "send",
            "search",
            "done",
            "go",
            "submit",
            "enter",
            "next"
        )

        private val instanceRef = AtomicReference<WeakReference<PassionAccessibilityService>?>(null)

        private val _activePackage = MutableStateFlow<String?>(null)
        val activePackageFlow: StateFlow<String?> = _activePackage.asStateFlow()

        private val _emergencyStop = MutableSharedFlow<Unit>(
            replay = 0,
            extraBufferCapacity = 4,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val emergencyStopFlow: SharedFlow<Unit> = _emergencyStop.asSharedFlow()

        val currentInstance: PassionAccessibilityService?
            get() = instanceRef.get()?.get()

        fun isServiceConnected(): Boolean = currentInstance != null
    }
}

/**
 * Concrete [DeviceController] bridging [PassionAccessibilityService] and Android [PackageManager]
 * to the shared platform contract.
 */
class AndroidDeviceController(context: Context) : DeviceController {

    private val appContext: Context = context.applicationContext

    override suspend fun tap(xNorm: Int, yNorm: Int): ToolExecutionResult {
        val service = requireService() ?: return accessibilityUnavailableResult()
        val (w, h) = service.getRealDisplaySizePx()
        val pt = CoordinateMapper.normalizedToPixel(xNorm, yNorm, w, h)

        val path = Path().apply { moveTo(pt.x, pt.y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS))
            .build()

        return service.dispatchGestureSuspend(
            gesture = gesture,
            description = "Tap($xNorm, $yNorm)"
        )
    }

    override suspend fun doubleTap(xNorm: Int, yNorm: Int): ToolExecutionResult {
        val first = tap(xNorm, yNorm)
        if (!first.success) {
            return first.copy(message = "Double-tap failed on first tap: ${first.message}")
        }
        delay(DOUBLE_TAP_INTERVAL_MS)
        val second = tap(xNorm, yNorm)
        return if (second.success) {
            ToolExecutionResult(
                success = true,
                message = "DoubleTap($xNorm, $yNorm) completed"
            )
        } else {
            second.copy(message = "Double-tap failed on second tap: ${second.message}")
        }
    }

    override suspend fun longPress(
        xNorm: Int,
        yNorm: Int,
        durationMs: Long
    ): ToolExecutionResult {
        val service = requireService() ?: return accessibilityUnavailableResult()
        val (w, h) = service.getRealDisplaySizePx()
        val pt = CoordinateMapper.normalizedToPixel(xNorm, yNorm, w, h)
        val safeDuration = durationMs.coerceIn(MIN_LONG_PRESS_MS, MAX_GESTURE_DURATION_MS)

        val path = Path().apply { moveTo(pt.x, pt.y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()

        return service.dispatchGestureSuspend(
            gesture = gesture,
            description = "LongPress($xNorm, $yNorm, ${safeDuration}ms)",
            timeoutMs = safeDuration + EXTRA_GESTURE_TIMEOUT_MS
        )
    }

    override suspend fun swipe(
        startXNorm: Int,
        startYNorm: Int,
        endXNorm: Int,
        endYNorm: Int,
        durationMs: Long
    ): ToolExecutionResult {
        val service = requireService() ?: return accessibilityUnavailableResult()
        val (w, h) = service.getRealDisplaySizePx()
        val start = CoordinateMapper.normalizedToPixel(startXNorm, startYNorm, w, h)
        val end = CoordinateMapper.normalizedToPixel(endXNorm, endYNorm, w, h)
        val safeDuration = durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_GESTURE_DURATION_MS)

        val path = Path().apply {
            moveTo(start.x, start.y)
            lineTo(end.x, end.y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()

        return service.dispatchGestureSuspend(
            gesture = gesture,
            description = "Swipe($startXNorm,$startYNorm -> $endXNorm,$endYNorm)",
            timeoutMs = safeDuration + EXTRA_GESTURE_TIMEOUT_MS
        )
    }

    override suspend fun scroll(direction: String, amount: Float): ToolExecutionResult {
        val clampedAmount = amount.coerceIn(0.15f, 0.9f)
        val halfSpan = (clampedAmount * 500f).roundToInt().coerceIn(75, 450)
        val center = 500
        val low = (center - halfSpan).coerceIn(CoordinateMapper.NORM_MIN, CoordinateMapper.NORM_MAX)
        val high = (center + halfSpan).coerceIn(CoordinateMapper.NORM_MIN, CoordinateMapper.NORM_MAX)

        return when (direction.trim().lowercase(Locale.US)) {
            "down" -> swipe(center, high, center, low, SCROLL_DURATION_MS)
            "up" -> swipe(center, low, center, high, SCROLL_DURATION_MS)
            "right" -> swipe(high, center, low, center, SCROLL_DURATION_MS)
            "left" -> swipe(low, center, high, center, SCROLL_DURATION_MS)
            else -> ToolExecutionResult(
                success = false,
                message = "Unsupported scroll direction '$direction'. Expected up, down, left, or right."
            )
        }
    }

    override suspend fun typeText(
        text: String,
        replaceExisting: Boolean,
        pressEnter: Boolean
    ): ToolExecutionResult {
        val service = requireService() ?: return accessibilityUnavailableResult()
        return service.performTypeText(
            text = text,
            replaceExisting = replaceExisting,
            pressEnter = pressEnter
        )
    }

    override suspend fun pressSystemKey(key: String): ToolExecutionResult {
        val service = requireService() ?: return accessibilityUnavailableResult()
        val normalized = key.trim().lowercase(Locale.US)
        val globalAction = when (normalized) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent", "overview" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog", "power" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "screenshot", "take_screenshot" -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            "lock_screen", "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            else -> {
                return ToolExecutionResult(
                    success = false,
                    message = "Unsupported system key '$key'"
                )
            }
        }

        val ok = runCatching { service.performGlobalAction(globalAction) }.getOrDefault(false)
        return ToolExecutionResult(
            success = ok,
            message = if (ok) "Pressed system key '$normalized'" else "Failed to perform system key '$normalized'"
        )
    }

    override suspend fun openApp(appNameOrPackage: String): ToolExecutionResult {
        val query = appNameOrPackage.trim()
        if (query.isEmpty()) {
            return ToolExecutionResult(success = false, message = "App name or package cannot be blank")
        }

        val pm = appContext.packageManager

        // 1. Direct package launch attempt
        val directIntent = runCatching { pm.getLaunchIntentForPackage(query) }.getOrNull()
        if (directIntent != null) {
            directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return launchResolvedIntent(directIntent, query, query)
        }

        // 2. Fuzzy match across all launchable apps (exact -> startsWith -> contains)
        val launcherQueryIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
                launcherQueryIntent,
                PackageManager.ResolveInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherQueryIntent, 0)
        }

        val queryLower = query.lowercase(Locale.US)
        val queryCompact = queryLower.filter { it.isLetterOrDigit() }

        val apps = candidates.mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: activityInfo.packageName
            val lower = label.lowercase(Locale.US)
            AppCandidate(
                packageName = activityInfo.packageName,
                activityName = activityInfo.name,
                label = label,
                labelLower = lower,
                labelCompact = lower.filter { it.isLetterOrDigit() }
            )
        }

        val matched = apps.firstOrNull { it.labelLower == queryLower || it.packageName.equals(queryLower, ignoreCase = true) }
            ?: apps.firstOrNull { it.labelCompact.isNotEmpty() && it.labelCompact == queryCompact }
            ?: apps.firstOrNull { it.labelLower.startsWith(queryLower) }
            ?: apps.firstOrNull { it.labelCompact.isNotEmpty() && queryCompact.isNotEmpty() && it.labelCompact.startsWith(queryCompact) }
            ?: apps.firstOrNull { it.labelLower.contains(queryLower) }
            ?: apps.firstOrNull { it.packageName.lowercase(Locale.US).contains(queryLower) }
            ?: apps.firstOrNull { it.labelCompact.isNotEmpty() && queryCompact.isNotEmpty() && it.labelCompact.contains(queryCompact) }

        if (matched == null) {
            return ToolExecutionResult(
                success = false,
                message = "Could not find an installed launchable app matching '$query'"
            )
        }

        val launchIntent = pm.getLaunchIntentForPackage(matched.packageName)
            ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(matched.packageName, matched.activityName)
            }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

        return launchResolvedIntent(launchIntent, matched.label, matched.packageName)
    }

    private fun launchResolvedIntent(
        intent: Intent,
        appLabel: String,
        packageName: String
    ): ToolExecutionResult {
        return try {
            appContext.startActivity(intent)
            ToolExecutionResult(
                success = true,
                message = "Opened $appLabel",
                data = mapOf(
                    "appName" to appLabel,
                    "packageName" to packageName
                )
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch app $packageName", t)
            ToolExecutionResult(
                success = false,
                message = "Failed to open $appLabel: ${t.message ?: "unknown error"}"
            )
        }
    }

    override suspend fun getScreenElements(maxNodes: Int): List<UiNodeInfo> {
        val service = requireService() ?: return emptyList()
        return service.dumpScreenElements(maxNodes)
    }

    override fun getActivePackage(): String? = PassionAccessibilityService.activePackageFlow.value

    override fun isAccessibilityConnected(): Boolean = PassionAccessibilityService.isServiceConnected()

    override fun observeActivePackage(): StateFlow<String?> = PassionAccessibilityService.activePackageFlow

    override fun observeEmergencyStop(): SharedFlow<Unit> = PassionAccessibilityService.emergencyStopFlow

    private fun requireService(): PassionAccessibilityService? = PassionAccessibilityService.currentInstance

    private fun accessibilityUnavailableResult(): ToolExecutionResult = ToolExecutionResult(
        success = false,
        message = "Passion Drive Accessibility Service is not connected. Please enable it in Android Accessibility Settings."
    )

    private data class AppCandidate(
        val packageName: String,
        val activityName: String,
        val label: String,
        val labelLower: String,
        val labelCompact: String
    )

    companion object {
        private const val TAG = "AndroidDeviceController"
        private const val TAP_DURATION_MS = 50L
        private const val DOUBLE_TAP_INTERVAL_MS = 120L
        private const val MIN_LONG_PRESS_MS = 300L
        private const val MIN_SWIPE_DURATION_MS = 100L
        private const val MAX_GESTURE_DURATION_MS = 5_000L
        private const val SCROLL_DURATION_MS = 380L
        private const val EXTRA_GESTURE_TIMEOUT_MS = 3_000L
    }
}

private fun AccessibilityNodeInfo?.safeRecycle() {
    if (this != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        @Suppress("DEPRECATION")
        runCatching { recycle() }
    }
}
