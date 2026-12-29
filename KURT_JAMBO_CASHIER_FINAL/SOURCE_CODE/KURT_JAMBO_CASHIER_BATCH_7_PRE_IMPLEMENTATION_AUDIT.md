# Kurt & Jambo Cashier — Batch 7 Pre-Implementation Audit

**Batch:** Batch 7 — Owner Pairing, Secure Connection, Business Verification & Offline Synchronization
**Date:** 2026-12-20
**Status:** Pre-Implementation Inspection Complete (No Source Code Modified Yet)

---

## 1. Existing Architecture Summary

The application is a single-module native Android app (Kotlin, Jetpack Compose, Material 3, Room v3, `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`) designed for lightweight cashier tablets and phones (2 GB RAM target).

| Layer | Key Files | Role |
|---|---|---|
| **Domain** | `domain/auth/AuthModels.kt`, `domain/catalog/CatalogModels.kt`, `domain/cart/*`, `domain/finance/FinancialEngine.kt`, `domain/payment/PaymentAndSaleModels.kt`, `domain/receipt/ReceiptModels.kt`, `domain/history/TransactionHistoryModels.kt` | Pure Kotlin models, minor-unit integer financial engine, state-transition guards, receipt snapshot builder, history filter/date range resolver |
| **Security & Auth** | `data/security/PinHashVerifier.kt`, `data/security/SessionStorage.kt`, `data/auth/CashierAuthRepository.kt`, `data/auth/SessionManager.kt` | PBKDF2-HMAC-SHA256 PIN hashing (120,000 iterations, constant-time compare), Android Keystore AES-256-GCM encrypted session storage (`kj_secure_session_prefs`), fail-closed session manager with `OWNER_AUTHENTICATED` vs `DEBUG_PREVIEW` isolation |
| **Persistence (Room v3)** | `data/local/KurtJamboDatabase.kt`, `CatalogEntities.kt`, `CatalogDao.kt`, `CartEntities.kt`, `CartDao.kt`, `SaleEntities.kt`, `SaleDao.kt`, `CatalogRepository.kt` | Offline-first SQLite database with explicit migrations (`v1 -> v2 -> v3`), atomic sale finalization transaction, business-scoped catalog and cart tables, immutable finalized sale snapshots, and durable `sync_outbox` table |
| **Sale Finalization & History** | `data/payment/SaleFinalizerRepository.kt`, `data/history/TransactionHistoryRepository.kt` | Mutex-serialized, idempotent cash checkout persisting `sales`, `sale_items`, `payments`, `local_sale_records`, `sync_outbox`, and clearing active cart atomically; read-only paginated transaction history and receipt re-preview |
| **UI & Navigation** | `MainActivity.kt`, `ui/navigation/KJAppShell.kt`, `KJDestination.kt`, `ui/screens/FoundationScreens.kt` (placeholder `SyncFoundationScreen`), `SalesScreen.kt`, `CartScreen.kt`, `CheckoutScreen.kt`, `SaleSuccessScreen.kt`, `TransactionHistoryScreen.kt`, `TransactionDetailsScreen.kt` | 5-tab bottom navigation (`Sales`, `Cart`, `Orders`, `Sync`, `Profile`), locked Kurt & Jambo blue-and-white visual system, Inter/Manrope typography, `testTag` hooks on primary elements |

---

## 2. Existing Offline Capabilities

- **Catalog browsing & search:** Works fully offline against Room `product_categories` and `products` (scoped strictly by `businessId`).
- **Cart management:** Works fully offline against Room `cart_headers` and `cart_items`, persisting across process death.
- **Cash sale finalization:** Works fully offline via `RoomSaleRepository.finalizeCashSale(...)` with integer minor-unit arithmetic (`FinancialEngine`), strict `CashTenderValidator`, mutex serialization, and unique `idempotencyKey`.
- **Immutable receipts & history:** Works fully offline. Historical `sales`, `sale_items`, and `payments` store price, name, category, option, tax, discount, and rounding snapshots so subsequent catalog edits cannot rewrite history.
- **Debug preview isolation:** Development preview sessions (`DEBUG_PREVIEW`) mark finalized sales with `saleStatus = COMPLETED_LOCAL` and `syncStatus = BLOCKED_DEBUG_PREVIEW`. They are blocked from Owner sync and separated from production history totals by default.
- **Session persistence:** Restores safely from Keystore AES-256-GCM encrypted preferences, failing closed if ciphertext is corrupted or session expired.

---

## 3. Existing Synchronization Infrastructure

- **`sync_outbox` table (`SaleEntities.kt`, Room v3):**
  - Columns: `outboxId` (PK), `businessId`, `entityType`, `entityId`, `idempotencyKey` (unique index), `operationType`, `payloadSummary`, `status`, `attemptCount`, `createdAtEpochMs`, `updatedAtEpochMs`.
  - Indexed on `(businessId, status, createdAtEpochMs)`.
  - Written atomically alongside `sales`, `sale_items`, `payments`, and `local_sale_records` inside `SaleDao.finalizeSaleAtomically(...)`.
