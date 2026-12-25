# KURT & JAMBO CASHIER — ROOM v4 TO v5 MIGRATION REPORT

**Date:** 2026-12-24
**Database:** `kurt_jambo_cashier.db` | **Room:** `2.7.0` | **KSP:** `2.3.14` | **`exportSchema`:** `true`

---

## 1. Authentic KSP-Exported Schema Files

Generated via real `./gradlew :app:kspDebugKotlin` runs (zero fabricated schema files):

| Schema File | Version | Entities | Size (B) | Room `identityHash` | Exact SHA-256 |
|---|---:|---:|---:|---|---|
| `app/schemas/com.example.data.local.KurtJamboDatabase/4.json` | `4` | `11` | `41,003` | `16f03c27de8b713ceb00233f39dbc6be` | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` |
| `app/schemas/com.example.data.local.KurtJamboDatabase/5.json` | `5` | `11` | `41,241` | `4a3a47cf7f63878e49884771f47ce6bd` | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` |

Historical schemas v1–v3 were **NOT** fabricated because `exportSchema` was `false` during Batches 3–8. Migration chains v1→v5, v2→v5, v3→v5, and v4→v5 are all tested directly against real SQLite files in Robolectric unit tests.

---

## 2. Exact `MIGRATION_4_5` DDL

```kotlin
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL(
      "ALTER TABLE `products` ADD COLUMN `isTaxable` INTEGER NOT NULL DEFAULT 1",
    )
  }
}
```

- **Entity Change (`CatalogEntities.kt`):**
  ```kotlin
  @ColumnInfo(defaultValue = "1")
  val isTaxable: Boolean = true,
  ```
- **Repository Mapping (`CatalogRepository.kt`):** Both `LocalProductEntity.toDomain()` and `CatalogProduct.toEntity(...)` now preserve `isTaxable`.
- **Backward Compatibility:** Existing v4 products automatically receive `isTaxable = 1` (`true`), preserving pre-migration behavior without deleting or altering any existing rows.
- **Policy Safety:** Production tax configuration remains `TaxConfiguration.Unconfigured` (`SaleFinalizerRepository` continues rejecting checkout until authoritative tax/rounding rules are configured).

---

## 3. Migration Verification Results

| Test | Path Tested | Result |
|---|---|---|
| `KJPhaseAHardeningTest.a1_room_schema_exports_v4_and_v5_exist_and_match_versions` | Real `4.json` & `5.json` exist & declare `products.isTaxable` | **PASS** |
| `KJPhaseAHardeningTest.a2_migration_4_to_5_preserves_products_and_defaults_isTaxable_true` | v4 → v5 upgrade preserving `Legacy Bread`, defaulting `isTaxable = true`, then saving & reading mixed `true`/`false` products | **PASS** |
| `KJBatch10FinalApplicationRegressionTest` | v1 → v2 → v3 → v4 → v5 full chain + `products.first().isTaxable == true` | **PASS** |
| `KJBatch8StaffAndShiftOperationsTest.migration3To4_preservesAllExistingV3SalesAndOutboxRecords` | v3 → v4 → v5 + raw SQLite `version == 5` check | **PASS** |
| `KJBatch5PaymentAndSaleTest.migration2To3_preservesExistingV2DataAndCreatesBatch5Tables` | v2 → v3 → v4 → v5 chain | **PASS** |
