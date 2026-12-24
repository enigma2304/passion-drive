# Passion Drive

**Native Android real-time voice, live vision, on-screen visual annotation, and full-device control AI agent powered by Gemini Live (`gemini-live-1`).**

[![Android CI](https://github.com/enigma2304/passion-drive/actions/workflows/android-ci.yml/badge.svg)](https://github.com/enigma2304/passion-drive/actions/workflows/android-ci.yml)
![Android](https://img.shields.io/badge/Android-10%E2%80%9315%20(API%2029%E2%80%9335)-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Gemini Live](https://img.shields.io/badge/Gemini%20Live-gemini--live--1-4285F4?logo=google&logoColor=white)

Passion Drive runs natively on your Android phone—seeing your live screen, listening to your voice with instant barge-in, coaching you with crisp on-screen visual annotations, and executing system-wide gestures across apps—with deterministic local safety guardrails, zero Passion Drive backend servers, and an offline local command mode that works with no API key.

---

## Download APK

Get the signed production Android APK directly from GitHub Releases:

> **[Download Passion Drive Latest Release (APK)](https://github.com/enigma2304/passion-drive/releases/latest)**

- **Release package:** `passion-drive-v1.0.0.apk` (`com.passiondrive.app`, Android 10–15 / API 29–35)
- **Integrity checksum:** `passion-drive-v1.0.0.apk.sha256`

### Verify APK Checksum

Before installing, verify the downloaded APK against the published SHA-256 checksum:

```bash
# Linux / macOS
sha256sum -c passion-drive-v1.0.0.apk.sha256

# macOS alternative (if sha256sum is not installed)
shasum -a 256 -c passion-drive-v1.0.0.apk.sha256
```

---

## Key Features

- **Real-Time Voice & Live Screen Vision (Gemini Live):** Full-duplex 16 kHz PCM microphone input, 24 kHz PCM voice replies, and throttled 1 FPS JPEG screen streaming over the Gemini Live (`BidiGenerateContent`) WebSocket with natural, instant voice barge-in.
- **Native System-Wide Device Control:** Powered by Android `AccessibilityService` operating in resolution-independent `[0..1000]` normalized screen coordinates across 12 native tools: `tap`, `double_tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_system_key`, `open_app`, `get_screen_elements`, `annotate_screen`, `clear_annotations`, and `wait`.
- **Skydive-Style On-Screen Visual Annotations & Floating HUD:** Draw crisp live overlays (`circle`, `box`, `arrow`, `ripple`, `label`) on top of any app alongside a draggable floating control pill with live captions, mute/pause toggles, and an always-accessible red **STOP** button.
- **Launch From Anywhere:** Start a live or offline session from the in-app **Launch Hub**, Android's **Quick Settings Tile**, or the **Home Screen Widget** (automatically routing through Android's `MediaProjection` consent flow).
- **Zero-API-Key Local Offline Command Mode:** Switch to **Local Offline Mode** (`LOCAL_OFFLINE`) to test native gestures, UI inspection, and visual annotations immediately with zero network traffic and no Gemini API key required.
- **Defense-in-Depth Safety & Privacy Guardrails:**
  - **Sensitive App Auto-Pause:** Automatically enters `PAUSED_PRIVACY`—halting screen capture and blocking inspection/automation—whenever banking, wallet, payment, crypto, password manager, 2FA authenticator, system credential, or user-protected apps are in the foreground.
  - **Human-in-the-Loop Confirmation Gate:** Prompts for explicit on-screen approval before high-risk actions (sending messages, payments/checkouts, deleting/uninstalling, granting permissions, entering passwords/OTPs/card numbers, or opening sensitive apps).
  - **Hardware-Backed Secret Storage:** Encrypts your Gemini API key locally with **Android Keystore AES-256-GCM** (`EncryptedSharedPreferences`) with `android:allowBackup="false"` and TLS-only transport (`usesCleartextTraffic="false"`).
  - **Prompt-Injection Defense & Runaway Protection:** Unconditionally redacts password fields to `[REDACTED]`, strips invisible Unicode/Trojan-Source/Tag prompt-smuggling payloads, enforces a sliding-window rate limiter (45 actions/60s), detects stuck gesture loops, and blocks self-tampering inside Passion Drive or Android Accessibility settings.
  - **4-Layer Emergency Kill-Switch:** Stop immediately at any time via the **Floating Red STOP pill**, **Foreground Notification STOP**, **Double-press Volume Down** hardware shortcut, or **Android OS capture revoke**.

---

## Quick Setup Guide (Android 10–15)

### 1. Install the APK
1. Download `passion-drive-v1.0.0.apk` from [GitHub Releases](https://github.com/enigma2304/passion-drive/releases/latest) onto your Android device (Android 10 / API 29 through Android 15 / API 35).
2. Tap the APK to install. If prompted, allow **Install unknown apps** for your browser or file manager.

### 2. Grant Permissions
Open **Passion Drive** and complete the setup checklist on the Launch Hub:
1. **Accessibility Service (`PassionAccessibilityService`):** Tap **Enable Accessibility** → select **Passion Drive** → toggle **On**.
   - *Android 13–15 sideload note:* If Android greys out Accessibility with *"Restricted setting"*, go to **Android Settings → Apps → Passion Drive → ⋮ (top-right menu) → Allow restricted settings**, then return to Accessibility settings and enable Passion Drive.
2. **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`):** Tap **Enable Overlay** and allow Passion Drive to display the floating HUD, visual annotations, and confirmation dialogs.
3. **Microphone (`RECORD_AUDIO`) & Notifications (`POST_NOTIFICATIONS`):** Allow microphone access for real-time voice sessions and notifications for the mandatory foreground service status bar with quick **STOP** / **MUTE** actions.
4. **Screen Capture (`MediaProjection`):** Requested via Android's standard system screen-sharing dialog each time you start a session.

### 3. Add Your Gemini API Key (or Use Offline Mode)
- **Gemini Live Mode:**
  1. Create a free or paid Gemini API key in [Google AI Studio](https://aistudio.google.com/apikey).
  2. In Passion Drive, open **Settings → Gemini API Key**, paste your key, and tap **Save**.
  3. Your key is encrypted locally in the Android Keystore (`AES-256-GCM`), never logged, and connects directly from your device to Google's Gemini Live API with zero intermediary servers.
  4. Optionally choose your voice preset (default `Puck`), screen capture FPS (default `1.0 FPS`), model (`gemini-live-1`), and custom **Protected Apps** list.
- **No API Key?** Select **Local Offline Mode** in Settings (or on the Launch Hub) to exercise native gestures and visual annotations immediately offline.

### 4. Optional: Quick Settings Tile & Home Screen Widget
- **Quick Settings Tile:** Swipe down twice from the top of your screen → tap the **Edit (pencil)** icon → drag the **Passion Drive** tile into your active Quick Settings panel.
- **Home Screen Widget:** Long-press an empty space on your home screen → **Widgets** → add the **Passion Drive** widget for instant one-tap launch.

---

## Offline Local Command Mode (Zero API Key)

**Local Offline Mode** makes **zero network connections** and routes typed commands through the exact same `SafetyPolicyEngine`, confirmation dialogs, visual annotations, and local audit log as Gemini Live mode.

Try these commands from the dashboard or floating HUD:

| Command | Action |
|---|---|
| `open chrome` / `launch settings` | Opens an installed app by name or package |
| `tap 500 500` / `double tap 500 500` | Single-tap or double-tap normalized `[0..1000]` coordinates |
| `long press 500 500` | Long-press at normalized coordinates |
| `swipe 500 800 500 200` | Swipe from `(500, 800)` to `(500, 200)` |
| `scroll down` / `scroll up` / `scroll left` / `scroll right` | Scrolls the active screen |
| `type Hello world` | Types text into the currently focused input field |
| `circle center Look here` / `box 500 300 Target` | Draws a Skydive-style visual annotation on screen |
| `arrow 200 200 Tap` / `ripple 500 500` / `label 500 200 Title` | Draws arrows, ripples, or floating labels |
| `clear` / `clear annotations` | Clears active visual annotations |
| `inspect` / `scan screen` | Inspects sanitized on-screen UI elements |
| `home` / `back` / `recents` / `notifications` / `quick settings` | Triggers Android system navigation & panels |

---

## Safety, Privacy & Emergency Kill-Switch

Passion Drive enforces deterministic security guardrails locally in Kotlin—independent of LLM behavior:

- **Zero Backend Retention:** Passion Drive operates no backend servers, analytics SDKs, or cloud storage. In Gemini Live mode, your device connects directly over TLS/WSS to Google's Gemini API using your own key. In Local Offline mode, no data ever leaves your device.
- **4-Layer Emergency Kill-Switch:**
  1. **Floating Red `STOP` Pill** on the always-on-top HUD.
  2. **Notification `STOP` Action** in Android's persistent foreground service notification.
  3. **Double-press Volume Down** hardware shortcut captured by `PassionAccessibilityService`.
  4. **Android OS Hard Revoke** via the status-bar screen-casting chip or Accessibility settings.

### Architecture & Documentation

- [Architecture (`docs/ARCHITECTURE.md`)](docs/ARCHITECTURE.md) — System topology, live tool-execution sequence diagram, normalized `[0..1000]` coordinate invariant, and module ownership.
- [Privacy Policy (`PRIVACY_POLICY.md`)](PRIVACY_POLICY.md) — Zero-backend architecture, data flow table, and prominent disclosure for `AccessibilityService`, `MediaProjection`, microphone, and overlay permissions.
- [Security & Threat Model (`SECURITY.md`)](SECURITY.md) — Threat model, 6-layer deterministic `SafetyPolicyEngine`, Unicode prompt-injection sanitization, Keystore encryption, and vulnerability disclosure.
- [Compliance Report (`docs/COMPLIANCE_REPORT.md`)](docs/COMPLIANCE_REPORT.md) — Android 14/15 Foreground Service, Google Play Accessibility policy, MediaProjection lifecycle, and R8 release hardening checklist.
- [QA Report (`docs/QA_REPORT.md`)](docs/QA_REPORT.md) — Unit test verification, Android Lint audit, and release build QA summary.

---

## Building from Source

### Prerequisites
- **JDK 17 or 21** (CI builds with Eclipse Temurin 21; Kotlin/Java compile target is JVM 17)
- **Android SDK** with Platform 35 (`compileSdk = 35`) and Build-Tools 35

### Clone, Test & Build

```bash
git clone https://github.com/enigma2304/passion-drive.git
cd passion-drive

# Run all JVM unit tests and Android Lint
./gradlew :app:testDebugUnitTest :app:lintDebug

# Build debug APK (app/build/outputs/apk/debug/app-debug.apk)
./gradlew :app:assembleDebug

# Build release APK (app/build/outputs/apk/release/)
./gradlew :app:assembleRelease
```

### Signed Release Builds

`app/build.gradle.kts` never stores signing credentials in source control. Provide signing parameters via either environment variables or a git-ignored `keystore.properties` file at the repository root:

```properties
PASSION_KEYSTORE_FILE=/absolute/path/to/passion-drive-release.jks
PASSION_KEYSTORE_PASSWORD=your-keystore-password
PASSION_KEY_ALIAS=passion-drive
PASSION_KEY_PASSWORD=your-key-password
```

Then build and verify the signed APK:

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
sha256sum app/build/outputs/apk/release/app-release.apk
```

For automated GitHub Releases on `v*` tags, configure the following repository secrets in GitHub Actions: `PASSION_KEYSTORE_BASE64`, `PASSION_KEYSTORE_PASSWORD`, `PASSION_KEY_ALIAS`, and `PASSION_KEY_PASSWORD`.