- **`sales` table sync columns:**
  - `saleStatus`: `COMPLETED_LOCAL`, `PENDING_OWNER_SYNC`, `ACCEPTED_BY_OWNER`, `REJECTED_BY_OWNER` (plus pre-finalized / failed-persistence states excluded from history & sync).
  - `syncStatus`: `PENDING`, `IN_PROGRESS`, `SYNCED`, `FAILED`, `BLOCKED_DEBUG_PREVIEW`.
  - Indexed on `(businessId, syncStatus)`.
- **`SaleStateTransitions` (`PaymentAndSaleModels.kt`):**
  - Already permits `PENDING_OWNER_SYNC -> ACCEPTED_BY_OWNER | REJECTED_BY_OWNER`, and forbids reversing `ACCEPTED_BY_OWNER` or `REJECTED_BY_OWNER`.
- **`OwnerCatalogGateway` (`CatalogRepository.kt`):**
  - Currently implemented only by `DisconnectedOwnerCatalogGateway`, returning `CatalogSyncStatus.OWNER_DISCONNECTED`.
- **Sync Tab UI (`FoundationScreens.kt` -> `SyncFoundationScreen`):**
  - Placeholder card stating `Disconnected • Contract Pending` and `Scheduled Next Batch`.

---

## 4. Existing Owner Integration Contracts

A repository-wide search across `app/src/main` confirmed:

- **Zero** Owner backend URLs, HTTP/HTTPS endpoints, or WebSocket endpoints.
- **Zero** QR pairing payload specifications or pairing code formats.
- **Zero** Owner authentication/token exchange protocols or certificate pinning configurations.
- **Zero** cryptographic public keys or signing keys from the Owner app.
- **Zero** authoritative business identity verification endpoints.
- **Zero** Owner catalog delta/version sync schemas or conflict-resolution rules.
- **Zero** Owner tax, rounding, discount-authorization, or receipt-numbering contracts.

No external network client dependency (Retrofit/OkHttp/Ktor) is currently configured, and `AndroidManifest.xml` does not request `INTERNET` permission.

---

## 5. Missing Integration Requirements (External Blockers)

The following contracts **must be supplied by the separate Owner application project** before live network pairing or synchronization can be enabled (`KJ-BLK-001`):

1. **Pairing transport & format:** QR/code schema, expiration rules, and handshake endpoint.
2. **Owner & device authentication:** Credential exchange, token lifetime, refresh mechanism, revocation semantics, and TLS pinning requirements.
3. **Business verification contract:** Authoritative signed business profile / business ID verification payload.
4. **Sale upload API contract:** Endpoint, JSON/protobuf schema, idempotency header/key contract, batch limits, and acceptance/duplicate/rejection error codes.
5. **Catalog synchronization contract:** Pull/delta API schema, pagination, tombstone/deactivation handling, modifier schema, and stock semantics.
6. **Fiscal & business rules:** Tax rates/modes, rounding modes, discount authorization rules, and authoritative receipt numbering sequence.

Per strict project rules, **none of these are invented, mocked, or simulated** in Batch 7.

---

## 6. Security Risks & Mitigations

| Risk | Mitigation in Batch 7 |
|---|---|
| Fake/misleading connection or sync status | Default `FailClosedOwnerPairingGateway` and `UnavailableOwnerSyncTransport` strictly report unconfigured/unavailable status. Zero fake endpoints, fake tokens, or fabricated sync timestamps. |
| Cross-business data leakage or mixing | `BusinessIdentityVerifier` enforces exact non-blank match between active session `businessId`, paired `businessId`, and every outgoing sale / incoming catalog item. All DAO queries remain strictly scoped by `businessId`. |
| Debug preview sales uploaded to Owner | `canAuthorizeOwnerSync` blocks `DEBUG_PREVIEW` sessions; SQL queries exclude `BLOCKED_DEBUG_PREVIEW`; `SyncStateTransitionGuard` forbids transitioning `BLOCKED_DEBUG_PREVIEW` to `IN_PROGRESS` or `SYNCED`. |
| Plaintext storage of pairing metadata/tokens | `KeystoreOwnerPairingStorage` mirrors `KeystoreSessionStorage` using Android Keystore `AES/GCM/NoPadding` (256-bit, dedicated alias `kj_owner_pairing_key_v1`) and fails closed on corrupt/tampered ciphertext. No secrets in `toString()` or logs. |
| Duplicate sale uploads & race conditions | `Mutex` serializes sync runs; `idempotencyKey` from Batch 5 is reused verbatim; `markOutboxInProgress` checks eligible state before incrementing `attemptCount`; `DUPLICATE_ACCEPTED` maps cleanly to `SYNCED`. |
| Process death mid-sync stranding outbox items | `resetStaleInProgressEntries` recovers stale `IN_PROGRESS` entries back to `PENDING` on sync start / recovery so sales are never permanently stuck. |
| Historical sale mutation during catalog sync | Catalog updates upsert only `product_categories` and `products`. Outgoing sync reads immutable `sales` / `sale_items` / `payments` snapshots without touching them or recalculating totals. |
| Unbounded retries / battery drain on 2 GB RAM devices | Manual trigger + bounded batch size (`20`) + `SyncRetryPolicy` (exponential backoff cap, `maxAttempts = 5`). Zero background polling loops. |

