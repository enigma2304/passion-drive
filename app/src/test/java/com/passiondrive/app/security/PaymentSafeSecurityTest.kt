package com.passiondrive.app.security

import com.passiondrive.app.core.model.AppSettings
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security & Payment-Safe regression tests verifying least-privilege Accessibility configuration,
 * Manifest hardening, default Payment-Safe Auto-Sleep settings, and expanded Indian/global
 * banking & UPI app protection.
 */
class PaymentSafeSecurityTest {

    @Test
    fun indianAndGlobalPaymentAndBankingAppsAreProtectedWithoutFalsePositives() {
        val engine = SafetyPolicyEngine()
        val mustProtect = listOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "com.phonepe.app.business",
            "net.one97.paytm",
            "in.org.npci.upiapp",
            "com.dreamplug.androidapp",
            "com.sbi.lotusintouch",
            "com.snapwork.hdfc",
            "com.hdfcbank.payzapp",
            "com.csam.icici.bank.imobile",
            "com.axis.mobile",
            "com.msf.kbank.mobile",
            "com.idfcfirstbank.optimus",
            "com.zerodha.kite3",
            "com.nextbillion.groww",
            "in.upstox.app",
            "com.razorpay.payments.app",
            "com.bharatpe.app",
            "com.mobikwik_new",
            "com.freecharge.android"
        )
        mustProtect.forEach { pkg ->
            assertTrue("Expected $pkg to be protected", engine.isSensitivePackage(pkg))
        }

        val mustNotFalsePositive = listOf(
            "com.android.chrome",
            "com.whatsapp",
            "com.google.android.youtube",
            "com.spotify.music",
            "com.duolingo"
        )
        mustNotFalsePositive.forEach { pkg ->
            assertFalse("Did not expect $pkg to be marked sensitive", engine.isSensitivePackage(pkg))
        }
    }

    @Test
    fun defaultAppSettingsEnforcePaymentSafeAutoSleepAndGuardrails() {
        val defaults = AppSettings()
        assertTrue(defaults.safetyGuardrailsEnabled)
        assertTrue(defaults.confirmHighRiskActions)
        assertTrue(defaults.autoPauseSensitiveApps)
        assertTrue(defaults.autoDisableAccessibilityOnStop)
    }

    @Test
    fun accessibilityConfigOmitsKeyloggerAndOverbroadEventFlags() {
        val configFile = locateProjectFile("src/main/res/xml/accessibility_service_config.xml")
        assertTrue("Expected accessibility_service_config.xml to exist", configFile.isFile)
        val xml = configFile.readText()

        assertFalse("Must not request hardware key event filtering", xml.contains("canRequestFilterKeyEvents"))
        assertFalse("Must not include flagRequestFilterKeyEvents", xml.contains("flagRequestFilterKeyEvents"))
        assertFalse("Must not include flagIncludeNotImportantViews", xml.contains("flagIncludeNotImportantViews"))
        assertFalse("Must not subscribe to typeViewClicked", xml.contains("typeViewClicked"))
        assertFalse("Must not subscribe to typeViewFocused", xml.contains("typeViewFocused"))
    }

    @Test
    fun manifestMaintainsHardenedSecurityBaseline() {
        val manifestFile = locateProjectFile("src/main/AndroidManifest.xml")
        assertTrue("Expected AndroidManifest.xml to exist", manifestFile.isFile)
        val xml = manifestFile.readText()

        assertTrue(xml.contains("android:allowBackup=\"false\""))
        assertTrue(xml.contains("android:usesCleartextTraffic=\"false\""))
        assertFalse("Must not request QUERY_ALL_PACKAGES", xml.contains("QUERY_ALL_PACKAGES"))
    }

    private fun locateProjectFile(relativeUnderApp: String): File {
        val direct = File(relativeUnderApp)
        if (direct.isFile) return direct
        return File("app/$relativeUnderApp")
    }
}
