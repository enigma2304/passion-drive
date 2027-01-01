# Passion Drive — Privacy Policy

**Effective Date:** December 27, 2026  
**Application ID:** `com.passiondrive.app`  
**Minimum Android SDK:** API 29 (Android 10) | **Target SDK:** API 35 (Android 15)

Passion Drive is an on-device multimodal AI assistant for Android that sees your screen, listens to your voice, annotates UI elements, and performs device actions on your behalf. Privacy and user control are foundational to its architecture.

---

## 1. Direct Gemini Connection & Opt-In Zero-PII Diagnostics

Passion Drive separates your private live AI sessions from minimal operational health telemetry:

- **Direct Device-to-Google Connection:** When you run a live session in **Gemini Live Mode**, your Android device connects directly over encrypted TLS/WSS (`usesCleartextTraffic="false"`) to the Google Gemini Live API using **your own user-supplied Gemini API key**.
- **Zero Retention of Private Content:** Passion Drive servers **never** receive, proxy, store, sell, or log your voice audio, screen frames, UI hierarchies, transcripts, or Gemini API key.
- **Opt-In Zero-PII Diagnostics & Crash Reporting:** To help detect crashes and enforce emergency remote safety notices (such as critical security pauses or minimum-version alerts), Passion Drive supports opt-in anonymous diagnostics (`https://passion-drive-ops.cloud.run`). When enabled in **Settings → Anonymous Diagnostics & Crash Reports**, the app sends only:
  - A randomly generated per-install UUID (never your Google account, email, phone number, IMEI, or Android ID)
  - App version, Android OS version, device model name, selected mode, and boolean permission readiness flags
  - Redacted uncaught crash stack traces and high-level session lifecycle/error codes scrubbed locally via `LogRedactor` before leaving your device