---

## 7. Compatibility Risks

- **Room schema compatibility:** Batch 7 requires **zero Room schema changes**. Existing `sync_outbox` (`status`, `attemptCount`, `createdAtEpochMs`, `updatedAtEpochMs`, `idempotencyKey`, `entityId`, `businessId`) and `sales` (`saleStatus`, `syncStatus`) columns already support all durable outbox and recovery operations. Keeping Room at **v3** eliminates destructive migration risk for existing installs.
- **API 24+ compatibility:** Must avoid `java.time.*` and `java.util.Base64`. Use `SimpleDateFormat` / `Calendar` / `android.util.Base64` / pure-Kotlin hex consistently.
- **Existing tests (`KJBatch1NavigationTest` etc.):** `KJAppShell()` must continue to accept optional nullable parameters with fail-closed defaults, and the Sync screen must keep `Modifier.testTag("screen_sync")`.
- **Upload keystore (`KJ-CFG-004`):** `my-upload-key.jks` is absent in this cloud environment; release compilation and lint remain verifiable, while `:app:packageRelease` remains blocked externally. Do not modify `signingConfigs`.

---

## 8. Exact Batch 7 Implementation Plan

1. **Domain contracts (`domain/sync/`):**
   - `OwnerConnectionModels.kt`: 7 required connection states (`NOT_CONNECTED`, `PAIRING_IN_PROGRESS`, `CONNECTED`, `AUTH_EXPIRED`, `CONNECTION_UNAVAILABLE`, `PAIRING_REJECTED`, `BUSINESS_VERIFICATION_FAILED`), `BusinessVerificationStatus`, `OwnerPairingRecord`, `OwnerPairingGateway` + `FailClosedOwnerPairingGateway`, `BusinessIdentityVerifier`.
   - `OwnerSyncModels.kt`: `SaleSyncPayload`, `SaleSyncAck`, `CatalogSyncPayload`, `OwnerSyncTransport` + `UnavailableOwnerSyncTransport`, `SyncRetryPolicy`, `SyncCountsSnapshot`, `SyncRunResult`, `SyncStateTransitionGuard`.
2. **Encrypted pairing & sync metadata storage (`data/security/OwnerPairingStorage.kt`):**
   - `OwnerPairingStorage` interface, `InMemoryOwnerPairingStorage`, and `KeystoreOwnerPairingStorage` (`kj_owner_pairing_key_v1`, `kj_owner_pairing_prefs`).
3. **Room DAO extensions (`data/local/SaleDao.kt`):**
   - Add business-scoped outbox count projection, bounded FIFO claimable/failed queries, stale `IN_PROGRESS` recovery, atomic `markOutboxInProgress`, atomic `applySaleSyncOutcome`, and bounded `requeueFailedOutboxEntries`.
   - Preserve Room version at **v3** (no migration needed).
4. **Sync engine (`data/sync/OwnerSyncEngine.kt`):**
   - `OwnerSyncCoordinator` interface + `RoomOwnerSyncCoordinator` implementing fail-closed pairing/business verification, mutex serialization, stale recovery, bounded batching, immutable sale payload assembly, retry/backoff handling, catalog validation & upsert, and honest sync status flow.
5. **UI & wiring (`ui/sync/SyncViewModel.kt`, `ui/screens/SyncScreen.kt`, `KJAppShell.kt`, `MainActivity.kt`, `strings.xml`):**
   - Replace `SyncFoundationScreen` inside `KJDestination.ROUTE_SYNC` with the compact, blue-and-white `SyncScreen` showing honest connection, business verification, auth status, last successful sync, pending/synced/failed/(debug blocked) counts, catalog sync status, and `Connect to Owner` / `Sync Now` / `Retry Failed` controls (with clear contract-unavailable notice dialog/card).
6. **Tests (`KJBatch7OwnerSyncAndPairingTest.kt`):**
   - Cover all 18 required test scenarios (business isolation, all 7 pairing states, invalid/expired auth, unavailable Owner, offline sales queuing, duplicate/concurrent upload prevention, partial failures, bounded retry/backoff, process-death recovery, accepted/duplicate/rejected acks, catalog sync + cross-business rejection, immutable historical snapshots, debug preview blocking, encrypted storage fail-closed behavior, and Sync UI honesty).
7. **Verification & Documentation:**
   - Full unit test suite, debug APK build, release Kotlin/Java compile, lint, security scan, `compile_applet`.
   - Write implementation, test, and security reports and update master status, defect register, and roadmap.
