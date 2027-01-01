# Kurt & Jambo Cashier — Batch 9 Pre-Implementation Audit

**Date:** 2026-12-20  
**Batch:** Batch 9 — Advanced Reporting, Sales Analytics, Product Performance & POS Operations  
**Status:** Audit Complete (Prior to Source Code Edits)  
**Database Version Audited:** Room v4 (`kurt_jambo_cashier.db`, migrations `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`)  
**Min SDK:** 24 (Android 7.0+) | **Target/Compile SDK:** 37

---

## 1. Existing Reporting & Data Architecture Inventory

| Component | Current File | Existing Capability | Gaps for Batch 9 |
| --- | --- | --- | --- |
| **Database Schema (v4)** | `data/local/KurtJamboDatabase.kt` | 11 tables: `product_categories`, `products`, `local_sale_records`, `cart_headers`, `cart_items`, `sales`, `sale_items`, `payments`, `sync_outbox`, `staff_profiles`, `cashier_shifts`. Non-destructive migrations `1→2`, `2→3`, `3→4`. | Already holds all authoritative finalized snapshots and indices (`sales(businessId, createdAtEpochMs)`, `sales(businessId, syncStatus)`, `sale_items(businessId, saleId)`, `payments(businessId, saleId)`, `cashier_shifts(businessId, cashierId, startedAtEpochMs)`). **No Room v5 migration required.** |
| **Financial Engine** | `domain/finance/FinancialEngine.kt` | Pure integer minor-unit `Long` math with `BigInteger` intermediate division (`multiplyDivideRounded`), explicit `CurrencyConfig`, `TaxConfiguration`, `DiscountSpec`, overflow guards. | Reporting must reuse `FinancialEngine.multiplyDivideRounded` for average transaction value and avoid all `Float`/`Double` math. |
| **Sales Summary Repo** | `data/local/CatalogRepository.kt` (`RoomSalesSummaryRepository`) | Returns today's `totalAmountMinor` and `transactionCount` using `SaleDao.observeAuthoritativeDailySalesSummary` (falling back to legacy `local_sale_records` if `saleDao == null`). | Limited to today only; omits average ticket, cash total, sync counts, trends, products, cashiers, shifts. |
| **Transaction History** | `data/history/TransactionHistoryRepository.kt`, `data/local/SaleDao.kt` | Bounded paginated history (`LIMIT/OFFSET`), wildcard-safe search, grouped `payments`/`sale_items` subqueries preventing duplicate joins, DST-safe `TransactionDateBoundary` (6 presets: Today, Yesterday, Last 7 days, Last 30 days, All history, Custom). | Missing `THIS_MONTH` and `LAST_MONTH` presets; `TransactionSummaryRow.toDomain()` hardcodes `CurrencyConfig.ETB` instead of inspecting row currency metadata; no day/week/month trend breakdown, product performance, cashier performance, or export. |
| **Staff & Shift Reporting** | `data/local/StaffShiftDao.kt`, `data/staff/StaffAndShiftRepository.kt` | Active shift summary and recent shifts list with `cashierDisplayNameSnapshot` and grouped `payments` subquery. | **N+1 query** in `observeRecentShiftSummaries` (`entities.map { dao.getShiftSalesSummary(...) }`). Also `includeDebugPreview = true` does not add `AND s.sessionSource = 'DEBUG_PREVIEW'`, risking cross-source mixing if a debug shift shares a `businessId` + `cashierId` with production rows. No shift duration calculation or aggregate cashier report. |
| **Sync Outbox** | `SaleDao.observeOutboxCounts`, `data/sync/OwnerSyncEngine.kt` | Tracks `PENDING`, `IN_PROGRESS`, `SYNCED`, `FAILED`, `BLOCKED_DEBUG_PREVIEW`. | Needs consistent per-period and per-cashier pending/synced counts in reporting layer. |
| **UI Entry Points** | `SalesScreen.kt`, `TransactionHistoryScreen.kt`, `ProfileScreen.kt`, `KJAppShell.kt` | Locked 5-tab curved raised bottom navigation (`Sales`, `Cart`, `Orders`, `Sync`, `Profile`). Secondary flows (`ProductDetails`, `Checkout`, `TransactionDetails`) open as full-screen overlays hiding bottom nav. | No Reports dashboard or export UI. Adding a full-screen `ReportsScreen` overlay accessible from `Orders` and `Profile` preserves the locked 5-tab nav unchanged. |
| **Tests & Defects** | `KJBatch1`–`KJBatch8`, `KURT_JAMBO_CASHIER_MASTER_DEFECT_REGISTER.md` | 108/108 unit & Robolectric tests passing. Known blockers: `KJ-BLK-001` (Owner contracts), `KJ-BLK-002` (printer spec). Known non-blocking lint items: `KJ-LNT-001`. | Batch 9 needs comprehensive `KJBatch9ReportingAndAnalyticsTest.kt` covering all reporting, DST, isolation, snapshot, CSV, Unicode, and pagination invariants. |

