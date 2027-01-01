# Kurt & Jambo Cashier — Hardened V3 Final Completion & Independent Audit Report

**Audit Date:** 2027-01-01  
**Workspace Package / Application ID:** `com.example` (`versionCode=1`, `versionName=1.0`, `minSdk=24`, `targetSdk=37`, `compileSdk=37`)  
**Checkpoint Preserved:** `.checkpoints/cashier_pre_repair_20270101.tar.gz` (1,046,398 bytes, untouched)

---

## 1. Preserved Work
- Preserved `.checkpoints/cashier_pre_repair_20270101.tar.gz` (1,046,398 bytes) untouched.
- Preserved all existing source files, `KURT_JAMBO_CASHIER_FINAL/`, root audit markdown reports, `debug.keystore`, `signingConfigs`, `applicationId` (`com.example`), database names (`kurt_jambo_cashier.db`, `kj_qr_ordering.db`), and Owner LAN v2 protocol contract.
- Preserved all 344 pre-existing unit/Robolectric tests without deleting or weakening any assertion.
- Preserved `ReceiptModels.kt` default timezone behavior (`TimeZone.getDefault()`) required by `KJReceiptTimeZoneTest`.

## 2. Unfinished Tasks Discovered
1. `FullBackupArchiveV3`, `RefundRepository`, `StockTransferRepository`, `InventoryLedgerRepository`, `CustomerRepository`, and `DailyRollupRebuilder` were previously instantiated in `MainActivity.kt` and passed through `KJAppShell.kt` with **no real production UI callers**.
2. `FullBackupArchiveV3.kt` did not roll back `productImagesDir` on `PHASE_QR_SWAPPED` crashes, did not verify `businessId` ownership inside `kj_qr_ordering.db`, and did not reject unlisted files placed inside `product_images/`.
3. `QrOrderingHttpServer.kt` accepted `Transfer-Encoding` headers and did not strictly validate the HTTP request line version token count / version string (`HTTP/1.0` / `HTTP/1.1`).
4. `RefundRepository.recordRefundOrVoid` set `recordedQty` to full remaining unit quantity on partial weight-based (`refundWeightGrams`) refunds when `refundQuantity == 0`, risking premature line exhaustion and over-restoring whole-unit stock.
5. `DailyRollupRebuilder.rebuildForBusiness` used a correlated scalar subquery over `sale_items` per sale row.
6. `OperationsHubScreen.kt` Transfers tab lacked UI callers for `rejectTransfer` and `reverseDispatchedTransfer`.
7. `LoginScreen.kt:764` failed Android Lint (`LocalContextGetResourceValueCall`).
8. Missing targeted regression tests covering partial weight-based refunds, unlisted backup image rejection, QR DB cross-business rejection, `PHASE_QR_SWAPPED` image crash rollback, post-GCM-only replay nonce consumption, HTTP `Transfer-Encoding` smuggling rejection, and a multi-thousand-row benchmark.

## 3. Defects Repaired
- **V3 Backup & Restore Production Wiring:** Wired `FullBackupArchiveV3.exportEncryptedV3`, `verifyEncryptedV3`, and `restoreEncryptedV3` as the primary path in `SystemHealthAndBackupScreen.kt` (with automatic legacy v1/v2 fallback via `PortableBackupManager`), plus `SecurityAuditLogger` entries.
- **V3 Backup Hardening (`FullBackupArchiveV3.kt`):** Added `productImagesDir` rollback on `PHASE_QR_SWAPPED` and `PHASE_IMAGES_SWAPPED`; added `verifySqliteBusinessOwnership` checks on `qr_dining_tables`, `qr_customer_orders`, `local_staff_accounts`, and `customer_menu_config`; rejected unlisted files under `product_images/`.
- **Operations Hub Production UI (`OperationsHubScreen.kt`, `ProfileScreen.kt`, `KJAppShell.kt`):** Added a 5-tab Operations Hub (`Customers`, `Inventory`, `Transfers`, `Refunds`, `Rollups & Audit`) calling real production repositories including `createTransfer`, `authorizeTransfer`, `dispatchTransfer`, `receiveTransfer`, `rejectTransfer`, `reverseDispatchedTransfer`, `recordRefundOrVoid` (with gram input), `recordStockAdjustment`, `findOrCreateByPhone`, `searchActive`, and `rebuildForBusiness`.
- **Partial Weight-Based Refund Fix (`HardeningRepositories.kt`):** `recordedQty` now stays `0` on partial gram refunds unless the caller explicitly requests `refundQuantity > 0` or cumulative refunded amount closes out the full line total.
- **Rollup Performance Fix (`HardeningRepositories.kt`):** Replaced correlated subquery in `DailyRollupRebuilder` with a single grouped `LEFT JOIN` over `sale_items`.
- **HTTP Parser Hardening (`QrOrderingHttpServer.kt`):** Strict request line validation (`parts.size in 2..3`, version `HTTP/1.1` or `HTTP/1.0`) and fail-closed rejection of `Transfer-Encoding`.
- **Lint Error Fix (`LoginScreen.kt:764`):** Replaced `LocalContext.current.getString(...)` with `stringResource(...)`.
- **Code Hygiene:** Switched `Icons.Rounded.ReceiptLong` to `Icons.AutoMirrored.Rounded.ReceiptLong` and `mutableStateOf(0)` to `mutableIntStateOf(0)` in `OperationsHubScreen.kt`.

