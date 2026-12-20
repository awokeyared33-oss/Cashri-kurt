# Kurt & Jambo Cashier — Batch 10 Financial Audit

**Date:** 2026-12-20  
**Scope:** Full audit of `FinancialEngine`, cart totals, checkout tender/change, finalized sale snapshots, shift summaries, reporting aggregates, and CSV/text exports.

---

## 1. Arithmetic & Policy Verification

| Requirement | Status | Evidence |
| --- | --- | --- |
| Integer minor-unit arithmetic (`Long`) | **PASS** | Zero `Float`/`Double` in any `domain/` or `data/` financial calculation. Only UI drawing (`KJCustomBottomNavigation.kt`) and bar height fraction (`KJLightweightBarChart.kt`) use `Float`. |
| Overflow protection | **PASS** | `FinancialEngine.safeAdd`, `safeSubtract`, `safeMultiply` use API 24+ compatible two's-complement/division checks; `multiplyDivideRounded` uses exact `BigInteger` intermediate arithmetic before checking `Long` bounds. |
| All 5 rounding modes | **PASS** | `HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, and `UP` verified on exact half boundaries in `KJBatch4FinancialEngineTest` and `KJBatch10FinalApplicationRegressionTest`. |
| Discounts (fixed & basis points) | **PASS** | Negative discounts, discounts > subtotal, and bps outside `0..10_000` are rejected cleanly without silent clamping. Live discount actions remain gated behind `DiscountAuthorizationPolicy.Unconfigured`. |
| Tax configuration states | **PASS** | `TaxConfiguration.Unconfigured` (`taxAmountMinor = null`, blocks checkout), `ZeroTax` (`0L`), and `Configured` (`EXCLUSIVE` & `INCLUSIVE`) are explicitly distinguished. |
| Cash tender & change | **PASS** | `CashTenderValidator` validates exact integer minor units, rejects empty/malformed/negative/excess-precision/overflow/insufficient tenders, and computes `changeDueMinor = received - due`. |
| Historical snapshot immutability | **PASS** | Receipts, transaction details, shift summaries, and product/cashier reports never join or recalculate from live `products`. |
| Multi-currency safety | **PASS** | `FinancialEngine` rejects currency mismatches. `RoomReportingRepository` isolates the dominant currency and surfaces mixed-currency warnings rather than summing heterogeneous amounts. |
| CSV financial exports | **PASS** | Numeric minor-unit columns are emitted unquoted and unprefixed (`CsvEscaper.escapeNumber`/`escapeInt`), while text cells are RFC 4180 escaped and formula-neutralized. |

---

## 2. Documented Latent Finding (`KJ-FIN-002`)

- **Location:** `FinancialEngine.kt:445–454` (`computeTaxableBase`).
- **Behavior:** When `applyAfterDiscount = true` and a cart contains *disjoint* taxable and discount-eligible subsets (e.g., Line A taxable + non-discount-eligible; Line B non-taxable + discount-eligible), `allocatedDiscount` is scaled by `taxableSubtotalMinor / discountEligibleSubtotalMinor`, which can reduce the taxable base of Line A even though Line A was not eligible for the discount.
- **Current Production Risk:** Low / inactive — live production checkout blocks unconfigured tax (`TaxConfiguration.Unconfigured`) and discounts (`DiscountAuthorizationPolicy.Unconfigured`) pending `KJ-BLK-001`.
- **Recommendation:** Do **not** alter `FinancialEngine` speculatively; once the Owner supplies authoritative line-level discount allocation rules (`KJ-BLK-001`), allocate discounts per line before summing `taxableBaseMinor` and add dedicated regression tests.