---

## 2. Identified Data, Query, Financial & Operational Risks

1. **Duplicate Counting from Joins:** Joining `sales` directly with `sale_items` and `payments` multiplies `grandTotalMinor` and `COUNT(*)`.
   - *Mitigation:* Every reporting query uses pre-aggregated subqueries grouped by `saleId` (`payments`) or starts strictly from distinct `sales` headers; product queries aggregate strictly at the `sale_items` grain using `COUNT(DISTINCT si.saleId)` for transaction counts.
2. **Debug Preview Contamination:** `DEBUG_PREVIEW` / `BLOCKED_DEBUG_PREVIEW` sales must NEVER appear in production reports or exports.
   - *Mitigation:* Every production query enforces:
     `s.saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')`
     `AND s.sessionSource = 'OWNER_AUTHENTICATED'`
     `AND s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'`.
     Production shift queries additionally enforce `sh.sessionSource = 'OWNER_AUTHENTICATED'`.
     When a `DEBUG_PREVIEW` session views Reports, an explicit banner explains that preview data is excluded from production reporting (0 production rows returned).
3. **DST & Timezone Drift:** SQLite's `'localtime'` modifier reads native OS timezone and can diverge from JVM `TimeZone.getDefault()` or DST spring-forward/fall-back boundaries.
   - *Mitigation:* Extend `TransactionDateBoundary` (using `java.util.Calendar` with explicit `TimeZone`) for `THIS_MONTH` and `LAST_MONTH`, and compute Day/Week/Month trend buckets in Kotlin using `Calendar` over a bounded SQL projection (`LIMIT 2000`, with an explicit `isTruncated` indicator). Never assume 86,400,000 ms/day.
4. **Mixed Currency Blind Summation:** Summing `grandTotalMinor` across different `currencyCode` rows would corrupt financial totals.
   - *Mitigation:* Reporting queries inspect distinct `(currencyCode, currencyFractionDigits)` in the filtered period. If more than one currency exists, `hasMixedCurrencies = true` is flagged honestly and totals are shown only for the dominant/primary currency with an explicit warning notice rather than silently mixing currencies.
5. **Historical Snapshot Integrity:** Joining live `products` to reconstruct names or prices would distort history when products are edited or deleted.
   - *Mitigation:* Product performance queries read strictly from `sale_items.productNameSnapshot`, `sale_items.categoryNameSnapshot`, `sale_items.productCodeSnapshot`, and `sale_items.finalLineTotalMinor` / `lineSubtotalMinor`. Zero joins to `products`.
6. **Float/Double Financial Arithmetic:** Average transaction value and chart percentages must not use `Double`/`Float` for currency amounts.
   - *Mitigation:* Average transaction value uses `FinancialEngine.multiplyDivideRounded(total, 1, count, FinancialRoundingMode.HALF_UP)`. Chart bar fill ratios use UI-only integer/proportion scaling computed strictly for pixel width (never altering reported financial figures).
7. **Unbounded Memory & N+1 Queries:** Loading the full `sales` table or querying per shift row in a loop harms 2 GB RAM devices.
   - *Mitigation:* SQL-side aggregation, `LIMIT`/`OFFSET` pagination on products, cashiers, shifts, and exports; capped trend scan with explicit truncation flag; all I/O dispatched on `Dispatchers.IO`.
8. **Sensitive Data Leakage in Export:** Exporting credentials, PINs, tokens, or another business's records would be a security defect.
   - *Mitigation:* Export generators accept strictly typed, business-scoped reporting domain records produced by `ReportingRepository` (never raw DB rows or UI text). Zero credentials/tokens exist in reporting models. CSV uses RFC 4180 escaping + Unicode-safe UTF-8 BOM + spreadsheet formula-injection neutralization for text fields. Uses Android Storage Access Framework (`CreateDocument`) and `ACTION_SEND` Sharesheet with **zero broad storage permissions**.
9. **Unsupported Financial Policies (External Blockers):** Tax rates (`KJ-BLK-001`), COGS/profit/margin, discount authorization, refunds, voids, cash-drawer opening floats/reconciliation, non-cash payment rails (`KJ-PAY-001`), and inventory stock deductions cannot be calculated reliably from existing data and MUST be omitted honestly (never fabricated).

---

## 3. Advanced POS Operational Review Summary