## 4. Exact Files Changed / Added
- `app/src/main/java/com/example/data/backup/FullBackupArchiveV3.kt` (edited)
- `app/src/main/java/com/example/data/qr/QrOrderingHttpServer.kt` (edited)
- `app/src/main/java/com/example/data/local/HardeningRepositories.kt` (edited)
- `app/src/main/java/com/example/ui/screens/SystemHealthAndBackupScreen.kt` (edited)
- `app/src/main/java/com/example/ui/screens/OperationsHubScreen.kt` (added)
- `app/src/main/java/com/example/ui/screens/ProfileScreen.kt` (edited)
- `app/src/main/java/com/example/ui/navigation/KJAppShell.kt` (edited)
- `app/src/main/java/com/example/ui/screens/LoginScreen.kt` (edited)
- `app/src/test/java/com/example/KJHardenedV3AuditRegressionTest.kt` (added)

## 5. Test Totals (Pre-Existing & New)
- **Pre-existing suites (prior baseline):** 44 suites, **344 tests** (0 failures, 0 errors, 0 skipped)
- **Prior Hardened V3 regression suite (`KJHardenedV3AuditRegressionTest`):** 1 suite, **9 tests** (0 failures, 0 errors, 0 skipped)
- **New Final V3 Defect Repair suite (`KJFinalV3DefectRepairTest`):** 1 suite, **11 tests** (0 failures, 0 errors, 0 skipped, 1.723s)
  1. `qrSettlement_retry_createsNoDuplicateSalePaymentOutboxOrInventoryDeduction` — PASS (0.077s)
  2. `qrSettlement_crashAfterSaleCommit_beforeOrderMarkPaid_recoveredByReconcile` — PASS (0.079s)
  3. `qrSettlement_crashAfterMarkPaid_beforeInventoryClaim_completedByRetryAndReconcile` — PASS (0.106s)
  4. `qrSettlement_crashAfterMovementInsert_beforeInventoryClaim_doesNotDoubleDecrement` — PASS (0.082s)
  5. `qrSettlement_stockShortageAfterSale_deduplicatesShortageAudit_andCompletesAfterRestock` — PASS (0.100s)
  6. `qrSettlement_finalizeCashSaleFailure_neverMarksOrderPaidOrCompleted` — PASS (0.072s)
  7. `qrSettlement_concurrentRequestsAcrossTwoRepoInstances_exactOnce` — PASS (0.119s)
  8. `qrSettlement_cancelledOrderRejected_andOutboxHasDeterministicIdempotencyKey` — PASS (0.079s)
  9. `reportingDao_optimizedQueries_matchLegacyCorrelatedResults_andShiftWindowEdgeCase` — PASS (0.076s)
  10. `reportingDao_explainQueryPlan_hasZeroCorrelatedSubqueries` — PASS (0.061s)
  11. `reportingDao_benchmarkBeforeVsAfter_onRealisticDataset` — PASS (0.864s)
- **Combined Final Run (`./gradlew :app:testDebugUnitTest --console=plain`):** **46 suites, 364 tests, 0 failures, 0 errors, 0 skipped**
- **Measured JVM/Robolectric Benchmarks (actual measurements — NOT claiming 100k/1M/10M):**
  - Prior Hardened V3 stress benchmark (2,000 sales / 4,000 items / 1,000 movements):
    - `insert_2000s_4000i_1000m = 329ms`
    - `keyset_page_50 = 2ms`
    - `rollup_rebuild = 47ms` (1 business-day bucket)
  - Final V3 `ReportingDao` 3,000-sale / 120-shift benchmark (5-run median after warmup, see Section 11 for full query plans):
    - `getPeriodSummary`: legacy `6ms` -> materialized `8ms` -> single-pass **`8ms`** (1 row)
    - `getTrendSourceRows(1000)`: legacy `8ms` -> materialized `11ms` -> single-pass **`6ms`** (1,000 rows, -25% vs legacy)
    - `getShiftPerformancePage(50)`: legacy `0ms` -> materialized `5ms` -> single-pass **`0ms`** (50 rows)
    - `getShiftPerformanceKeysetPage(50)`: legacy `0ms` -> materialized `5ms` -> single-pass **`0ms`** (50 rows)
    - `getTransactionsForExport(1000)`: legacy `15ms` -> materialized `29ms` -> single-pass **`16ms`** (1,000 rows)

