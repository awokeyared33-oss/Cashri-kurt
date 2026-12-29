# KURT & JAMBO CASHIER — DATABASE & QUERY OPTIMIZATION REPORT

**Date:** 2026-12-24
**Scope:** Tasks A3 (`KJ-PRF-001`), A4 (`KJ-DB-003`), and A5 (`KJ-DB-004`)

---

## 1. Task A3 — Eliminated Shift-Summary N+1 Query (`KJ-PRF-001`)

- **Before:** `RoomStaffAndShiftRepository.observeRecentShiftSummaries` observed `N` rows from `dao.observeRecentShifts(...)` and then called `dao.getShiftSalesSummary(...)` **inside a loop** — `1 + N` database queries per emission (up to 51 queries for `limit = 50`).
- **After:** Added `ShiftSummaryQueryRow` and single-query `StaffShiftDao.observeRecentShiftSummaries(businessId, includeDebugPreview, limit)`:
  - Outer shift window is strictly bounded via subquery `LIMIT :limit` before joining sales.
  - `LEFT JOIN sales` preserves empty shifts (`transactionCount = 0`, `totalSalesMinor = 0`).
  - Grouped `payments` subquery prevents duplicate counting when a sale has multiple payment rows.
  - Debug-preview isolation preserved per shift: `(sh.sessionSource = 'DEBUG_PREVIEW' OR s.syncStatus != 'BLOCKED_DEBUG_PREVIEW')`.
  - Uses only SQLite 3.9+ constructs (no window functions) for Android 7.0+ (API 24) compatibility.
- **Query Count Reduction:** **`1 + N` queries (up to 51) → `1` query** (constant `O(1)` DB round trips per emission).
- **Verified By:** `KJPhaseAHardeningTest.a3_observeRecentShiftSummaries_handles_empty_isolation_debug_filtering_and_limit` (multi-payment zero double-counting, empty shift, debug exclusion, cross-business isolation, `limit = 1` bounding).

---

## 2. Task A4 — Transactional `saveCatalog` (`KJ-DB-003`)

- **Before:** `RoomCatalogRepository.saveCatalog` called `dao.upsertCategories(...)` and `dao.upsertProducts(...)` sequentially without a transaction wrapper.
- **After:** Added `@Transaction suspend fun saveCatalogAtomically(...)` in `CatalogDao` and routed `RoomCatalogRepository.saveCatalog` through it. No extra constructor dependency needed on `RoomCatalogRepository`.
- **Verified By:** `KJPhaseAHardeningTest.a4_saveCatalog_rolls_back_category_writes_when_product_insert_fails`, which installs a SQLite `BEFORE INSERT` trigger raising `ABORT` on a bad product after categories were written and confirms **both** the new category and valid product in the same batch rolled back completely.

---

## 3. Task A5 — Escaped `CatalogDao` LIKE Wildcards (`KJ-DB-004`)

- **Before:** `CatalogDao.observeProducts` interpolated `:query` directly into `LIKE '%' || LOWER(:query) || '%'` without escaping `%`, `_`, or `\`.
- **After:** Reused the project's existing `SqlSearchEscaper.sanitizeAndEscapeLike(query)` and added explicit `ESCAPE '\'` on all four searchable columns (`name`, `code`, `barcode`, `categoryName`). Kept the exact `observeProducts(...)` signature intact via a Kotlin interface default method delegating to `observeProductsByEscapedQuery(...)`, so **both** repository callers and direct DAO callers are protected.
- **Verified By:** `KJPhaseAHardeningTest.a5_catalog_search_escapes_percent_underscore_and_backslash_literally` testing literal `%`, `_`, `tea_green` vs `TeaXGreen`, literal `\`, ordinary substring `tea`, and whitespace-only `"   "`.

---

## 4. Remaining Low/Info Database Items (Deferred Cleanly)

- **`KJ-DB-005` (Low):** `sales` table still correlates shifts by `(businessId, cashierId, sessionSource, createdAtEpochMs)` window (no `shiftId` FK yet — wait for Contract `C11` shift sync spec before altering `sales`).
- **`KJ-DB-006` (Info):** Legacy `local_sale_records` table retained for backward compatibility with existing tests/summaries.
