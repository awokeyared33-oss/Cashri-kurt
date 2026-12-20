# Kurt & Jambo Cashier — Batch 9 Test Report

**Date:** 2026-12-20  
**Environment:** Linux cloud build container, Robolectric JVM (`@Config(sdk = [36])`), no emulator/ADB  
**Command:** `./gradlew :app:testDebugUnitTest`

---

## 1. Suite Totals

| Test Class | Tests | Failures | Errors | Skipped | Time |
| --- | ---: | ---: | ---: | ---: | ---: |
| `com.example.ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 0.047s |
| `com.example.ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001s |
| `com.example.KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 1.842s |
| `com.example.KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 2.14s |
| `com.example.KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 2.289s |
| `com.example.KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.506s |
| `com.example.KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.02s |
| `com.example.KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 1.616s |
| `com.example.KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 1.432s |
| `com.example.KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 1.767s |
| `com.example.KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 1.035s |
| `com.example.KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 12.201s |
| `com.example.KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.422s |
| **TOTAL** | **118** | **0** | **0** | **0** | **—** |

---

## 2. Batch 9 Test Coverage (`KJBatch9ReportingAndAnalyticsTest`)

1. `daily_weekly_and_monthly_sales_summaries_and_avg_ticket` — Verified day/week (Monday start)/month/`THIS_MONTH`/`LAST_MONTH` aggregation and rounded average ticket value.
2. `custom_date_range_inclusive_boundaries_and_dst_safety` — Verified inclusive local start/end boundaries and `America/New_York` 23-hour spring-forward and 25-hour fall-back day lengths.
3. `duplicate_payments_business_isolation_debug_and_failed_exclusions` — Verified multi-payment sales are never double-counted, `businessId` isolation holds strictly, and drafts/`FAILED`/debug/blocked rows are excluded.
4. `product_performance_uses_historical_snapshots_even_after_catalog_rename_or_delete` — Verified product sales continue reporting historical snapshot names and captured prices after live catalog mutation or deletion.
5. `cashier_and_shift_performance_preserve_snapshots_duration_and_isolation` — Verified immutable `cashierDisplayNameSnapshot`, shift aggregation, inverted clock drift duration handling, and business/sessionSource isolation.
6. `csv_escaping_formula_neutralization_and_unicode_export` — Verified RFC 4180 quoting, spreadsheet formula neutralization on text cells only (leaving numeric cells intact), Amharic Unicode preservation, and UTF-8 BOM encoding.
7. `large_history_pagination_and_trend_truncation_and_empty_state` — Verified empty-state totals, bounded page queries, and trend scan truncation flag (`isTruncated = true`).
8. `reports_screen_renders_tabs_and_debug_isolation_banner` — Verified `screen_reports`, `reports_debug_banner`, disabled `reports_export_button`, tab click handling, and scrolled `reports_empty_state` in Compose/Robolectric.
9. `reports_viewmodel_debug_session_returns_empty_and_blocks_export` — Verified `DEBUG_PREVIEW` sessions return zero metrics and block export payload creation with error feedback.
10. `reporting_math_rounding_and_average_safety` — Verified zero-count guard, half-up rounding via `FinancialEngine`, and shift duration formatting edge cases (`< 1m`, inverted timestamps, null end).

---

## 3. Issues Caught & Fixed During Verification

1. `ReportsDialogs.kt:182` — `KJPrimaryButton` does not expose a `loading` parameter; removed `loading = isExporting` while preserving `enabled = !isExporting`.
2. `KJBatch9ReportingAndAnalyticsTest.kt:617` — Added missing `expiresAtEpochMs = null` parameter to `CashierSession` construction.
3. `KJBatch9ReportingAndAnalyticsTest.kt:600` — Scrolled `reports_list` to `hasTestTag("reports_empty_state")` before calling `assertIsDisplayed()` because the empty-state card sits below the hero summary and KPI grid in Robolectric's default viewport height.

---

## 4. Non-Executed / Out-of-Container Tests

- Instrumented Android tests (`androidTest/`), real-device SAF document saving UI, system Sharesheet intent chooser, TalkBack screen-reader walkthrough, multi-screen visual screenshots, and ~2 GB RAM device profiling could not be executed in this container (`KJ-VIS-001`).
- Known pre-existing warning: `createComposeRule()` deprecation notice across Batch 1–9 tests (`KJ-TST-001`).
