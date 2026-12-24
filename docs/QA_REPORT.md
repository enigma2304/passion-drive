# Passion Drive — QA & Verification Report

## Summary

- **Gradle Verification Command**: `./gradlew :app:testDebugUnitTest :app:lintDebug --no-daemon`
- **Build Status**: **PASS** (exit code `0`)
- **Unit & Integration Tests**: **53 / 53 passed** (`0` failures, `0` errors, `0` skipped)
- **Android Lint (`:app:lintDebug`)**: **0 errors**, `25` non-blocking warnings

---

## Test Suite Breakdown

| Test Suite | Location | Tests | Passed | Failed | Skipped | Duration |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| `CoordinateMapperTest` | `app/src/test/java/com/passiondrive/app/core/util/CoordinateMapperTest.kt` | 9 | 9 | 0 | 0 | 0.039s |
| `LogRedactorTest` | `app/src/test/java/com/passiondrive/app/security/LogRedactorTest.kt` | 6 | 6 | 0 | 0 | 0.011s |
| `GeminiLiveProtocolTest` | `app/src/test/java/com/passiondrive/app/ai/GeminiLiveProtocolTest.kt` | 15 | 15 | 0 | 0 | 0.053s |
| `SafetyPolicyEngineTest` | `app/src/test/java/com/passiondrive/app/security/SafetyPolicyEngineTest.kt` | 9 | 9 | 0 | 0 | 0.071s |
| `LocalCommandParserTest` | `app/src/test/java/com/passiondrive/app/ai/LocalCommandParserTest.kt` | 7 | 7 | 0 | 0 | 0.042s |
| `AgentSessionControllerTest` | `app/src/test/java/com/passiondrive/app/ai/AgentSessionControllerTest.kt` | 7 | 7 | 0 | 0 | 1.060s |
| **Total** | | **53** | **53** | **0** | **0** | **1.276s** |

### Key Coverage Areas Verified

1. **Coordinate Mapping (`CoordinateMapperTest`)**
   - Normalized `[0..1000]` clamping for negative, boundary, and out-of-range coordinates.
   - Portrait (`1080x2400`) and landscape (`2400x1080`) pixel projection and inverse mapping.
   - Grid round-trip accuracy (`±1` normalized unit) across multiple display resolutions.
   - Safe handling of zero, negative, and `1x1` display dimensions without `NaN` or division-by-zero.
   - Inverted rectangle ordering and `normalizedLengthToPixel` clamping.

2. **Credential & Log Redaction (`LogRedactorTest`)**
   - `maskApiKey` handling of null, blank, short (`<= 7`), and standard `AIza...` keys.
   - URL query parameter redaction (`?key=`, `&api_key=`, `&apikey=`, `&token=`, `&access_token=`, `&secret=`, `&auth=`) while preserving non-sensitive params and fragments.
   - Header redaction (`Authorization: Bearer ...`, `x-goog-api-key: ...`) and standalone Google API key masking.

3. **Gemini Live Protocol (`GeminiLiveProtocolTest`)**
   - `buildSetupMessage`: `models/gemini-live-1` normalization, `responseModalities: ["AUDIO"]`, `prebuiltVoiceConfig`, `inputAudioTranscription`, `outputAudioTranscription`, `sessionResumption` handle inclusion/omission, `systemInstruction`, and all 12 `PassionToolRegistry` `functionDeclarations`.
   - `buildAudioInputMessage` (`audio/pcm;rate=16000`), `buildVideoFrameMessage` (`image/jpeg`), `buildTextInputMessage`, and multi-response `buildToolResponseMessage`.
   - `parseServerMessage`: `setupComplete`, compound `serverContent` (`inlineData` 24 kHz PCM audio + `outputTranscription` + `turnComplete` in one envelope), `inputTranscription`, `interrupted`, multi-call `toolCall` with typed arg helpers, `toolCallCancellation`, `goAway`, `sessionResumptionUpdate`, and malformed/non-object/empty/unknown JSON resilience.

4. **Safety, Privacy & Prompt-Injection Guardrails (`SafetyPolicyEngineTest`)**
   - Self-protection blocking automation inside `com.passiondrive.app` (including `.debug`) and Settings Accessibility tampering, while permitting safe escape actions (`home`, `open_app` to external apps).
   - Sensitive app auto-pause across banking, wallets, password managers, 2FA authenticators, and Android system credential UIs without falsely blocking `com.duolingo` or standard consumer apps.
   - User-defined `protectedPackages` (exact package and keyword matching).
   - High-risk confirmation gate for `isPassword` fields, 4–8 digit OTP/PINs, credit card numbers, high-risk button labels (`Send`, `Pay`, `Delete`, `Uninstall`, `Confirm order`), zero-width/bidi Unicode obfuscation (`S\u200Bend`, `P\u200Day`, `De\u202Elete`), and direct `target_label` tool arguments.
   - Deterministic sliding-window rate limiter (45 mutating actions / 60s) and recovery after window expiry using an injectable fake clock.
   - Stuck-loop guard escalating on the 4th consecutive identical tap within 10s and resetting on distinct actions or window expiry.
   - Prompt-injection sanitizer stripping zero-width, bidi override, BOM, C0/C1 control, and Unicode Tag characters (`U+E0000..U+E007F`), redacting password nodes to `[REDACTED]`, and truncating cleanly.

