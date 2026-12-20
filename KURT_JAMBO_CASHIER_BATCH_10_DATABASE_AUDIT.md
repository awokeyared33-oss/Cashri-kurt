# Kurt & Jambo Cashier — Batch 10 Database & Migration Audit

**Date:** 2026-12-20  
**Database:** `kurt_jambo_cashier.db` (Room **version 4**, `exportSchema = false`, no destructive fallback)

---

## 1. Entities & Tables (11 Total)

- **v1 (Batch 3):** `product_categories`, `products`, `local_sale_records`
- **v2 (Batch 4):** `cart_headers`, `cart_items`
- **v3 (Batch 5–7):** `sales`, `sale_items` (FK `ON DELETE RESTRICT`), `payments` (FK `ON DELETE RESTRICT`), `sync_outbox`
- **v4 (Batch 8):** `staff_profiles`, `cashier_shifts`

---

## 2. Migration Verification

| Migration | Status | Notes |
| --- | --- | --- |
| `MIGRATION_1_2` | **PASS** | Creates `cart_headers`, `cart_items`, and business-scoped/unique indices; preserves all v1 rows. |
| `MIGRATION_2_3` | **PASS** | Creates `sales`, `sale_items`, `payments`, `sync_outbox`, foreign keys, unique idempotency/reference indices, and business-scoped indices; preserves v1–v2 rows. |
| `MIGRATION_3_4` | **PASS** | Creates `staff_profiles` and `cashier_shifts` with unique `localReference` and composite business/status/cashier indices; preserves v1–v3 rows. |
| Full chain `v1 → v2 → v3 → v4` | **PASS** | Tested on an authentic on-disk SQLite v1 file in `KJBatch10FinalApplicationRegressionTest.full_sqlite_migration_v1_through_v4_preserves_all_records`. |

---

## 3. Integrity & Isolation Checks

- **Business isolation:** All DAOs (`CatalogDao`, `CartDao`, `SaleDao`, `StaffShiftDao`, `ReportingDao`) filter explicitly by `businessId = :businessId`.
- **Shift `sessionSource` isolation (`KJ-STF-002`):** Verified fixed in `StaffShiftDao` and regression-tested when an owner shift and debug-preview shift share `(businessId, cashierId)`.
- **Idempotency & atomicity:** `sales.idempotencyKey`, `sales.localReference`, `payments.localPaymentReference`, `sync_outbox.idempotencyKey`, and `cashier_shifts.localReference` are enforced by SQLite `UNIQUE` indices. Cart is never cleared on failed persistence.
- **Process-death recovery:** `RoomOwnerSyncCoordinator.recoverStaleEntries` resets stale `IN_PROGRESS` outbox items back to `PENDING`. Active shifts persist in `cashier_shifts` and survive restart.
- **SQLite 3.9+ / API 24+ compatibility:** Zero SQLite window functions (`OVER (...)`) across all DAOs.
- **Note:** `exportSchema = false` remains unchanged from template; enabling Room schema export JSON artifacts is recommended before shipping schema v5+.
