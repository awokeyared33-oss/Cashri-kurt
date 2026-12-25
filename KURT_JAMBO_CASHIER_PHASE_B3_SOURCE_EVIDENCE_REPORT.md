# KURT & JAMBO CASHIER — PHASE B3 SOURCE EVIDENCE REPORT

**Document ID:** `KURT_JAMBO_CASHIER_PHASE_B3_SOURCE_EVIDENCE_REPORT`  
**Phase:** B3 — Cashier Evidence Collection and Owner–Cashier Reconciliation Handover  
**Audit Mode:** Strictly read-only inspection (zero production source, test, Gradle, manifest, Room v5 schema, resource, or signing config modifications)  
**Authoritative Repository Scope:** Kurt & Jambo Cashier application only (`app/src/main/java`: **83** files; `app/src/test/java`: **17** files)  
**Owner Evidence Caveat:** Neither the separate Owner application repository (reported frozen at Room v12) nor any Owner Phase B2 report exists in this workspace (`NO_OWNER_B2_REPORT_IN_WORKSPACE`). No Owner-side verification is claimed.

---

## 1. Executive Summary

This report captures the verified, directly inspected Cashier-side technical baseline supporting Phase B2 reconciliation with the separately maintained Owner application.

- **Room Schema:** Version **5** (`kurt_jambo_cashier.db`), `exportSchema = true`, `identityHash = 4a3a47cf7f63878e49884771f47ce6bd`, **11 entities**, **5 DAOs**, explicit non-destructive migrations `1→2→3→4→5`.
- **Financial Safeguards:** **Active and fail-closed.** `TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `FINANCIAL_CONFIG_INCOMPLETE`, and `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` remain enforced; zero `Float`/`Double` arithmetic exists in `domain/finance/` or `data/payment/`.
- **Network / Sync / Pairing:** **Zero live networking.** No `INTERNET` permission, no `networkSecurityConfig`, no HTTP/socket/TLS client libraries; `FailClosedOwnerPairingGateway`, `FailClosedOwnerAuthRepository`, and `UnavailableOwnerSyncTransport` remain active.
- **Security & Storage:** Android Keystore AES-256-GCM encrypted preferences for session and pairing state, PBKDF2-HMAC-SHA256 (`120,000` iterations) PIN verifier, `CharArray`/`ByteArray` zeroing in `finally`, and explicit backup exclusion rules for secrets and the SQLite database.
- **Lightweight / Legacy Android (API 24+):** Verified `minSdk = 24`, zero background polling, bounded memory and query batching, no `java.time` code dependency, no heavy networking/Firebase/image-loading dependencies enabled. Physical ~2 GB RAM runtime metrics remain **unmeasured** in this container.

---

## 2. Build Configuration & Measured Artifacts

### 2.1 Gradle / SDK Configuration (`app/build.gradle.kts`)

| Parameter | Verified Value | Notes |
|---|---|---|
| `namespace` | `com.example` | Source package root |
| `applicationId` | `com.example` | **Open blocker `KJ-REL-001`** (requires production reverse-domain ID) |
| `minSdk` | `24` | Android 7.0+ preserved |
| `targetSdk` / `compileSdk` | `37` (`minorApiLevel = 0`) | Matches template toolchain |
| `versionCode` / `versionName` | `1` / `1.0` | Pre-release |
| `compileOptions` | Java 11 source & target | Kotlin / Compose compatible |
| `buildTypes.release` | `isMinifyEnabled = true`, `isShrinkResources = true`, `isCrunchPngs = false` | Uses `release` signing config (`KEYSTORE_PATH` / `my-upload-key.jks`) |
| `dependenciesInfo.includeInApk` | `false` | Reduces APK metadata |
| `ksp("room.schemaLocation")` | `$projectDir/schemas` | Schema JSON exported |
| Active core deps | Compose BOM, `activity-compose`, `material-icons-core/extended`, `material3`, `ui`, `ui-graphics`, `core-ktx`, `lifecycle-runtime-compose/ktx`, `lifecycle-viewmodel-compose`, `navigation-compose`, `room-ktx/runtime`, `kotlinx-coroutines-android/core` | Minimal runtime footprint |
| Commented-out unused deps | Firebase BOM/AI/Firestore/Auth/AppCheck, CameraX, DataStore, Coil, Moshi, Retrofit, OkHttp, Logging Interceptor, Play Services Location, `ui-tooling-preview` | Commented out per `KJ-CFG-003` / `KJ-DEP-001` |

*Environment note:* During initial GitHub import migration prior to Phase B3, a comments-only `/.env.example` was created solely to satisfy the Secrets Gradle Plugin (`defaultPropertiesFileName = ".env.example"` at `app/build.gradle.kts:78`). No production source, test, Gradle, manifest, schema, resource, or signing files were modified during Phase B3.

### 2.2 Measured Artifact Sizes & SHA-256 Hashes

| Artifact | Measured Size (Bytes) | SHA-256 Digest | Verification Note |
|---|---|---|---|
| `app/schemas/com.example.data.local.KurtJamboDatabase/4.json` | `41,003` | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` | Exact match to historical Phase A/B baseline |
| `app/schemas/com.example.data.local.KurtJamboDatabase/5.json` | `41,241` | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` | Exact match to historical Phase A/B baseline |
| `app/build/outputs/apk/debug/app-debug.apk` | `21,028,915` (~20.05 MiB) | `db01cd7421113be2aa386d497d9b4688c57fa77ecc0c846fc4691a0fd30c8e95` | Rebuilt during Turn 1 import verification; **differs** from historical Phase A/B report (`21,255,214 B`, `1d49e867...`) |
| `app/build/intermediates/dex/release/minifyReleaseWithR8/classes.dex` | *Not present* | *N/A* | Release build not executed in this workspace; R8 size/hash **unmeasured** |

### 2.3 Physical Device & Runtime Measurements

- **Not measured in this environment:** Cold/warm startup time, PSS/Java heap usage on ~2 GB RAM devices, SQLite query latency on flash storage, OS Auto Backup dry-run, and physical ESC/POS printing. No benchmark numbers are invented.

---

## 3. Room v5 Database Schema, Entities & DAOs

**Source:** `app/src/main/java/com/example/data/local/KurtJamboDatabase.kt` (lines 10–322) and `app/schemas/com.example.data.local.KurtJamboDatabase/5.json`  
**Database Name:** `kurt_jambo_cashier.db` | **Version:** `5` | **Identity Hash:** `4a3a47cf7f63878e49884771f47ce6bd`  
**Migrations (Explicit & Non-Destructive):** `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`, `MIGRATION_4_5` (`KurtJamboDatabase.kt:41-304, 316`). No `fallbackToDestructiveMigration()` is configured.  
**SQLite Compatibility:** Uses standard SQLite constructs compatible with Android 7.0+ (API 24+ / SQLite 3.9+); no window functions.

### 3.1 Entities (11 / 11)

| Table Name | Kotlin Entity & File | Primary Key / FKs | Notable Columns & Integration Evidence |
|---|---|---|---|
| `product_categories` | `LocalProductCategoryEntity` (`CatalogEntities.kt:8-21`) | PK: `id` | `businessId`, `name`, `sortOrder`, `isActive`, `updatedAtEpochMs`; index `(businessId, isActive, sortOrder)` |
| `products` | `LocalProductEntity` (`CatalogEntities.kt:23-52`) | PK: `id` | `businessId`, `categoryId`, `categoryName`, `name`, `code?`, `barcode?`, `description?`, `unitPriceMinor: Long`, `currencyCode`, `imageResName?`, `imageLocalPath?`, `isAvailable`, `isActive`, `trackStock`, `stockQuantity?`, **`isTaxable: Boolean = true`** (`@ColumnInfo(defaultValue = "1")`, added in `MIGRATION_4_5`), `updatedAtEpochMs`. **Absent:** `discountEligible`, `modifierGroups` |
| `local_sale_records` | `LocalSaleSummaryEntity` (`CatalogEntities.kt:58-70`) | PK: `saleId` | Lightweight read-only summary: `businessId`, `totalAmountMinor`, `currencyCode`, `completedAtEpochMs` |
| `cart_headers` | `LocalCartHeaderEntity` (`CartEntities.kt`) | PK: `cartId` | Unique index on `businessId`; `currencyCode`, `createdAtEpochMs`, `updatedAtEpochMs` |
| `cart_items` | `LocalCartItemEntity` (`CartEntities.kt`) | PK: `lineId` | `cartId`, `businessId`, `productId`, `configurationKey`, `encodedSelectedOptions`, `capturedBasePriceMinor`, `capturedOptionsDeltaMinor`, `currentCatalogPriceMinor?`, `quantity`, `isAvailableInCatalog`, `trackStock`, `stockQuantity?`, `isTaxable` |
| `sales` | `LocalSaleEntity` (`SaleEntities.kt:12-46`) | PK: `saleId`; unique `idempotencyKey`, `localReference` | `businessId`, `cashierId`, `cashierDisplayName`, `sessionSource`, `createdAtEpochMs`, `currencyCode`, `currencyFractionDigits`, `subtotalMinor`, `discountAmountMinor`, `discountLabel?`, `taxableBaseMinor`, `taxAmountMinor`, `taxMode?`, `taxRateBasisPoints?`, `taxLabel?`, `grandTotalMinor`, `roundingMode`, `saleStatus`, `syncStatus`, `isProvisionalReference`, `receiptCreatedAtEpochMs`. **Absent:** `shiftId` (`KJ-DB-005`), `ownerReference`, `customerId` |
| `sale_items` | `LocalSaleItemEntity` (`SaleEntities.kt:52-84`) | PK: `saleItemId`; FK `saleId -> sales(saleId)` `ON DELETE RESTRICT` | `businessId`, `productId`, `productNameSnapshot`, `productCodeSnapshot?`, `categoryNameSnapshot`, `configurationSummary`, `encodedSelectedOptions`, `quantity`, `unitPriceSnapshotMinor`, `lineSubtotalMinor`, `discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `isTaxable` |
| `payments` | `LocalPaymentEntity` (`SaleEntities.kt:90-119`) | PK: `paymentId`; FK `saleId -> sales(saleId)` `ON DELETE RESTRICT`; unique `localPaymentReference` | `businessId`, `method`, `amountDueMinor`, `amountReceivedMinor`, `changeDueMinor`, `currencyCode`, `paymentStatus`, `localPaymentReference`, `providerReference?`, `createdAtEpochMs` |
| `sync_outbox` | `LocalSyncOutboxEntity` (`SaleEntities.kt:124-143`) | PK: `outboxId`; unique `idempotencyKey` | `businessId`, `entityType`, `entityId`, `operationType`, `payloadSummary`, `status`, `attemptCount`, `createdAtEpochMs`, `updatedAtEpochMs`; index `(businessId, status, createdAtEpochMs)` |
| `staff_profiles` | `LocalStaffProfileEntity` (`StaffShiftEntities.kt:12-27`) | Composite PK: `(businessId, staffId)` | `displayName`, `roleLabel`, `isActive`, `lastSeenAtEpochMs`, `updatedAtEpochMs`. **Zero PINs, passwords, or tokens stored** |
| `cashier_shifts` | `LocalShiftEntity` (`StaffShiftEntities.kt:35-54`) | PK: `shiftId`; unique `localReference` | `businessId`, `cashierId`, `cashierDisplayNameSnapshot`, `sessionSource`, `status`, `startedAtEpochMs`, `endedAtEpochMs?`, `updatedAtEpochMs`. **Absent:** opening float, counted cash, expected drawer balance, variance |

