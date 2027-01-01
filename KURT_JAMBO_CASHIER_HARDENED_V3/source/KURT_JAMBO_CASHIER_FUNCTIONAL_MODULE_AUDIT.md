# KURT & JAMBO CASHIER — FUNCTIONAL MODULE AUDIT

**Audit Date:** 2026-12-24
**Classification Legend:**
- **SOURCE-IMPLEMENTED & UNIT/ROBOLECTRIC-VERIFIED** — Real production code backed by Room/domain logic and passing JVM/Robolectric tests.
- **DEBUG-SIMULATED ONLY** — Development convenience strictly gated behind debug builds; disabled in release.
- **FAIL-CLOSED STUB (AWAITING SPEC)** — Honest interface/boundary returning explicit unavailable/blocked status; zero fake data.
- **NOT VERIFIED ON EMULATOR / HARDWARE** — Cannot be visually/physically verified in this container.

---

## 1. Module-by-Module Audit Matrix

| Module | Primary Files | Implementation Status | Test Coverage | Known Gaps / Restrictions |
|---|---|---|---|---|
| **App Shell & Navigation** | `MainActivity.kt`, `KJAppShell.kt` (776L), `KJDestination.kt`, 6 screens with `BackHandler` | Source-Implemented | `KJBatch1NavigationTest` (3/3) | No physical/emulator visual QA; `KJAppShell.kt` >500L |
| **Login & Authentication** | `LoginScreen.kt` (553L), `SessionManager.kt`, `CashierAuthRepository.kt`, `PinHashVerifier.kt`, `SessionStorage.kt` | Source-Implemented (Fail-Closed Auth) + Debug Preview (`DEBUG-PREVIEW` gated by `isDebugBuild`) | `KJBatch2AuthAndLoginTest` (8/8), `KJLoginPanelProportionTest` (4/4) | Live Owner credential verification is fail-closed stub (`KJ-BLK-001`); `"DEBUG-PREVIEW"` literal remains in R8 DEX (unreachable in release) |
| **Sales & Product Catalog** | `SalesScreen.kt` (524L), `ProductDetailsScreen.kt` (570L), `CatalogEntities.kt`, `CatalogDao.kt`, `CatalogRepository.kt`, debug/release `CatalogSeedProvider.kt` | Source-Implemented (release catalog empty until Owner sync) | `KJBatch3SalesCatalogTest` (12/12) | **New:** `LocalProductEntity` lacks `isTaxable` (`KJ-DB-002`); `saveCatalog` lacks `@Transaction` (`KJ-DB-003`); unescaped `LIKE` (`KJ-DB-004`) |
| **Cart & Line Modifiers** | `CartScreen.kt` (850L), `RoomCartRepository.kt` (804L), `CartEntities.kt`, `CartDao.kt`, `domain/cart/*` | Source-Implemented | `KJBatch4CartAndUiTest` (10/10) | `LocalProductEntity` drops `modifierGroups` (`emptyList()`); `RoomCartRepository.kt` 804L |
| **Financial Engine** | `FinancialEngine.kt` (534L) | Source-Implemented (strict `Long` minor units, fail-closed unconfigured tax) | `KJBatch4FinancialEngineTest` (14/14), `KJFin002FinancialEdgeCaseAuditTest` (7/7) | `KJ-FIN-002` unreachable while tax/discount remain gated; no mixed tax-exempt + selective-discount line intersection |
| **Checkout & Cash Payment** | `CheckoutEntryScreen.kt`, `CheckoutScreen.kt` (759L), `CheckoutViewModel.kt`, `SaleFinalizerRepository.kt` (529L), `PaymentAndSaleModels.kt` (537L) | Source-Implemented (atomic cash finalization, idempotency, outbox enqueue) | `KJBatch5PaymentAndSaleTest` (14/14) | Cash-only; no refund/void workflow; `expectedBreakdown` checks only `grandTotalMinor` (`KJ-FIN-003`); line tax/discount allocations are `0L` (`KJ-FIN-004`); blocks when tax config is unconfigured |
| **Receipts & Preview** | `SaleSuccessScreen.kt`, `ReceiptModels.kt`, `KJReceiptPreviewDialog.kt` | Source-Implemented (in-app formatted text/preview) + Printer Stub | Covered in Batch 5/6/10 tests | **No real ESC/POS thermal printer integration** (`KJ-BLK-002`); `SimpleDateFormat` uses implicit device timezone (`KJ-TMP-001`) |
| **Transaction History & Details** | `TransactionHistoryScreen.kt` (918L), `TransactionDetailsScreen.kt` (609L), `TransactionHistoryRepository.kt`, `TransactionHistoryModels.kt`, `SaleDao.kt` (659L) | Source-Implemented (escaped `LIKE`, date boundary, immutable records) | `KJBatch6TransactionHistoryTest` (12/12) | Refund/void UI & backend absent; `TransactionHistoryScreen.kt` 918L |
| **Owner Pairing & Sync** | `SyncScreen.kt` (708L), `OwnerSyncEngine.kt` (646L), `OwnerConnectionModels.kt`, `OwnerSyncModels.kt`, `OwnerPairingStorage.kt` | **Local Outbox Implemented; Live Pairing/Sync Fail-Closed Stub** | `KJBatch7OwnerSyncAndPairingTest` (17/17) | Zero HTTP/socket/TLS/LanSecureChannel transport; blocked on `C01–C13` (`KJ-BLK-001`) |
| **Staff, Profile & Shifts** | `ProfileScreen.kt` (758L), `StaffAndShiftRepository.kt`, `StaffShiftEntities.kt`, `StaffShiftDao.kt`, `domain/staff/*` | Source-Implemented (local staff roster & shifts; Owner policies fail-closed) | `KJBatch8StaffAndShiftOperationsTest` (12/12) | **New:** N+1 query in `observeRecentShiftSummaries` (`KJ-PRF-001`); no `shiftId` FK on `sales` (`KJ-DB-005`) |
| **Reporting, Analytics & Exports** | `ReportsScreen.kt` (882L), `ReportsDialogs.kt`, `ReportsViewModel.kt` (609L), `ReportingRepository.kt`, `ReportingDao.kt`, `ReportExportModels.kt` (531L) | Source-Implemented (SQL JOIN aggregations, CSV/text formatting) | `KJBatch9ReportingAndAnalyticsTest` (10/10) | Owner-side reconciliation & printer output blocked (`KJ-BLK-001`, `KJ-BLK-002`); `ReportsScreen.kt` 882L |
| **Cross-Cutting UI / Accessibility** | 14 `ui/components/*.kt`, 14 `ui/screens/*.kt`, 5 `ui/theme/*.kt` | Source-Implemented (`enableEdgeToEdge` 2 hits, `BackHandler` 12 hits / 6 files, `contentDescription` 90 hits / 25 files, `testTag` 211 hits / 22 files, `Lazy*` 4 screens) | UI structure tested in Robolectric | TalkBack, DPI scaling, 2 GB RAM jank, rotation, and visual clipping **NOT verified on physical device** (`KJ-VIS-001`) |

