# KURT & JAMBO CASHIER — FINANCIAL ENGINE DEFECT REMEDIATION REPORT

**Date:** 2026-12-24
**File Modified:** `/app/src/main/java/com/example/domain/finance/FinancialEngine.kt`, `/app/src/main/java/com/example/data/payment/SaleFinalizerRepository.kt`

---

## 1. Defects Resolved

### `KJ-FIN-003` — `expectedBreakdown` Validation (Task A6)
- **Previous Gap:** `SaleFinalizerRepository.kt:230-237` checked only `expectedBreakdown.grandTotalMinor != breakdown.grandTotalMinor`, allowing offsetting changes (e.g., higher subtotal + higher discount yielding the same grand total) or malformed expected breakdowns to slip through.
- **Fix:** Added `BreakdownMismatchField`, `BreakdownValidationResult`, `FinancialEngine.validateBreakdownConsistency(...)`, and `FinancialEngine.validateExpectedBreakdown(...)` checking:
  - Internal consistency: non-negative amounts, `discountEligibleSubtotalMinor <= subtotalMinor`, `taxableAndDiscountEligibleSubtotalMinor <= discountEligibleSubtotalMinor`, `afterDiscountMinor == subtotalMinor - discountAmountMinor`, line totals summing strictly to order totals, tax nullability matching `TaxConfiguration`, and `grandTotalMinor` matching `TaxMode`.
  - Exact equality of `currencyConfig`, `taxConfiguration`, `discountSpec`, `roundingModeUsed`, `lineBreakdowns` (size + every line field including allocations), `subtotalMinor`, `discountEligibleSubtotalMinor`, `taxableAndDiscountEligibleSubtotalMinor`, `discountAmountMinor`, `afterDiscountMinor`, `taxableBaseMinor`, `taxAmountMinor`, and `grandTotalMinor`.
- **Verification:** `a6_validateExpectedBreakdown_detects_mismatches_even_with_identical_grandTotal` and `a6_saleFinalizer_rejects_stale_expectedBreakdown_with_same_grandTotal` both **PASS**.

### `KJ-FIN-004` — Deterministic Line-Level Allocations (Task A7)
- **Previous Gap:** `SaleFinalizerRepository.kt:329-331` persisted `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, and `finalLineTotalMinor = lineBreakdown.lineSubtotalMinor`.
- **Fix:** Added `discountAllocationMinor`, `taxAllocationMinor`, and `finalLineTotalMinor` to `FinancialLineBreakdown` and implemented `allocateProportionallyLargestRemainder(totalMinor, weights)`:
  - Exact `BigInteger` intermediate arithmetic (zero `Float`/`Double`, zero overflow).
  - Deterministic largest-remainder residual distribution (earliest line index breaks ties).
  - Strict invariants guaranteed: `sum(line.discountAllocationMinor) == discountAmountMinor`, `sum(line.taxAllocationMinor) == (taxAmountMinor ?: 0L)`, `sum(line.finalLineTotalMinor) == grandTotalMinor`.
  - Wired into `SaleFinalizerRepository` so `sale_items` persists true line allocations.
  - Added pure read-only helper `calculateCappedLineRefundMinor(...)` (NOT a refund workflow or UI) proving persisted line totals safely bound cumulative partial refunds without exceeding `finalLineTotalMinor`.
- **Verification:** `a7_line_allocations_sum_strictly_with_rounding_residuals_and_persist_to_sale_items` (`333/333/333`, `100` discount → `34/33/33` summing to `100`, persisted in `sale_items`) and `a7_tax_allocation_with_mixed_taxable_and_exempt_lines_sums_exactly` both **PASS**.

### `KJ-FIN-002` — Tax / Discount Subset Intersection Defect (Task A8)
- **Mathematical Root Cause:** Prior `computeTaxableBase` lacked the intersection term `taxableAndDiscountEligibleSubtotalMinor` and contained a faulty equality shortcut (`if (taxableSubtotalMinor == discountEligibleSubtotalMinor) discountAmountMinor`), causing non-taxable line discounts to reduce the taxable base in disjoint unequal, disjoint equal, and partial-overlap cases.
- **Policy-Independent Fixes Implemented:**
  - Added `taxableAndDiscountEligibleSubtotalMinor` to `OrderFinancialBreakdown`.
  - Disjoint unequal (`A=100_000` taxable/non-eligible, `B=50_000` exempt/eligible, `Fixed 50_000`, 15% excl.): fixed from `taxableBase=0, tax=0, grand=100_000` → **`taxableBase=100_000, tax=15_000, grand=115_000`**.
  - Disjoint equal (`A=50_000` taxable/non-eligible, `B=50_000` exempt/eligible, `Fixed 20_000`, 15% excl.): fixed from `taxableBase=30_000, tax=4_500, grand=84_500` → **`taxableBase=50_000, tax=7_500, grand=87_500`**.
  - Partial overlap with `PercentageBps` (`A=100_000` taxable+eligible, `B=100_000` taxable/non-eligible, `C=100_000` exempt+eligible, `30%`, 15% incl.): fixed from `taxableBase=140_000` → **`taxableBase=170_000`**.
- **Unresolved Policy Decision — Kept Fail-Closed:**
  - Partial overlap with **`DiscountSpec.FixedMinor`** spanning **both** taxable-eligible AND tax-exempt-eligible lines when `TaxConfiguration.Configured(rateBasisPoints > 0, applyAfterDiscount = true)` **is rejected fail-closed** with `FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`.
  - **Why:** Apportioning a fixed-currency voucher across mixed taxable/exempt lines (proportional vs taxable-first vs exempt-first) is a **business/tax-authority policy decision**, NOT a pure math identity. No policy was invented on behalf of the owner.

---

## 2. Preserved Production Fail-Closed Safeguards

- `RoomCartRepository` & `InMemoryCartRepository` default to `TaxConfiguration.Unconfigured` and `DiscountSpec.None`.
- `CartLineItem.toFinancialLineInput()` still sets `discountEligible = true`.
- `SaleFinalizerRepository` still blocks checkout with `SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE` when `!breakdown.isConfigurationComplete`.
- Zero `Float` or `Double` arithmetic exists anywhere in `FinancialEngine.kt` or `SaleFinalizerRepository.kt`.
