package com.passiondrive.app.security

import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.NormalizedRect
import com.passiondrive.app.core.model.SafetyDecisionType
import com.passiondrive.app.core.model.UiNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyPolicyEngineTest {

    private var fakeTimeMs: Long = 100_000L

    private fun newEngine(
        maxActionsPerMinute: Int = SafetyPolicyEngine.DEFAULT_MAX_ACTIONS_PER_MINUTE,
        rateWindowMs: Long = SafetyPolicyEngine.DEFAULT_RATE_WINDOW_MS,
        loopRepeatThreshold: Int = SafetyPolicyEngine.DEFAULT_LOOP_REPEAT_THRESHOLD,
        loopWindowMs: Long = SafetyPolicyEngine.DEFAULT_LOOP_WINDOW_MS
    ): SafetyPolicyEngine = SafetyPolicyEngine(
        clock = { fakeTimeMs },
        maxActionsPerMinute = maxActionsPerMinute,
        rateWindowMs = rateWindowMs,
        loopRepeatThreshold = loopRepeatThreshold,
        loopWindowMs = loopWindowMs
    )

    private fun node(
        text: String? = null,
        contentDesc: String? = null,
        viewId: String? = null,
        className: String? = "android.widget.Button",
        packageName: String? = "com.example.app",
        clickable: Boolean = true,
        editable: Boolean = false,
        scrollable: Boolean = false,
        isPassword: Boolean = false,
        bounds: NormalizedRect = NormalizedRect(400, 400, 600, 500)
    ): UiNodeInfo = UiNodeInfo(
        text = text,
        contentDesc = contentDesc,
        viewId = viewId,
        className = className,
        packageName = packageName,
        isClickable = clickable,
        isEditable = editable,
        isScrollable = scrollable,
        isPassword = isPassword,
        boundsNorm = bounds
    )

    // -------------------------------------------------------------------------
    // Layer 1: Self-protection
    // -------------------------------------------------------------------------

    @Test
    fun selfProtection_blocksAutomatingPassionDriveEvenWhenGuardrailsDisabled() {
        val engine = newEngine()
        val relaxedSettings = AppSettings(
            safetyGuardrailsEnabled = false,
            confirmHighRiskActions = false,
            autoPauseSensitiveApps = false
        )

        val tapSelf = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "500"),
            activePackage = "com.passiondrive.app",
            settings = relaxedSettings
        )
        assertEquals(SafetyDecisionType.BLOCK, tapSelf.decision)

        val tapSelfDebug = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "secret"),
            activePackage = "com.passiondrive.app.debug",
            settings = relaxedSettings
        )
        assertEquals(SafetyDecisionType.BLOCK, tapSelfDebug.decision)

        val openSelfByPkg = engine.evaluateToolCall(
            toolName = "open_app",
            args = mapOf("app_name" to "com.passiondrive.app"),
            activePackage = "com.android.launcher",
            settings = relaxedSettings
        )
        assertEquals(SafetyDecisionType.BLOCK, openSelfByPkg.decision)

        val openSelfByName = engine.evaluateToolCall(
            toolName = "open_app",
            args = mapOf("app_name" to "Passion Drive"),
            activePackage = "com.android.launcher",
            settings = relaxedSettings
        )
        assertEquals(SafetyDecisionType.BLOCK, openSelfByName.decision)

        // Safe escape actions out of Passion Drive are allowed
        val escapeHome = engine.evaluateToolCall(
            toolName = "press_system_key",
            args = mapOf("key" to "home"),
            activePackage = "com.passiondrive.app",
            settings = AppSettings()
        )
        assertEquals(SafetyDecisionType.ALLOW, escapeHome.decision)

        val escapeOpenChrome = engine.evaluateToolCall(
            toolName = "open_app",
            args = mapOf("app_name" to "Chrome"),
            activePackage = "com.passiondrive.app",
            settings = AppSettings()
        )
        assertEquals(SafetyDecisionType.ALLOW, escapeOpenChrome.decision)
    }

    @Test
    fun selfProtection_blocksSettingsAccessibilityTamperingButAllowsNormalSettings() {
        val engine = newEngine()
        val settings = AppSettings()

        val accessibilityNodes = listOf(
            node(text = "Accessibility", packageName = "com.android.settings", bounds = NormalizedRect(50, 50, 500, 120)),
            node(text = "Use Passion Drive", className = "android.widget.Switch", packageName = "com.android.settings", bounds = NormalizedRect(100, 300, 900, 420))
        )

        val tamperVerdict = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "360"),
            activePackage = "com.android.settings",
            screenNodes = accessibilityNodes,
            settings = settings
        )
        assertEquals(SafetyDecisionType.BLOCK, tamperVerdict.decision)

        // Normal Android Settings screen unrelated to Passion Drive is allowed
        val wifiNodes = listOf(
            node(text = "Network & internet", packageName = "com.android.settings", bounds = NormalizedRect(50, 200, 950, 320)),
            node(text = "Wi-Fi", packageName = "com.android.settings", bounds = NormalizedRect(50, 340, 950, 460))
        )
        val wifiVerdict = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "400"),
            activePackage = "com.android.settings",
            screenNodes = wifiNodes,
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, wifiVerdict.decision)
    }

    // -------------------------------------------------------------------------
    // Layer 2: Sensitive app auto-pause & user custom protectedPackages
    // -------------------------------------------------------------------------

    @Test
    fun sensitiveApps_blocksBankingWalletsPasswordManagersAnd2faWithoutFalseBlockingDuolingo() {
        val engine = newEngine()

        val sensitivePackages = listOf(
            "com.chase.sig.android",
            "com.wf.wellsfargomobile",
            "com.infonow.bofa",
            "com.paypal.android.p2pmobile",
            "com.venmo",
            "com.google.android.apps.walletnfcrel",
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "com.google.android.apps.authenticator2",
            "com.duosecurity.duo",
            "com.authy.authy",
            "com.android.permissioncontroller",
            "com.android.packageinstaller"
        )
        for (pkg in sensitivePackages) {
            assertTrue("Expected $pkg to be sensitive", engine.isSensitivePackage(pkg))
            val verdict = engine.evaluateToolCall(
                toolName = "tap",
                args = mapOf("x" to "500", "y" to "500"),
                activePackage = pkg,
                settings = AppSettings(autoPauseSensitiveApps = true)
            )
            assertEquals("Expected BLOCK for $pkg", SafetyDecisionType.BLOCK, verdict.decision)
        }

        // Overlay cleanup remains permitted during privacy pause
        val clearVerdict = engine.evaluateToolCall(
            toolName = "clear_annotations",
            args = emptyMap(),
            activePackage = "com.chase.sig.android",
            settings = AppSettings(autoPauseSensitiveApps = true)
        )
        assertEquals(SafetyDecisionType.ALLOW, clearVerdict.decision)

        // Must NOT falsely block Duolingo or standard consumer apps
        val nonSensitivePackages = listOf(
            "com.duolingo",
            "com.android.chrome",
            "com.google.android.youtube",
            "com.spotify.music",
            "com.whatsapp",
            "com.google.android.apps.maps"
        )
        for (pkg in nonSensitivePackages) {
            assertFalse("Expected $pkg NOT to be sensitive", engine.isSensitivePackage(pkg))
        }
    }

    @Test
    fun userProtectedPackages_areRespectedForExactAndKeywordMatches() {
        val engine = newEngine()
        val customProtected = setOf("com.acme.healthrecords", "workvault")

        assertTrue(engine.isSensitivePackage("com.acme.healthrecords", customProtected))
        assertTrue(engine.isSensitivePackage("org.corp.workvault.app", customProtected))
        assertFalse(engine.isSensitivePackage("com.acme.notes", customProtected))

        val settings = AppSettings(
            autoPauseSensitiveApps = true,
            protectedPackages = customProtected
        )
        val verdict = engine.evaluateToolCall(
            toolName = "get_screen_elements",
            args = emptyMap(),
            activePackage = "com.acme.healthrecords",
            settings = settings
        )
        assertEquals(SafetyDecisionType.BLOCK, verdict.decision)
    }

    // -------------------------------------------------------------------------
    // Layer 5: High-risk confirmation gate
    // -------------------------------------------------------------------------

    @Test
    fun highRiskGate_triggersOnPasswordFieldOtpAndCreditCardDigits() {
        val engine = newEngine()
        val settings = AppSettings()

        // Visible isPassword node on screen
        val passwordNodes = listOf(
            node(text = "••••••", editable = true, isPassword = true)
        )
        val passwordVerdict = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "mySecretPass"),
            activePackage = "com.android.chrome",
            screenNodes = passwordNodes,
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, passwordVerdict.decision)

        // 6-digit OTP code
        val otpVerdict = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "482910"),
            activePackage = "com.android.chrome",
            screenNodes = emptyList(),
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, otpVerdict.decision)

        // Hyphenated OTP code
        val hyphenOtpVerdict = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "482-910"),
            activePackage = "com.android.chrome",
            screenNodes = emptyList(),
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, hyphenOtpVerdict.decision)

        // Credit card number
        val cardVerdict = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "4532 1234 5678 9010"),
            activePackage = "com.android.chrome",
            screenNodes = emptyList(),
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, cardVerdict.decision)

        // Benign text into normal field is allowed
        val normalVerdict = engine.evaluateToolCall(
            toolName = "type_text",
            args = mapOf("text" to "best coffee shops near me"),
            activePackage = "com.android.chrome",
            screenNodes = listOf(node(text = "Search", editable = true, isPassword = false)),
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, normalVerdict.decision)
    }

    @Test
    fun highRiskGate_triggersOnHighRiskButtonLabelsIncludingZeroWidthObfuscation() {
        val engine = newEngine()
        val settings = AppSettings()

        val highRiskLabels = listOf(
            "Send",
            "Pay now",
            "Delete account",
            "Uninstall",
            "Confirm order",
            "S\u200Bend",       // Zero-width space obfuscation
            "P\u200Day",        // Zero-width joiner obfuscation
            "De\u202Elete"      // Bidi override obfuscation
        )

        for ((index, label) in highRiskLabels.withIndex()) {
            val btnNode = node(
                text = label,
                bounds = NormalizedRect(400, 600, 600, 700)
            )
            // Use distinct packages per iteration so loop guard does not interfere
            val verdict = engine.evaluateToolCall(
                toolName = "tap",
                args = mapOf("x" to "500", "y" to "650"),
                activePackage = "com.example.app$index",
                screenNodes = listOf(btnNode),
                settings = settings
            )
            assertEquals(
                "Expected REQUIRE_CONFIRMATION for label '$label'",
                SafetyDecisionType.REQUIRE_CONFIRMATION,
                verdict.decision
            )
        }

        // Direct target_label argument on tap (matching PassionToolRegistry schema) also triggers confirmation
        val directTargetLabelVerdict = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "650", "target_label" to "Pay $49.99"),
            activePackage = "com.example.shop",
            screenNodes = emptyList(),
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, directTargetLabelVerdict.decision)

        // Benign button label is allowed
        val safeVerdict = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "650"),
            activePackage = "com.example.reader",
            screenNodes = listOf(node(text = "Next page", bounds = NormalizedRect(400, 600, 600, 700))),
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, safeVerdict.decision)
    }

    // -------------------------------------------------------------------------
    // Layer 4: Sliding-window rate limiter (45 actions / 60s)
    // -------------------------------------------------------------------------

    @Test
    fun rateLimiter_blocksAfter45MutatingActionsAndRecoversAfterWindowExpires() {
        fakeTimeMs = 1_000_000L
        val engine = newEngine()
        val settings = AppSettings()

        // Read-only actions do not consume rate limit budget
        repeat(10) { engine.recordAction("annotate_screen") }
        assertEquals(0, engine.currentActionCountInWindow())

        // Record 44 mutating actions -> 45th check is still allowed
        repeat(44) { engine.recordAction("scroll") }
        assertEquals(44, engine.currentActionCountInWindow())
        val allowed45th = engine.evaluateToolCall(
            toolName = "scroll",
            args = mapOf("direction" to "down"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, allowed45th.decision)

        // Record 45th mutating action -> next check is blocked
        engine.recordAction("scroll")
        assertEquals(45, engine.currentActionCountInWindow())
        val blocked46th = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "100", "y" to "100"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.BLOCK, blocked46th.decision)

        // Still blocked 59,999ms later
        fakeTimeMs += 59_999L
        val stillBlocked = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "200", "y" to "200"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.BLOCK, stillBlocked.decision)

        // Recovers at exactly 60,000ms after the window expires
        fakeTimeMs += 1L
        assertEquals(0, engine.currentActionCountInWindow())
        val recovered = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "300", "y" to "300"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, recovered.decision)
    }

    // -------------------------------------------------------------------------
    // Layer 6: Stuck-loop guard (>= 4 consecutive identical taps within 10s)
    // -------------------------------------------------------------------------

    @Test
    fun stuckLoopGuard_flagsFourthConsecutiveIdenticalTapWithin10Seconds() {
        fakeTimeMs = 500_000L
        val engine = newEngine()
        val settings = AppSettings()

        repeat(3) { step ->
            fakeTimeMs += 1_000L
            val verdict = engine.evaluateToolCall(
                toolName = "tap",
                args = mapOf("x" to "500", "y" to "500"),
                activePackage = "com.android.chrome",
                settings = settings
            )
            assertEquals("Tap #${step + 1} should be allowed", SafetyDecisionType.ALLOW, verdict.decision)
        }

        // 4th consecutive identical tap within 10s triggers confirmation
        fakeTimeMs += 1_000L
        val fourthVerdict = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "502", "y" to "501"), // same 15-unit coordinate bucket
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, fourthVerdict.decision)

        // Tapping elsewhere breaks consecutive streak
        fakeTimeMs += 1_000L
        val differentTap = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "100", "y" to "100"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, differentTap.decision)

        // Advancing clock past 10s window resets loop history cleanly
        fakeTimeMs += 11_000L
        val afterWindow = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "500", "y" to "500"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, afterWindow.decision)
    }

    @Test
    fun scrollLoopGuard_allowsNineConsecutiveScrollsAndPromptsAtTenWhileTapPromptsAtFour() {
        fakeTimeMs = 600_000L
        val engine = newEngine()
        val settings = AppSettings()

        // First 9 consecutive scrolls within 10s are allowed
        repeat(9) { step ->
            fakeTimeMs += 500L
            val verdict = engine.evaluateToolCall(
                toolName = "scroll",
                args = mapOf("direction" to "down"),
                activePackage = "com.android.chrome",
                settings = settings
            )
            assertEquals("Scroll #${step + 1} should be allowed", SafetyDecisionType.ALLOW, verdict.decision)
        }

        // 10th consecutive scroll within 10s triggers confirmation
        fakeTimeMs += 500L
        val tenthScroll = engine.evaluateToolCall(
            toolName = "scroll",
            args = mapOf("direction" to "down"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, tenthScroll.decision)

        // Meanwhile, strict stuck-tap guard still prompts at 4 consecutive taps
        repeat(3) { step ->
            fakeTimeMs += 500L
            val verdict = engine.evaluateToolCall(
                toolName = "tap",
                args = mapOf("x" to "400", "y" to "400"),
                activePackage = "com.android.chrome",
                settings = settings
            )
            assertEquals("Tap #${step + 1} should be allowed", SafetyDecisionType.ALLOW, verdict.decision)
        }
        fakeTimeMs += 500L
        val fourthTap = engine.evaluateToolCall(
            toolName = "tap",
            args = mapOf("x" to "400", "y" to "400"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.REQUIRE_CONFIRMATION, fourthTap.decision)
    }

    @Test
    fun clearLoopHistory_resetsLoopStreakWithoutResettingRateLimiter() {
        fakeTimeMs = 700_000L
        val engine = newEngine()
        val settings = AppSettings()

        // Populate rate limiter with 10 recorded mutating actions
        repeat(10) { engine.recordAction("scroll") }
        assertEquals(10, engine.currentActionCountInWindow())

        // Trigger the 10-scroll loop guard
        repeat(9) {
            fakeTimeMs += 200L
            assertEquals(
                SafetyDecisionType.ALLOW,
                engine.evaluateToolCall("scroll", mapOf("direction" to "down"), "com.android.chrome", settings).decision
            )
        }
        fakeTimeMs += 200L
        assertEquals(
            SafetyDecisionType.REQUIRE_CONFIRMATION,
            engine.evaluateToolCall("scroll", mapOf("direction" to "down"), "com.android.chrome", settings).decision
        )

        // Clear only loop history (simulating user approval)
        engine.clearLoopHistory()

        // Sliding-window rate limiter count MUST remain intact
        assertEquals(10, engine.currentActionCountInWindow())

        // Next scroll starts with a fresh runway (immediately allowed)
        fakeTimeMs += 200L
        val nextScroll = engine.evaluateToolCall(
            toolName = "scroll",
            args = mapOf("direction" to "down"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.ALLOW, nextScroll.decision)

        // Rate limiter still enforces the 45/min cap (35 more brings total to 45)
        repeat(35) { engine.recordAction("scroll") }
        assertEquals(45, engine.currentActionCountInWindow())
        val rateBlocked = engine.evaluateToolCall(
            toolName = "scroll",
            args = mapOf("direction" to "up"),
            activePackage = "com.android.chrome",
            settings = settings
        )
        assertEquals(SafetyDecisionType.BLOCK, rateBlocked.decision)
    }

    // -------------------------------------------------------------------------
    // Layer 7: Prompt-injection sanitizer
    // -------------------------------------------------------------------------

    @Test
    fun sanitizer_stripsInvisibleUnicodeRedactsPasswordsAndTruncatesSafely() {
        val engine = newEngine()

        // Zero-width, bidi override, BOM, C0 control, and Unicode Tag characters (U+E0041 = Tag 'A')
        val tagChars = String(Character.toChars(0xE0001)) + String(Character.toChars(0xE0041))
        val poisoned = "\uFEFF  Hello\u200B\u202E   World\u0007$tagChars  "
        assertEquals("Hello World", engine.sanitizeUiText(poisoned))

        // Safe truncation with ellipsis
        val longText = "A".repeat(50)
        val truncated = engine.sanitizeUiText(longText, maxLen = 10)
        assertEquals(10, truncated.length)
        assertTrue(truncated.endsWith("…"))

        // Password node redaction
        val pwdNode = node(text = "SuperSecret123!", contentDesc = "Password field", isPassword = true)
        assertEquals(SafetyPolicyEngine.REDACTED_PASSWORD_LABEL, engine.sanitizeUiText(pwdNode))

        val sanitizedNodes = engine.sanitizeScreenNodes(
            listOf(
                pwdNode,
                node(text = "Click\u200B here", contentDesc = "Bidi\u202Edesc", isPassword = false)
            )
        )
        assertEquals(SafetyPolicyEngine.REDACTED_PASSWORD_LABEL, sanitizedNodes[0].text)
        assertEquals(SafetyPolicyEngine.REDACTED_PASSWORD_LABEL, sanitizedNodes[0].contentDesc)
        assertEquals("Click here", sanitizedNodes[1].text)
        assertEquals("Bididesc", sanitizedNodes[1].contentDesc)

        // Node containing only invisible characters becomes null
        val invisibleOnlyNode = node(text = "\u200B\u200C\uFEFF", contentDesc = null, isPassword = false)
        assertNull(engine.sanitizeUiText(invisibleOnlyNode))
    }
}
