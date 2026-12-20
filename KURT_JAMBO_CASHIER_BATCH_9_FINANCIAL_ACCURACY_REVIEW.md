# Kurt & Jambo Cashier — Batch 9 Financial Accuracy Review

**Date:** 2026-12-20  
**Reviewer:** Automated Build & Code Audit (Batch 9)

---

## 1. Financial Invariants Checked

| Rule | Status | Implementation Evidence |
| --- | --- | --- |
| Integer minor units only (no `Float`/`Double` for money) | **Verified** | `ReportingModels.kt`, `ReportingDao.kt`, `ReportingRepository.kt`, and `ReportExportModels.kt` use `Long` minor units exclusively. Ratio basis points use integer scaling in `ReportingMath.ratioBasisPoints`. |
| Respects existing `FinancialEngine` | **Verified** | `ReportingMath.averageTransactionValueMinor` delegates rounding to `FinancialEngine.multiplyDivideRounded`. No replacement financial engine introduced. |
| Authoritative finalized sales only | **Verified** | All `ReportingDao` queries enforce `saleStatus IN ('COMPLETED_LOCAL', 'PENDING_OWNER_SYNC', 'ACCEPTED_BY_OWNER', 'REJECTED_BY_OWNER')` and `syncStatus != 'BLOCKED_DEBUG_PREVIEW'`. |
| `DEBUG_PREVIEW` isolation | **Verified** | All `ReportingDao` queries enforce `sessionSource = 'OWNER_AUTHENTICATED'`. `ReportsViewModel` additionally blocks reads and exports for `DEBUG_PREVIEW` sessions. Fixed `StaffShiftDao` (`KJ-STF-002`) so shift summaries filter by `s.sessionSource = :sessionSource`. |
| Business isolation | **Verified** | Every query in `ReportingDao` requires `businessId = :businessId` across `sales`, `sale_items`, `payments`, and `cashier_shifts`. |
| Duplicate payment / item join prevention | **Verified** | Payment totals are aggregated in grouped `payments` subqueries (`GROUP BY businessId, saleId`) before joining to `sales`. Product metrics query `sale_items` directly with no join to `payments`. |
| Historical snapshot integrity | **Verified** | Product reports read strictly from `sale_items` (`productNameSnapshot`, `finalLineTotalMinor`, `quantity`) with zero join to live `products` catalog. Cashier reports preserve immutable `cashierDisplayNameSnapshot`. |
| Mixed-currency safety | **Verified** | `ReportingDao.getCurrencyBuckets` detects mixed currencies in the selected range; `RoomReportingRepository` isolates the dominant/configured currency and flags `hasMixedCurrencies` + `excludedOtherCurrencyCount` so totals never silently add heterogeneous currencies. |
| Export security & numeric integrity | **Verified** | `CsvEscaper` applies RFC 4180 escaping and formula-injection prefixing (`'`) to text cells only (leaving numeric columns untouched), preserves Amharic Unicode with UTF-8 BOM, and exports zero PINs, hashes, tokens, or pairing secrets. |
| DST & inclusive local date boundaries | **Verified** | `ReportDateBoundary` uses `java.util.Calendar` with inclusive start-of-day to start-of-next-day minus 1 ms semantics (verified across `America/New_York` 23h spring-forward and 25h fall-back days). |

---

## 2. Intentionally Omitted Metrics (Zero Fabrication)

The following metrics are **not** computed or displayed because authoritative schemas/contracts do not yet exist in the app (`KJ-BLK-001`):
- Tax breakdown (waiting on Owner tax rules; `TaxConfiguration.Unconfigured`).
- COGS, gross/net profit, and margin (no unit-cost schema stored on products or sale items).
- Discounts, refunds, and voids (not yet supported in checkout/ledger).
- Non-cash payment rails breakdown (card, bank transfer, mobile money, credit disabled behind `KJ-PAY-001`).
- Inventory consumption / stock accuracy (no stock ledger).
- Shift opening/closing cash drawer floats and over/short reconciliation (not yet persisted).

---

## 3. Residual Risk Notes

- `ReportingRepository` caps trend scan rows at `DEFAULT_TREND_SCAN_LIMIT = 2_000` to protect ~2 GB RAM devices; periods exceeding 2,000 sales set `isTruncated = true` and should surface that flag to the user when hit.
- `LocalSaleItemEntity.finalLineTotalMinor` currently equals `lineSubtotalMinor` because tax and discount allocations are `0L` prior to `KJ-BLK-001` handover.
