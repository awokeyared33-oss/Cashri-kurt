# Kurt & Jambo Cashier — Batch 7 Test Report

**Batch:** Batch 7 — Owner Pairing, Secure Connection, Business Verification & Offline Synchronization
**Date:** 2026-12-20
**Command:** `./gradlew :app:testDebugUnitTest --rerun --console=plain`
**Result:** **96/96 PASSED** (0 failures, 0 errors, 0 skipped)

---

## 1. Test Suite Breakdown

| Test Suite | Tests | Skipped | Failures | Errors |
|---|---:|---:|---:|---:|
| `ExampleRobolectricTest` | 1 | 0 | 0 | 0 |
| `ExampleUnitTest` | 1 | 0 | 0 | 0 |
| `KJBatch1NavigationTest` | 3 | 0 | 0 | 0 |
| `KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 |
| `KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 |
| `KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 |
| `KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 |
| `KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 |
| `KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 |
| `KJBatch7OwnerSyncAndPairingTest` | **17** | **0** | **0** | **0** |
| `KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 |
| **Total** | **96** | **0** | **0** | **0** |

---

## 2. Batch 7 Test Coverage Matrix (`KJBatch7OwnerSyncAndPairingTest`)

All tests run on Robolectric pinned to `@Config(sdk = [36])` with an in-memory Room v3 database.

| # | Test Method | Coverage Verified |
|---|---|---|
| 1 | `businessIdentityVerifier_enforcesStrictIsolationAndAllFailureStates` | Unauthenticated, debug preview, expired session, blank business ID, unpaired, revoked pairing, expired pairing, unverified pairing, cross-business mismatch, verified happy path |
| 2 | `pairingStateTransitions_supportAllSevenRequiredStates` | Verifies all 7 `OwnerConnectionStatus` values and allowed/disallowed state transitions |
| 3 | `failClosedDefaults_reportUnavailableWithoutTouchingOutboxOrTimestamp` | `FailClosedOwnerPairingGateway` & `UnavailableOwnerSyncTransport` return `Unavailable`, leave `sync_outbox` `PENDING` with `attemptCount = 0`, and keep `lastSuccessfulSyncEpochMs = null` |
| 4 | `pairingGateway_rejectsMismatchedBusinessAndStoresVerifiedPairing` | Rejects cross-business pairing response; stores verified matching pairing; confirms `toString()` omits `connectionToken` |
| 5 | `syncNow_handlesAcceptedAndDuplicateAcceptedWithoutAlteringTotals` | Both `Accepted` and `DuplicateAccepted` transition to `ACCEPTED_BY_OWNER` / `SYNCED` while preserving `grandTotalMinor`; updates `lastSuccessfulSyncEpochMs` and outbox counts |
| 6 | `syncNow_partialFailureAndPermanentRejectionKeepSalesSafe` | Mix of `Accepted`, `TransientFailure`, and `Rejected`; preserves all sales; does NOT advance `lastSuccessfulSyncEpochMs`; excludes `REJECTED_BY_OWNER` from retryable queue |
| 7 | `retryPolicy_enforcesBoundedExponentialBackoffAndMaxAttempts` | Integer shift backoff progression and cap (no overflow); blocks immediate retry before backoff elapses; succeeds after backoff window; stops at `maxAttempts` |
| 8 | `syncNow_authFailureStopsBatchAndFlagsPairingExpired` | `AuthFailed` stops batch after first failure, leaves remaining sales `PENDING`, and marks stored pairing expired |
| 9 | `processDeathRecovery_resetsStaleInProgressWithoutMutatingSale` | `recoverStaleEntries` resets stranded `IN_PROGRESS` entry and sale back to `PENDING` without altering `grandTotalMinor` or `attemptCount` |
| 10 | `concurrentSyncCalls_preventDuplicateUploadsViaMutex` | Second concurrent `syncNow` returns `AlreadyRunning` via `Mutex`; sale uploaded exactly once |
| 11 | `debugPreviewSales_areStrictlyBlockedFromSyncAndPairing` | `DEBUG_PREVIEW` rejected for pairing and sync; `BLOCKED_DEBUG_PREVIEW` rows never claimable even under an Owner session; `blockedDebugCount` tracked separately |
| 12 | `catalogSync_updatesProductsWhilePreservingImmutableHistoricalSaleSnapshots` | Passes `sinceEpochMs`, updates live `products`/`product_categories`, leaves finalized historical sale name and price untouched |
| 13 | `catalogSync_rejectsCrossBusinessPayloadAndMarksVerificationFailed` | Rejects entire catalog payload when a single product carries a foreign `businessId`; sets pairing `verificationStatus = MISMATCH_FAILED` |
| 14 | `crossBusinessOutboxCounts_areStrictlyIsolated` | `observeOutboxCounts` isolates pending sales strictly per `businessId` |
| 15 | `keystoreOwnerPairingStorage_failsClosedOnCorruptedCiphertext` | Corrupted IV/ciphertext wiped safely and returns empty `OwnerPairingSnapshot` |
| 16 | `syncScreen_showsHonestUnconfiguredStateAndDisablesUnsupportedActions` | Renders `screen_sync`, `"Never synced"`, disables `Sync Now` & `Retry Failed` when unconfigured, enables honest `Connect to Owner` trigger |
| 17 | `syncScreen_pairingDialogShowsHonestMissingContractNotice` | Pairing dialog explains missing Owner contract clearly with `Understood` dismissal |

---

## 3. Build, Compile & Lint Checks

| Check | Command / Tool | Result |
|---|---|---|
| Full Debug Unit Tests | `./gradlew :app:testDebugUnitTest --rerun --console=plain` | **PASSED** (96/96) |
| Debug APK Assembly | `./gradlew :app:assembleDebug` | **PASSED** (`27,050,534` bytes / `26 MB`) |
| Release Kotlin & Java Compile | `./gradlew :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac` | **PASSED** |
| Android Lint (Debug) | `./gradlew :app:lintDebug` | **0 errors** in Batch 7 files (8 pre-existing errors in earlier `CartScreen.kt`, `SalesScreen.kt`, `KJAppShell.kt`; 2 `UseKtx` style warnings in `OwnerPairingStorage.kt`) |
| Signed Release APK | `:app:packageRelease` | **Blocked externally** — `/app/applet/my-upload-key.jks` absent (`KJ-CFG-004`) |

---

## 4. Not Covered by JVM Tests (Requires Real Hardware / Live Contracts)

- Real hardware-backed `AndroidKeyStore` AES-256-GCM key generation and decryption across OS restarts (API 24–36).
- Real HTTP/TLS networking, certificate pinning, server-side idempotency, and intermittent cellular/Wi-Fi failover (blocked by `KJ-BLK-001`).
- Live emulator/device visual rendering, TalkBack focus order, and 2 GB RAM device profiling (no emulator/ADB in cloud build environment).