| Area | Current State | Assessment |
| --- | --- | --- |
| Cart handling | `RoomCartRepository` + `CartViewModel`, modifier-aware line identity, price-change banner, stock checks | Operational; no policy changes needed |
| Product availability | `CatalogProduct.canAddToCart`, honest `Unknown`/`Available`/`OutOfStock` states | Operational |
| Order completion | `RoomSaleRepository` atomic `@Transaction` with idempotency key + mutex; blocked while tax unconfigured (`KJ-FIN-001`) | Correctly fail-closed |
| Transaction history | Paginated, wildcard-safe search, inclusive custom dates, immutable detail screen | Operational; adding direct link to Reports from header |
| Receipt preview | Immutable snapshot, plain-text share, fail-safe `UnconfiguredReceiptPrinter` (`KJ-BLK-002`) | Operational |
| Cash payments | Strict integer minor-unit `CashTenderValidator`; external rails disabled (`KJ-PAY-001`) | Operational |
| Shift management | `RoomStaffAndShiftRepository` mutex + atomic open/close; `DEBUG_PREVIEW` collision bug already fixed in Batch 8 | Operational; N+1 shift summary query identified for Batch 9 avoidance in reporting |
| Session switching | `SessionManager.prepareCashierSwitch()` clears session immediately before login | Operational |
| Sync states | `RoomOwnerSyncCoordinator` fail-closed groundwork; live API pending `KJ-BLK-001` | Operational |

**Identified In-Scope Fix:** Add `sessionSource` scoping when querying `cashier_shifts` sales summaries inside the new `ReportingDao` AND fix `StaffShiftDao.observeShiftSalesSummary` / `getShiftSalesSummary` so debug shifts never match production `OWNER_AUTHENTICATED` sales if IDs collide. Also provide a single-query / bounded shift summary query in `ReportingDao` to avoid N+1 queries in reporting.

---

## 4. Batch 9 Implementation Plan

1. **Domain Layer (`domain/reporting/`):**
   - `ReportingModels.kt`: `ReportDatePreset` (all 8 presets), `ReportPeriodBounds`, `ReportPeriodBucket`, `SalesOverviewReport`, `ProductPerformanceItem`, `ProductPerformanceSort`, `CashierPerformanceItem`, `ShiftPerformanceItem`, `ShiftDurationFormatter`, `ReportDataQualityFlags`, `ReportingUnsupportedNotice`.
   - `ReportExportModels.kt`: `ReportExportType` (all 5 types), `ReportExportFormat` (CSV & Plain Text), `CsvEscaper`, `ReportExportFormatter`, `ReportExportHelper` (SAF & Sharesheet).
2. **Data Layer (`data/local/ReportingDao.kt` & `data/reporting/ReportingRepository.kt`):**
   - Parameterized SQLite reporting queries strictly enforcing business isolation, finalized statuses, `sessionSource = 'OWNER_AUTHENTICATED'`, and `syncStatus != 'BLOCKED_DEBUG_PREVIEW'`.
   - Zero schema changes (Room v4 preserved, zero migration risk).
   - Register `abstract fun reportingDao(): ReportingDao` in `KurtJamboDatabase`.
   - Fix `StaffShiftDao` `sessionSource` scoping on shift sales summaries (no schema change).
3. **UI Layer (`ui/reporting/` & `ui/screens/ReportsScreen.kt`):**
   - `ReportsViewModel.kt`: reactive `StateFlow`, debounced/explicit period switching, paginated products/cashiers/shifts, export state handling, error/retry/refresh.
   - `ReportsScreen.kt` + lightweight native Canvas/Row bar chart component (`KJLightweightBarChart`): compact Material 3 layout using official `KJColors`, accessible labels & text alternatives, 48.dp touch targets, loading/empty/error/debug-isolation states, export bottom sheet/dialog with SAF `CreateDocument` and Sharesheet.
   - Integrate navigation cleanly into `KJAppShell.kt` (full-screen overlay), with entry points in `TransactionHistoryScreen.kt` header and `ProfileScreen.kt`.
4. **Strings (`res/values/strings.xml`):**
   - Add descriptive Batch 9 reporting/export string resources.
5. **Testing (`KJBatch9ReportingAndAnalyticsTest.kt`):**
   - Cover all 21 required scenarios plus full regression across Batches 0–8.
6. **Verification & Reports:**
   - Run `:app:compileDebugKotlin`, `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:compileReleaseKotlin`, `:app:compileReleaseJavaWithJavac`, `:app:packageRelease` (reporting signing status honestly).
   - Generate `KURT_JAMBO_CASHIER_BATCH_9_IMPLEMENTATION_REPORT.md`, `KURT_JAMBO_CASHIER_BATCH_9_TEST_REPORT.md`, `KURT_JAMBO_CASHIER_BATCH_9_FINANCIAL_ACCURACY_REVIEW.md`, and update master status/defect/roadmap docs.