*Tenant Isolation:* All **11 / 11** tables carry a non-null `businessId` column and business-scoped index.

*Historical Documentation Drift Note:* `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` predated Phase A Room v5 and stated that `products.isTaxable` was missing (`KJ-DB-002`) and referred to `staff_profiles`/`cashier_shifts` as Room v4. In the current live Room v5 source, **`products.isTaxable` is present** (`CatalogEntities.kt:49-50`, `MIGRATION_4_5` at `KurtJamboDatabase.kt:298-304`, `5.json`).

### 3.2 DAOs (5 / 5)

| DAO | Declared in `KurtJamboDatabase.kt` | Key Evidence |
|---|---|---|
| `CatalogDao` | Line 28 | Includes `@Transaction saveCatalogAtomically` (`CatalogDao.kt:106-117`) preventing partial catalog writes (`KJ-DB-003` resolved in Phase A) |
| `CartDao` | Line 29 | Business-isolated cart header/item reads & mutations |
| `SaleDao` | Line 30 | Atomic sale/item/payment/outbox persistence, debug-preview upload exclusion (`SaleDao.kt:427-436`), stale `IN_PROGRESS` recovery (`SaleDao.kt:516-543`), atomic outbox claim & outcome updates (`SaleDao.kt:550-625`) |
| `StaffShiftDao` | Line 31 | Composite-key staff profile CRUD and single-query shift summaries (`StaffShiftDao.kt:252-302`) attributing sales by `(businessId, cashierId, sessionSource, timestamp window)` due to missing `sales.shiftId` (`KJ-DB-005`) |
| `ReportingDao` | Line 32 | Single-query shift/period aggregations (`ReportingDao.kt:301-348`) scoped to `businessId` |