---

## 2. Explicit Separation: Real vs Simulated vs Blocked

- **Real Local Implementations:** Room v4 persistence (`kurt_jambo_cashier.db`), migrations 1→2→3→4, cash checkout atomic transactions, idempotent sale finalization, sync outbox durability, process-death `IN_PROGRESS` recovery, staff shift tracking, local SQLite reporting aggregations, CSV/text report formatting, PIN hashing (`PinHashVerifier.kt`), backup exclusion XML rules.
- **Debug-Only Simulations (Strictly Gated):**
  - `app/src/debug/java/com/example/data/catalog/CatalogSeedProvider.kt` + 4 sample product images (63,786 B). Release source set provides empty stub.
  - `SessionManager.startDebugPreviewSession()` gated by `if (!isDebugBuild) return false`.
- **Fail-Closed Stubs (Awaiting External Spec):**
  - `FailClosedOwnerPairingGateway`, `UnavailableOwnerSyncTransport`, Owner credential verification, thermal printer driver (`ReceiptModels.kt:218`), QR/barcode camera scanner (zero CameraX/MLKit/ZXing deps active).
- **Completely Absent Features (Not Implemented):**
  - Live LAN/TLS/HTTP Owner transport, `processRefund` / `voidSale` / partial refund, `customerId` association, non-cash payment methods (card/mobile money/Telebirr/credit), cash drawer kick, ESC/POS printing, barcode scanning, multi-branch/cloud sync, crash/analytics telemetry.
