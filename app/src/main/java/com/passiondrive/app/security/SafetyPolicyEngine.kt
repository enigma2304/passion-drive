package com.passiondrive.app.security

import com.passiondrive.app.core.contract.SafetyPolicy
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.NormalizedRect
import com.passiondrive.app.core.model.SafetyDecisionType
import com.passiondrive.app.core.model.SafetyVerdict
import com.passiondrive.app.core.model.UiNodeInfo

/**
 * Defense-in-depth safety, privacy, and prompt-injection guardrail engine for Passion Drive.
 *
 * Pure Kotlin (zero Android framework dependencies) so every policy invariant can be verified
 * deterministically on the JVM using an injectable [clock].
 *
 * Guardrail layers enforced in order:
 * 1. **Self-protection**: Blocks automation targeting Passion Drive (`com.passiondrive.app`)
 *    and blocks tampering with Passion Drive's AccessibilityService / permissions in Settings.
 * 2. **Sensitive app auto-pause**: Blocks screen inspection and autonomous actions when a
 *    banking, wallet, crypto, password manager, 2FA authenticator, system credential UI,
 *    or user-protected package is in the foreground.
 * 3. **Read-only visual fast-path**: Allows non-mutating visual tools outside sensitive apps.
 * 4. **Action rate limiter**: Caps mutating autonomous actions over a sliding 60-second window.
 * 5. **High-risk confirmation gate**: Requires human confirmation for password/OTP/PIN/card input,
 *    taps near financial/destructive/permission/comms keywords, or opening sensitive apps.
 * 6. **Stuck-loop guard**: Detects repeated identical consecutive gesture actions within 10s
 *    and escalates to confirmation to halt runaway loops.
 * 7. **Prompt-injection UI sanitizer**: Strips invisible zero-width/bidi/tag Unicode characters
 *    and redacts password nodes before text reaches the model.
 */
