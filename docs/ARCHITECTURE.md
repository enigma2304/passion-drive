# Passion Drive — System Architecture

Passion Drive is a native Android real-time multimodal voice, vision, screen annotation, and full-device control AI agent powered by the Gemini Live API (with an offline local command fallback).

## High-Level System Architecture

```mermaid
flowchart TD
    subgraph EntryPoints["Android Entry Points"]
        MainActivity["MainActivity (Compose UI)"]
        QSTile["PassionQuickSettingsTile"]
        Widget["PassionDriveWidgetProvider"]
        ConsentAct["MediaProjectionConsentActivity"]
    end

    subgraph Foreground["Android Platform & Services"]
        FGS["PassionDriveForegroundService\n(mediaProjection | microphone)"]
        A11y["PassionAccessibilityService\n(DeviceController)"]
        Capture["ScreenCaptureSource\n(MediaProjection -> JPEG)"]
        Audio["AudioIO\n(16kHz PCM In / 24kHz PCM Out)"]
        Overlay["OverlayController\n(HUD + Canvas Annotations)"]
    end

    subgraph Core["Shared Core Contracts (com.passiondrive.app.core)"]
        Locator["ServiceLocator"]
        Models["SessionModels & CoordinateMapper"]
        Settings["AppSettingsRepository (SettingsStore)"]
    end

    subgraph Security["Security & Guardrails"]
        Creds["CredentialStore\n(Android Keystore / EncryptedSharedPrefs)"]
        Policy["SafetyPolicy\n(Sensitive App Pause, Risk Gate, Redaction)"]
    end

    subgraph AI["AI & Session Engine"]
        Orch["SessionOrchestrator"]
        Live["Gemini Live WebSocket Client\n(Bidi Audio/Video/Tool Calling)"]
        Offline["Local Offline Command Engine"]
    end

    MainActivity --> Orch
    QSTile --> ConsentAct
    Widget --> ConsentAct
    ConsentAct --> FGS
    FGS --> Capture
    FGS --> Audio
    FGS --> Overlay
    FGS --> Orch

    Orch --> Live
    Orch --> Offline
    Orch --> Policy
    Orch --> Creds
    Orch --> Settings
    Orch --> A11y
    Orch --> Overlay
    Capture -->|JPEG framesFlow| Orch
    Audio -->|PCM16 inputAudioFlow| Orch
    Orch -->|PCM24k playback| Audio
    A11y -->|activePackage / emergencyStop| Orch
    Locator -.-> Core
```

## Live Tool-Execution & Safety Flow

```mermaid
sequenceDiagram
    participant User
    participant Audio as AudioIO / Capture
    participant Orch as SessionOrchestrator
    participant Live as Gemini Live API
    participant Policy as SafetyPolicy
    participant Overlay as OverlayController
    participant A11y as DeviceController

    User->>Audio: Speaks command + screen stream
    Audio->>Orch: PCM16 audio + JPEG frames (throttled FPS)
    Orch->>Live: Stream multimodal realtimeInput
    Live-->>Orch: Audio reply + ToolCall (e.g. tap / typeText / annotate)
    Orch->>Policy: evaluateToolCall(tool, args, activePackage, settings)

    alt Verdict == BLOCK
        Policy-->>Orch: BLOCK + reason
        Orch->>Live: ToolResponse(blocked)
    else Verdict == REQUIRE_CONFIRMATION
        Policy-->>Orch: REQUIRE_CONFIRMATION
        Orch->>Overlay: showConfirmation(PendingConfirmation)
        User->>Overlay: Approve or Deny
        Overlay-->>Orch: respondToConfirmation(callId, approved)
    end

    Orch->>Overlay: showAnnotation(RIPPLE / CIRCLE / LABEL)
    Orch->>A11y: Execute action in [0..1000] normalized space
    A11y-->>Orch: ToolExecutionResult
    Orch->>Live: ToolResponse(result + updated UI context)
    Orch->>Audio: Play 24kHz PCM voice response
```

## Package & Module Ownership Matrix

| Package | Owner Team | Responsibilities | Primary Contracts |
|---|---|---|---|
| `com.passiondrive.app.core.*` | **Architecture / Core** | Domain models, `[0..1000]` `CoordinateMapper`, shared interfaces, `AppSettingsRepository`, `ServiceLocator`, Gradle & Manifest scaffolding | `SessionModels.kt`, `PlatformContracts.kt`, `CoordinateMapper.kt`, `ServiceLocator.kt` |
| `com.passiondrive.app.platform.*` | **Android Platform Team** | `PassionDriveForegroundService`, `MediaProjectionConsentActivity`, `PassionAccessibilityService`, `MediaProjection` screen capturer, `AudioRecord`/`AudioTrack` full-duplex audio, `PassionQuickSettingsTile` | `DeviceController`, `ScreenCaptureSource`, `AudioIO` |
| `com.passiondrive.app.ai.*` | **AI & Live Engine Team** | Gemini Live bidirectional WebSocket client, tool declarations & dispatcher, barge-in handling, local offline command interpreter, `SessionOrchestrator` implementation | `SessionOrchestrator` |
| `com.passiondrive.app.security.*` | **Security & Privacy Team** | Hardware-backed Keystore / `EncryptedSharedPreferences` API key storage, sensitive package auto-pause detector, high-risk confirmation policy, password field redaction, rate limiter | `CredentialStore`, `SafetyPolicy` |
| `com.passiondrive.app.ui.*` & `com.passiondrive.app.overlay.*` & `com.passiondrive.app.widget.*` | **UI / Design / Overlay Team** | Jetpack Compose Material 3 app (`MainActivity`, Onboarding, Live Dashboard, Audit Logs, Settings), `WindowManager` floating HUD & annotation canvas, `PassionDriveWidgetProvider` | `OverlayController`, `OverlayCallbacks` |
| `app/src/test/**` | **QA & Verification Team** | Unit tests for `CoordinateMapper`, `SafetyPolicy`, Gemini protocol serialization, tool dispatch, `SessionOrchestrator` state transitions, and offline fallback | Pure JVM JUnit4 + Coroutines Test |

## Key Architectural Invariants

1. **Normalized Coordinate System (`[0..1000]`)**:
   - All UI node bounding boxes, touch targets, swipe endpoints, and screen annotations cross module boundaries in `[0..1000]` integer space via `CoordinateMapper`.
   - Only `DeviceController` and `OverlayController` convert to display pixels using live display metrics, ensuring rotation and multi-density safety.
2. **Android 14/15 Foreground Service Compliance**:
   - `PassionDriveForegroundService` declares `foregroundServiceType="mediaProjection|microphone"`.
   - Launching from Quick Settings Tile or Home Screen Widget routes through transparent `MediaProjectionConsentActivity` so user consent is acquired cleanly before starting projection capture.
3. **Zero Hardcoded Secrets & Hardened Transport**:
   - `android:allowBackup="false"`, `android:usesCleartextTraffic="false"`, and `network_security_config.xml` restrict connections to HTTPS/WSS with system trust anchors.
   - API keys are never logged, never stored in `AppSettingsRepository`, and live exclusively in `CredentialStore`.
4. **Hardware Emergency Stop & Privacy Auto-Pause**:
   - `PassionAccessibilityService` filters key events (`canRequestFilterKeyEvents="true"`) to emit `observeEmergencyStop()` for instant session termination.
   - Whenever `observeActivePackage()` transitions into a banking, password-manager, or user-protected package (with `autoPauseSensitiveApps` enabled), screen capture and automation automatically enter `SessionState.PAUSED_PRIVACY`.
