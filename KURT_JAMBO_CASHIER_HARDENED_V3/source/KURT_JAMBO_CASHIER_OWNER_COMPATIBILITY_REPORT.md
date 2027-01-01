# Kurt & Jambo — Owner–Cashier Joint Integration Compatibility Report

**Verdict:** **`PARTIAL`**  
**Scope:** Cashier-side compatibility audit, safe fail-closed hardening, regression tests, and C3.2 contract reconciliation against the reported Owner O1–O5 updates.  
**Evidence Boundary:** Kurt & Jambo Cashier source code, Gradle files, Room `v5` schema (`4.json`, `5.json`), and test/build/lint outputs were **directly verified**. The Owner repository is **not present in this workspace** — all Owner O1–O5 statements (lowercase payment IDs, exact-money utility, transaction validator, bounded server protections, device authorization/revocation, reported `86/86` tests) are **brief-supplied and NOT directly verified against Owner source (`D-16` remains open)**.  
**Safety Guardrails Preserved:** Zero LAN networking, zero `INTERNET` permission, zero pairing/sync activation, zero Owner repository modifications, zero tax/financial policy inventions, and zero Room database/schema modifications (`KurtJamboDatabase` remains at `v5`).

---

## 1. Executive Summary & Safe Cashier Corrections Applied

The Cashier app already had strong offline-first foundations (`Long` minor-unit ETB math, atomic idempotent finalization, fail-closed auth/pairing/sync stubs, Room `v5` `isTaxable` + `isActive`, bounded retry backoff, zero background polling). This audit identified and fixed **silent fail-open payment deserialization bugs** and added an isolated, non-breaking compatibility codec and regression suite:

1. **`app/src/main/java/com/example/domain/payment/PaymentAndSaleModels.kt`**  
   Added `PaymentMethod.fromCodeOrNull(rawCode: String?): PaymentMethod?` (exact, case-sensitive lookup; rejects null, blank, unknown, wrong-case, and whitespace-padded codes; never defaults to `CASH`).
2. **`app/src/main/java/com/example/domain/sync/OwnerPaymentMethodCodec.kt`** *(new)*  
   Added `OwnerPaymentMethod` (`cash`, `telebirr`, `cbe`, `credit`, `split`) with strict fail-closed `fromWireCodeOrNull(...)` and `OwnerPaymentMethodCodec`. Maps only unambiguous 1:1 pairs (`CASH ↔ cash`, `CREDIT ↔ credit`); fails closed on `CARD`, `MOBILE_MONEY`, `BANK_TRANSFER`, `telebirr`, `cbe`, `split`, and all unknown values. **Does NOT alter `SaleSyncPayload.paymentMethodCode` on the wire** pending formal contract sign-off.
3. **`app/src/main/java/com/example/data/payment/SaleFinalizerRepository.kt`**  
   Fixed fail-open coercion (`runCatching { PaymentMethod.valueOf(payment.method) }.getOrDefault(PaymentMethod.CASH)`) in `toDomain()`. Now returns `null` when `PaymentMethod.fromCodeOrNull(payment.method)` fails, causing `finalizeCashSale()` to return `PERSISTENCE_FAILED` instead of misreporting an unrecognized payment as `CASH`.
4. **`app/src/main/java/com/example/data/history/TransactionHistoryRepository.kt`**  
   Fixed fail-open coercion in `toFinalizedSale()` (returns `null` instead of defaulting to `PaymentMethod.CASH`). `loadDetailIfAllowed()` now returns `null` for unrecognized payment methods, and `TransactionHistoryRow.toDomain()` uses `PaymentMethod.fromCodeOrNull(paymentMethod)`.
5. **`app/src/main/java/com/example/data/reporting/ReportingRepository.kt`**  
   Updated export label lookup to `PaymentMethod.fromCodeOrNull(code)?.displayLabel ?: code`, preserving the raw unknown code rather than coercing to `CASH`.
