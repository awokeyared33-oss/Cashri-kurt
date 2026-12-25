# KURT & JAMBO CASHIER — DATABASE & MIGRATION AUDIT

**Audit Date:** 2026-12-24
**Database File:** `kurt_jambo_cashier.db`
**Room Version:** `2.7.0` | **Schema Version:** `4` | **`exportSchema`:** `false` (`KJ-DB-001`)
**Primary File:** `/app/src/main/java/com/example/data/local/KurtJamboDatabase.kt` (310 lines)

---

## 1. Safety & Configuration Checks

- **`fallbackToDestructiveMigration`:** **0 occurrences** (verified via static scan).
- **`allowMainThreadQueries`:** **0 occurrences**.
- **`SimpleSQLiteQuery` / SQL `rawQuery()`:** **0 occurrences** (`rawQuery` regex hit only a parameter name `rawQuery: String` inside `TransactionHistoryModels.kt:329-330`).
- **`execSQL`:** **28 occurrences**, all confined to explicit DDL migrations in `KurtJamboDatabase.kt`.
- **Database Instantiation:** Singleton double-checked locking with `context.applicationContext` and explicit `.addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)`.
- **Schema Exports:** **MISSING (`exportSchema = false`)** — no `app/schemas/` JSON history exists. Historical schema evolution must be reconstructed from migration DDL until `exportSchema = true` is enabled (`KJ-DB-001`).

---

## 2. Complete Table Inventory (11 Entities, 5 DAOs)

**DAOs:** `CatalogDao`, `CartDao`, `SaleDao`, `StaffShiftDao`, `ReportingDao`

| # | Table | Primary Key | Key Foreign Keys / Unique Constraints | Introduced |
|---|---|---|---|---|
| 1 | `product_categories` | `id` | Index `(businessId, isActive, sortOrder)` | v1 (Batch 3) |
| 2 | `products` | `id` | Indexes `(businessId, isActive, categoryId)`, `(businessId, name)`, `(businessId, code)`, `(businessId, barcode)` | v1 (Batch 3) |
| 3 | `local_sale_records` | `saleId` | Index `(businessId, completedAtEpochMs)` *(legacy summary table)* | v1 (Batch 3) |
| 4 | `cart_headers` | `cartId` | UNIQUE `(businessId)`; Index `(updatedAtEpochMs)` | v2 (Batch 4) |
| 5 | `cart_items` | `lineId` | Indexes `(businessId, cartId)`, `(businessId, productId)`, `(updatedAtEpochMs)` | v2 (Batch 4) |
| 6 | `sales` | `saleId` | UNIQUE `(idempotencyKey)`, UNIQUE `(localReference)`; Indexes `(businessId, createdAtEpochMs)`, `(businessId, syncStatus)` | v3 (Batch 5) |
| 7 | `sale_items` | `saleItemId` | **FK `saleId` → `sales.saleId` `ON DELETE RESTRICT`**; Indexes `(saleId)`, `(businessId, saleId)` | v3 (Batch 5) |
| 8 | `payments` | `paymentId` | **FK `saleId` → `sales.saleId` `ON DELETE RESTRICT`**; UNIQUE `(localPaymentReference)`; Indexes `(saleId)`, `(businessId, saleId)` | v3 (Batch 5) |
| 9 | `sync_outbox` | `outboxId` | UNIQUE `(idempotencyKey)`; Index `(businessId, status, createdAtEpochMs)` | v3 (Batch 5) |
| 10 | `staff_profiles` | `(businessId, staffId)` | Index `(businessId, isActive)` | v4 (Batch 8) |
| 11 | `cashier_shifts` | `shiftId` | UNIQUE `(localReference)`; Indexes `(businessId, status, startedAtEpochMs)`, `(businessId, cashierId, startedAtEpochMs)` | v4 (Batch 8) |

---

## 3. Explicit Migration History

1. **`MIGRATION_1_2` (`KurtJamboDatabase.kt:41-98`):** Non-destructive; creates `cart_headers` and `cart_items` + indexes. Preserves all v1 catalog and summary rows.
2. **`MIGRATION_2_3` (`KurtJamboDatabase.kt:105-237`):** Non-destructive; creates `sales`, `sale_items`, `payments`, and `sync_outbox` with `ON DELETE RESTRICT` FKs and uniqueness indexes. Preserves all v1/v2 data.
3. **`MIGRATION_3_4` (`KurtJamboDatabase.kt:244-291`):** Non-destructive; creates `staff_profiles` and `cashier_shifts` + indexes. Preserves all v1–v3 records.

---

## 4. Database, Query & Schema Defects Identified

| ID | Severity | Location | Exact Issue | Recommended Future Fix |
|---|---|---|---|---|
| `KJ-DB-001` | Medium | `KurtJamboDatabase.kt:25` | `exportSchema = false`; no exported JSON schemas for Room `MigrationTestHelper` verification across v1–v4. | Enable `exportSchema = true`, configure Room schema directory, and commit schema JSON for v4+. |
| `KJ-DB-002` | **Medium** | `CatalogEntities.kt:31-49`, `CatalogRepository.kt:184-201` | `products` table lacks `isTaxable` column (and `modifierGroups` table/column); `toDomain()` defaults every persisted product to `isTaxable = true`. | Plan `MIGRATION_4_5` adding `isTaxable INTEGER NOT NULL DEFAULT 1` (plus Owner modifier schema once `C03` is locked). |
| `KJ-PRF-001` | **Medium** | `StaffAndShiftRepository.kt:137-155` | `observeRecentShiftSummaries` calls `dao.getShiftSalesSummary(...)` once per shift (N+1 query, up to 50 round trips). | Replace with a single JOIN/correlated aggregate query like `ReportingDao.getShiftPerformancePage`. |
| `KJ-DB-003` | Low | `CatalogRepository.kt:97-108` | `saveCatalog` calls `upsertCategories` and `upsertProducts` sequentially without `@Transaction`. | Wrap in `database.withTransaction { ... }` so partial updates cannot occur on crash/error. |
| `KJ-DB-004` | Low | `CatalogDao.kt:35-38` | `observeProducts` uses `LIKE '%' || LOWER(:query) || '%'` without `ESCAPE '\'`, treating `%` and `_` as SQLite wildcards. | Escape wildcards using the same helper pattern as `TransactionHistoryModels.sanitizeAndEscapeLike`. |
| `KJ-DB-005` | Low | `KurtJamboDatabase.kt:109-136` | `sales` has no `shiftId` column; shift attribution relies on `(businessId, cashierId, sessionSource, createdAtEpochMs BETWEEN startedAtEpochMs AND endedAtEpochMs)`. | Add nullable `shiftId` column/index in future `MIGRATION_4_5` if clock skew or overlapping shifts must be eliminated. |
| `KJ-DB-006` | Info | `CatalogEntities.kt:55-67` | Legacy `local_sale_records` summary table remains in schema (`RoomSalesSummaryRepository` prefers `saleDao` when provided). | Keep until future cleanup or deprecate cleanly once Owner schema reconciliation happens. |

---

## 5. Multi-Tenant & Backup Isolation

- All operational queries filter by `businessId` (`product_categories`, `products`, `cart_headers`, `cart_items`, `sales`, `sale_items`, `payments`, `sync_outbox`, `staff_profiles`, `cashier_shifts`).
- Debug preview sessions write `SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW` so test sales are excluded from production sync queries.
- Both `backup_rules.xml` (API < 31) and `data_extraction_rules.xml` (API 31+) exclude `kurt_jambo_cashier.db`, `-wal`, `-shm`, and `-journal` from cloud backup and device transfer.