---

## 4. Authentication, Session Handling, Security & Backup Exclusions

### 4.1 Entry Wiring (`MainActivity.kt:50-73`)
Production runtime wires fail-closed defaults:
- `RoomSaleRepository(..., isDebugBuild = BuildConfig.DEBUG)`
- `KeystoreOwnerPairingStorage`
- `FailClosedOwnerPairingGateway`
- `UnavailableOwnerSyncTransport`
- `FailClosedOwnerAuthRepository()`
- `KeystoreSessionStorage`
- `SessionManager(..., isDebugBuild = BuildConfig.DEBUG)`

### 4.2 Auth & Session Components
- **`CashierAuthRepository.kt:11-66`:** `FailClosedOwnerAuthRepository` denies Owner login until contract exists. `LoginInputValidator` (`lines 25-46`) enforces numeric PIN length `4..8` and Cashier ID regex `^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$`. PIN `CharArray` buffers are wiped in `finally`.
- **`AuthModels.kt:37-44` & `SessionManager.kt:22-196`:** Defaults to `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`). Enforces `expiresAtEpochMs` fail-closed on restore, resume, switch, sync, and sale finalize. Strictly blocks `SessionSource.DEBUG_PREVIEW` in release builds (`SessionManager.kt:186-195`).
- **`PinHashVerifier.kt:13-94`:** `PBKDF2WithHmacSHA256`, `120_000` iterations, 256-bit key, 16-byte `SecureRandom` salt, constant-time `MessageDigest.isEqual`, buffer wiping in `finally`, redacted `toString()`.
- **`SessionStorage.kt:46-161`:** Android Keystore AES-256-GCM encryption (`kj_secure_session_prefs`, alias `kj_cashier_session_key_v1`), zero-dependency `org.json` serialization, fail-closed wipe on error/corruption, plaintext `ByteArray` zeroed in `finally`.
- **`OwnerPairingStorage.kt:61-262`:** Android Keystore AES-256-GCM encryption (`kj_owner_pairing_prefs`, alias `kj_owner_pairing_key_v1`), preserves non-secret sync telemetry on unpair (`lines 110-119`), plaintext `ByteArray` zeroed in `finally`.