class SafetyPolicyEngine(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxActionsPerMinute: Int = DEFAULT_MAX_ACTIONS_PER_MINUTE,
    private val rateWindowMs: Long = DEFAULT_RATE_WINDOW_MS,
    private val loopRepeatThreshold: Int = DEFAULT_LOOP_REPEAT_THRESHOLD,
    private val loopWindowMs: Long = DEFAULT_LOOP_WINDOW_MS,
    private val scrollLoopRepeatThreshold: Int = DEFAULT_SCROLL_LOOP_REPEAT_THRESHOLD
) : SafetyPolicy {

    private data class LoopActionRecord(
        val fingerprint: String,
        val timestampMs: Long
    )

    private val lock = Any()
    private val actionTimestamps = ArrayDeque<Long>()
    private val recentLoopActions = ArrayDeque<LoopActionRecord>()

    override fun isSensitivePackage(
        packageName: String?,
        protectedPackages: Set<String>
    ): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false

        // 1. User-configured protected packages (exact package or keyword match)
        for (rawCustom in protectedPackages) {
            val custom = rawCustom.trim().lowercase()
            if (custom.isEmpty()) continue
            if (pkg == custom || (!custom.contains('.') && pkg.contains(custom))) {
                return true
            }
        }

        // 2. Exact built-in sensitive package names
        if (pkg in EXACT_SENSITIVE_PACKAGES) return true

        // 3. Unambiguous substring matches across banking, wallets, crypto, password managers, 2FA
        if (SENSITIVE_PACKAGE_SUBSTRINGS.any { pkg.contains(it) }) return true

        // 4. Segment-bounded matches for short tokens (prevents false positives like com.duolingo)
        val segments = pkg.split('.', '_', '-')
        if (segments.any { seg ->
                seg in SENSITIVE_PACKAGE_EXACT_SEGMENTS ||
                    SENSITIVE_PACKAGE_SEGMENT_PREFIXES.any { prefix -> seg.startsWith(prefix) }
            }
        ) {
            return true
        }

        return false
    }

    override fun evaluateToolCall(
        toolName: String,
        args: Map<String, String>,
        activePackage: String?,
        settings: AppSettings
    ): SafetyVerdict = evaluateToolCall(
        toolName = toolName,
        args = args,
        activePackage = activePackage,
        screenNodes = emptyList(),
        settings = settings
    )

    /**
     * Full context-aware tool call evaluation incorporating visible [screenNodes] for
     * coordinate-to-button matching, password-field detection, and Settings self-protection.
     */
    override fun evaluateToolCall(
        toolName: String,
        args: Map<String, String>,
        activePackage: String?,
        screenNodes: List<UiNodeInfo>,
        settings: AppSettings
    ): SafetyVerdict {
        val tool = toolName.trim().lowercase()
        val pkg = activePackage?.trim()?.lowercase()

        // ------------------------------------------------------------------
        // Layer 1: Self-protection (always enforced, regardless of toggles)
        // ------------------------------------------------------------------
        if (tool == TOOL_OPEN_APP) {
            val appTarget = extractAppTarget(args)
            if (isSelfAppTarget(appTarget)) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.BLOCK,
                    reason = "Blocked: Passion Drive cannot automate or target its own application.",
                    riskLevel = RISK_CRITICAL
                )
            }
        }

        if (isSelfPackage(pkg)) {
            val isSafeEscapeAction = tool in PASSIVE_ESCAPE_TOOLS ||
                (tool == TOOL_OPEN_APP && !isSelfAppTarget(extractAppTarget(args))) ||
                (tool == TOOL_PRESS_SYSTEM_KEY && isEscapeSystemKey(args))

            if (!isSafeEscapeAction) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.BLOCK,
                    reason = "Blocked: Self-automation inside Passion Drive is prohibited to protect your API key and safety settings.",
                    riskLevel = RISK_CRITICAL
                )
            }
        }

        if (isAndroidSettingsPackage(pkg) && tool in MUTATING_UI_TOOLS) {
            if (isSelfTamperingInSettings(tool, args, screenNodes)) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.BLOCK,
                    reason = "Blocked: Passion Drive cannot modify its own AccessibilityService, permissions, or app state.",
                    riskLevel = RISK_CRITICAL
                )
            }
        }

        // ------------------------------------------------------------------
        // Layer 2: Sensitive App Auto-Pause
        // ------------------------------------------------------------------
        if (settings.autoPauseSensitiveApps && isSensitivePackage(activePackage, settings.protectedPackages)) {
            if (tool == TOOL_CLEAR_ANNOTATIONS) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.ALLOW,
                    reason = "Overlay cleanup permitted during privacy pause.",
                    riskLevel = RISK_LOW
                )
            }
            return SafetyVerdict(
                decision = SafetyDecisionType.BLOCK,
                reason = "Paused for privacy inside protected app (${activePackage ?: "unknown"}).",
                riskLevel = RISK_HIGH
            )
        }

        if (settings.autoPauseSensitiveApps &&
            isAndroidSettingsPackage(pkg) &&
            isSensitiveSettingsScreen(screenNodes) &&
            tool != TOOL_CLEAR_ANNOTATIONS
        ) {
            return SafetyVerdict(
                decision = SafetyDecisionType.BLOCK,
                reason = "Paused for privacy inside Android security/biometrics settings.",
                riskLevel = RISK_HIGH
            )
        }

        // ------------------------------------------------------------------
        // Layer 3: Read-only / visual tools fast-path
        // ------------------------------------------------------------------
        if (tool in READ_ONLY_TOOLS) {
            return SafetyVerdict(
                decision = SafetyDecisionType.ALLOW,
                reason = "Read-only visual tool allowed.",
                riskLevel = RISK_LOW
            )
        }

        // ------------------------------------------------------------------
        // Layer 4: Sliding-window action rate limiter
        // ------------------------------------------------------------------
        val now = clock()
        if (settings.safetyGuardrailsEnabled) {
            val countInWindow = synchronized(lock) {
                pruneRateWindowLocked(now)
                actionTimestamps.size
            }
            if (countInWindow >= maxActionsPerMinute) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.BLOCK,
                    reason = "Action rate limit exceeded ($maxActionsPerMinute actions per ${rateWindowMs / 1000}s). Pausing autonomous actions.",
                    riskLevel = RISK_HIGH
                )
            }
        }

        // ------------------------------------------------------------------
        // Layer 5: High-risk action confirmation gate
        // ------------------------------------------------------------------
        if (settings.safetyGuardrailsEnabled && settings.confirmHighRiskActions) {
            evaluateHighRiskGate(tool, args, screenNodes, settings.protectedPackages)?.let { verdict ->
                return verdict
            }
        }

        // ------------------------------------------------------------------
        // Layer 6: Stuck-loop guard for repeated identical gestures
        // ------------------------------------------------------------------
        if (settings.safetyGuardrailsEnabled && tool in LOOP_GUARDED_TOOLS) {
            val consecutiveRepeats = recordAndCountConsecutiveLoop(tool, args, pkg, now)
            val effectiveThreshold = if (tool in SCROLL_LOOP_GUARDED_TOOLS) {
                scrollLoopRepeatThreshold
            } else {
                loopRepeatThreshold
            }
            if (consecutiveRepeats >= effectiveThreshold) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                    reason = "Repeated identical '$toolName' action detected ($consecutiveRepeats times within ${loopWindowMs / 1000}s). Possible stuck loop — confirm to continue.",
                    riskLevel = RISK_MEDIUM
                )
            }
        }

        return SafetyVerdict(
            decision = SafetyDecisionType.ALLOW,
            reason = "Action permitted by safety policy.",
            riskLevel = RISK_LOW
        )
    }

    override fun sanitizeUiText(node: UiNodeInfo): String? {
        if (node.isPassword) {
            return REDACTED_PASSWORD_LABEL
        }
        val raw = node.text?.takeIf { it.isNotBlank() }
            ?: node.contentDesc?.takeIf { it.isNotBlank() }
            ?: return null
        val cleaned = sanitizeUiText(raw, DEFAULT_MAX_UI_TEXT_LEN)
        return cleaned.ifEmpty { null }
    }

    /**
     * Sanitizes raw UI text before sending it to an LLM to mitigate invisible prompt injection.
     *
     * Strips zero-width characters, bidirectional override controls, C0/C1 control characters,
     * and Unicode Tag characters (`U+E0000..U+E007F`), collapses excessive whitespace, and
     * truncates safely to [maxLen] characters.
     */
    fun sanitizeUiText(raw: String, maxLen: Int = DEFAULT_MAX_UI_TEXT_LEN): String {
        if (raw.isEmpty() || maxLen <= 0) return ""

        val sb = StringBuilder(raw.length.coerceAtMost(maxLen + 32))
        var lastWasSpace = true
        var i = 0
        while (i < raw.length) {
            val codePoint = Character.codePointAt(raw, i)
            val charCount = Character.charCount(codePoint)
            i += charCount

            if (isDisallowedInvisibleOrControl(codePoint)) {
                continue
            }

            if (Character.isWhitespace(codePoint)) {
                if (!lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                sb.appendCodePoint(codePoint)
                lastWasSpace = false
            }
        }

        // Trim trailing space without extra allocation
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }

        val cleaned = sb.toString()
        if (cleaned.length <= maxLen) return cleaned

        if (maxLen == 1) return "…"
        var cutIndex = maxLen - 1
        // Avoid splitting a UTF-16 surrogate pair
        if (cutIndex > 0 && Character.isHighSurrogate(cleaned[cutIndex - 1])) {
            cutIndex -= 1
        }
        val prefix = cleaned.substring(0, cutIndex).trimEnd()
        return "$prefix…"
    }

    /**
     * Returns a sanitized copy of [nodes] suitable for inclusion in LLM context.
     * Password nodes have their text and content description redacted.
     */
    fun sanitizeScreenNodes(
        nodes: List<UiNodeInfo>,
        maxLen: Int = DEFAULT_MAX_UI_TEXT_LEN
    ): List<UiNodeInfo> = nodes.map { node ->
        if (node.isPassword) {
            node.copy(
                text = REDACTED_PASSWORD_LABEL,
                contentDesc = REDACTED_PASSWORD_LABEL
            )
        } else {
            node.copy(
                text = node.text?.let { sanitizeUiText(it, maxLen).ifEmpty { null } },
                contentDesc = node.contentDesc?.let { sanitizeUiText(it, maxLen).ifEmpty { null } }
            )
        }
    }

    override fun resetRateLimiter() {
        synchronized(lock) {
            actionTimestamps.clear()
            recentLoopActions.clear()
        }
    }

    /**
     * Clears only the stuck-loop history while preserving the sliding-window rate limiter.
     *
     * Intended to be invoked when a user explicitly approves a loop-guard confirmation so
     * subsequent scrolls or taps start with a fresh runway rather than re-prompting immediately.
     */
    fun clearLoopHistory() {
        synchronized(lock) {
            recentLoopActions.clear()
        }
    }

    override fun recordAction(toolName: String) {
        val tool = toolName.trim().lowercase()
        if (tool in READ_ONLY_TOOLS) return
        val now = clock()
        synchronized(lock) {
            pruneRateWindowLocked(now)
            actionTimestamps.addLast(now)
        }
    }

    /**
     * Returns the current number of mutating actions recorded within the active sliding window.
     */
    fun currentActionCountInWindow(): Int {
        val now = clock()
        return synchronized(lock) {
            pruneRateWindowLocked(now)
            actionTimestamps.size
        }
    }

    // =========================================================================
    // Internal policy evaluators
    // =========================================================================

    private fun evaluateHighRiskGate(
        tool: String,
        args: Map<String, String>,
        screenNodes: List<UiNodeInfo>,
        protectedPackages: Set<String>
    ): SafetyVerdict? {
        return when (tool) {
            TOOL_TYPE_TEXT -> evaluateTypeTextRisk(args, screenNodes)
            TOOL_TAP, TOOL_DOUBLE_TAP, TOOL_LONG_PRESS -> evaluateTapRisk(args, screenNodes)
            TOOL_OPEN_APP -> evaluateOpenAppRisk(args, protectedPackages)
            else -> null
        }
    }

    private fun evaluateTypeTextRisk(
        args: Map<String, String>,
        screenNodes: List<UiNodeInfo>
    ): SafetyVerdict? {
        // 1. Visible password node on screen
        if (screenNodes.any { it.isPassword }) {
            return SafetyVerdict(
                decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                reason = "Typing into a password or protected credential field requires your explicit confirmation.",
                riskLevel = RISK_HIGH
            )
        }

        // 2. Editable node with sensitive label / hint (OTP, PIN, CVV, card number, password)
        val sensitiveEditableNode = screenNodes.firstOrNull { node ->
            node.isEditable && matchesSensitiveInputHint(node)
        }
        if (sensitiveEditableNode != null) {
            val label = sanitizeUiText(
                sensitiveEditableNode.text
                    ?: sensitiveEditableNode.contentDesc
                    ?: extractViewIdLabel(sensitiveEditableNode.viewId)
                    ?: "sensitive field",
                60
            )
            return SafetyVerdict(
                decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                reason = "Typing into sensitive input field '$label' requires your confirmation.",
                riskLevel = RISK_HIGH
            )
        }

        // 3. Input payload looks like an OTP, PIN, or credit/debit card number
        val textToType = (args["text"] ?: args["value"] ?: args["input"]).orEmpty().trim()
        if (textToType.isNotEmpty()) {
            if (looksLikeCreditCard(textToType)) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                    reason = "Text appears to contain a payment card number — confirm before typing.",
                    riskLevel = RISK_HIGH
                )
            }
            if (looksLikeOtpOrPin(textToType)) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                    reason = "Text appears to be a PIN or one-time verification code (OTP) — confirm before typing.",
                    riskLevel = RISK_HIGH
                )
            }
        }

        return null
    }

    private fun evaluateTapRisk(
        args: Map<String, String>,
        screenNodes: List<UiNodeInfo>
    ): SafetyVerdict? {
        val x = parseNormalizedCoord(args, "x", "x_norm", "xNorm")
        val y = parseNormalizedCoord(args, "y", "y_norm", "yNorm")

        val candidateLabels = mutableListOf<String>()

        if (x != null && y != null && screenNodes.isNotEmpty()) {
            val nearbyNodes = findNodesNearPoint(screenNodes, x, y)
            for (node in nearbyNodes) {
                node.text?.takeIf { it.isNotBlank() }?.let { candidateLabels.add(sanitizeUiText(it, 100)) }
                node.contentDesc?.takeIf { it.isNotBlank() }?.let { candidateLabels.add(sanitizeUiText(it, 100)) }
                extractViewIdLabel(node.viewId)?.let { candidateLabels.add(it) }
            }
        }

        // Also inspect any descriptive label supplied directly in tool arguments
        for (argKey in TAP_LABEL_ARG_KEYS) {
            args[argKey]?.takeIf { it.isNotBlank() }?.let {
                candidateLabels.add(sanitizeUiText(it, 100))
            }
        }

        for (label in candidateLabels) {
            val matchedKeyword = findHighRiskKeyword(label)
            if (matchedKeyword != null) {
                return SafetyVerdict(
                    decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                    reason = "High-risk action on '$label' matched protected keyword '$matchedKeyword' — please confirm.",
                    riskLevel = RISK_HIGH
                )
            }
        }

        return null
    }

    private fun evaluateOpenAppRisk(
        args: Map<String, String>,
        protectedPackages: Set<String>
    ): SafetyVerdict? {
        val target = extractAppTarget(args)
        if (target.isEmpty()) return null

        if (isSensitivePackage(target, protectedPackages) || isSensitiveFriendlyAppName(target)) {
            val safeTarget = sanitizeUiText(target, 80)
            return SafetyVerdict(
                decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                reason = "Launching sensitive application '$safeTarget' requires your explicit confirmation.",
                riskLevel = RISK_HIGH
            )
        }
        return null
    }

    private fun isSelfTamperingInSettings(
        tool: String,
        args: Map<String, String>,
        screenNodes: List<UiNodeInfo>
    ): Boolean {
        val screenTextCorpus = screenNodes
            .flatMap { listOfNotNull(it.text, it.contentDesc) }
            .joinToString(" ") { sanitizeUiText(it, 80).lowercase() }

        val referencesPassionDrive = screenTextCorpus.contains("passion drive") ||
            screenTextCorpus.contains("passiondrive") ||
            args.values.any {
                val lower = it.lowercase()
                lower.contains("passion drive") || lower.contains("passiondrive")
            }

        if (!referencesPassionDrive) return false

        val referencesSecurityControl = SELF_TAMPER_SETTINGS_KEYWORDS.any { kw ->
            screenTextCorpus.contains(kw) ||
                args.values.any { it.lowercase().contains(kw) }
        }
        if (referencesSecurityControl) return true

        // If on a Settings screen mentioning Passion Drive and tapping a toggle/button
        if (tool in TAP_TOOLS) {
            val x = parseNormalizedCoord(args, "x", "x_norm", "xNorm")
            val y = parseNormalizedCoord(args, "y", "y_norm", "yNorm")
            if (x != null && y != null) {
                val tappedNodes = findNodesNearPoint(screenNodes, x, y)
                if (tappedNodes.any { node ->
                        val cls = node.className.orEmpty().lowercase()
                        val txt = "${node.text.orEmpty()} ${node.contentDesc.orEmpty()}".lowercase()
                        cls.contains("switch") || cls.contains("checkbox") ||
                            txt.contains("passion drive") || txt.contains("accessibility")
                    }
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun isSensitiveSettingsScreen(screenNodes: List<UiNodeInfo>): Boolean {
        if (screenNodes.isEmpty()) return false
        val combined = screenNodes
            .take(30)
            .flatMap { listOfNotNull(it.text, it.contentDesc) }
            .joinToString(" ") { sanitizeUiText(it, 80).lowercase() }

        return SENSITIVE_SETTINGS_SCREEN_PHRASES.any { combined.contains(it) }
    }

    private fun findNodesNearPoint(
        nodes: List<UiNodeInfo>,
        x: Int,
        y: Int
    ): List<UiNodeInfo> {
        val directHits = mutableListOf<UiNodeInfo>()
        val nearbyHits = mutableListOf<UiNodeInfo>()

        for (node in nodes) {
            val rect = node.boundsNorm
            // Skip full-screen root containers that would falsely match every tap
            if (rect.width > MAX_CONTAINER_SPAN && rect.height > MAX_CONTAINER_SPAN) {
                continue
            }
            if (rect.containsPoint(x, y, margin = 0)) {
                directHits.add(node)
            } else if (rect.containsPoint(x, y, margin = NEARBY_TAP_MARGIN)) {
                nearbyHits.add(node)
            }
        }

        // Order direct hits smallest-area first (most specific child), then nearby hits
        return directHits.sortedBy { it.boundsNorm.width * it.boundsNorm.height } +
            nearbyHits.sortedBy { it.boundsNorm.width * it.boundsNorm.height }
    }

    private fun NormalizedRect.containsPoint(x: Int, y: Int, margin: Int): Boolean {
        return x >= (left - margin) &&
            x <= (right + margin) &&
            y >= (top - margin) &&
            y <= (bottom + margin)
    }

    private fun findHighRiskKeyword(label: String): String? {
        if (label.isBlank()) return null
        val normalized = label.lowercase().replace('_', ' ').replace('-', ' ')
        for ((keyword, regex) in HIGH_RISK_KEYWORD_PATTERNS) {
            if (regex.containsMatchIn(normalized)) {
                return keyword
            }
        }
        return null
    }

    private fun matchesSensitiveInputHint(node: UiNodeInfo): Boolean {
        val combined = listOfNotNull(
            node.text?.let { sanitizeUiText(it, 100) },
            node.contentDesc?.let { sanitizeUiText(it, 100) },
            extractViewIdLabel(node.viewId)
        ).joinToString(" ").lowercase()

        if (combined.isBlank()) return false
        return SENSITIVE_INPUT_HINT_REGEX.containsMatchIn(combined)
    }

    private fun looksLikeOtpOrPin(text: String): Boolean {
        val compact = text.trim()
        // Pure 4-8 digit PIN or OTP (allowing a single space or hyphen separator, e.g. "482-910")
        if (OTP_PIN_PURE_REGEX.matches(compact)) {
            val digitCount = compact.count { it.isDigit() }
            if (digitCount in 4..8) return true
        }
        // Explicit OTP/PIN phrase accompanied by digits
        if (OTP_PHRASE_WITH_DIGITS_REGEX.containsMatchIn(compact)) return true
        return false
    }

    private fun looksLikeCreditCard(text: String): Boolean {
        val compact = text.trim()
        if (!CARD_CANDIDATE_CHARS_REGEX.matches(compact)) return false
        val digitsOnly = compact.filter { it.isDigit() }
        return digitsOnly.length in 13..19
    }

    private fun isSensitiveFriendlyAppName(target: String): Boolean {
        val normalized = sanitizeUiText(target, 120)
            .lowercase()
            .replace('_', ' ')
            .replace('-', ' ')
        if (normalized.isEmpty()) return false

        if (SENSITIVE_FRIENDLY_APP_SUBSTRINGS.any { normalized.contains(it) }) return true
        return SENSITIVE_FRIENDLY_APP_WORD_REGEX.containsMatchIn(normalized)
    }

    private fun isSelfPackage(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        return pkg == SELF_PACKAGE || pkg.startsWith("$SELF_PACKAGE.")
    }

    private fun isSelfAppTarget(target: String): Boolean {
        if (target.isEmpty()) return false
        val normalized = target.lowercase().trim()
        return normalized == SELF_PACKAGE ||
            normalized.startsWith("$SELF_PACKAGE.") ||
            normalized.contains("passion drive") ||
            normalized.contains("passiondrive")
    }

    private fun isAndroidSettingsPackage(pkg: String?): Boolean {
        return pkg == "com.android.settings"
    }

    private fun isEscapeSystemKey(args: Map<String, String>): Boolean {
        val key = (args["key"] ?: args["action"] ?: args["name"]).orEmpty().trim().lowercase()
        return key == "home" || key == "recents" || key == "overview"
    }

    private fun extractAppTarget(args: Map<String, String>): String {
        for (key in APP_TARGET_ARG_KEYS) {
            val value = args[key]?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return ""
    }

    private fun extractViewIdLabel(viewId: String?): String? {
        if (viewId.isNullOrBlank()) return null
        val suffix = viewId.substringAfterLast('/', viewId)
        val cleaned = sanitizeUiText(suffix.replace('_', ' ').replace('-', ' '), 80)
        return cleaned.ifEmpty { null }
    }

    private fun parseNormalizedCoord(args: Map<String, String>, vararg keys: String): Int? {
        for (key in keys) {
            val raw = args[key]?.trim() ?: continue
            raw.toIntOrNull()?.let { return it }
            raw.toFloatOrNull()?.toInt()?.let { return it }
        }
        return null
    }

    private fun pruneRateWindowLocked(nowMs: Long) {
        val cutoff = nowMs - rateWindowMs
        while (actionTimestamps.isNotEmpty() && actionTimestamps.first() <= cutoff) {
            actionTimestamps.removeFirst()
        }
    }

    private fun recordAndCountConsecutiveLoop(
        tool: String,
        args: Map<String, String>,
        pkg: String?,
        nowMs: Long
    ): Int {
        val fingerprint = buildLoopFingerprint(tool, args, pkg)
        synchronized(lock) {
            val cutoff = nowMs - loopWindowMs
            while (recentLoopActions.isNotEmpty() && recentLoopActions.first().timestampMs <= cutoff) {
                recentLoopActions.removeFirst()
            }
            recentLoopActions.addLast(LoopActionRecord(fingerprint, nowMs))
            val historyCap = maxOf(MAX_LOOP_HISTORY, scrollLoopRepeatThreshold + 4, loopRepeatThreshold + 4)
            while (recentLoopActions.size > historyCap) {
                recentLoopActions.removeFirst()
            }

            var consecutive = 0
            for (idx in recentLoopActions.size - 1 downTo 0) {
                if (recentLoopActions[idx].fingerprint == fingerprint) {
                    consecutive++
                } else {
                    break
                }
            }
            return consecutive
        }
    }

    private fun buildLoopFingerprint(
        tool: String,
        args: Map<String, String>,
        pkg: String?
    ): String {
        val pkgPart = pkg.orEmpty()
        return when (tool) {
            TOOL_TAP, TOOL_DOUBLE_TAP, TOOL_LONG_PRESS -> {
                val xBucket = parseNormalizedCoord(args, "x", "x_norm", "xNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                val yBucket = parseNormalizedCoord(args, "y", "y_norm", "yNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                "$tool|$pkgPart|$xBucket|$yBucket"
            }

            TOOL_SWIPE -> {
                val sx = parseNormalizedCoord(args, "start_x", "startX", "startXNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                val sy = parseNormalizedCoord(args, "start_y", "startY", "startYNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                val ex = parseNormalizedCoord(args, "end_x", "endX", "endXNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                val ey = parseNormalizedCoord(args, "end_y", "endY", "endYNorm")?.div(LOOP_COORD_BUCKET_SIZE)
                "$tool|$pkgPart|$sx|$sy|$ex|$ey"
            }

            else -> {
                val canonicalArgs = args.entries
                    .sortedBy { it.key }
                    .joinToString("&") { "${it.key.lowercase()}=${it.value.trim().lowercase()}" }
                "$tool|$pkgPart|$canonicalArgs"
            }
        }
    }

    private fun isDisallowedInvisibleOrControl(codePoint: Int): Boolean {
        return when {
            // Zero-width & directional marks
            codePoint in 0x200B..0x200F -> true
            // Bidirectional embedding / override controls (Trojan Source)
            codePoint in 0x202A..0x202E -> true
            // Word joiner, invisible operators, bidi isolates
            codePoint in 0x2060..0x206F -> true
            // BOM / zero-width no-break space
            codePoint == 0xFEFF -> true
            // Soft hyphen, Arabic letter mark, Mongolian vowel separator
            codePoint == 0x00AD || codePoint == 0x061C || codePoint == 0x180E -> true
            // Unicode Tag block (used in invisible LLM prompt smuggling)
            codePoint in 0xE0000..0xE007F -> true
            // C0 control characters (keep tab/LF/CR for whitespace collapsing)
            codePoint in 0x0000..0x0008 -> true
            codePoint == 0x000B || codePoint == 0x000C -> true
            codePoint in 0x000E..0x001F -> true
            // DEL and C1 control characters
            codePoint in 0x007F..0x009F -> true
            else -> false
        }
    }

    companion object {
        const val DEFAULT_MAX_ACTIONS_PER_MINUTE = 45
        const val DEFAULT_RATE_WINDOW_MS = 60_000L
        const val DEFAULT_LOOP_REPEAT_THRESHOLD = 4
        const val DEFAULT_SCROLL_LOOP_REPEAT_THRESHOLD = 10
        const val DEFAULT_LOOP_WINDOW_MS = 10_000L
        const val DEFAULT_MAX_UI_TEXT_LEN = 200
        const val REDACTED_PASSWORD_LABEL = "[REDACTED]"

        private const val SELF_PACKAGE = "com.passiondrive.app"
        private const val NEARBY_TAP_MARGIN = 35
        private const val MAX_CONTAINER_SPAN = 850
        private const val LOOP_COORD_BUCKET_SIZE = 15
        private const val MAX_LOOP_HISTORY = 32

        private const val RISK_LOW = "LOW"
        private const val RISK_MEDIUM = "MEDIUM"
        private const val RISK_HIGH = "HIGH"
        private const val RISK_CRITICAL = "CRITICAL"

        private const val TOOL_TAP = "tap"
        private const val TOOL_DOUBLE_TAP = "double_tap"
        private const val TOOL_LONG_PRESS = "long_press"
        private const val TOOL_SWIPE = "swipe"
        private const val TOOL_SCROLL = "scroll"
        private const val TOOL_TYPE_TEXT = "type_text"
        private const val TOOL_PRESS_SYSTEM_KEY = "press_system_key"
        private const val TOOL_OPEN_APP = "open_app"
        private const val TOOL_GET_SCREEN_ELEMENTS = "get_screen_elements"
        private const val TOOL_ANNOTATE_SCREEN = "annotate_screen"
        private const val TOOL_CLEAR_ANNOTATIONS = "clear_annotations"
        private const val TOOL_WAIT = "wait"

        private val READ_ONLY_TOOLS = setOf(
            TOOL_GET_SCREEN_ELEMENTS,
            TOOL_ANNOTATE_SCREEN,
            TOOL_CLEAR_ANNOTATIONS,
            TOOL_WAIT
        )

        private val PASSIVE_ESCAPE_TOOLS = setOf(
            TOOL_ANNOTATE_SCREEN,
            TOOL_CLEAR_ANNOTATIONS,
            TOOL_WAIT
        )

        private val TAP_TOOLS = setOf(
            TOOL_TAP,
            TOOL_DOUBLE_TAP,
            TOOL_LONG_PRESS
        )

        private val MUTATING_UI_TOOLS = setOf(
            TOOL_TAP,
            TOOL_DOUBLE_TAP,
            TOOL_LONG_PRESS,
            TOOL_SWIPE,
            TOOL_SCROLL,
            TOOL_TYPE_TEXT,
            TOOL_PRESS_SYSTEM_KEY
        )

        private val STRICT_LOOP_GUARDED_TOOLS = setOf(
            TOOL_TAP,
            TOOL_DOUBLE_TAP,
            TOOL_LONG_PRESS,
            TOOL_PRESS_SYSTEM_KEY
        )

        private val SCROLL_LOOP_GUARDED_TOOLS = setOf(
            TOOL_SCROLL,
            TOOL_SWIPE
        )

        private val LOOP_GUARDED_TOOLS = STRICT_LOOP_GUARDED_TOOLS + SCROLL_LOOP_GUARDED_TOOLS

        private val TAP_LABEL_ARG_KEYS = listOf(
            "target_label", "label", "target", "target_text", "text", "element", "description"
        )

        private val APP_TARGET_ARG_KEYS = listOf(
            "app_name", "appName", "app", "package", "package_name", "packageName", "name", "target"
        )

        private val EXACT_SENSITIVE_PACKAGES = setOf(
            // System credential, installer, permission & VPN dialogs
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.vpndialogs",
            "com.android.keychain",
            "com.android.certinstaller",
            "com.google.android.gms.auth.api.credentials",
            // Wallets & payments (Global + India UPI)
            "com.google.android.apps.walletnfcrel",
            "com.google.android.apps.nbu.paisa.user",
            "com.paypal.android.p2pmobile",
            "com.venmo",
            "com.squareup.cash",
            "com.zellepay.zelle",
            "com.phonepe.app",
            "com.phonepe.app.business",
            "net.one97.paytm",
            "com.paytm.business",
            "in.org.npci.upiapp",
            "com.dreamplug.androidapp",
            "com.freecharge.android",
            "com.mobikwik_new",
            "com.bharatpe.app",
            "com.razorpay.payments.app",
            "indwin.c3.shareapp",
            "money.jupiter",
            "com.epifi.paisa",
            "com.naviapp",
            "com.fampay.in",
            "money.super.payments",
            "com.hdfcbank.payzapp",
            // Banking & investing (Global + India)
            "com.sbi.lotusintouch",
            "com.sbi.sbifreedomplus",
            "com.snapwork.hdfc",
            "com.csam.icici.bank.imobile",
            "com.axis.mobile",
            "com.msf.kbank.mobile",
            "com.kotak811mobilebankingapp.instantsavingsupiscanandpayrecharge",
            "com.idfcfirstbank.optimus",
            "com.fss.indus",
            "com.iris.yesbank",
            "com.bankofbaroda.mconnect",
            "com.canarabank.mobility",
            "com.infrasoft.uboi",
            "com.fedmobile",
            "com.rblbank.mobank",
            "com.aubank.aumobile.lite",
            "com.zerodha.kite3",
            "com.nextbillion.groww",
            "in.upstox.app",
            "com.msf.angelmobile",
            "in.indwealth",
            "com.dhan.live",
            "com.chase.sig.android",
            "com.infonow.bofa",
            "com.wf.wellsfargomobile",
            "com.citi.citimobile",
            "com.konylabs.capitalone",
            "com.coinbase.android",
            "com.robinhood.android",
            "io.metamask",
            "app.phantom",
            // Password managers & 2FA authenticators
            "com.agilebits.onepassword",
            "com.onepassword.android",
            "com.x8bit.bitwarden",
            "com.lastpass.lpandroid",
            "com.dashlane",
            "keepass2android.keepass2android",
            "proton.android.pass",
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.duosecurity.duo",
            "com.okta.android.auth",
            "com.microsoft.azureauthenticator"
        )

        private val SENSITIVE_PACKAGE_SUBSTRINGS = listOf(
            // Banking, UPI & payments
            "wallet",
            "bank",
            "chase",
            "wellsfargo",
            "citibank",
            "capitalone",
            "venmo",
            "paypal",
            "cashapp",
            "squareup",
            "zelle",
            "stripe",
            "coinbase",
            "robinhood",
            "metamask",
            "phantom",
            "paisa",
            "phonepe",
            "paytm",
            "payzapp",
            "bharatpe",
            "mobikwik",
            "freecharge",
            "razorpay",
            "dreamplug",
            "imobile",
            "hdfc",
            "icici",
            "kotak",
            "zerodha",
            "upstox",
            "groww",
            "fintech",
            "creditcard",
            "revolut",
            "monzo",
            "schwab",
            "fidelity",
            "vanguard",
            // Password managers & 2FA authenticators
            "1password",
            "onepassword",
            "bitwarden",
            "lastpass",
            "dashlane",
            "keepass",
            "protonpass",
            "authenticator",
            "authy",
            "microsoft.azureauthenticator",
            "yubico",
            "passkey",
            "keychain",
            // System credential / security UIs
            "packageinstaller",
            "permissioncontroller",
            "vpndialogs",
            "biometric",
            "locksettings",
            "deviceadmin"
        )

        private val SENSITIVE_PACKAGE_EXACT_SEGMENTS = setOf(
            "bofa",
            "citi",
            "gpay",
            "bhim",
            "upi",
            "duo",
            "okta",
            "amex"
        )

        private val SENSITIVE_PACKAGE_SEGMENT_PREFIXES = listOf(
            "upiapp",
            "duosecurity",
            "gpay"
        )

        private val SENSITIVE_FRIENDLY_APP_SUBSTRINGS = listOf(
            "wallet",
            "bank",
            "chase",
            "wells fargo",
            "citibank",
            "capital one",
            "venmo",
            "paypal",
            "cash app",
            "cashapp",
            "zelle",
            "stripe",
            "coinbase",
            "robinhood",
            "metamask",
            "phantom",
            "google pay",
            "gpay",
            "phonepe",
            "paytm",
            "1password",
            "bitwarden",
            "lastpass",
            "dashlane",
            "keepass",
            "proton pass",
            "protonpass",
            "authenticator",
            "authy",
            "duo mobile",
            "okta",
            "password manager"
        )

        private val SENSITIVE_FRIENDLY_APP_WORD_REGEX = Regex(
            pattern = """\b(?:bofa|bhim|upi|duo)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val HIGH_RISK_KEYWORDS = listOf(
            "confirm order",
            "factory reset",
            "allow permission",
            "sign in",
            "log out",
            "send",
            "pay",
            "buy",
            "purchase",
            "checkout",
            "transfer",
            "confirm",
            "delete",
            "erase",
            "remove",
            "uninstall",
            "format",
            "reset",
            "allow",
            "grant",
            "authorize",
            "approve",
            "post",
            "publish",
            "call",
            "dial"
        )

        private val HIGH_RISK_KEYWORD_PATTERNS: List<Pair<String, Regex>> =
            HIGH_RISK_KEYWORDS.map { keyword ->
                keyword to Regex("""\b${Regex.escape(keyword)}\b""", RegexOption.IGNORE_CASE)
            }

        private val SELF_TAMPER_SETTINGS_KEYWORDS = listOf(
            "accessibility",
            "force stop",
            "uninstall",
            "disable",
            "permission",
            "device admin",
            "use passion drive",
            "turn off",
            "revoke"
        )

        private val SENSITIVE_SETTINGS_SCREEN_PHRASES = listOf(
            "device admin",
            "biometrics",
            "fingerprint",
            "face unlock",
            "screen lock",
            "change pin",
            "confirm your pin",
            "confirm your password",
            "enter your pin",
            "enter your password",
            "credential storage",
            "encryption & credentials",
            "factory data reset",
            "erase all data"
        )

        private val SENSITIVE_INPUT_HINT_REGEX = Regex(
            pattern = """\b(?:password|passcode|pin|otp|verification\s+code|security\s+code|cvv|cvc|card\s+number|ssn|social\s+security)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val OTP_PIN_PURE_REGEX = Regex(
            pattern = """^\d{2,4}(?:[\s-]\d{2,4})?$|^\d{4,8}$"""
        )

        private val OTP_PHRASE_WITH_DIGITS_REGEX = Regex(
            pattern = """\b(?:otp|pin|passcode|code|cvv|cvc)\b.{0,12}\b\d{3,8}\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val CARD_CANDIDATE_CHARS_REGEX = Regex(
            pattern = """^[\d\s-]{13,25}$"""
        )
    }
}
