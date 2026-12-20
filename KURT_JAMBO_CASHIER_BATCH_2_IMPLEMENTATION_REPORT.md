# Kurt & Jambo Cashier — Batch 2 Implementation Report

**Batch:** Batch 2 — Premium Login Screen, Cashier Authentication & Session Management  
**Date:** 2026-12-20  
**Build Result:** `compile_applet` succeeded (`BUILD SUCCESSFUL`).  
**Test Result:** `./gradlew :app:testDebugUnitTest --rerun --console=plain` succeeded (`BUILD SUCCESSFUL`, 13/13 unit & Robolectric tests passed).

---

## 1. Files Created

| File | Purpose |
| --- | --- |
| `app/src/main/java/com/example/domain/auth/AuthModels.kt` | `CashierSession`, `SessionSource`, `SessionState`, `SessionPolicy`, `UnspecifiedOwnerSessionPolicy`, `AuthResult`, `LoginConnectionState`, `LoginValidationError` (zero PIN fields) |
| `app/src/main/java/com/example/data/security/PinHashVerifier.kt` | Salted PBKDF2-HMAC-SHA256 hashing (120,000 iterations), constant-time digest comparison, buffer zeroing, pure-Kotlin hex encoding (API 24+ safe) |
| `app/src/main/java/com/example/data/security/SessionStorage.kt` | `SessionStorage` interface, `KeystoreSessionStorage` (Android Keystore AES-256-GCM encrypted prefs, fail-closed corruption wipe), `InMemorySessionStorage` (for deterministic tests) |
| `app/src/main/java/com/example/data/auth/CashierAuthRepository.kt` | `CashierAuthRepository` interface, `LoginInputValidator`, and `FailClosedOwnerAuthRepository` (honest `AuthUnavailable` awaiting Owner contract) |
| `app/src/main/java/com/example/data/auth/SessionManager.kt` | `StateFlow<SessionState>` manager handling restore, expiry checks, invalidation, logout wipe, and `BuildConfig.DEBUG`-gated preview access |
| `app/src/main/java/com/example/ui/auth/LoginViewModel.kt` | MVVM ViewModel with input validation, masked PIN toggle, loading state, buffer clearing, and redacted `toString()` |
| `app/src/main/java/com/example/ui/components/KJLoginBackgroundShape.kt` | Custom Canvas asymmetrical blue organic curved-zigzag panel reproducing the approved Kurt & Jambo login reference |
| `app/src/main/java/com/example/ui/components/KJConfirmationDialog.kt` | Reusable rounded Kurt & Jambo confirmation dialog (used for Logout confirmation) |
| `app/src/main/java/com/example/ui/screens/LoginScreen.kt` | Approved blue-and-white login UI with all validation, loading, error, session-notice, connection, and debug-only states |
| `app/src/test/java/com/example/KJBatch2AuthAndLoginTest.kt` | 8 JVM + Robolectric tests covering validation, PIN hashing, fail-closed auth, loading/PIN redaction, persistence/expiry/restart, release gating, protected navigation, and logout |

## 2. Files Modified

- `app/src/main/java/com/example/ui/navigation/KJAppShell.kt` — Added `KJAppRoot(sessionManager)` enforcing the authentication gate so protected tabs never compose prior to authentication; wired logout callback to `ProfileFoundationScreen` and `activeSession` to `SyncFoundationScreen`.
- `app/src/main/java/com/example/ui/screens/FoundationScreens.kt` — Surfaced real active session info on Profile (including honest `Debug Preview • Not Production` warning badge when in debug preview mode) and added `Logout` action with `KJConfirmationDialog`.
- `app/src/main/java/com/example/MainActivity.kt` — Initialized `SessionManager` with `FailClosedOwnerAuthRepository` and `KeystoreSessionStorage`; called `restoreSession()` on start and `verifyActiveSession()` on resume.
- `app/src/main/res/values/strings.xml` — Added Batch 2 login, validation, auth error, session notice, debug preview, and logout string resources.
- `app/src/main/res/xml/backup_rules.xml` & `app/src/main/res/xml/data_extraction_rules.xml` — Excluded `kj_secure_session_prefs.xml` from Android Auto Backup, cloud backup, and device transfer.

## 3. Approved Login Design Implementation

- **Upper White Section:** Centered `KJBrandLogo`, `Kurt & Jambo` wordmark, and `Restaurant` subtitle on clean white surface.
- **Main Blue Organic Curved-Zigzag Section (`KJLoginWavePanel`):** Full-width `#173A8A` panel drawn via custom cubic-Bezier `Canvas` paths creating asymmetrical sweeping wave crests and curved zigzag transitions on both top and bottom edges, with a subtle `#3159B7` translucent depth layer and faint utensil watermark on the right edge.
- **Login Content:** `Kurt & Jambo`, `CASHIER`, `Welcome Back!`, `Sign in to continue`, rounded white `Cashier ID` input with user icon, rounded white masked `PIN` input with lock icon + `48dp` show/hide toggle, `#3159B7` rounded `Login →` CTA with inline loading spinner, and honest connection status indicator (`Owner auth not configured` amber dot until real Owner pairing is wired).
- **Bottom White Footer:** App version (`BuildConfig.VERSION_NAME`), business identification, subtle fail-closed security notice, and discreet `Dev Preview Access (Debug Only)` button visible strictly when `BuildConfig.DEBUG` is true.
- **Small-screen & keyboard resilience:** Scrollable layout with `imePadding()` and `systemBars` insets prevents clipping on compact phones and when the numeric keyboard opens.

