# KJ-FIN-002 — Financial Edge-Case Audit

**Date:** 2026-12-20  
**Scope:** Final Release Qualification Audit (Not a new development batch)  
**Target Defect:** `KJ-FIN-002` — Disjoint / partially overlapping tax & discount subset calculation in `FinancialEngine.computeTaxableBase`  
**Qualification Verdict:** **B. PASS WITH DOCUMENTED RESTRICTION**

---

## 1. Executive Summary

`KJ-FIN-002` is a **real mathematical bug** in `FinancialEngine.computeTaxableBase` (`app/src/main/java/com/example/domain/finance/FinancialEngine.kt:256–299, 432–456`) when `taxConfiguration` is `TaxConfiguration.Configured(..., applyAfterDiscount = true)` **and** an order mixes lines whose `isTaxable` and `discountEligible` flags form disjoint or partially overlapping subsets.

However, **four independent fail-closed production gates make `KJ-FIN-002` completely unreachable in the shipping codebase today**:

1. `MainActivity.kt:49` instantiates `RoomCartRepository(database.cartDao())` using the default `taxConfiguration = TaxConfiguration.Unconfigured` (`InMemoryCartRepository.kt:24` has the same default).
2. `RoomCartRepository.kt:129, 167, 506` hardcodes `activeDiscount = DiscountSpec.None`.
3. `CartModels.kt:93–99` (`CartLineItem.toFinancialLineInput()`) always sets `discountEligible = true`; no `discountEligible` column exists in `products`, `cart_items`, or `sale_items`.
4. `CheckoutViewModel.kt:205–212` and `SaleFinalizerRepository.kt:223–228` strictly block finalizing any sale when `TaxConfiguration.Unconfigured` is active (`SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE`).

Because the defect is unreachable in production and the authoritative Owner fiscal policy (proportional vs sequential vs disallow mixed taxability) has not been delivered (`KJ-BLK-001`), **zero speculative changes were made to `FinancialEngine.kt`**.

---

## 2. Source-Code Root Cause Analysis

In `FinancialEngine.calculateOrder` (`FinancialEngine.kt:257–288`), the loop tracks three aggregate subtotals:

- `subtotalMinor` — sum of all line subtotals
- `discountEligibleSubtotalMinor` — sum of lines with `line.discountEligible == true`
- `taxableSubtotalMinor` — sum of lines with `line.isTaxable == true`

It **does not track the intersection** `taxableAndDiscountEligibleSubtotalMinor` (sum of lines where both `line.isTaxable && line.discountEligible`).

`computeTaxableBase` (`FinancialEngine.kt:432–456`) then executes:

```kotlin
private fun computeTaxableBase(
  taxableSubtotalMinor: Long,
  discountEligibleSubtotalMinor: Long,
  discountAmountMinor: Long,
  applyAfterDiscount: Boolean,
  roundingMode: FinancialRoundingMode,
): Long {
  if (!applyAfterDiscount || discountAmountMinor == 0L || taxableSubtotalMinor == 0L) {
    return taxableSubtotalMinor
  }
  if (discountEligibleSubtotalMinor <= 0L) {
    return taxableSubtotalMinor
  }
  val allocatedDiscount = if (taxableSubtotalMinor == discountEligibleSubtotalMinor) {
    discountAmountMinor
  } else {
    multiplyDivideRounded(
      value = discountAmountMinor,
      multiplier = taxableSubtotalMinor,
      divisor = discountEligibleSubtotalMinor,
      roundingMode = roundingMode,
    ).coerceIn(0L, taxableSubtotalMinor)
  }
  return safeSubtract(taxableSubtotalMinor, allocatedDiscount)
}
```

Two distinct flaws occur when `applyAfterDiscount == true` and `discountAmountMinor > 0L`:

1. **Missing intersection numerator:** Proportional allocation uses `taxableSubtotalMinor` instead of `taxableAndDiscountEligibleSubtotalMinor`, incorrectly reducing the taxable base of non-discount-eligible taxable lines.
2. **Invalid equality shortcut:** `if (taxableSubtotalMinor == discountEligibleSubtotalMinor)` assumes identical sums imply identical line sets. Disjoint or partially overlapping subsets with equal sums subtract the full `discountAmountMinor` from the taxable base.

---

## 3. Deterministic Reproduction Scenarios

All scenarios below are deterministically reproduced in `app/src/test/java/com/example/KJFin002FinancialEdgeCaseAuditTest.kt` (7/7 passing):