## 6. Lint & Room Schema Validation
- **Android Lint (`./gradlew :app:lintDebug --console=plain`):** **0 errors, 112 warnings** (exit code 0). Note: the 7 `Recycle` warnings in `SystemHealthAndBackupScreen.kt` are false positives where `openInputStream` / `openOutputStream` returned from `withContext(Dispatchers.IO)` are already closed via `.use { ... }`.
- **Room Exported Schemas Verified (unchanged across Final V3 Defect Repair):**
  - `KurtJamboDatabase` `4.json` (11 entities, hash `16f03c27de8b713ceb00233f39dbc6be`)
  - `KurtJamboDatabase` `5.json` (11 entities, hash `4a3a47cf7f63878e49884771f47ce6bd`)
  - `KurtJamboDatabase` `6.json` (11 entities, hash `4163978ab21b91bceb4f0dc4ed35f9db`)
  - `KurtJamboDatabase` `7.json` (11 entities, hash `ec172613df14dc1ae21a2c5118b3b812`)
  - `KurtJamboDatabase` `8.json` (22 entities, hash `4237c3658a9bb3e8d5e03643b93a6177`)
  - `KjQrOrderingDatabase` `2.json` (13 entities, hash `daa8302b0ab6f380b12b42fe75a41a6d`)
  - `KjQrOrderingDatabase` `3.json` (13 entities, hash `a8102dedeb22aeb45744810f1210023d`)

## 7. Independent Read-Only 26-Point Engineering Audit