5. **Offline Local Command Parser (`LocalCommandParserTest`)**
   - System navigation and panels (`go home`, `go back`, `recents`, `notifications`, `open notifications`, `quick settings`), app launches (`open settings`, `launch ...`), directional scrolling, gestures (`tap`, `tap center`, `double tap`, `long press`, `swipe`), case/spacing-preserving `type`, visual annotations (`circle`, `highlight center`, `box`, `arrow`, `label`, `clear`), `inspect`, `wait`, coordinate/duration clamping, typed `toFunctionCall` conversion, and unrecognized input rejection.

6. **Session Orchestration Integration (`AgentSessionControllerTest`)**
   - Uses deterministic in-memory fakes for `DeviceController`, `ScreenCaptureSource`, `AudioIO`, `OverlayController`, `CredentialStore`, `SettingsStore`, and OkHttp `WebSocket.Factory`.
   - Local Offline end-to-end execution (`tap 500 500`, `circle 500 500 Tap here`), overlay HUD/annotation updates, audit logging, and clean stop.
   - Gemini Live handshake ordering (`setup` before any `realtimeInput`), 16 kHz audio & JPEG frame forwarding after `setupComplete`, 24 kHz audio output playback, live captions, and barge-in (`Interrupted`) flushing audio playback immediately.
   - Automatic privacy pause when foreground switches to `com.chase.sig.android` (pausing capture, suppressing outbound frames, entering `PAUSED_PRIVACY`) and automatic resume upon returning to `com.android.chrome`.
   - High-risk confirmation gate on `"Pay now"` (`AWAITING_CONFIRMATION`), verifying both approval (executes tap + sends `toolResponse`), denial (blocks tap + sends `denied_by_user`), and `ToolCallCancellation` (dismisses prompt without executing or responding).
   - `emergencyStop()` immediately tearing down audio input/playback, screen capture, annotations, confirmation prompt, overlay bar, WebSocket (`1000`), and resetting to `IDLE`.
   - Missing API key in `GEMINI_LIVE` mode transitioning cleanly to `SessionState.ERROR`.

---

## Defects Found & Fixed During QA

1. **Critical: Gemini Live session self-terminated immediately on start (`app/src/main/java/com/passiondrive/app/ai/AgentSessionController.kt`)**
   - **Root Cause**: `startSession()` called `teardownInternal()`, which set `GeminiLiveClient.connectionState` to `CLOSED`. It then launched `startGeminiLiveCollectors(scope)` with `CoroutineStart.UNDISPATCHED` *before* calling `liveClient.connect(...)`. Because `connectionState` is a `StateFlow`, the collector immediately received the stale `CLOSED` emission and called `stopSession("Gemini Live session closed")`, reverting every new Gemini Live session straight back to `IDLE`.
   - **Fix**: Guarded `startGeminiLiveCollectors` with `observedCurrentAttempt` so pre-connect `CLOSED`/`ERROR` replays from prior teardowns are ignored until the new connection attempt transitions through `CONNECTING` / `SETTING_UP` / `RECONNECTING` / `READY`.

2. **High: `target_label` tool parameter not inspected by high-risk tap gate (`app/src/main/java/com/passiondrive/app/security/SafetyPolicyEngine.kt`)**
   - **Root Cause**: `PassionToolRegistry` declares `target_label` on the `tap` tool (and `AgentSessionController` reads `target_label`), but `SafetyPolicyEngine.TAP_LABEL_ARG_KEYS` omitted `"target_label"`.
   - **Fix**: Added `"target_label"` to `TAP_LABEL_ARG_KEYS` so high-risk labels supplied directly by the model trigger confirmation even when `screenNodes` are empty.

3. **Lint Error: `StartActivityAndCollapseDeprecated` (`app/src/main/java/com/passiondrive/app/platform/PassionQuickSettingsTile.kt`)**
   - **Root Cause**: Android Lint flagged `startActivityAndCollapse(intent)` in the `Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE` fallback branch as an error.
   - **Fix**: Isolated the pre-API 34 fallback into `startActivityAndCollapseLegacy(intent)` with `@SuppressLint("StartActivityAndCollapseDeprecated")` while retaining the `PendingIntent` API on Android 14+ (API 34+).

---

## Android Lint Summary

- **Report**: `app/build/reports/lint-results-debug.html`
- **Errors**: `0`
- **Warnings**: `25` (non-blocking advisories: `GradleDependency` version notices, `OldTargetApi`, `UnusedResources` for future UI strings, `UnusedAttribute` for API 31+ widget cell attributes, `ObsoleteSdkInt` on `mipmap-anydpi-v26`, `DataExtractionRules`, `SwitchIntDef`, `UseCompoundDrawables`, `ViewConstructor`, and `SetTextI18n`).