## 4. Security & Authentication Decisions

- **No fabricated Owner auth:** Because Owner integration contracts remain absent, `FailClosedOwnerAuthRepository` strictly fails closed (`AuthResult.AuthUnavailable`) and never accepts arbitrary IDs/PINs or creates fake production cashiers.
- **Zero plaintext PIN exposure:** `PinHashVerifier` uses salted PBKDF2-HMAC-SHA256 with constant-time comparison and zeroes out char/byte arrays; `LoginViewModel` drops raw `pin` string from state during submission and redacts `toString()`; no PIN is ever saved, logged, or placed in error messages or `SavedStateHandle`.
- **Encrypted local session storage:** `KeystoreSessionStorage` encrypts session metadata using Android Keystore AES-256-GCM and excludes it from cloud backups; corrupted records wipe cleanly and fail closed.
- **Configurable session policy:** `SessionPolicy` defaults to `UnspecifiedOwnerSessionPolicy` (`null` max duration — no invented token TTL). When a policy or contract `expiresAtEpochMs` is supplied, `SessionManager` enforces expiration on startup and foreground resume.
- **Strict debug-only preview isolation:** Debug preview sessions are blocked both in UI (`BuildConfig.DEBUG`) and inside `SessionManager` (`!isDebugBuild`), rejected on restart in release builds, clearly labeled as non-production, and return `canAuthorizeOwnerSync = false`.
- **No new permissions or dependencies added.**

## 5. Build & Test Results

- **`compile_applet`:** Passed (`Build succeeded - the applet is compiled`).
- **`./gradlew :app:testDebugUnitTest --rerun --console=plain`:** Passed (`BUILD SUCCESSFUL in 20s`, **13/13 tests completed, 0 failures**).
  - Covers: `ExampleUnitTest` (1), `ExampleRobolectricTest` (1), `KJBatch1NavigationTest` (3), and `KJBatch2AuthAndLoginTest` (8).
  - Fixed during verification: replaced `java.util.Base64` (API 26+) with pure-Kotlin hex encoding in `PinHashVerifier` for full `minSdk 24` compatibility; aligned `StandardTestDispatcher` scheduling and compact-viewport scrolling inside `KJBatch2AuthAndLoginTest`.
- **Emulator Visual Verification:** No Android Emulator/ADB exists in this cloud build container; live visual verification occurs in the user's streaming emulator preview.

## 6. Missing External Contracts & Remaining Work

- Real Owner authentication endpoint, pairing/handshake protocol, signed cashier role claims, and official session expiry TTL remain blocked on Kurt & Jambo Owner handover documentation.
- **Next batch:** Batch 3 — Sales / Home Screen, Local Room Product Catalog & Food Photography (awaiting confirmation).

## 7. Focused Visual Refinement — Expanded Blue Wave Panel Height

**Date:** 2026-12-20  
**Scope:** Visual-only refinement of `KJLoginWavePanel.kt` and `LoginScreen.kt` (no changes to authentication, session management, security, navigation, database, or unrelated screens).

### Changes Applied
- Wrapped `LoginScreen` inside `BoxWithConstraints` to calculate proportional responsive heights from available space (`upperMinHeight = 19%`, `waveMinHeight = 64%`, `footerMinHeight = 14%`, safely clamped for short devices with `verticalScroll` preserved).
- Refined `KJLoginWavePanel` with bounded organic wave amplitude (`waveAmp = (h * 0.088f).coerceIn(26.dp, 48.dp)`) and centered content alignment so the asymmetric curved-zigzag silhouette stays crisp across tall screens without over-stretching.
- Tightened compact-height (`< 640dp`) internal vertical padding (`top = 34.dp, bottom = 32.dp`) while keeping balanced breathing room (`56.dp`) on 6-inch+ displays. Logo, text sizes, inputs, and buttons were kept unchanged.
- Added `KJLoginPanelProportionTest.kt` using real Robolectric screen-size qualifiers.

### Measured Proportions (`:app:testDebugUnitTest --rerun --console=plain`)
| Device Class | Viewport | Upper White | Blue Wave Panel | White Footer | Panel Share |
| --- | --- | --- | --- | --- | --- |
| 4.5-inch | `320×568dp` | `112.0dp` | `416.7dp` | `63.3dp` | `73.4%` (scrolls ~24dp, zero clipping) |
| 5-inch | `360×640dp` | `106.0dp` | `442.0dp` | `73.5dp` | `69.1%` (fits cleanly) |
| 6-inch | `393×852dp` | `142.0dp` | `545.3dp` | `103.3dp` | `64.0%` (fits cleanly) |
| Larger phone | `412×915dp` | `148.0dp` | `585.7dp` | `112.0dp` | `64.0%` (fits cleanly) |

### Verification & Lightweight Check
- **`compile_applet`:** Succeeded.
- **`./gradlew :app:testDebugUnitTest :app:assembleDebug --rerun --console=plain`:** Succeeded (**17/17 tests passed**, including 4 multi-size proportion checks).
- **Actual Debug APK Size:** `27M` (`app/build/outputs/apk/debug/app-debug.apk`, unminified debug build; still includes unused template `firebase-ai`/`appcheck` dependencies tracked under `KJ-CFG-003`). Zero new dependencies, images, or animations added.
- **Startup / RAM / CPU Benchmarks:** Not measurable in this headless cloud build container (no emulator/ADB/device profiler available; zero invented figures).
- **Emulator Visual Inspection:** Not performed in this container — please inspect the updated login screen in your streaming emulator preview.