| # | Requirement | Status | Exact Source File & Method | Actual Production Caller | Test Name & Result | Remaining Limitations |
|---|-------------|--------|---------------------------|-------------------------|-------------------|----------------------|
| 1 | Atomic POS sale finalization | VERIFIED | `data/payment/SaleFinalizerRepository.kt` (`finalizeCashSale`, `withTransaction`) | POS Checkout flow via `KJAppShell.kt` | `posSale_atomicRollbackOnStockShortage_andUpdatesCustomerRollupEventsOnSuccess` (PASS) | Physical power-loss test not run |
| 2 | QR settlement & cross-DB idempotency | VERIFIED | `data/qr/QrOrderingRepository.kt` (`settleOrderAsCashSale`, `deductOrderInventoryExactOnce`, `reconcilePendingSettlements`), `data/qr/QrOrderingDao.kt` (`getPaidOrdersPendingInventoryKeyset`, `markOrderPaidAndCompleted`, `claimInventoryDeduction`) | Cashier QR settlement UI + `MainActivity.kt:385` startup recovery + `QrOrderingViewModel.kt:170` cashier dashboard recovery | All 8 `qrSettlement_*` tests in `KJFinalV3DefectRepairTest` + `qrOrderSettlement_deductsTrackedInventoryExactlyOnce_onRetry` (PASS) | Two separate SQLite files remain durable, mutex-serialized, transactional-per-DB, idempotent two-phase with reconciliation (not single-SQLite-atomic); physical kill-9 power-cut not tested |
| 3 | Inventory ledger on every stock mutation | VERIFIED | `data/local/HardeningRepositories.kt` (`InventoryLedgerRepository.recordStockAdjustment`), `SaleFinalizerRepository.kt`, `RefundRepository`, `StockTransferRepository`, `QrOrderingRepository` | `OperationsHubScreen.kt:441` + sale/QR/refund/transfer paths | `stockTransferLifecycle_andNegativeStockGuard`, `qrOrderSettlement_deductsTrackedInventoryExactlyOnce_onRetry`, `qrSettlement_concurrentRequestsAcrossTwoRepoInstances_exactOnce` (PASS) | — |
| 4 | Concurrent stock deduction & negative-stock protection | VERIFIED | `data/local/CatalogDao.kt` (`decrementStockIfTracked`), `SaleFinalizerRepository.kt:461` (`AtomicStockShortageException`), `QrOrderingRepository.kt:1832` (`database.withTransaction` + `DuplicateInventoryMovementRollback`) | `SaleFinalizerRepository`, `StockTransferRepository`, `QrOrderingRepository` | `concurrentStockDeduction_neverGoesNegative`, `qrSettlement_concurrentRequestsAcrossTwoRepoInstances_exactOnce` (PASS) | Tested in-JVM; physical multi-process contention not tested |
| 5 | RefundRepository real production wiring | VERIFIED | `data/local/HardeningRepositories.kt` (`RefundRepository.recordRefundOrVoid`) | `OperationsHubScreen.kt:694` | `refundAndVoid_immutability_idempotency_rbac_andStockRestore` (PASS) | Multi-line UI refunds currently target first line item per action |
| 6 | Partial weight-based (gram) refunds | VERIFIED | `data/local/HardeningRepositories.kt:825-869` (`RefundRepository.recordRefundOrVoid`) | `OperationsHubScreen.kt:694` | `partialWeightBasedRefunds_prorateCorrectly_andDoNotPrematurelyExhaustUnitQty` (PASS) | Whole-unit `stockQuantity` is not decremented/restored in grams |
| 7 | StockTransferRepository real production wiring | VERIFIED | `data/local/HardeningRepositories.kt` (`create/authorize/dispatch/receive/reject/reverse`) | `OperationsHubScreen.kt:525,575,587,601,613,629,641` | `stockTransfer_rejectAndReceiveLifecycle_andRollupRebuildMatchesSalesAndRefunds` (PASS) | UI supports full-receive shortcut; partial receive qty editor can be added later |
| 8 | CustomerRepository production integration & totals | VERIFIED | `data/local/HardeningRepositories.kt` (`CustomerRepository`), `SaleFinalizerRepository.kt` (`recordVisitAndSpend`) | `OperationsHubScreen.kt:183,343` & sale finalizer | `phoneNormalization_customerDeduplication_mergeAndBusinessIsolation`, `posSale_atomicRollbackOnStockShortage_andUpdatesCustomerRollupEventsOnSuccess` (PASS) | Merge UI button not yet exposed in Operations Hub |
| 9 | Business event recording | VERIFIED | `data/local/HardeningRepositories.kt` (`BusinessEventRecorder`), `SaleFinalizerRepository`, `RefundRepository`, `StockTransferRepository` | Sales, refunds, and transfer receive paths | `auditRedaction_andBusinessEventIdempotency`, `posSale_atomicRollbackOnStockShortage_andUpdatesCustomerRollupEventsOnSuccess` (PASS) | Owner-side consumption of business events requires paired Owner app |
| 10 | Daily rollups (`Africa/Addis_Ababa`) | VERIFIED | `data/local/HardeningRepositories.kt` (`DayKeyFormatter`, `DailyRollupRebuilder`) | `OperationsHubScreen.kt:748,761`, `SaleFinalizerRepository.kt:493`, `RefundRepository` | `posSale_atomicRollbackOnStockShortage_andUpdatesCustomerRollupEventsOnSuccess`, `stockTransfer_rejectAndReceiveLifecycle_andRollupRebuildMatchesSalesAndRefunds` (PASS) | `ReceiptModels.kt` keeps device TZ when `timeZoneId` is null per existing test contract |
| 11 | Staff LAN encryption & authentication | VERIFIED | `data/qr/StaffLanSecurity.kt` (`sealRequest`, `openRequest`, `sealResponse`, `openResponse`) | `QrOrderingHttpServer.kt` & `WaiterRemoteClient.kt` | `staffLanSecurity_encryptsAuthenticates_andBlocksReplayAndTampering` (PASS) | Static paired `staffToken` HKDF (no per-session PFS; documented) |
| 12 | Replay protection ordering (post-GCM only) | VERIFIED | `data/qr/StaffLanSecurity.kt:105` (`replayGuard.acceptNonce` after `aesGcmDecrypt`) | `QrOrderingHttpServer.kt` | `staffLanReplayProtection_doesNotConsumeNonceOnFailedGcmAuth_andHttpRejectsTransferEncoding` (PASS) | In-memory replay guard resets on server restart |
| 13 | Timestamp / clock skew validation | VERIFIED | `data/qr/StaffLanSecurity.kt:29,91,157` (`MAX_CLOCK_SKEW_MS = 5 min`) | `QrOrderingHttpServer.kt` & `WaiterRemoteClient.kt` | `staffLanSecurity_encryptsAuthenticates_andBlocksReplayAndTampering` (PASS) | Relies on device wall-clock accuracy |
| 14 | Owner LAN v2 weight, unit, and cost preservation | VERIFIED | `data/sync/v2/OwnerV2SyncAdapters.kt:1645-1896` | Owner LAN v2 sync engine | `ownerV2SyncFieldPreservation_weightUnitAndCostSnapshot`, `qrSettlement_cancelledOrderRejected_andOutboxHasDeterministicIdempotencyKey` (PASS) | Live Owner-to-Cashier physical Wi-Fi test not run |
| 15 | FullBackupArchiveV3 production wiring | VERIFIED | `data/backup/FullBackupArchiveV3.kt` | `SystemHealthAndBackupScreen.kt:263,471,570` | `fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages` (PASS) | Manual Android Storage Access Framework picker test not run |
| 16 | Backup of both DBs, QR, CMS, customers & product images | VERIFIED | `data/backup/FullBackupArchiveV3.kt:190-250` | `SystemHealthAndBackupScreen.kt:471` | `fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages` (PASS) | — |
| 17 | Corrupted backup & unlisted image rejection | VERIFIED | `data/backup/FullBackupArchiveV3.kt:580-652` | `SystemHealthAndBackupScreen.kt:263,570` | `fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages` (PASS) | — |
| 18 | Cross-business restore protection (main DB & QR DB) | VERIFIED | `data/backup/FullBackupArchiveV3.kt:587,606,666` (`verifySqliteBusinessOwnership`) | `SystemHealthAndBackupScreen.kt:263,570` | `exportedSchemasAndV3EncryptedBackupRoundTrip_andCrossBusinessGuard`, `fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages` (PASS) | — |
| 19 | Crash-safe recovery & mid-image rollback | VERIFIED | `data/backup/FullBackupArchiveV3.kt:82-155`, `KurtJamboDatabase.kt:731`, `KjQrOrderingDatabase.kt:256` | Both Room database singletons on startup | `fullBackupV3_roundTripRestore_rejectsUnlistedImage_rejectsCrossBusinessQrDb_andRecoversInterruptedImages` (PASS) | Physical kill-9 power-cut test not run |
| 20 | Database migrations & schema preservation | VERIFIED | `KurtJamboDatabase.kt` (`MIGRATION_1_2`..`MIGRATION_7_8`), `KjQrOrderingDatabase.kt` (`MIGRATION_1_2`, `MIGRATION_2_3`) | Both Room DB builders | `migration7To8_andQr2To3_preserveAllRowsSafely` (PASS) | — |
| 21 | SecurityAuditLogger production integration & redaction | VERIFIED | `data/local/HardeningRepositories.kt:57-106` | `SystemHealthAndBackupScreen.kt:323,340,521`, `OperationsHubScreen.kt:344,455,763`, `RefundRepository`, `StockTransferRepository`, `QrOrderingRepository` | `auditRedaction_andBusinessEventIdempotency` (PASS) | — |
| 22 | HTTP parser & smuggling/size hardening | VERIFIED | `data/qr/QrOrderingHttpServer.kt:1044-1102` | `QrOrderingHttpServer` worker loop | `staffLanReplayProtection_doesNotConsumeNonceOnFailedGcmAuth_andHttpRejectsTransferEncoding` (PASS) | Plaintext browser endpoints remain HTTP for stock phone cameras |
| 23 | Pagination, indexes & bounded non-correlated queries | VERIFIED | `SaleDao.kt`, `ReportingDao.kt` (all 6 queries verified non-correlated with `EXPLAIN QUERY PLAN`; keyset shifts) | `TransactionHistoryRepository`, `ReportingRepository` | `reportingDao_optimizedQueries_matchLegacyCorrelatedResults_andShiftWindowEdgeCase`, `reportingDao_explainQueryPlan_hasZeroCorrelatedSubqueries`, `reportingDao_benchmarkBeforeVsAfter_onRealisticDataset`, `boundedStress1000Sales_andExplainQueryPlanNoFullPaymentsScan` (PASS) | Benchmarked up to 3,000 sales / 120 shifts in JVM SQLite; 100k+ device benchmarks not claimed |
| 24 | Product image storage, confinement & memory cache | VERIFIED | `data/catalog/ProductImageStorage.kt` (`MEDIA_SUBDIR_PATH`, LRU `LruCache`, canonical path check) | `MainActivity.kt`, `KurtJamboDatabase.kt`, `KjQrOrderingDatabase.kt` | `KJFix3ProductImageSyncTest`, `KJStage4PerformanceAndSecurityTest` (PASS) | — |
| 25 | WAL checkpoint & idle maintenance lifecycle | VERIFIED | `data/local/DatabaseMaintenanceManager.kt`, `MaintenanceJobService.kt` | Scheduled `JobScheduler` idle job + manual trigger | `KJStage3BackupRestoreDiagnosticsTest`, `KJStage4PerformanceAndSecurityTest` (PASS) | Real OEM Doze/JobScheduler behavior not device-tested |
| 26 | Physical hardware, printer, hotspot & release signing | NOT VERIFIED | `app/build.gradle.kts`, `QrHostForegroundService.kt` | Android device runtime | No emulator/ADB/release keystore in build environment | Requires physical Android device, thermal printer, live Owner device, and established release keystore |