| Scenario | Lines (`unitPrice × 1`, ETB) | Discount & Tax Config | Current `FinancialEngine` Output | Intersection-Expected Output | Delta / Impact |
| --- | --- | --- | --- | --- | --- |
| **1. Unequal disjoint subsets** (`reproduce_kj_fin_002_disjoint_unequal_subsets_exclusive_tax`) | A: taxable=true, eligible=false, `100_000` <br> B: taxable=false, eligible=true, `50_000` | Fixed `50_000` <br> 15% `EXCLUSIVE`, `applyAfterDiscount = true`, `HALF_UP` | `taxableBaseMinor = 0` <br> `taxAmountMinor = 0` <br> `grandTotalMinor = 100_000` | `taxableBaseMinor = 100_000` <br> `taxAmountMinor = 15_000` <br> `grandTotalMinor = 115_000` | **-15,000 minor (-150.00 ETB) tax undercharge** if reachable |
| **2. Equal-sum disjoint subsets** (`reproduce_kj_fin_002_disjoint_equal_subsets_hits_equality_shortcut`) | A: taxable=true, eligible=false, `50_000` <br> B: taxable=false, eligible=true, `50_000` | Fixed `20_000` <br> 15% `EXCLUSIVE`, `applyAfterDiscount = true` | `taxableBaseMinor = 30_000` <br> `taxAmountMinor = 4_500` <br> `grandTotalMinor = 84_500` | `taxableBaseMinor = 50_000` <br> `taxAmountMinor = 7_500` <br> `grandTotalMinor = 87_500` | **-3,000 minor (-30.00 ETB) tax undercharge** if reachable |
| **3. Partially overlapping subsets, inclusive tax** (`reproduce_kj_fin_002_partial_overlap_and_inclusive_tax`) | A: true/true, `100_000` <br> B: true/false, `100_000` <br> C: false/true, `100_000` | Fixed `60_000` <br> 15% `INCLUSIVE`, `applyAfterDiscount = true` | `taxableBaseMinor = 140_000` <br> `grandTotalMinor = 240_000` | `taxableBaseMinor = 170_000` <br> `grandTotalMinor = 240_000` | Grand total unchanged for inclusive tax, but extracted tax & taxable base are **misallocated by 30,000 minor** |
| **4. `applyAfterDiscount = false`** (`verify_apply_after_discount_false_is_unaffected_by_kj_fin_002`) | A: true/false, `100_000` <br> B: false/true, `50_000` | Fixed `50_000` <br> 15% `EXCLUSIVE`, `applyAfterDiscount = false` | `taxableBaseMinor = 100_000` <br> `taxAmountMinor = 15_000` <br> `grandTotalMinor = 115_000` | `taxableBaseMinor = 100_000` <br> `taxAmountMinor = 15_000` <br> `grandTotalMinor = 115_000` | **Unaffected** |

---

## 4. Additional Pre-Enablement Finding (`SaleFinalizerRepository.kt:329–331`)

When persisting finalized sales into `sale_items`, `SaleFinalizerRepository.kt:329–331` currently writes:

```kotlin
discountAllocationMinor = 0L,
taxAllocationMinor = 0L,
finalLineTotalMinor = lineBreakdown.lineSubtotalMinor,
```

Line-level discount and tax allocations are not yet computed or persisted. For zero-tax, zero-discount transactions (`TaxConfiguration.ZeroTax`, `DiscountSpec.None`), `finalLineTotalMinor == lineSubtotalMinor` is exact. Before enabling live taxes or discounts, line-level allocation persistence must be designed alongside the Owner fiscal contract (`KJ-BLK-001`).

---

## 5. Production Reachability Conclusion

| Gate | File & Line | Effect |
| --- | --- | --- |
| 1 | `MainActivity.kt:49`, `InMemoryCartRepository.kt:24` | Defaults to `TaxConfiguration.Unconfigured` |
| 2 | `RoomCartRepository.kt:129, 167, 506` | Hardcodes `activeDiscount = DiscountSpec.None` |
| 3 | `CartModels.kt:93–99` | Hardcodes `discountEligible = true` (no schema field exists) |
| 4 | `CheckoutViewModel.kt:205–212`, `SaleFinalizerRepository.kt:223–228` | Blocks finalization when `TaxConfiguration.Unconfigured` (`FINANCIAL_CONFIG_INCOMPLETE`) |

**Result:** `KJ-FIN-002` **cannot** be triggered by any cashier workflow in the current shipping build. Verified by `verify_production_fail_closed_gates_make_kj_fin_002_unreachable`.