### 4.3 Backup Exclusion Rules
Verified in `app/src/main/res/xml/backup_rules.xml` and `app/src/main/res/xml/data_extraction_rules.xml`:
- Excludes `kj_secure_session_prefs` and `kj_owner_pairing_prefs`.
- Excludes `kurt_jambo_cashier.db` along with `-wal`, `-shm`, and `-journal` sidecar files.
- *Runtime OS backup dry-run remains unverified without a physical device.*

---

## 5. Transport, Pairing & Synchronization Layer

### 5.1 Zero Live Networking Proof
Source grep across `app/src/main/` for `INTERNET|networkSecurityConfig|OkHttp|Retrofit|HttpURLConnection|ServerSocket|SSLSocket|LanSecureChannel|CatalogSyncResponse|catalogVersion|customerId|processRefund|voidSale|usesCleartextTraffic|java\.time`:
- **0 code hits.**
- **1 comment-only hit:** `TransactionHistoryModels.kt:16` (doc comment stating formatting operates "without `java.time`").
- `AndroidManifest.xml` declares zero `INTERNET` permission and zero `networkSecurityConfig`.

### 5.2 Pairing & Identity Verification (`OwnerConnectionModels.kt:1-329`)
- `OwnerConnectionStatus` (7 states): `NOT_CONNECTED`, `PAIRING_IN_PROGRESS`, `CONNECTED`, `AUTH_EXPIRED`, `CONNECTION_UNAVAILABLE`, `PAIRING_REJECTED`, `BUSINESS_VERIFICATION_FAILED`.
- `BusinessVerificationStatus`: `UNVERIFIED`, `VERIFIED`, `MISMATCH_FAILED`.
- `OwnerPairingRecord` (8 fields): `pairedBusinessId`, `pairedBusinessName?`, `pairedOwnerId`, `pairedAtEpochMs`, `lastVerifiedEpochMs`, `expiresAtEpochMs?`, `verificationStatus`, `isRevoked`; `toString()` masks `pairedBusinessId`.
- `OwnerPairingSnapshot`: omits `connectionToken` from `toString()`.
- `BusinessIdentityVerifier.verifyForSync` (`lines 190-261`): rejects null/blank session, `DEBUG_PREVIEW`, expired session, missing session `businessId`, missing/revoked/expired/unverified pairing, and mismatched `pairedBusinessId`.
- `OwnerConnectionStateTransitions` (`lines 276-328`): explicit state-transition guard.
- `FailClosedOwnerPairingGateway` (`lines 149-169`): `isContractConfigured = false`, always returns `OwnerPairingResult.Unavailable`.