6. **`app/src/test/java/com/example/KJJointOwnerCompatibilityTest.kt`** *(new — 10 tests)*  
   Covers all 5 Owner lowercase payment IDs, case/whitespace/legacy/unknown rejection, `PaymentMethod.fromCodeOrNull`, `OwnerPaymentMethodCodec`, Room DB fail-closed deserialization on `telebirr`/`cbe`/`split`/`cash`/`CORRUPT`/`""`, ETB `Long` minor-unit & `CashTenderValidator` math, `SaleSyncPayload` wire preservation, `LocalTransactionReference`, `LoginInputValidator`, `SyncRetryPolicy`, `BusinessIdentityVerifier` revocation/expiry/mismatch, and `CatalogDao` `isActive`/`isTaxable` persistence.
7. **`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_V1_0_DRAFT.md`** *(updated `C3.1 → C3.2`)*  
   Reconciled contradictions with brief-supplied Owner O1–O5 updates while preserving authoritative Phase B controlled totals (`VERIFIED: 0, PROPOSED: 1, CONFLICT: 5, MISSING: 5, REQUIRES BUSINESS APPROVAL: 2`) and keeping `D-01–D-16` pending/unsigned.

---

## 2. Detailed Audit Findings (Items 1–9)

### 2.1 Payment Serialization, Deserialization & Five-Identifier Mapping
- **Cashier persisted/domain codes (uppercase):** `CASH`, `CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`, `CREDIT`. Only `CASH` is operationally enabled (`isAvailableInBatch5 = true`); all others are blocked by `FailClosedExternalPaymentGateway`.
- **Owner O1–O5 wire codes (reported lowercase, fail closed on unknown):** `cash`, `telebirr`, `cbe`, `credit`, `split`.
- **Exact Mapping Table:**

| Owner Wire ID | Cashier `PaymentMethod` | Status | Notes |
|---|---|---|---|
| `cash` | `CASH` | **MISMATCH** (case only) | Safe 1:1 semantic match via `OwnerPaymentMethodCodec`; persisted/wire migration pending contract approval |
| `credit` | `CREDIT` | **MISMATCH** (case only) | Safe 1:1 semantic match via `OwnerPaymentMethodCodec`; checkout still disabled pending credit policy (`D-14`) |
| `telebirr` | `MOBILE_MONEY` | **REQUIRES APPROVAL** | Ambiguous — cannot assume every mobile wallet rail is `telebirr` |
| `cbe` | `BANK_TRANSFER` | **REQUIRES APPROVAL** | Ambiguous — cannot assume every bank transfer is `cbe` |
| `split` | *(none)* | **MISSING** | Missing in `PaymentMethod`, `SaleSyncPayload` (single payment fields only), and `firstOrNull()` repository reads |
| *(absent)* | `CARD` | **MISMATCH** | Exists in Cashier enum; absent from Owner's 5 identifiers |

- **SQL Hardcoding & Split-Payment Hazard (Unchanged in Room v5):**  
  `SaleDao.kt:285`, `ReportingDao.kt:149,181,270,313`, and `StaffShiftDao.kt:181,216,267` hardcode `p.method = 'CASH'` (uppercase) and join with `MIN(method)` grouped by `saleId`. Multi-row `split` payments cannot be safely stored in `payments` until these queries are redesigned.
- **Serialization sites inspected:** `SaleFinalizerRepository.kt:345` writes `PaymentMethod.CASH.code`; `OwnerSyncModels.kt:58` writes `sale.payment.method.code`; `TransactionHistoryRepository.kt:122,160,190` pass `paymentMethod?.code`; `CheckoutScreen.kt:708` uses `method.code.lowercase()` for `testTag`.

