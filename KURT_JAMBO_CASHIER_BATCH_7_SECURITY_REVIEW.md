# Kurt & Jambo Cashier — Batch 7 Security Review

**Batch:** Batch 7 — Owner Pairing, Secure Connection, Business Verification & Offline Synchronization
**Date:** 2026-12-20
**Scope:** New and modified Batch 7 files (`domain/sync/*`, `data/security/OwnerPairingStorage.kt`, `data/sync/OwnerSyncEngine.kt`, `data/local/SaleDao.kt`, `ui/sync/SyncViewModel.kt`, `ui/screens/SyncScreen.kt`, `ui/navigation/KJAppShell.kt`, `MainActivity.kt`)

---

## 1. Static Scan Findings

Command executed across all new Batch 7 production source files:
```text
grep -rnIE 'Float|Double|java\.time|java\.util\.Base64|Log\.|println|http://|https://|apiKey|password' ...
```
- **Result:** Clean — only a KDoc comment in `OwnerPairingStorage.kt` noting that cashier PINs and passwords are never stored.
- **Zero** hardcoded URLs, endpoints, API keys, credentials, signing keys, or QR formats.
- **Zero** `Float`/`Double` monetary arithmetic (minor units `Long` exclusively).
- **Zero** `Log.*` or `println` calls that could expose tokens, payloads, or business identifiers.
- **Zero** `java.time.*` or `java.util.Base64` calls (API 24+ safe).

---

## 2. Security Controls Verified

| Control | Implementation | Verification |
|---|---|---|
| **Fail-Closed Pairing & Sync** | `FailClosedOwnerPairingGateway` and `UnavailableOwnerSyncTransport` are wired by default in `MainActivity.kt` and `KJAppShell.kt`. No fake connection, sync, or Owner acknowledgment can occur. | Unit test + UI test |
| **Single-Business Isolation** | `BusinessIdentityVerifier` validates exact non-blank match between active session `businessId`, stored pairing `businessId`, and every outgoing sale / incoming catalog record. All `SaleDao` outbox queries require `businessId`. | Unit tests (`businessIdentityVerifier_enforcesStrictIsolationAndAllFailureStates`, `catalogSync_rejectsCrossBusinessPayloadAndMarksVerificationFailed`, `crossBusinessOutboxCounts_areStrictlyIsolated`) |
| **Debug Preview Segregation** | `DEBUG_PREVIEW` sessions cannot pair or sync; SQLite queries exclude `BLOCKED_DEBUG_PREVIEW`; `SyncStateTransitionGuard` forbids transitioning `BLOCKED_DEBUG_PREVIEW` to `SYNCED` or `IN_PROGRESS`. | Unit test (`debugPreviewSales_areStrictlyBlockedFromSyncAndPairing`) |
| **Encrypted Storage at Rest** | `KeystoreOwnerPairingStorage` encrypts pairing metadata, optional connection token, and sync metadata with Android Keystore `AES/GCM/NoPadding` (256-bit key alias `kj_owner_pairing_key_v1`, 128-bit GCM tag). Plaintext byte arrays are zeroized in `finally`. Corrupted/tampered data is wiped and fails closed. | Unit test (`keystoreOwnerPairingStorage_failsClosedOnCorruptedCiphertext`) |
| **Redacted Logging / `toString()`** | `OwnerPairingRecord.toString()` truncates `pairedBusinessId` and omits sensitive identifiers; `OwnerPairingSnapshot.toString()` replaces `connectionToken` with boolean presence flag. | Code review + unit test |
| **Parameterized SQL Queries** | All Room queries added to `SaleDao.kt` use bound parameters (`:businessId`, `:outboxId`, `:saleId`, `:maxAttempts`, `:limit`). Zero string-concatenated SQL. | Code review + Room compile check |
| **Idempotency & Concurrency** | `Mutex.tryLock()` prevents concurrent duplicate sync runs; existing Batch 5 `idempotencyKey` is transmitted verbatim; `claimOutboxEntryForUpload` verifies status atomically inside a Room `@Transaction`; `DuplicateAccepted` marks sale `SYNCED` cleanly. | Unit tests (`concurrentSyncCalls_preventDuplicateUploadsViaMutex`, `syncNow_handlesAcceptedAndDuplicateAcceptedWithoutAlteringTotals`) |
| **Snapshot Immutability** | Outgoing sync payloads read finalized `sales`, `sale_items`, and `payments` snapshots without modification. `applySaleSyncOutcome` updates status columns only. Catalog sync updates `product_categories`/`products` only. | Unit tests (`catalogSync_updatesProductsWhilePreservingImmutableHistoricalSaleSnapshots`, `processDeathRecovery_resetsStaleInProgressWithoutMutatingSale`) |
| **Least-Privilege Manifest** | `AndroidManifest.xml` was not broadened; no `INTERNET` or camera/QR permissions were added while no real Owner contract exists. | Manifest review |

---

## 3. Residual Risks & External Dependencies

1. **Owner Integration Security Contract (`KJ-BLK-001`):** Before enabling live network sync, the separate Owner app project must define: TLS 1.2+/1.3 requirements and certificate pinning, signed pairing token format and replay protection, token expiration/refresh/revocation, server-side authorization checks per `businessId`, and rate limiting.
2. **Hardware Keystore Verification:** Automated Robolectric tests verify fail-closed corruption handling; real hardware-backed `AndroidKeyStore` key persistence, lock-screen state, and backup-exclusion behavior should be confirmed on a physical Android 7.0+ device.
3. **Upload Signing Key (`KJ-CFG-004`):** Release APK signing requires `/app/applet/my-upload-key.jks`, which is intentionally absent from this build container.
4. **Pre-existing Lint Items:** 8 pre-existing lint errors exist in earlier batches (`CartScreen.kt`, `SalesScreen.kt`, `KJAppShell.kt`) and 2 minor `UseKtx` style warnings exist in `OwnerPairingStorage.kt`. None represent runtime security vulnerabilities in Batch 7.
