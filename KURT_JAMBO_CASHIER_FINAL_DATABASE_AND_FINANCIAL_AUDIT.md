# Kurt & Jambo Cashier — Final Database & Financial Audit

**Date:** 2026-12-20  
**Scope:** Independent source verification of `KurtJamboDatabase.kt`, DAOs, `FinancialEngine.kt`, `SaleFinalizerRepository.kt`, `ReportingDao.kt`, and `StaffShiftDao.kt`.

---

## 1. Room Database & Migration Audit (`KurtJamboDatabase.kt`, v4)

- **Database file:** `kurt_jambo_cashier.db` (`KurtJamboDatabase.DATABASE_NAME`).
- **Schema version:** `4` with **11 entities** (`LocalProductCategoryEntity`, `LocalProductEntity`, `LocalSaleSummaryEntity`, `LocalCartHeaderEntity`, `LocalCartItemEntity`, `LocalSaleEntity`, `LocalSaleItemEntity`, `LocalPaymentEntity`, `LocalSyncOutboxEntity`, `LocalStaffProfileEntity`, `LocalShiftEntity`).
- **DAOs:** `CatalogDao`, `CartDao`, `SaleDao`, `StaffShiftDao`, `ReportingDao`.
- **Destructive migrations / raw SQL:** **0** `fallbackToDestructiveMigration`, **0** `rawQuery`, **0** `SimpleSQLiteQuery`. `db.execSQL(...)` appears **only** inside static DDL migrations (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`).
- **Historical migration chain verified:**
  - `MIGRATION_1_2`: adds `cart_headers`, `cart_items`, unique/composite indices (non-destructive).
  - `MIGRATION_2_3`: adds `sales`, `sale_items` (`ON DELETE RESTRICT` FK to `sales`), `payments` (`ON DELETE RESTRICT` FK to `sales`), `sync_outbox`, unique `idempotencyKey` / `localReference` / `localPaymentReference` indices (non-destructive).
  - `MIGRATION_3_4`: adds `staff_profiles` (composite PK `businessId, staffId`) and `cashier_shifts` (unique `localReference`, composite indices).
- **Immutability & Business Isolation:**
  - `sales`, `sale_items`, `payments` snapshot product names, prices, options, currency, and cashier name; catalog updates never rewrite history.
  - Only `SaleDao.kt:498` executes `UPDATE sales` (sync status transitions only, never financial totals).
  - Zero `DELETE FROM sales`/`sale_items`/`payments` queries exist.
  - `ReportingDao` strictly filters `s.sessionSource = 'OWNER_AUTHENTICATED' AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'` across all aggregates and enforces `LIMIT :limit` / `LIMIT :limit OFFSET :offset`.
  - `StaffShiftDao` enforces `sessionSource = :sessionSource` and `(:includeDebugPreview = 1 OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')` (`KJ-STF-002` verified intact).
  - `SaleDao` search uses parameterized LIKE escaping (`TransactionHistoryModels.sanitizeAndEscapeLike`).
  - Atomic idempotent checkout (`finalizationMutex` + unique `idempotencyKey` + `saleDao.finalizeSaleAtomically(..., clearCart = true)`) ensures retries return existing sale (`wasDuplicate = true`) and failures preserve the active cart.
- **Audit Note (`KJ-DB-001`, Low/Info):** `exportSchema = false` (`KurtJamboDatabase.kt:25`). Room JSON schema snapshots are not committed to disk; migrations are verified instead via JVM/Robolectric SQLite tests (`KJBatch10FinalApplicationRegressionTest`). Consider enabling `exportSchema = true` before future v5+ schema changes for `KJ-BLK-001`.

---

## 2. Financial Engine & `KJ-FIN-002` Source Verification

- **Integer minor-unit arithmetic:** Confirmed **0** `Float` / `Double` / `toFloat` / `toDouble` financial calculations anywhere in `domain/`, `data/`, `ui/checkout/`, or `ui/cart/`.
- **Overflow safety:** Custom API-24-compatible `safeAdd`, `safeSubtract`, `safeMultiply` (two's-complement checks) + exact `BigInteger` intermediate arithmetic in `multiplyDivideRounded` supporting all 5 rounding modes (`HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, `UP`).
- **Explicit tax & discount contracts:** `TaxConfiguration.Unconfigured` is distinct from `ZeroTax`; `DiscountSpec.None` default; `DiscountAuthorizationPolicy.Unconfigured` default.

### Direct Verification of `KJ-FIN-002`

| Audit Question | Verified Answer |
| --- | --- |
| 1. Is the defect still present? | **Yes.** `FinancialEngine.kt:258–259, 432–456` accumulates `discountEligibleSubtotalMinor` and `taxableSubtotalMinor` independently without `taxableAndDiscountEligibleSubtotalMinor`, and uses `if (taxableSubtotalMinor == discountEligibleSubtotalMinor)` shortcut when `applyAfterDiscount = true`. |
| 2. Is it reachable through any production path? | **No.** Verified across all call sites. |
| 3. Are the fail-closed restrictions still enforced? | **Yes — all 4 gates intact:** (1) `TaxConfiguration.Unconfigured` default (`RoomCartRepository.kt:46`, `InMemoryCartRepository.kt:24`, `CartModels.kt:159`), (2) `DiscountSpec.None` (`RoomCartRepository.kt:129, 167, 506`, `PaymentAndSaleModels.kt:505`), (3) `discountEligible = true` default (`FinancialEngine.kt:137`), and (4) `FINANCIAL_CONFIG_INCOMPLETE` block (`SaleFinalizerRepository.kt:223–228`). |
| 4. Is line-level allocation still missing? | **Yes.** `SaleFinalizerRepository.kt:329–331` still persists `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, and `finalLineTotalMinor = lineBreakdown.lineSubtotalMinor`. |
| 5. When does it become commercially relevant? | Only when `applyAfterDiscount = true` **and** live taxes + live discounts are enabled **and** mixed taxable/discount-eligible lines exist. |
| 6. Safe under currently supported configuration? | **Yes.** Live sales finalization remains blocked until Owner fiscal policy (`KJ-BLK-001`) is supplied; safe to declare Cashier development complete with this documented restriction. |
| Recommended resolution | Track `taxableAndDiscountEligibleSubtotalMinor` intersection, replace the equality shortcut with intersection-based proportional allocation, and persist deterministic per-line `discountAllocationMinor`/`taxAllocationMinor`/`finalLineTotalMinor` when implementing `KJ-BLK-001` (with regression tests in `KJFin002FinancialEdgeCaseAuditTest.kt`). |
