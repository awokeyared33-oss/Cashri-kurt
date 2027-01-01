# Kurt & Jambo Cashier — Batch 7 Implementation Report

**Batch:** Batch 7 — Owner Pairing, Secure Connection, Business Verification & Offline Synchronization
**Date:** 2026-12-20
**Status:** Local Groundwork & Fail-Closed Sync Architecture Complete; Live Owner Pairing/Sync Blocked on External Owner Contracts (`KJ-BLK-001`)

---

## 1. Summary

Batch 7 implements the complete local, offline-first, fail-closed foundation for Owner pairing, business identity verification, encrypted pairing metadata storage, durable `sync_outbox` synchronization, validated catalog updates, and the upgraded **Sync** tab UI — without inventing any Owner API endpoints, QR pairing formats, authentication credentials, cryptographic keys, business IDs, sync protocols, or fiscal rules.

- **Room database version:** Unchanged at **v3** (zero unnecessary schema changes, zero migration risk).
- **New third-party dependencies:** **0**.
- **Network permission added:** **No** (no genuine Owner endpoint exists yet).
- **Batch 0–6 regressions:** **None** (all 79 pre-existing tests continue to pass alongside 17 new Batch 7 tests = **96/96** passing).

---

## 2. Files Added

| File | Purpose |
|---|---|
| `app/src/main/java/com/example/domain/sync/OwnerConnectionModels.kt` | Defines all 7 required `OwnerConnectionStatus` states (`NOT_CONNECTED`, `PAIRING_IN_PROGRESS`, `CONNECTED`, `AUTH_EXPIRED`, `CONNECTION_UNAVAILABLE`, `PAIRING_REJECTED`, `BUSINESS_VERIFICATION_FAILED`), `BusinessVerificationStatus`, `OwnerAuthStatus`, `OwnerPairingRecord` (redacted `toString()`), `SyncMetadataRecord`, `OwnerPairingSnapshot` (redacted `toString()`), `OwnerPairingGateway`, `FailClosedOwnerPairingGateway`, `BusinessIdentityVerifier`, and `OwnerConnectionStateTransitions`. |
| `app/src/main/java/com/example/domain/sync/OwnerSyncModels.kt` | Defines immutable `SaleSyncPayload` & `SaleSyncLineItemPayload` (built strictly from persisted `FinalizedSale` snapshots, integer minor units only), `SaleSyncAck` (`Accepted`, `DuplicateAccepted`, `Rejected`, `TransientFailure`, `AuthFailed`, `BusinessMismatch`), `CatalogSyncPayload`, `CatalogSyncResult`, `OwnerSyncTransport`, `UnavailableOwnerSyncTransport`, `SyncRetryPolicy` (bounded integer exponential backoff), `SyncCountsSnapshot`, `CatalogSyncDisplayState`, `SyncRunResult`, and `SyncStateTransitionGuard`. |
| `app/src/main/java/com/example/data/security/OwnerPairingStorage.kt` | Implements `OwnerPairingStorage`, `InMemoryOwnerPairingStorage`, and `KeystoreOwnerPairingStorage` (Android Keystore `AES/GCM/NoPadding`, 256-bit key alias `kj_owner_pairing_key_v1`, 128-bit GCM tag, prefs `kj_owner_pairing_prefs`). Zeroizes temporary plaintext byte arrays and fails closed (wipes ciphertext and returns empty state) on corruption or decrypt error. |
| `app/src/main/java/com/example/data/sync/OwnerSyncEngine.kt` | Implements `OwnerSyncCoordinator` and `RoomOwnerSyncCoordinator` with `Mutex` concurrency protection, stale `IN_PROGRESS` process-death recovery, fail-closed precondition enforcement, bounded FIFO outbox batching (`batchSize = 20`), bounded backoff retries, immutable sale payload transmission, atomic outcome persistence, and single-business-verified catalog upserts. |
| `app/src/main/java/com/example/ui/sync/SyncViewModel.kt` | Drives the Sync tab UI state from `OwnerSyncCoordinator`, keying state strictly by active session, recovering stale entries on init, observing real SQLite outbox counts, and exposing safe manual `Connect to Owner`, `Sync Now`, `Retry Failed`, and `Disconnect Owner` actions. |
| `app/src/main/java/com/example/ui/screens/SyncScreen.kt` | Replaces the placeholder `SyncFoundationScreen` inside `KJDestination.ROUTE_SYNC` using the locked Kurt & Jambo visual identity (`KJColors`, `Manrope`/`Inter`, `KJInfoCard`, `KJPrimaryButton`, `KJSecondaryButton`, `KJDangerOutlineButton`, `KJStatusIndicator`). Preserves `testTag("screen_sync")` and displays honest status, counts, `"Never synced"`, contract-unavailable notice, and pairing info dialog. |
| `app/src/test/java/com/example/KJBatch7OwnerSyncAndPairingTest.kt` | 17 Robolectric/JVM unit, Room, concurrency, security, and Compose UI tests (`@Config(sdk = [36])`). |

