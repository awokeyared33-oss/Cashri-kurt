# KURT & JAMBO CASHIER — FINANCIAL ENGINE DEEP AUDIT

**Audit Date:** 2026-12-24
**Primary Files Inspected:** `domain/finance/FinancialEngine.kt` (534L), `data/payment/SaleFinalizerRepository.kt` (529L), `domain/payment/PaymentAndSaleModels.kt` (537L), `domain/receipt/ReceiptModels.kt`, `data/local/CatalogEntities.kt`, `data/local/CatalogRepository.kt`

---

## 1. Numeric Representation & Precision Verification

- **Internal Money Type:** **100% integer minor units (`Long`)** — verified by static regex scan showing **0 `Float` or `Double` declarations/usages** in `domain/finance/`, `data/`, `cart/`, `checkout/`, `reporting/`, `payment/`, `history/`, and `sync/`.
- **Default Currency:** `ETB` (`MoneyFormatter.DEFAULT_CURRENCY_CODE`), fraction digits stored per sale in `sales.currencyFractionDigits`.
- **Rounding Modes:** Explicit `FinancialRoundingMode` enum kept against R8 shrinking in `app/proguard-rules.pro`.
- **Tax Modes:** Explicit `TaxMode` enum (`INCLUSIVE` / `EXCLUSIVE` / unconfigured) kept in R8 rules. `TaxConfiguration.Unconfigured` is the fail-closed default.
- **Immutability:** Finalized sales write immutable rows to `sales`, `sale_items`, `payments`, and `sync_outbox` inside a single DB transaction. Static scan confirmed **0 `DELETE FROM sales`** statements and **only 1 `UPDATE sales`** statement (`SaleDao.kt:498-509`: `updateSaleSyncState`, modifying only `saleStatus` and `syncStatus`).

---

## 2. Fail-Closed Barriers & `KJ-FIN-002` Exact Status

**Finding `KJ-FIN-002` (CONFIRMED LIVE, CURRENTLY UNREACHABLE):**
- `FinancialEngine.kt:258-259` and `432-456` lack a `taxableAndDiscountEligibleSubtotalMinor` intersection term and keep the shortcut `if (taxableSubtotalMinor == discountEligibleSubtotalMinor) discountAmountMinor`.
- **Why it is currently safe (Verdict B — restricted):** Production code enforces **4 independent fail-closed barriers**:
  1. `TaxConfiguration.Unconfigured` default (blocks finalization in production unless configured).
  2. `DiscountSpec.None` default (no selective discounts are applied in production checkout).
  3. `discountEligible = true` default on line inputs.
  4. `SaleFinalizerRepository.kt:223-228` explicitly rejects checkout with `SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE` whenever `!breakdown.isConfigurationComplete`.
- **Impact if Owner later enables selective discounts + mixed taxability:** `KJ-FIN-002` MUST be fixed BEFORE enabling Owner-driven tax + selective discount combinations, otherwise taxable base calculation could over/under-subtract discounts on mismatched line subsets.

---

## 3. Additional Financial Findings Discovered in This Audit

| ID | Severity | Location | Exact Issue | Impact |
|---|---|---|---|---|
| `KJ-DB-002` | **Medium** | `CatalogEntities.kt:31-49`, `CatalogRepository.kt:184-201` | `LocalProductEntity` lacks an `isTaxable` column; `toDomain()` silently defaults every persisted product to `isTaxable = true`. | Once Owner syncs tax-exempt items, taxability will be lost after Room persistence and items would be over-taxed unless schema migration v4→v5 adds `isTaxable`. |
| `KJ-FIN-003` | **Low** | `SaleFinalizerRepository.kt:230-237` | `expectedBreakdown` comparison checks only `grandTotalMinor` (does not check `subtotalMinor`, `taxAmountMinor`, `discountAmountMinor`). | An offsetting change in subtotal/discount/tax yielding the same grand total would pass the stale-total check. |
| `KJ-FIN-004` | **Low** | `SaleFinalizerRepository.kt:329-331` | Writes `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, `finalLineTotalMinor = lineBreakdown.lineSubtotalMinor`. | Line-level reporting/partial refunds cannot rely on `sale_items` allocation columns until populated. |
| `KJ-FIN-005` | **Info** | `PaymentAndSaleModels.kt:375-390` | `LocalTransactionReference.generate` uses 4 random bytes (32-bit entropy/day) with UTC date prefix `KJ-LOC-yyMMdd-XXXXXXXX`. | Collision risk is mitigated by DB `UNIQUE INDEX index_sales_localReference` (and UUID `saleId`/`idempotencyKey`), though retry-on-collision handling is worth verifying when volume grows. |
| `KJ-TMP-001` | **Info** | `ReceiptModels.kt:92` | `ReceiptDocument.formattedTimestamp` uses `SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)` with implicit device timezone. | Printed/displayed timestamps depend on device TZ rather than explicit business TZ (`Africa/Addis_Ababa` or Owner-supplied TZ). |

---

## 4. Cash Tender, Idempotency & Concurrency

- **Cash Validation:** `CashTenderValidator.validateMinor(receivedMinor, amountDueMinor)` (`SaleFinalizerRepository.kt:240-253`) validates exact integer minor units (`INSUFFICIENT_TENDER` / `INVALID_TENDER`).
- **Idempotency:** `sales.idempotencyKey` and `sync_outbox.idempotencyKey` both enforce SQLite `UNIQUE INDEX`, preventing double-charge on retry/tap-spam.
- **Process-Death Recovery:** `SaleDao.recoverStaleInProgressEntries` (`SaleDao.kt:515-520`) resets stranded `IN_PROGRESS` outbox/sale rows back to `PENDING` inside a `@Transaction` without mutating finalized totals, items, payments, or `saleStatus`.
- **Debug Session Isolation:** Debug preview sales are persisted with `SaleStatus.COMPLETED_LOCAL` and `SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW` (`SaleFinalizerRepository.kt:256-265`) so they never enter production Owner sync (`PENDING`).

---

## 5. Owner Money-Representation Conflict (Cross-App Risk)

- **Cashier:** `Long` minor units (`santim` equivalent when fractionDigits = 2).
- **Owner (user-provided fact):** Currently stores money as `Double` ETB (`Long` minor-unit santim proposed, **unapproved**).
- **Risk:** Direct `Double` ↔ `Long` conversion across sync risks rounding drift (e.g., `0.1 + 0.2`, Banker's vs HALF_UP). **Contract `C02`/`C05` must formally lock wire unit, rounding mode, and tax formula BEFORE implementing live sync.**