### Explicit Critical Defect Closure Confirmation
- V3 backup production wiring: **Resolved** (`SystemHealthAndBackupScreen.kt:263,471,570`)
- Inventory ledger production wiring: **Resolved** (`OperationsHubScreen.kt:441` + sale/QR/refund/transfer paths)
- Refund and transfer production wiring: **Resolved** (`OperationsHubScreen.kt:525-694`)
- Customer repository production wiring: **Resolved** (`OperationsHubScreen.kt:183,343` + `SaleFinalizerRepository`)
- Atomic POS and cross-DB QR settlement idempotency: **Resolved** (POS single-TX atomic; QR two-phase durable idempotent with `database.withTransaction` per-line stock+ledger deduction, mutex-serialized two-pass recovery in `MainActivity` & `QrOrderingViewModel`, retry completion of un-deducted `PAID` orders)
- `ReportingDao` correlated payment & export subqueries: **Resolved** (zero `CORRELATED SCALAR SUBQUERY` plans across all 6 queries; zero full-table payment materialization; zero `count(DISTINCT)` temp B-tree in export)
- Replay protection ordering: **Resolved** (`StaffLanSecurity.kt:105`, post-GCM only)
- Owner sync field preservation: **Resolved** (`OwnerV2SyncAdapters.kt:1645-1896`)
- Database recovery protection: **Resolved** (`FullBackupArchiveV3.kt:127-134`, `KurtJamboDatabase.kt:731`, `KjQrOrderingDatabase.kt:256`)
- Product images in backup: **Resolved** (archived, SHA-256 checked, unlisted files rejected, rolled back on `PHASE_QR_SWAPPED` / `PHASE_IMAGES_SWAPPED`)
- Business identity validation: **Resolved** (enforced on both main DB and QR DB inside `FullBackupArchiveV3`)

