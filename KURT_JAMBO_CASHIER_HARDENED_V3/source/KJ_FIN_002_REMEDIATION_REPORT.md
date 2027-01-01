# KJ-FIN-002 — Remediation Decision Report

**Date:** 2026-12-20  
**Defect ID:** `KJ-FIN-002`  
**Decision:** **No speculative production code change — documented fail-closed restriction retained**  
**Qualification Verdict:** **B. PASS WITH DOCUMENTED RESTRICTION**

---

## 1. Summary of Changes Made

- **Production source code (`app/src/main/`):** **0 files modified.**
  - `FinancialEngine.kt` — **unchanged**.
  - `SaleFinalizerRepository.kt` — **unchanged**.
  - Room v4 database schema & migrations (`v1 → v2 → v3 → v4`) — **unchanged**.
  - UI, navigation, dependencies, and build configs — **unchanged**.
- **Test code (`app/src/test/`):** Added `/app/src/test/java/com/example/KJFin002FinancialEdgeCaseAuditTest.kt` (7 deterministic audit/qualification tests verifying reproduction, all 4 fail-closed production gates, zero-tax end-to-end consistency, `sale_items` allocation fields, and boundary/overflow guards).

---

## 2. Rationale for Not Modifying `FinancialEngine.kt`

1. **Unreachable in production:** Four independent fail-closed gates (`TaxConfiguration.Unconfigured` default, hardcoded `DiscountSpec.None`, hardcoded `discountEligible = true`, and checkout/finalizer refusal of `Unconfigured` tax) prevent any live transaction from reaching the faulty branch.
2. **No authoritative Owner fiscal specification (`KJ-BLK-001`):** Fixing `computeTaxableBase` requires choosing an authoritative business/tax policy—specifically:
   - Proportional allocation across `taxable && discountEligible` lines using exact largest-remainder / line-level rounding?
   - Sequential discount ordering (eligible-taxable first vs eligible-exempt first)?
   - Disallowing mixed taxability/eligibility carts under a single order-level discount?
   - Rounding direction and remainder assignment across lines for both `EXCLUSIVE` and `INCLUSIVE` tax modes?
3. **Avoids silent policy invention:** Silently modifying `FinancialEngine.kt` without Owner handover would substitute unapproved tax rules for an explicitly blocked configuration.

---

## 3. Mandatory Prerequisites Before Enabling Live Tax or Discounts

Before removing the `TaxConfiguration.Unconfigured` gate or enabling `DiscountSpec` / per-line `discountEligible` in production:

1. **Owner Fiscal Contract (`KJ-BLK-001`):** Obtain written specification for tax rates, `EXCLUSIVE` vs `INCLUSIVE` mode, `applyAfterDiscount` semantics, rounding mode, discount authorization policy, and mixed-taxability/discount-eligibility allocation rules.
2. **Fix `FinancialEngine.computeTaxableBase`:** Replace the aggregate subtotal ratio and equality shortcut with the approved policy (e.g., tracking `taxableAndDiscountEligibleSubtotalMinor` or line-level discount allocation) and replace the reproduction assertions in `KJFin002FinancialEdgeCaseAuditTest.kt` with exact approved assertions.
3. **Persist Line-Level Allocations (`SaleFinalizerRepository.kt:329–331`):** Compute and store authoritative `discountAllocationMinor`, `taxAllocationMinor`, and `finalLineTotalMinor` on `LocalSaleItemEntity` rather than `0L` / `lineSubtotalMinor`.
4. **Schema Support if Per-Line Eligibility Is Required:** If products can vary in `discountEligible`, add the column with a tested Room migration (`v4 → v5`) rather than leaving `CartLineItem.toFinancialLineInput()` hardcoded to `true`.
5. **Re-run Full Regression & Qualification Suite:** Re-verify all unit/Robolectric tests, reporting/CSV exports, and real-device receipt output against the approved tax/discount fixtures.