- **Full User Opt-Out:** Turning off **Anonymous Diagnostics & Crash Reports** in Settings immediately halts all outbound telemetry and crash uploads.
- **Third-Party Processing (Google Gemini API):** When Gemini Live Mode is active, audio, screen frames, and sanitized UI context are transmitted directly to Google's Gemini API under Google's applicable API Terms of Service and Privacy Policy (https://ai.google.dev/gemini-api/terms and https://policies.google.com/privacy).
- **Offline Command Mode:** When you select **Local Offline Mode** (`AgentMode.LOCAL_OFFLINE`) with diagnostics disabled, Passion Drive makes **zero network connections**. All command parsing and device actions execute strictly on your device.

---

## 2. Data That Leaves Your Device (Gemini Live Mode Only)

Data leaves your device **only** while an active Gemini Live session is running and **not** muted or paused:

| Data Type | When Transmitted | Safeguards Applied Before Transmission |
|---|---|---|
| **Microphone Audio** (16 kHz mono PCM16) | Only during an active live session when the microphone is unmuted. | Instant mute toggle in floating HUD & notification; hardware emergency stop. |
| **Screen Frames** (JPEG, throttled to configured FPS, default 1.0 FPS) | Only after explicit Android `MediaProjection` consent and only while screen sharing is not paused. | **Automatic Privacy Pause** halts screen capture whenever a banking, payment, wallet, crypto, password manager, 2FA authenticator, system credential, or user-protected app enters the foreground. |
| **Sanitized UI Element Tree** (labels, bounds, interactive flags) | Only when the AI requests `get_screen_elements` outside protected apps. | Password fields (`isPassword == true`) are strictly redacted to `[REDACTED]`; invisible/control Unicode characters are stripped; inspection is **blocked** inside sensitive apps and inside Passion Drive itself. |
| **Text Commands** | Only when you manually type and submit a prompt in the chat or floating HUD. | Sent directly to Gemini Live API; never sent to third-party trackers. |

When a session ends (or is stopped via the emergency kill switch), screen capture and microphone input terminate immediately.

---

## 3. Data Stored Locally on Your Device

All persisted state stays exclusively inside Android's private app sandbox with **`android:allowBackup="false"`** (preventing unencrypted cloud backup extraction):

1. **Gemini API Key (`SecureCredentialStore`)**:
   - Stored in `EncryptedSharedPreferences` (`passion_drive_secure_credentials`) backed by an **Android Keystore `MasterKey` (`AES256_GCM`)**, using `AES256_SIV` for preference keys and `AES256_GCM` for preference values.
   - Never stored in plaintext `SharedPreferences`, never included in `AppSettings`, never backed up to Android Auto Backup, and never written to Logcat.
   - You can delete your stored API key at any time from **Settings → Clear API Key** or by clearing app storage.
2. **User Preferences (`AppSettingsRepository`)**:
   - Stores non-secret configuration (selected model name, voice preset, screen FPS, safety guardrail toggles, floating caption preference, accent color, and your custom list of protected packages).
3. **Session Transcripts & Action Audit Log**:
   - Maintained locally on-device so you can inspect every action attempted, every safety decision (`ALLOW`, `REQUIRE_CONFIRMATION`, `BLOCK`), and every target package.
   - You can clear the local audit log and transcript history at any time with **Clear Logs**.

---

## 4. Prominent Disclosure of Sensitive Android Permissions

Passion Drive requests high-privilege Android permissions strictly to deliver core hands-free voice, vision, and device-automation features. Every permission is explicitly explained in-app before you grant it and can be revoked at any time in Android Settings.

### 4.1 AccessibilityService (`BIND_ACCESSIBILITY_SERVICE` — `PassionAccessibilityService`)
> **Prominent Disclosure:** Passion Drive uses the Android `AccessibilityService` API strictly to:
> 1. Read on-screen UI element structure (labels, bounding boxes, clickable/editable/password flags) so the assistant can locate controls accurately across screen sizes.
> 2. Detect the foreground application package name so **Sensitive App Auto-Pause** automatically suspends screen sharing, detaches all overlays, and blocks automation in banking, UPI, payment, password manager, and 2FA apps.
> 3. Inject user-requested gestures (`tap`, `double_tap`, `long_press`, `swipe`, `scroll`), text input, and system navigation keys (`home`, `back`, `recents`).
> 4. Automatically disable itself via Android's `disableSelf()` (**Payment-Safe Auto-Sleep**) when your session ends so banking and UPI apps do not encounter an idle Accessibility Service.
>
> **What AccessibilityService NEVER does:** Passion Drive never intercepts or filters hardware keystrokes (`canRequestFilterKeyEvents` is not requested), never reads or transmits password field contents (all `isPassword` nodes are redacted to `[REDACTED]`), never modifies Android Accessibility or security settings on its own, never operates silently in the background when no session is active, and never harvests personal data for advertising or analytics.

### 4.2 Screen Capture (`MediaProjection` & `FOREGROUND_SERVICE_MEDIA_PROJECTION`)
- Requested via Android's standard system screen-capture consent dialog (`MediaProjectionConsentActivity`) before each screen-sharing session.
- Displays a persistent Android foreground notification and visual floating indicator whenever capture is active.
- Automatically pauses when protected/sensitive apps enter the foreground and stops immediately if you revoke consent or trigger Stop.

### 4.3 Microphone (`RECORD_AUDIO` & `FOREGROUND_SERVICE_MICROPHONE`)
- Used solely for real-time two-way voice conversation during an active session.
- Never records audio when a session is `IDLE`, muted, or stopped.

### 4.4 Display Over Other Apps (`SYSTEM_ALERT_WINDOW`)
- Used to render the persistent floating control pill (including the always-accessible red **STOP** button), live captions, visual screen annotations (circles, boxes, arrows, tap ripples), and **Human-in-the-Loop Confirmation Dialogs** for high-risk actions.
- All overlay windows are completely detached from `WindowManager` whenever a protected banking, UPI, wallet, or password-manager app enters the foreground.

### 4.5 Notifications (`POST_NOTIFICATIONS`) & Installed Launcher Apps (`<queries>`)
- `POST_NOTIFICATIONS`: Required on Android 13+ to display the mandatory foreground service notification with quick **STOP**, **Pause**, and **Pay-Safe** controls.
- Scoped `<queries>` (`ACTION_MAIN` / `CATEGORY_LAUNCHER`): Used solely to resolve and launch apps you ask Passion Drive to open (no `QUERY_ALL_PACKAGES` permission is requested).

---

## 5. User Controls & Data Deletion

You remain in complete control at all times:
- **Stop Immediately:** Tap the floating red **STOP** button, tap **STOP** or **Pay-Safe** in the foreground notification, or revoke screen sharing from Android's status bar.
- **Payment-Safe Auto-Sleep:** Enabled by default so Passion Drive calls Android's `disableSelf()` when a session stops, or tap **Sleep Accessibility for Payments** anytime from the dashboard.
- **Customize Protected Apps:** Add any package name to your personal blocklist in **Settings → Protected Apps**.
- **Delete All Local Data:** Use **Settings → Clear API Key** and **Clear Logs**, or uninstall Passion Drive / clear app storage in Android Settings to permanently erase all local preferences and encrypted keystore material.

---

## 6. Children's Privacy

Passion Drive is not directed to children under 13 (or the applicable age of digital consent in your jurisdiction) and requires a user-provisioned Google Gemini API key for cloud sessions.

---

## 7. Contact & Policy Updates

Because Passion Drive collects no user accounts or email addresses, updates to this Privacy Policy are published directly alongside each release in this repository (`PRIVACY_POLICY.md`). For privacy inquiries or deletion assistance, please open an issue or contact the repository maintainers through the project's official support channel.