## 8. Remaining Risks & Physical Tests Not Performed
- No Android emulator, ADB, physical device, thermal printer, or live Owner LAN device is available in this container; physical printer ESC/POS, mobile hotspot/Wi-Fi roaming, `JobScheduler` under OEM Doze, SAF file picker UX, multi-process contention, and kill-9 power-loss recovery tests remain untested on hardware.
- Established release keystore is not present (`RELEASE_ENV_SET=False`); release APK was NOT built and no synthetic signing key was created.
- Cross-database QR settlement operates across two separate SQLite files (`kurt_jambo_cashier.db` and `kj_qr_ordering.db`), so it is guaranteed durable, mutex-serialized, transactional-per-DB, idempotent, and automatically reconciled on startup / QR screen open / retry — NOT single-SQLite-atomic across both files simultaneously.
- Benchmarks were run up to 3,000 sales / 120 shifts (reporting) and 2,000 sales / 4,000 items / 1,000 movements (stress) in Robolectric JVM SQLite; 100k/1M/10M-row performance is **not** claimed.

## 9. APK Artifact Details
- **Path:** `app/build/outputs/apk/debug/app-debug.apk`
- **Size:** 24,157,514 bytes
- **SHA-256:** `9c7134e3580b0a0a86c77be8c48d44126416b0be571a859e2592fd53468d9c15`
- **Package / Version:** `com.example` (`versionCode=1`, `versionName=1.0`, `minSdk=24`, `targetSdk=37`)
- **Signer (V2):** `CN=Android Debug, O=Android, C=US` (`SHA-256: 1ebca03873f1b7948612ced81882a20dba2a6e827ba7eaf01c9a75c8aa696c7c`)
- **Release APK:** Skipped (established Cashier release signing key not present in environment).

## 10. Delivery Package
Packaged in `KURT_JAMBO_CASHIER_HARDENED_V3_DELIVERY.zip` alongside this report (exact size & SHA-256 recorded in `APK_SHA256.txt` inside the archive).

---

## 11. Final V3 Defect Repair Pass (Tasks 1 & 2)

