# KJ-FIN-002 — Regression Test & Build Verification Report

**Date:** 2026-12-20  
**Qualification Verdict:** **B. PASS WITH DOCUMENTED RESTRICTION**

---

## 1. Automated Test Suite Results

**Command:** `./gradlew :app:testDebugUnitTest --rerun`  
**Result:** **BUILD SUCCESSFUL — 132 / 132 tests passed across 15 test classes (0 failures, 0 errors, 0 skipped)**

| Test Class | Tests | Failures | Errors | Skipped | Time (s) |
| --- | ---: | ---: | ---: | ---: | ---: |
| `com.example.ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 0.073 |
| `com.example.ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001 |
| `com.example.KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 5.303 |
| `com.example.KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 2.149 |
| `com.example.KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 2.219 |
| `com.example.KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.187 |
| `com.example.KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.014 |
| `com.example.KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 1.587 |
| `com.example.KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 1.322 |
| `com.example.KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 1.443 |
| `com.example.KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 1.110 |
| `com.example.KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 0.909 |
| `com.example.KJBatch10FinalApplicationRegressionTest` | 7 | 0 | 0 | 0 | 1.292 |
| `com.example.KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.427 |
| `com.example.KJFin002FinancialEdgeCaseAuditTest` *(new)* | 7 | 0 | 0 | 0 | 8.104 |
| **TOTAL** | **132** | **0** | **0** | **0** | — |

### New Tests in `KJFin002FinancialEdgeCaseAuditTest.kt`

1. `reproduce_kj_fin_002_disjoint_unequal_subsets_exclusive_tax` — Confirms exact current misallocation (`0L` taxable base / `0L` tax vs `100_000L` / `15_000L` expected).
2. `reproduce_kj_fin_002_disjoint_equal_subsets_hits_equality_shortcut` — Confirms equality shortcut subtracts full `20_000L` from unrelated taxable line (`30_000L` / `4_500L` / `84_500L`).
3. `reproduce_kj_fin_002_partial_overlap_and_inclusive_tax` — Confirms `taxableBaseMinor = 140_000L` (vs `170_000L`) while inclusive `grandTotalMinor` remains `240_000L`.
4. `verify_apply_after_discount_false_is_unaffected_by_kj_fin_002` — Confirms `applyAfterDiscount = false` yields `100_000L` / `15_000L` / `115_000L`.
5. `verify_production_fail_closed_gates_make_kj_fin_002_unreachable` — Confirms all 4 gates: default `Unconfigured`, `DiscountSpec.None`, hardcoded `discountEligible = true`, and `FINANCIAL_CONFIG_INCOMPLETE` block preserving cart and writing 0 sales.
6. `verify_zero_tax_end_to_end_consistency_and_line_allocation_fields` — Confirms `Cart == Sale == Receipt == Report == 150_000L` with `50_000L` change due, and verifies `sale_items` persists `discountAllocationMinor = 0L` and `taxAllocationMinor = 0L`.
7. `verify_boundary_cases_full_discount_zero_lines_and_overflow` — Confirms 100% discount (`0L`), discount exceeding eligible subtotal (`DISCOUNT_EXCEEDS_SUBTOTAL`), and `Long.MAX_VALUE + 1L` (`ARITHMETIC_OVERFLOW`).

---

## 2. Compilation, Lint & Artifact Verification

**Command:** `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac :app:lintDebug`  
**Result:** **BUILD SUCCESSFUL**

| Check | Result | Notes |
| --- | --- | --- |
| `:app:compileDebugKotlin` | **PASS** | Unchanged production sources |
| `:app:compileReleaseKotlin` | **PASS** | Unchanged production sources |
| `:app:compileReleaseJavaWithJavac` | **PASS** | Unchanged production sources |
| `:app:lintDebug` | **PASS** | **0 Errors, 0 Hints, 81 Warnings** (`GradleDependency`: 23, `PluralsCandidate`: 16, `UnusedResources`: 16, `NewerVersionAvailable`: 9, `IconLauncherShape`: 5, `IconLocation`: 5, `UseKtx`: 4, `AndroidGradlePluginVersion`: 2, `RedundantLabel`: 1) |
| Debug APK (`app/build/outputs/apk/debug/app-debug.apk`) | **Present** | **27,277,938 bytes** (unchanged; zero production source modifications) |
| Release signed APK | **Not built** | `/app/applet/my-upload-key.jks` absent (`KJ-CFG-004`) |
| Emulator / Real-Device QA | **Not run** | No emulator or ADB in container (`KJ-VIS-001`) |