---

## 3. Files Modified

| File | Change |
|---|---|
| `app/src/main/java/com/example/data/local/SaleDao.kt` | Added `OutboxCountsRow` projection and business-scoped outbox operations: `observeOutboxCounts`, `getOutboxEntryById`, `getClaimableOutboxEntries`, `getRetryableFailedOutboxEntries`, `getStaleInProgressOutboxEntries`, `updateOutboxState`, `updateSaleSyncState`, atomic `recoverStaleInProgressEntries`, atomic `claimOutboxEntryForUpload`, atomic `applySaleSyncOutcome`, and `requeueFailedOutboxEntries`. |
| `app/src/main/java/com/example/ui/navigation/KJAppShell.kt` | Added `EmptyOwnerSyncCoordinator` fail-closed default (preserving 0-arg `KJAppShell()` test compatibility), added optional `ownerSyncCoordinator` parameter to `KJAppRoot` and `KJAppShell`, and replaced `SyncFoundationScreen` in `ROUTE_SYNC` with `SyncScreen`. |
| `app/src/main/java/com/example/MainActivity.kt` | Wired `KeystoreOwnerPairingStorage`, `FailClosedOwnerPairingGateway`, `UnavailableOwnerSyncTransport`, and `RoomOwnerSyncCoordinator` into `KJAppRoot`. |
| `app/src/main/res/values/strings.xml` | Added Batch 7 Sync UI, pairing dialog, and disconnect dialog strings; updated `tx_detail_sync_pending_note` to reflect honest offline outbox status. |

---

## 4. Key Architectural & Operational Guarantees

1. **Implemented & Tested:**
   - All 7 Owner connection states and deterministic transition guards.
   - Strict single-business isolation across session, stored pairing, outgoing sales, and incoming catalog updates.
   - `DEBUG_PREVIEW` sessions and `BLOCKED_DEBUG_PREVIEW` sales strictly blocked from pairing and sync.
   - AES-256-GCM Keystore-backed pairing metadata storage with fail-closed corruption wipe.
   - Mutex-serialized manual sync runs preventing concurrent duplicate uploads.
   - Process-death recovery resetting stale `IN_PROGRESS` rows to `PENDING` without altering totals or `saleStatus`.
   - Bounded integer exponential backoff (`maxAttempts = 5`, base 30s, cap 15m); zero background polling.
   - `Accepted` and `DuplicateAccepted` map atomically to `ACCEPTED_BY_OWNER` / `SYNCED`; `TransientFailure` maps to `PENDING_OWNER_SYNC` / `FAILED` (retryable); `Rejected` maps to `REJECTED_BY_OWNER` / `FAILED` (excluded from retry); `AuthFailed` and `BusinessMismatch` halt the batch immediately without stranding remaining sales.
   - Catalog sync rejects entire payload on any cross-business mismatch and never modifies historical `sales`/`sale_items`/`payments` snapshots.
   - Upgraded Sync tab displays honest unconfigured states, `"Never synced"`, real SQLite counts, and disables unsupported actions.

2. **Not Implemented / Blocked by Missing Owner Contracts (`KJ-BLK-001`):**
   - Live Owner QR/code pairing format and handshake endpoint.
   - Live Owner authentication/token exchange, refresh, and TLS pinning.
   - Signed business identity verification response format.
   - HTTP/API sale upload transport and server response codes.
   - Live Owner catalog delta/pagination/tombstone transport.
   - Authoritative Owner tax, rounding, discount authorization, and receipt numbering rules.

3. **Requires Real-Device Verification:**
   - Hardware-backed `AndroidKeyStore` encryption/decryption round-trip across app restarts on Android 7.0+ (API 24+).
   - Real network interruption / airplane mode transitions once live transport is connected.
   - Memory and scrolling smoothness on 2 GB RAM physical cashier devices.
   - Visual verification via streaming emulator / physical device.

---

## 5. Build & Artifact Verification

- `:app:testDebugUnitTest --rerun --console=plain`: **96/96 passed** (0 failures, 0 errors, 0 skipped).
- `:app:assembleDebug`: **PASSED** (`app/build/outputs/apk/debug/app-debug.apk`, `27,050,534` bytes / `26 MB`).
- `:app:compileReleaseKotlin` & `:app:compileReleaseJavaWithJavac`: **PASSED**.
- `:app:lintDebug`: **0 errors** in all Batch 7 files (8 pre-existing errors in earlier `CartScreen.kt`, `SalesScreen.kt`, and `KJAppShell.kt` unused `Scaffold` padding; 2 minor `UseKtx` style warnings in `OwnerPairingStorage.kt`).
- `:app:packageRelease`: Remains blocked externally because `/app/applet/my-upload-key.jks` is absent (`KJ-CFG-004`). Signing configuration was not modified.