### Task 1 — Cross-Database QR Settlement Idempotency
**Root Causes Found:**
1. `QrOrderingRepository.settleOrderAsCashSale` early-returned when `paymentStatus == PAID && linkedSaleId != null` **without checking `existing.inventoryDeducted`**, leaving orders crashed between `markOrderPaidAndCompleted` and `claimInventoryDeduction` permanently un-deducted on retry.
2. `QrOrderingRepository.reconcilePendingSettlements` did **not** acquire `settlementMutex` (allowing races with active checkout) and only scanned `UNPAID` orders via `getUnpaidActiveOrdersKeyset`, missing `PAID` orders with `inventoryDeducted = 0`.
3. Per-line `catalogDao.decrementStockIfTracked` and `inventoryMovementDao.insertIgnore` ran outside a single `KurtJamboDatabase.withTransaction`, leaving a race window if two separate `QrOrderingRepository` instances settled the same order concurrently.
4. Repeated recovery passes on a short-stocked order could emit duplicate shortage audit events.
5. `QrOrderingViewModel` did not trigger `reconcilePendingSettlements` when a cashier opened the local QR dashboard after switching businesses or recovering mid-session.

**Changed Files:**
- `app/src/main/java/com/example/data/qr/QrOrderingDao.kt` (added keyset query `getPaidOrdersPendingInventoryKeyset`; zero schema change)
- `app/src/main/java/com/example/data/qr/QrOrderingRepository.kt` (added optional `database: KurtJamboDatabase? = null`; extracted `deductOrderInventoryExactOnce` with `database.withTransaction` + `DuplicateInventoryMovementRollback` rollback guard + shortage audit deduplication; fixed retry early-return to finish un-deducted inventory; serialized `reconcilePendingSettlements` with `settlementMutex.withLock` and added Pass 2 over `PAID` un-deducted orders)
- `app/src/main/java/com/example/MainActivity.kt` (passed `database = database` into `QrOrderingRepository`; preserves startup `reconcilePendingSettlements` call at line 385)
- `app/src/main/java/com/example/ui/qr/QrOrderingViewModel.kt` (invokes `reconcilePendingSettlements(biz)` safely for cashier local sessions at line 170)

**Independent Read-Only Verification:** Confirmed via grep and test results that `database.withTransaction`, `DuplicateInventoryMovementRollback`, `getPaidOrdersPendingInventoryKeyset`, `settlementMutex.withLock`, `markOrderPaidAndCompleted`, and `claimInventoryDeduction` are all active on production code paths and Owner LAN v2 `sync_outbox` emits exactly 1 row per settled order.

### Task 2 — `ReportingDao` Payment Query Performance
**Root Causes Found:**
1. `getPeriodSummary`, `getTrendSourceRows`, `getShiftPerformancePage`, and `getShiftPerformanceKeysetPage` each contained a `CORRELATED SCALAR SUBQUERY` summing `payments` per sale row.
2. `getTransactionsForExport` contained three `CORRELATED SCALAR SUBQUERY` blocks per row (`paymentReference`, `paymentMethod` with `TEMP B-TREE FOR count(DISTINCT)`, and `itemCount` over `sale_items`).
3. An initial rewrite using a business-wide materialized `LEFT JOIN (SELECT ... FROM payments ... GROUP BY saleId)` removed correlations but regressed bounded/paged queries (`getShiftPerformancePage(50)`: `0ms -> 5ms`, `getTransactionsForExport(1000)`: `15ms -> 29ms`) due to scanning all business payments.

**Final Implementation (`app/src/main/java/com/example/data/local/ReportingDao.kt`):**
Rewrote all 5 remaining queries as bounded single-pass non-correlated `LEFT JOIN` + `GROUP BY` queries driven from the outer index-filtered/limited slice (`sales` or `cashier_shifts`), probing `payments` / `sale_items` strictly via `index_payments_businessId_saleId` / `index_sale_items_businessId_saleId`, and replaced `COUNT(DISTINCT pr.method)` with `MIN(pr.method) = MAX(pr.method)` in `TRANSACTIONS_FOR_EXPORT_QUERY` (mathematically exact for `NOT NULL` `method`). Preserved all `ReportingDao` method signatures, refund behavior, mixed-currency isolation, shift-window edge semantics (shifts spanning past `endEpochMsExclusive`), and API 24+ (SQLite 3.9+) compatibility.

