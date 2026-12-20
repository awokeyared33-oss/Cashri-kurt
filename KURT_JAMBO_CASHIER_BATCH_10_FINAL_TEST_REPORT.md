# Kurt & Jambo Cashier — Batch 10 Final Test Report

**Date:** 2026-12-20  
**Environment:** Linux cloud build container, Robolectric JVM (`@Config(sdk = [36])`), no emulator/ADB  
**Command:** `./gradlew :app:testDebugUnitTest --rerun`

---

## 1. Complete Regression Suite Totals

| Test Class | Tests | Failures | Errors | Skipped | Time |
| --- | ---: | ---: | ---: | ---: | ---: |
| `com.example.ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 13.408s |
| `com.example.ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001s |
| `com.example.KJBatch10FinalApplicationRegressionTest` | 7 | 0 | 0 | 0 | 2.88s |
| `com.example.KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 8.167s |
| `com.example.KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 3.154s |
| `com.example.KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 3.465s |
| `com.example.KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.816s |
| `com.example.KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.063s |
| `com.example.KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 2.179s |
| `com.example.KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 2.092s |
| `com.example.KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 1.99s |
| `com.example.KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 1.493s |
| `com.example.KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 1.348s |
| `com.example.KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.597s |
| **TOTAL** | **125** | **0** | **0** | **0** | **—** |

---

## 2. Batch 10 Regression Test Coverage (`KJBatch10FinalApplicationRegressionTest`)

1. `full_sqlite_migration_v1_through_v4_preserves_all_records` — Builds an authentic SQLite v1 schema on disk with seeded category, product, and summary rows, opens via Room v4 applying `MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4`, verifies version `4`, verifies all v1 rows survive intact, and verifies v2/v3/v4 tables query cleanly.
2. `end_to_end_sale_history_receipt_shift_report_export_and_idempotency` — Full cross-batch workflow covering shift start, cash sale finalization, duplicate `idempotencyKey` protection, live catalog rename/deactivation after sale, immutable receipt & transaction detail verification, shift summary, shift end, reporting summary & product snapshot integrity, Amharic Unicode CSV export without credentials, and UTF-8 BOM bytes.
3. `kj_stf_002_shift_summaries_strictly_isolate_owner_and_debug_preview_sessions` — Proves an `OWNER_AUTHENTICATED` shift and a `DEBUG_PREVIEW` shift sharing the exact same `(businessId, cashierId)` never mix sales.
4. `release_mode_blocks_debug_preview_sales_sessions_and_auth_fails_closed` — Proves `isDebugBuild = false` blocks debug preview sessions and sale finalization, and `FailClosedOwnerAuthRepository` returns `AuthUnavailable` while wiping the PIN buffer.
5. `kj_sec_002_backup_rules_exclude_both_session_and_owner_pairing_prefs` — Verifies both `backup_rules.xml` and `data_extraction_rules.xml` exclude `kj_secure_session_prefs.xml` and `kj_owner_pairing_prefs.xml`.
6. `pin_verifier_and_fail_closed_permissions_and_switch_cleanup` — Verifies PBKDF2 buffer wiping & constant-time checks, denial of all 9 `ProtectedOperation`s (including throwing policies), and session wipe during failed cashier switches.
7. `financial_engine_all_five_rounding_modes_and_tax_modes_remain_exact` — Verifies `HALF_UP`, `HALF_DOWN`, `HALF_EVEN`, `DOWN`, `UP`, `TaxConfiguration.Unconfigured`, and `TaxMode.INCLUSIVE`.

---

## 3. Android Lint Verification (`./gradlew :app:lintDebug`)

- **Result:** `BUILD SUCCESSFUL` — **0 Errors, 0 Hints, 81 Warnings** (down from 8 Errors, 4 Hints, 82 Warnings in Batch 9).
- Remaining warnings breakdown (all non-blocking dependency/resource/template notices):
  - `GradleDependency`: 23
  - `PluralsCandidate`: 16
  - `UnusedResources`: 16
  - `NewerVersionAvailable`: 9
  - `IconLauncherShape`: 5
  - `IconLocation`: 5
  - `UseKtx`: 4
  - `AndroidGradlePluginVersion`: 2
  - `RedundantLabel`: 1 (`AndroidManifest.xml:17` activity label duplicating application label)

---

## 4. Environment Limitations (Not Executed)

- Real-device / emulator UI screenshots, TalkBack walkthrough, large font scale (`1.3×`, `1.5×`, `2.0×`) visual verification, SAF picker manual run, physical ESC/POS thermal printing, and ~2 GB RAM profiling were **not** executed in this container (`KJ-VIS-001`, `KJ-BLK-002`).
- Existing `createComposeRule()` deprecation warning across Batch 1–9 tests remains documented as `KJ-TST-001`.
