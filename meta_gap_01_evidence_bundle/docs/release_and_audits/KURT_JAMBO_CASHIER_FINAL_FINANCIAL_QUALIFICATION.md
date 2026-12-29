# Kurt & Jambo Cashier — Final Financial Qualification Report

**Date:** 2026-12-20  
**Scope:** `KJ-FIN-002` Final Financial Edge-Case Audit (Final Release Qualification)  
**Qualification Verdict:** **B. PASS WITH DOCUMENTED RESTRICTION**  
**Commercial Release Approval:** **NOT APPROVED based on this audit alone** (external Owner contracts, printer spec, release keystore, and real-device QA remain open).

---

## 1. Verdict Selection

| Option | Verdict | Applies? |
| --- | --- | --- |
| A | `PASS — FINANCIALLY QUALIFIED` | No — `KJ-FIN-002` reproduces mathematically in `FinancialEngine.computeTaxableBase` and `SaleFinalizerRepository` does not yet persist line-level tax/discount allocations. |
| **B** | **`PASS WITH DOCUMENTED RESTRICTION`** | **YES** — `KJ-FIN-002` is confirmed real in `FinancialEngine.kt` when `applyAfterDiscount = true` and line subsets are disjoint/partially overlapping, **but is strictly unreachable in production** behind four fail-closed gates (`TaxConfiguration.Unconfigured`, `DiscountSpec.None`, hardcoded `discountEligible = true`, and checkout/finalizer refusal). |
| C | `FAIL — FINANCIAL DEFECT REQUIRES FIX BEFORE RELEASE` | No — no reachable production path can trigger the miscalculation while live tax/discount configuration remains blocked pending `KJ-BLK-001`. |
| D | `BLOCKED — CANNOT VERIFY` | No — source inspection and deterministic automated verification succeeded (132/132 tests passing). |

---

## 2. Phase 3 Financial Correctness Invariants

| # | Invariant | Status | Evidence / Notes |
| --- | --- | --- | --- |
| 1 | Integer minor units throughout (`Long`), no `Float`/`Double` | **PASS** | `FinancialEngine.kt` uses `Long` minor units exclusively across calculations, Room entities, and reports. |
| 2 | Explicit currency match & precision validation | **PASS** | `CURRENCY_MISMATCH` and `INVALID_CURRENCY_CONFIG` guards verified (`FinancialEngine.kt:243–267`). |
| 3 | API 24+ overflow protection (`safeAdd`, `safeSubtract`, `safeMultiply`) | **PASS** | Bitwise two's-complement overflow checks verified; `Long.MAX_VALUE + 1L` returns `ARITHMETIC_OVERFLOW`. |
| 4 | Negative price, invalid quantity, negative discount rejection | **PASS** | `NEGATIVE_PRICE`, `INVALID_QUANTITY`, `NEGATIVE_DISCOUNT`, and `INVALID_PERCENTAGE_RANGE` enforced. |
| 5 | Discount never silently exceeds eligible subtotal or order subtotal | **PASS** | `DISCOUNT_EXCEEDS_SUBTOTAL` returned on excess fixed discount (`KJFin002FinancialEdgeCaseAuditTest`). |
| 6 | Five rounding modes supported (`HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, `UP`) | **PASS** | Verified in `KJBatch4FinancialEngineTest` (14/14 passing). |
| 7 | `applyAfterDiscount = false` taxable base isolation | **PASS** | Verified unaffected (`100_000L` base, `15_000L` tax, `115_000L` total). |
| 8 | Disjoint / partially overlapping tax & discount subsets (`applyAfterDiscount = true`) | **RESTRICTED (`KJ-FIN-002`)** | Fails mathematically when reachable (`FinancialEngine.kt:432–456`); **unreachable in production** via 4 fail-closed gates. Must be fixed against Owner policy before enabling live tax/discounts. |
| 9 | Unconfigured tax fails closed before sale finalization | **PASS** | `CheckoutViewModel.kt:205–212` and `SaleFinalizerRepository.kt:223–228` reject `TaxConfiguration.Unconfigured` (`FINANCIAL_CONFIG_INCOMPLETE`) while preserving cart items. |
| 10 | Cart == Sale == Receipt == Report consistency (zero-tax path) | **PASS** | Verified end-to-end at `150_000L` with `50_000L` change due (`KJFin002FinancialEdgeCaseAuditTest`). |
| 11 | Line-level `sale_items` tax & discount allocation persistence | **RESTRICTED (Pre-enablement)** | `SaleFinalizerRepository.kt:329–331` persists `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, `finalLineTotalMinor = lineSubtotalMinor`. Exact while tax & discounts are disabled; must be implemented before enabling them. |
| 12 | Atomic idempotent sale persistence & historical snapshot immutability | **PASS** | Verified across `KJBatch5PaymentAndSaleTest`, `KJBatch6TransactionHistoryTest`, `KJBatch9ReportingAndAnalyticsTest`, and `KJBatch10FinalApplicationRegressionTest`. |

---

## 3. Documented Operational Restriction

- **Allowed today:** Local offline-first catalog, cart, checkout gating, zero-tax test paths, transaction history, shifts, and reporting with `TaxConfiguration.Unconfigured` / `DiscountSpec.None`.
- **Restricted until `KJ-BLK-001` is resolved and prerequisites in `KJ_FIN_002_REMEDIATION_REPORT.md` are completed:**
  - Do **not** enable `TaxConfiguration.Configured(..., applyAfterDiscount = true)` together with `DiscountSpec` and mixed `isTaxable` / `discountEligible` lines.
  - Do **not** rely on `sale_items.discountAllocationMinor` or `sale_items.taxAllocationMinor` for line-level fiscal reporting until `SaleFinalizerRepository.kt:329–331` is updated.

---

## 4. Verification Summary

- **Tests:** `./gradlew :app:testDebugUnitTest --rerun` → **132 / 132 passed** (15 classes, 0 failures, 0 errors, 0 skipped).
- **Compilation:** `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:compileReleaseJavaWithJavac` → **PASS**.
- **Lint:** `:app:lintDebug` → **PASS (0 Errors, 0 Hints, 81 Warnings)**.
- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` → **27,277,938 bytes** (unchanged).
- **Unverified externally (blockers remain open):** `KJ-BLK-001` (Owner contracts), `KJ-BLK-002` (thermal printer), `KJ-CFG-004` (release signing keystore), `KJ-VIS-001` (real-device visual, TalkBack, and ~2 GB RAM profiling).