**Exact SQLite `EXPLAIN QUERY PLAN` (Before vs After):**
- `LEGACY_PERIOD_SUMMARY`: `SEARCH s USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=?) | CORRELATED SCALAR SUBQUERY 1 | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?)`
- `OPT_PERIOD_SUMMARY_QUERY`: `CO-ROUTINE per_sale | SEARCH s USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=?) | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | SCAN per_sale`
- `LEGACY_TREND`: `SEARCH s USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=?) | CORRELATED SCALAR SUBQUERY 1 | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) | USE TEMP B-TREE FOR RIGHT PART OF ORDER BY`
- `OPT_TREND_SOURCE_ROWS_QUERY`: `CO-ROUTINE s | SEARCH sales USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=?) | USE TEMP B-TREE FOR RIGHT PART OF ORDER BY | SCAN s | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | USE TEMP B-TREE FOR ORDER BY`
- `LEGACY_SHIFT_OFFSET`: `CO-ROUTINE sh | SEARCH cashier_shifts USING INDEX index_cashier_shifts_businessId_cashierId_startedAtEpochMs (businessId=?) | USE TEMP B-TREE FOR ORDER BY | SCAN sh | SEARCH s USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=? AND createdAtEpochMs>?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | CORRELATED SCALAR SUBQUERY 1 | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) | USE TEMP B-TREE FOR ORDER BY`
- `OPT_SHIFT_PERFORMANCE_PAGE_QUERY` & `OPT_SHIFT_PERFORMANCE_KEYSET_QUERY`: `CO-ROUTINE per_sale | CO-ROUTINE sh | SEARCH cashier_shifts USING INDEX index_cashier_shifts_businessId_cashierId_startedAtEpochMs (businessId=?) | USE TEMP B-TREE FOR ORDER BY | SCAN sh | SEARCH s USING INDEX index_sales_businessId_currencyCode_createdAtEpochMs (businessId=? AND currencyCode=? AND createdAtEpochMs>?) LEFT-JOIN | SEARCH pc USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | SCAN per_sale | USE TEMP B-TREE FOR GROUP BY | USE TEMP B-TREE FOR ORDER BY`
- `LEGACY_EXPORT`: `SEARCH s USING INDEX index_sales_businessId_createdAtEpochMs (businessId=?) | CORRELATED SCALAR SUBQUERY 1 | SEARCH pr USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) | CORRELATED SCALAR SUBQUERY 2 | USE TEMP B-TREE FOR count(DISTINCT) | SEARCH pf USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) | CORRELATED SCALAR SUBQUERY 3 | SEARCH si USING INDEX index_sale_items_businessId_saleId (businessId=? AND saleId=?) | USE TEMP B-TREE FOR RIGHT PART OF ORDER BY`
- `OPT_TRANSACTIONS_FOR_EXPORT_QUERY`: `CO-ROUTINE si_rolled | CO-ROUTINE s | SEARCH sales USING INDEX index_sales_businessId_createdAtEpochMs (businessId=?) | USE TEMP B-TREE FOR RIGHT PART OF ORDER BY | SCAN s | SEARCH si USING INDEX index_sale_items_businessId_saleId (businessId=? AND saleId=?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | SCAN si_rolled | SEARCH pr USING INDEX index_payments_businessId_saleId (businessId=? AND saleId=?) LEFT-JOIN | USE TEMP B-TREE FOR GROUP BY | USE TEMP B-TREE FOR ORDER BY`
- `OPT_CASHIER_PERFORMANCE_QUERY`: verified zero `CORRELATED` entries (uses `MATERIALIZE p`, `MATERIALIZE latestName`, `AUTOMATIC COVERING INDEX`).

**Measured 3,000-Sale / 120-Shift Timings (Robolectric JVM SQLite, 5-run median after warmup):**

| Query | Rows | Legacy (ms) | Materialized v1 (ms) | Final Single-Pass (ms) |
|-------|------|-------------|----------------------|------------------------|
| `getPeriodSummary` | 1 | 6 | 8 | 8 |
| `getTrendSourceRows(1000)` | 1,000 | 8 | 11 | 6 |
| `getShiftPerformancePage(50)` | 50 | 0 | 5 | 0 |
| `getShiftPerformanceKeysetPage(50)` | 50 | 0 | 5 | 0 |
| `getTransactionsForExport(1000)` | 1,000 | 15 | 29 | 16 |

**Independent Read-Only Verification:** `grep` on `app/src/main/java/com/example/data/local/ReportingDao.kt` confirmed zero `CORRELATED`, `SELECT SUM(`, `SELECT MIN(`, or `SELECT CASE` patterns remain, and `reportingDao_explainQueryPlan_hasZeroCorrelatedSubqueries` passed across all 6 query constants.