### 2.2 ETB Money Calculations vs Proposed `Long` Minor-Unit Representation
- **Cashier uses 100% integer `Long` minor units** (`CurrencyConfig.ETB`, `fractionDigits = 2`, 1 ETB = 100 santim) with `BigInteger` intermediates and API 24+-compatible `safeAdd`/`safeSubtract`/`safeMultiply` in `FinancialEngine.kt`. Zero `Float`/`Double` arithmetic exists in `domain/` or `data/`.
- `CashTenderValidator` parses strings strictly via `BigInteger`, rejecting `EMPTY`, `MALFORMED`, `NEGATIVE`, `INVALID_PRECISION`, `OVERFLOW`, and `INSUFFICIENT`.
- `TaxConfiguration.Unconfigured` remains the active default, blocking checkout (`FINANCIAL_CONFIG_INCOMPLETE`).
- `OrderFinancialBreakdown.taxAmountMinor` is nullable (`null` = unconfigured, `0L` = zero tax), whereas `LocalSaleEntity.taxAmountMinor` and `SaleSyncPayload.taxAmountMinor` are non-null `Long` (safe only because unconfigured tax is blocked prior to commit) and omit `taxPolicyType`.
- **Owner O1–O5:** Reported to add a new exact-money utility, but exact wire format (`Long` santim vs decimal string), commercial rounding mode, currency scope, and max amount cap remain unverified (`D-16`) and `REQUIRES APPROVAL` (`D-07`).