### 5.3 Sync DTOs, Policies & Engine (`OwnerSyncModels.kt:1-320`, `OwnerSyncEngine.kt`)
- **`SaleSyncPayload` (`lines 13-82`, 23 fields):** `outboxId`, `saleId`, `idempotencyKey`, `businessId`, `localReference`, `cashierId`, `createdAtEpochMs`, `currencyCode`, `currencyFractionDigits`, `subtotalMinor`, `discountAmountMinor`, `taxableBaseMinor`, `taxAmountMinor`, `taxMode?`, `taxRateBasisPoints?`, `grandTotalMinor`, `roundingMode`, `paymentMethodCode`, `paymentAmountDueMinor`, `paymentAmountReceivedMinor`, `paymentChangeDueMinor`, `localPaymentReference`, `items: List<SaleSyncLineItemPayload>`.
  - **Omitted relative to local Room v5 / broader contract:** `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`, `shiftId`, `customerId`, `refund*`.
- **`SaleSyncLineItemPayload` (`lines 84-98`, 13 fields):** `saleItemId`, `productId`, `productNameSnapshot`, `productCodeSnapshot?`, `categoryNameSnapshot`, `configurationSummary`, `quantity`, `unitPriceSnapshotMinor`, `lineSubtotalMinor`, `discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `isTaxable`.
- **`SaleSyncAck` (`lines 103-127`):** `Accepted(ownerReference?, acceptedAtEpochMs)`, `DuplicateAccepted(ownerReference?, acceptedAtEpochMs)`, `Rejected(reason)`, `TransientFailure(reason)`, `AuthFailed(reason)`, `BusinessMismatch(reason)`.
- **`CatalogSyncPayload` (`lines 132-137`, 4 fields):** `businessId`, `categories`, `products`, `serverTimestampEpochMs`. **Lacks `catalogVersion`.**
- **`UnavailableOwnerSyncTransport` (`lines 172-190`):** `isConfigured = false`; returns `TransientFailure` for uploads and `Unavailable` for catalog pulls.
- **`SyncRetryPolicy` (`lines 196-234`):** pure integer-shift exponential backoff (`maxAttempts = 5`, `baseBackoffMs = 30_000L`, `maxBackoffMs = 900_000L`, `staleInProgressMs = 120_000L`, `batchSize = 20`). Zero background polling.
- **`SyncStateTransitionGuard` (`lines 294-319`):** restricts uploadable sales to `SaleStatus.PENDING_OWNER_SYNC` and blocks `BLOCKED_DEBUG_PREVIEW`, `SYNCED`, and `IN_PROGRESS`.
- **`RoomOwnerSyncCoordinator` (`OwnerSyncEngine.kt`):** `Mutex`-serialized, `Dispatchers.IO`, crash recovery via `recoverStaleInProgressEntries`, stops batch immediately on `AuthFailed`/`BusinessMismatch`, validates per-item `businessId` on catalog downlink. **Observed gap:** `ack.ownerReference` returned by `SaleSyncAck.Accepted` / `DuplicateAccepted` is **not persisted** on the `sales` table (`OwnerSyncEngine.kt:385-407`).

---

## 6. Catalog, Options Codec, Financial Engine & Safeguard Verification

### 6.1 Catalog & Selected Options Codec
- `CatalogModels.kt`: `CatalogProduct` carries `isActive`, `isTaxable`, and `modifierGroups`, though `modifierGroups` and `discountEligible` are **not persisted** in `LocalProductEntity`.
- `CatalogRepository.kt:103-106` delegates to transactional `CatalogDao.saveCatalogAtomically`.
- `SelectedOptionsCodec.kt`: zero-dependency escape-safe serialization using `\u001F` / `\u001E` delimiters.

### 6.2 Financial Engine & Active Fail-Closed Safeguards

Zero `Float` or `Double` code occurrences exist in `domain/finance/` or `data/payment/` (only a doc comment at `FinancialEngine.kt:243`). Intermediate arithmetic uses `BigInteger`.

| Safeguard Required by Phase B3 | Verified Status | Exact Source Evidence |
|---|---|---|
| `TaxConfiguration.Unconfigured` active default | **INTACT** | `FinancialEngine.kt:275`, `CartModels.kt:159`, `RoomCartRepository.kt:46`, `InMemoryCartRepository.kt:24` |
| `DiscountSpec.None` active default | **INTACT** | `FinancialEngine.kt:274`, `CartModels.kt:160`, `PaymentAndSaleModels.kt:505`, `RoomCartRepository.kt:129,167,506` |
| `FINANCIAL_CONFIG_INCOMPLETE` fail-closed | **INTACT** | `SaleFinalizerRepository.kt:224-229` (blocks finalization when `!breakdown.isConfigurationComplete`) |
| `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` enforced | **INTACT** | `FinancialEngine.kt:356-371` (blocks mixed taxable/exempt eligible lines under `FixedMinor` + active tax with `applyAfterDiscount = true`) |
| No live network / sync implementation | **INTACT** | `AndroidManifest.xml`, `UnavailableOwnerSyncTransport` (`OwnerSyncModels.kt:172-190`), `MainActivity.kt:63-64`, grep `0` code hits |

Additional financial verification facts:
- `DiscountAuthorizationPolicy.Unconfigured` is active (`FinancialEngine.kt:124`).
- **Subtle default documented:** `FinancialLineInput.discountEligible` defaults to `true` (`FinancialEngine.kt:137`), and `CartLineItem.toFinancialLineInput()` relies on that default (`CartModels.kt:93-99`).
- `validateExpectedBreakdown` and `validateBreakdownConsistency` are enforced (`FinancialEngine.kt:512-678`, `SaleFinalizerRepository.kt:231-242`).

---

## 7. Transactions, Refunds, Customer ID, Staff/Shifts, Receipts & Reporting

- **Payments & References (`PaymentAndSaleModels.kt`):** Only `PaymentMethod.CASH` is enabled. `CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`, and `CREDIT` are disabled fail-closed via `FailClosedExternalPaymentGateway`. `CashTenderValidator` uses pure integer/`BigInteger` math. `LocalTransactionReference` generates provisional `KJ-LOC-yyMMdd-XXXXXXXX` (UTC date + 4-byte `SecureRandom` hex) and UUID v4 `idempotencyKey`.
- **Refunds & Voids:** **0** `processRefund` or `voidSale` methods, workflows, database tables, or UI screens exist. `ProtectedOperation.VOID_FINALIZED_SALE` and `PROCESS_REFUND` are denied fail-closed (`StaffAndAccessModels.kt:45-52`). A pure read-only helper `FinancialEngine.calculateCappedLineRefundMinor(...)` exists (`FinancialEngine.kt:738-764`) with no live caller workflow.
- **Customer Identity (`customerId`):** **0** occurrences anywhere in `app/src/main/`. `PaymentMethod.CREDIT` is disabled fail-closed.
- **Staff Permissions & Shifts (`StaffAndAccessModels.kt`, `ShiftModels.kt`, `StaffAndShiftRepository.kt`):** All 9 `ProtectedOperation` entries are denied by `FailClosedPermissionPolicy`. Shift references follow `KJ-SHF-yyMMdd-XXXXXXXX`. Sales are attributed to shifts via `(businessId, cashierId, sessionSource, timestamp window)` because `sales.shiftId` is absent (`KJ-DB-005`).
- **Receipts & Fiscal Metadata (`ReceiptModels.kt`):** `DEFAULT_BRAND_NAME = "Kurt & Jambo Restaurant"`, nullable `businessAddress`/`businessContact` (omitted when null). `formattedTimestamp` (`lines 90-94`) uses **implicit device timezone** (`KJ-TMP-001`). Hardware printing uses `UnconfiguredReceiptPrinter` stub; sharing uses native `ACTION_SEND` text (`ReceiptShareHelper`).
- **Report Export (`ReportExportModels.kt`):** Zero-dependency RFC 4180 CSV generator with formula-injection neutralization and UTF-8 BOM, shared via `ACTION_SEND`. Zero credentials exported.

---

## 8. Lightweight & Legacy Android Assessment

- **Preserved strengths:** `minSdk = 24`, Room SQLite 3.9+ safe queries, `Mutex`-guarded background `Dispatchers.IO` operations, zero continuous background polling, pure-integer backoff/money math, zero `java.time` runtime code, zero Firebase/HTTP/Coil/CameraX runtime libraries, zero-dependency `org.json` / `SelectedOptionsCodec` / RFC 4180 CSV exporter.
- **Verified APK size:** `app-debug.apk` = **`21,028,915` bytes** (~20.05 MiB).
- **Documented measurement gaps:** Release R8 `classes.dex` size, cold-start latency, heap/PSS footprint on ~2 GB RAM hardware, and low-end flash I/O benchmarks are **not measurable** in this headless container.
