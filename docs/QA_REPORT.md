# Passion Drive — QA & Verification Report

## Release `v1.0.1` (`versionCode = 2`) Summary

- **Gradle Verification Command**: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:compileReleaseKotlin --no-daemon`
- **Build Status**: **PASS** (exit code `0`)
- **Unit & Integration Tests**: **58 / 58 passed** (`0` failures, `0` errors, `0` skipped)
- **Android Lint (`:app:lintDebug`)**: **0 errors**, `25` non-blocking warnings
- **Release Compilation (`:app:compileReleaseKotlin`)**: **PASS**

---

## Test Suite Breakdown

| Test Suite | Location | Tests | Passed | Failed | Skipped | Duration |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| `CoordinateMapperTest` | `app/src/test/java/com/passiondrive/app/core/util/CoordinateMapperTest.kt` | 9 | 9 | 0 | 0 | 0.039s |
| `LogRedactorTest` | `app/src/test/java/com/passiondrive/app/security/LogRedactorTest.kt` | 6 | 6 | 0 | 0 | 0.012s |
| `GeminiLiveProtocolTest` | `app/src/test/java/com/passiondrive/app/ai/GeminiLiveProtocolTest.kt` | 16 | 16 | 0 | 0 | 0.087s |
| `SafetyPolicyEngineTest` | `app/src/test/java/com/passiondrive/app/security/SafetyPolicyEngineTest.kt` | 11 | 11 | 0 | 0 | 0.056s |
| `LocalCommandParserTest` | `app/src/test/java/com/passiondrive/app/ai/LocalCommandParserTest.kt` | 7 | 7 | 0 | 0 | 0.058s |
| `AgentSessionControllerTest` | `app/src/test/java/com/passiondrive/app/ai/AgentSessionControllerTest.kt` | 9 | 9 | 0 | 0 | 1.049s |
| **Total** | | **58** | **58** | **0** | **0** | **1.301s** |

### New `v1.0.1` Coverage Added

- **`SafetyPolicyEngineTest` (+2 tests)**:
  - `scrollLoopGuard_allowsNineConsecutiveScrollsAndPromptsAtTenWhileTapPromptsAtFour`: verifies non-destructive `scroll` actions are allowed up to 9 consecutive times within 10s and escalate to `REQUIRE_CONFIRMATION` on the 10th, while strict `tap` actions still escalate on the 4th consecutive repeat.
  - `clearLoopHistory_resetsLoopStreakWithoutResettingRateLimiter`: verifies `clearLoopHistory()` resets only the stuck-loop runway so the next `scroll` is immediately allowed, while preserving the 45-actions/60s sliding-window rate limiter count and enforcement.
- **`GeminiLiveProtocolTest` (+1 test)**:
  - `buildSetupMessage_scrollDeclarationIncludesDistanceAndSpeedEnums`: verifies the `scroll` tool declaration inside `setup.tools[0].functionDeclarations` includes `direction` (`up`/`down`/`left`/`right`), `distance` (`small`/`medium`/`large`), and `speed` (`gentle`/`normal`/`fast`), with only `direction` required.
- **`AgentSessionControllerTest` (+2 tests)**:
  - `scrollTool_mapsDistanceSmallAndLargeToExpectedAmounts`: verifies `scroll` with `distance = "small"` dispatches `amount = 0.28f` and `distance = "large"` dispatches `amount = 0.72f` to `DeviceController`.
  - `loopConfirmationApproval_clearsLoopHistorySoNextScrollIsAllowedImmediately`: verifies 9 consecutive `scroll` calls succeed without prompting, the 10th transitions to `AWAITING_CONFIRMATION`, approving it executes the 10th scroll and invokes `clearLoopHistory()`, and the 11th scroll executes immediately without re-prompting.

### Baseline `v1.0.0` Coverage Retained

1. **Coordinate Mapping (`CoordinateMapperTest`)**
   - Normalized `[0..1000]` clamping, portrait (`1080x2400`) & landscape (`2400x1080`) pixel projection and inverse mapping, grid round-trip accuracy (`±1` normalized unit), zero/negative/`1x1` display safety, inverted rectangle ordering, and `normalizedLengthToPixel` clamping.
2. **Credential & Log Redaction (`LogRedactorTest`)**
   - `maskApiKey` handling of null, blank, short (`<= 7`), and standard keys; URL query parameter redaction (`key`, `api_key`, `apikey`, `token`, `access_token`, `secret`, `auth`); header redaction (`Authorization: Bearer ...`, `x-goog-api-key: ...`); and standalone Google API key masking.
3. **Gemini Live Protocol (`GeminiLiveProtocolTest`)**
   - `buildSetupMessage` (`models/gemini-live-1`, `["AUDIO"]`, voice config, input/output transcription, session resumption handle, systemInstruction, all 12 `functionDeclarations`), `realtimeInput` (16 kHz PCM audio, JPEG video, text), `toolResponse`, and `parseServerMessage` (`setupComplete`, compound `serverContent` 24 kHz audio + transcription + `turnComplete`, `inputTranscription`, `interrupted`, multi-call `toolCall`, `toolCallCancellation`, `goAway`, `sessionResumptionUpdate`, and malformed/unknown JSON resilience).
4. **Safety, Privacy & Prompt-Injection Guardrails (`SafetyPolicyEngineTest`)**
   - Self-protection (`com.passiondrive.app`, Settings Accessibility tampering), sensitive app auto-pause (banking/wallets/password managers/2FA without falsely blocking `com.duolingo`), custom `protectedPackages`, high-risk confirmation gate (`isPassword`, OTP/PIN, credit card numbers, high-risk labels with zero-width/bidi obfuscation, direct `target_label`), 45/60s sliding-window rate limiter, stuck-loop guard, and prompt-injection Unicode sanitizer + password redaction.
5. **Offline Local Command Parser (`LocalCommandParserTest`)**
   - System navigation/panels, app launches, directional scroll, gestures, case/spacing-preserving `type`, visual annotations, `inspect`, `wait`, clamping, `toFunctionCall`, and unrecognized input handling.
6. **Session Orchestration Integration (`AgentSessionControllerTest`)**
   - Deterministic in-memory fakes + fake OkHttp `WebSocket.Factory` covering local offline mode, Gemini Live duplex streaming + barge-in audio flush, banking privacy auto-pause & auto-resume, `"Pay now"` confirmation approve/deny/`ToolCallCancellation`, `emergencyStop()` full teardown, and missing API key error state.

---

## Defects Found & Fixed During QA

### `v1.0.1` Verification
- **No regressions or new defects found**: All 58 unit/integration tests, `:app:lintDebug`, and `:app:compileReleaseKotlin` passed cleanly on the first verification run.

### Previously Caught & Fixed in `v1.0.0`
1. **Critical: Gemini Live session self-terminated immediately on start (`app/src/main/java/com/passiondrive/app/ai/AgentSessionController.kt`)** — Guarded `startGeminiLiveCollectors` with `observedCurrentAttempt` so stale `CLOSED`/`ERROR` `StateFlow` replays from pre-start `teardownInternal()` do not terminate newly started sessions.
2. **High: `target_label` tool parameter not inspected by high-risk tap gate (`app/src/main/java/com/passiondrive/app/security/SafetyPolicyEngine.kt`)** — Added `"target_label"` to `TAP_LABEL_ARG_KEYS`.
3. **Lint Error: `StartActivityAndCollapseDeprecated` (`app/src/main/java/com/passiondrive/app/platform/PassionQuickSettingsTile.kt`)** — Isolated pre-API 34 `startActivityAndCollapse(intent)` fallback into `startActivityAndCollapseLegacy(intent)` with `@SuppressLint("StartActivityAndCollapseDeprecated")`.

---

## Android Lint Summary

- **Report**: `app/build/reports/lint-results-debug.html`
- **Errors**: `0`
- **Warnings**: `25` (non-blocking advisories: `GradleDependency` version notices, `OldTargetApi`, `UnusedResources`, `UnusedAttribute` for API 31+ widget cell attributes, `ObsoleteSdkInt` on `mipmap-anydpi-v26`, `DataExtractionRules`, `SwitchIntDef`, `UseCompoundDrawables`, `ViewConstructor`, and `SetTextI18n`).