### 2.3 Transaction IDs, Order Numbers, Device IDs, Cashier IDs, Retry/Idempotency & Revocation
- **Transaction IDs:** `saleId`, `paymentId`, `outboxId` = `UUID.randomUUID().toString()`; `saleItemId` = `"$saleId-${index.padStart(3, '0')}"`.
- **Local References:** `KJ-LOC-yyMMdd-XXXXXXXX` (UTC date + 4-byte `SecureRandom` hex, `isProvisionalReference = true`); `paymentRef` = `"$localRef-PAY1"`; `shift.localReference` = `KJ-SHF-yyMMdd-XXXXXXXX`.
- **`ownerReference`:** Present on `SaleSyncAck.Accepted` / `DuplicateAccepted`, but **dropped** in `OwnerSyncEngine.kt:385-407` and absent from Room `v5` `sales`.
- **`deviceId`:** **MISSING** completely from Cashier (`OwnerPairingRecord`, `OwnerPairingRequest`, `OwnerPairingStorage`, `SaleSyncPayload`, Room `v5`).
- **`cashierId`:** Validated by `LoginInputValidator` (`^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$`, 2–24 chars); persisted on `sales` and `cashier_shifts`.
- **`productCodeSnapshot`:** Currently hardcoded `null` in `SaleFinalizerRepository.kt:327` (`CartLineItem` omits `productCode`).
- **Idempotency & Retry:** `idempotencyKey = UUID.randomUUID().toString()`. Global `UNIQUE(idempotencyKey)` on `sales` and `sync_outbox` (stricter than Owner's proposed composite `UNIQUE(businessId, idempotencyKey)`). Checked before empty-cart guard under `finalizationMutex` + `@Transaction finalizeSaleAtomically`. `LocalSyncOutboxEntity.payloadSummary` is summary-only; payloads are rebuilt from immutable `sales`/`sale_items`/`payments`. `SyncRetryPolicy`: `maxAttempts = 5`, `baseBackoffMs = 30_000L`, `maxBackoffMs = 900_000L`, `staleInProgressMs = 120_000L`, `batchSize = 20`, zero background polling.
- **Revocation Gap:** `BusinessIdentityVerifier` checks `isRevoked`, `isExpired()`, and `VERIFIED`, **but `SaleSyncAck` lacks a distinct `DeviceRevoked` / `PairingRevoked` variant** (`AuthFailed` in `OwnerSyncEngine.kt:463-477` only sets `expiresAtEpochMs = clockMs()`, never flipping `isRevoked = true` or wiping `connectionToken`).

### 2.4 Catalog Fields, Taxability, Active Status & Versioning
- Room `v5` `LocalProductEntity` has `isActive: Boolean`, `isTaxable: Boolean = true` (`MIGRATION_4_5`), `isAvailable`, `trackStock`, `stockQuantity`, `unitPriceMinor: Long`, and `currencyCode`. `LocalProductCategoryEntity` has `isActive: Boolean`.
- Atomic persistence via `@Transaction saveCatalogAtomically` with envelope and per-item `businessId` verification (`OwnerSyncEngine.kt:511-535`).
- **Gaps:** `CatalogSyncPayload` lacks `catalogVersion: Long`, `isFullSnapshot`, and `nextPageToken`. `LocalProductEntity` lacks `discountEligible` (`CartModels.kt:93` hardcodes `true`) and does not persist `modifierGroups`.

### 2.5 Offline Transaction Exchange & Duplicate Handling
- Offline sales queue durably in `sync_outbox` scoped by `businessId`; debug preview rows are tagged `BLOCKED_DEBUG_PREVIEW` and excluded from sync.
- `SaleSyncAck.DuplicateAccepted` is recognized cleanly as idempotent success, though `ownerReference` is not yet persisted in Room `v5`.
- Live transport remains `UnavailableOwnerSyncTransport` (no networking enabled).

### 2.6 Room `v5` Status & Proposed `v5 → v6` Migration Requirements (NOT APPLIED)
- Current database version: **Room `v5`** (`identityHash = 4a3a47cf7f63878e49884771f47ce6bd`, schema files `4.json`, `5.json`).
- Existing `MIGRATION_4_5` adds `products.isTaxable INTEGER NOT NULL DEFAULT 1`.
- **Proposed `MIGRATION_5_6` (ONLY after contract freeze & `D-01–D-16` sign-off):**
  1. `sales.ownerReference TEXT DEFAULT NULL` (persist `SaleSyncAck.ownerReference`).
  2. `sales.shiftId TEXT DEFAULT NULL` + index `(businessId, shiftId)` (`KJ-DB-005`).
  3. `sales.deviceId TEXT DEFAULT NULL` (per-install auditing/revocation if approved).
  4. Optional `sales.branchId TEXT DEFAULT NULL` (only if multi-branch approved in `D-05`).
  5. Optional `sales.taxPolicyType TEXT DEFAULT NULL` (explicitly distinguish `ZERO_TAX` vs `CONFIGURED`).
  6. Optional `sales.customerId TEXT DEFAULT NULL` (only if `D-14` approves customer scope).
  7. `products.discountEligible INTEGER NOT NULL DEFAULT 1` (`C06`/`C07`).
  8. `catalog_sync_metadata` table (`businessId`, `catalogVersion INTEGER`, `lastFullSyncEpochMs`).
  9. `cart_items.productCode TEXT DEFAULT NULL` (to populate `sale_items.productCodeSnapshot`).
  10. Optional `modifierGroups` storage on catalog if Owner sends modifiers.
  11. `payments` multi-tender/split strategy + rewrite hardcoded `p.method = 'CASH'` / `MIN(method)` SQL in `SaleDao`, `ReportingDao`, `StaffShiftDao`.
  12. Optional append-only refund/void tables (only if `D-13` includes refunds in `v1.0`).

---

## 3. Consolidated Owner–Cashier Compatibility Matrix

| Area | Item / Requirement | Cashier Evidence | Owner Evidence | Status |
|---|---|---|---|---|
| **Payment IDs** | `cash` identifier | `PaymentMethod.CASH` (`"CASH"`); codec maps `CASH ↔ cash` | Reported `"cash"` (O1–O5 brief) | **MISMATCH** *(case only)* |
| **Payment IDs** | `credit` identifier | `PaymentMethod.CREDIT` (`"CREDIT"`); disabled at checkout; codec maps `CREDIT ↔ credit` | Reported `"credit"` (O1–O5 brief) | **MISMATCH** *(case only)* |
| **Payment IDs** | `telebirr` vs `MOBILE_MONEY` | Generic `MOBILE_MONEY`; codec fails closed | Reported `"telebirr"` (O1–O5 brief) | **REQUIRES APPROVAL** |
| **Payment IDs** | `cbe` vs `BANK_TRANSFER` | Generic `BANK_TRANSFER`; codec fails closed | Reported `"cbe"` (O1–O5 brief) | **REQUIRES APPROVAL** |
| **Payment IDs** | `split` payment | Not in enum, payload, or `firstOrNull()` reads; SQL uses `MIN(method)` | Reported `"split"` (O1–O5 brief) | **MISSING** |
| **Payment IDs** | `CARD` payment | Present in `PaymentMethod` enum (disabled) | Absent from Owner's 5 IDs | **MISMATCH** |
| **Payment Safety** | Unknown payment fails closed | Fixed via `PaymentMethod.fromCodeOrNull()` in sale & history repos | Reported fail-closed (O1–O5 brief) | **MATCH** *(pending `D-16` source check)* |
| **Money** | Exact arithmetic / no `Double` math | `Long` minor units + `BigInteger` (`FinancialEngine`, `CashTenderValidator`) | Reported new exact-money utility | **REQUIRES APPROVAL** *(wire format `D-07`)* |
| **Money** | Rounding mode & max cap | 5 modes supported; `HALF_UP` default in helpers | Unverified (`D-16`) | **REQUIRES APPROVAL** (`D-07`) |
| **Tax / Discount** | Tax policy & mixed fixed discount | `TaxConfiguration.Unconfigured` blocks checkout; mixed fixed fails closed | Unverified (`D-16`); discounts absent in prior draft | **REQUIRES APPROVAL** (`D-08`–`D-10`) |
| **IDs & Refs** | `idempotencyKey` deduplication | Global `UNIQUE(idempotencyKey)` UUID; `DuplicateAccepted` handled | Proposed composite `UNIQUE(businessId, idempotencyKey)` | **MISMATCH** *(scoping)* |
| **IDs & Refs** | `ownerReference` persistence | Returned in `SaleSyncAck` but dropped in `OwnerSyncEngine` | Unverified | **MISSING** |
| **IDs & Refs** | `deviceId` tracking | Absent from pairing, payload, and Room `v5` | Reported improved device auth/revocation | **MISSING** |
| **IDs & Refs** | `cashierId` format | `^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$` (2–24 chars) | Unverified (`D-16`) | **REQUIRES APPROVAL** |
| **IDs & Refs** | `productCodeSnapshot` | Hardcoded `null` in `SaleFinalizerRepository.kt:327` | Unverified | **MISSING** |
| **IDs & Refs** | `sales.shiftId` FK (`KJ-DB-005`) | Absent in Room `v5` `sales` | Unverified | **MISSING** |
| **Security / Auth** | Device revocation handling | `BusinessIdentityVerifier` checks `isRevoked`; no `DeviceRevoked` ack variant | Reported improved revocation (O1–O5) | **MISMATCH** |
| **Security / Auth** | Session TTL alignment | `UnspecifiedOwnerSessionPolicy` (`null`) | Reported 15-min `LanSecureChannel` TTL | **MISMATCH** (`D-02`) |
| **Security / Auth** | Transport framing & TLS | Unwired (`UnavailableOwnerSyncTransport`, no `INTERNET`) | Reported raw `ServerSocket` HTTP / AEAD | **REQUIRES APPROVAL** (`D-01`) |
| **Catalog** | `isTaxable` field | Room `v5` (`MIGRATION_4_5`), round-trip tested | Unverified (`D-16`) | **REQUIRES APPROVAL** (`D-11`) |
| **Catalog** | `isActive` field | Room `v5` products & categories | Reported omitted in `CatalogSyncResponse` | **MISMATCH** (`D-11`) |
| **Catalog** | `catalogVersion` & pagination | Absent from `CatalogSyncPayload` & Room `v5` | Reported absent | **MISSING** (`D-11`) |
| **Catalog** | `discountEligible` & `modifierGroups` | Not persisted in `LocalProductEntity` | Unverified | **MISSING** (`D-09`/`D-11`) |
| **Offline Exchange** | Bounded FIFO retry & backoff | `batchSize=20`, `maxAttempts=5`, `30s→15m`, zero polling | Reported bounded server protections | **MATCH** *(design aligned; pending `D-06`/`D-16`)* |
| **Offline Exchange** | `businessId` tenant isolation | Enforced on all 11 Room `v5` tables & `BusinessIdentityVerifier` | Unverified (`D-16`) | **REQUIRES APPROVAL** (`D-05`/`D-16`) |

---

## 4. Verification, Build, Lint & Lightweight Metrics (Directly Measured)

| Check | Command / Tool | Result |
|---|---|---|
| **Unit & Robolectric Tests** | `./gradlew :app:testDebugUnitTest` | **`160 / 160` passed** across **19 suites** (`150` existing + `10` new in `KJJointOwnerCompatibilityTest`); `0` failures, `0` errors, `0` skipped |
| **Compilation & Debug APK** | `compile_applet` | **Build succeeded** |
| **Android Lint** | `lint_applet` (`:app:lint`) | **`BUILD SUCCESSFUL`** — **0 errors**, **67 warnings** (`GradleDependency`: 23, `PluralsCandidate`: 16, `NewerVersionAvailable`: 9, `IconLauncherShape`: 5, `UnusedResources`: 4, `IconLocation`: 4, `UseKtx`: 4, `AndroidGradlePluginVersion`: 2) |
| **Debug APK Size** | `app/build/outputs/apk/debug/app-debug.apk` | **`20,775,776` bytes** (`~19.81 MiB`) |
| **New Dependencies / Assets / Polling** | Audit | **0** new dependencies, **0** new image assets/animations, **0** background services/polling, **0** `java.time` usages, API 24+ (`minSdk = 24`) preserved |
| **Physical-Device RAM / CPU / Startup** | N/A | **UNMEASURED** — no emulator/ADB/device attached in this environment |

---

## 5. Exact Remaining Integration Blockers & Verdict

**Verdict: `PARTIAL`**

All independently safe Cashier-side fail-closed fixes, compatibility codec, regression tests, and C3.2 contract updates are complete and passing (`160/160` tests, `0` lint errors, clean build). Full Owner–Cashier compatibility remains blocked on:

1. **`D-16` — Direct Owner Repository Source Audit:** Inspect Owner source and Room `v12` schema (`cash`/`telebirr`/`cbe`/`credit`/`split`, exact-money utility, transaction validator, bounded server protections, revocation payloads) — not present in this workspace.
2. **Contract Approval (`D-01–D-15`):** Sign off transport/TLS (`D-01`), session TTL & offline auth (`D-02`, `D-03`), pairing/`deviceId` (`D-04`), tenant/branch (`D-05`), batch/retry/`ownerReference` (`D-06`), money wire format & rounding (`D-07`), tax/discount/mixed rules (`D-08–D-10`), catalog versioning/`isActive`/`isTaxable` (`D-11`), payment wire mapping (`MOBILE_MONEY` vs `telebirr`, `BANK_TRANSFER` vs `cbe`, `CARD`, `split`) and transaction DTO (`D-12`), refunds (`D-13`), customer/credit (`D-14`), and fiscal/receipt/printer metadata (`D-15`).
3. **Approved Room `v5 → v6` Migration (`MIGRATION_5_6`):** Add `ownerReference`, `shiftId` (`KJ-DB-005`), `deviceId`, `discountEligible`, `catalog_sync_metadata`, `cart_items.productCode`, and multi-tender/lowercase payment SQL updates (removing hardcoded `'CASH'` / `MIN(method)` in `SaleDao`, `ReportingDao`, `StaffShiftDao`).
4. **Revocation Protocol Wiring:** Add distinct `DeviceRevoked` / `PairingRevoked` `SaleSyncAck` handling in `OwnerSyncEngine` to set `isRevoked = true` and clear `connectionToken`.
5. **External Release Blockers:** `KJ-BLK-002` (printer spec), `KJ-REL-001` (`applicationId`), `KJ-CFG-004` (release signing keystore), `KJ-VIS-001` (physical ~2 GB RAM & API 24+/12+ device qualification).
