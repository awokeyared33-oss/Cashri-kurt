# Kurt & Jambo Cashier — Batch 10 Performance & Lightweight Audit

**Date:** 2026-12-20  
**Target Profile:** Older Android devices (Android 7.0+ / API 24+, ~2 GB RAM, low-power CPUs)

---

## 1. Measured Build & Asset Footprint

| Metric | Measured Value |
| --- | --- |
| Debug APK (`app/build/outputs/apk/debug/app-debug.apk`) | **27,277,938 bytes** (~26.0 MiB; +0 B vs Batch 9, +214,876 B vs Batch 8) |
| `app/src/main/res/` total | **713 KB** |
| `app/src/main/res/font/` (`inter.ttf` 66 KB + `manrope.ttf` 36 KB) | **102 KB** |
| `app/src/main/res/drawable/kj_launcher_icon_1797758161546.jpg` | **366 KB** (adaptive foreground asset; left untouched to preserve visual artwork without device preview) |
| `app/src/debug/res/drawable/` (4 sample product JPEGs, debug-only) | **64 KB** (excluded from release APK) |
| Third-party charting / analytics / animation libraries added | **0** |

---

## 2. Lightweight Architecture Findings

- **Background I/O:** Room repositories (`RoomReportingRepository`, `RoomOwnerSyncCoordinator`, `RoomStaffAndShiftRepository`, `RoomSaleRepository`, `RoomTransactionHistoryRepository`) execute on `Dispatchers.IO`. SAF export writes execute on `Dispatchers.IO`.
- **No continuous polling or idle services:** Zero background polling loops, foreground services, or WorkManager timers running while idle.
- **Bounded queries & memory:**
  - Transaction History: paginated `LIMIT`/`OFFSET` queries with grouped subqueries.
  - Reporting: bounded `LIMIT`/`OFFSET` queries (`DEFAULT_PAGE_SIZE = 20`, `MAX_PAGE_SIZE = 100`), trend scan capped at `DEFAULT_TREND_SCAN_LIMIT = 2_000` with explicit `isTruncated` flag, export capped at `DEFAULT_EXPORT_LIMIT = 1_000`.
  - Bar chart (`KJLightweightBarChart`): plain Compose `Box` columns with zero chart library overhead and zero animations.
- **Compose optimizations applied in Batch 10:**
  - Eliminated `LocalContext.current.getString` and `LocalContext.current.resources` reads via `LocalResources.current` (`CartScreen.kt`, `SalesScreen.kt`, `KJProductCard.kt`).
  - Replaced `mutableStateOf` on `Long` timestamps with `mutableLongStateOf` (`ReportsDialogs.kt`, `TransactionHistoryScreen.kt`) to avoid autoboxing allocations.
- **Documented future optimization opportunities (non-blocking):**
  - Unused template dependencies (`firebase-ai`, `firebase-appcheck-*`, `retrofit`, `converter-moshi`, `moshi-kotlin`, `okhttp`, `logging-interceptor`) have zero imports in `app/src/main/java/` (`KJ-CFG-003`). Pruning unused deps and enabling R8 (`isMinifyEnabled = true`) can substantially reduce final release APK size once Owner integration confirms which networking libraries are required.
  - `kj_launcher_icon_1797758161546.jpg` (366 KB) could be downsized to a smaller WebP/PNG matching 108dp xxxhdpi (~20–40 KB) after visual verification.
  - `StaffAndShiftRepository.observeRecentShiftSummaries` runs one summary query per shift (bounded default `limit = 10`, max `50`); safe at default limits, can be consolidated into a single query like `ReportingDao.getShiftPerformancePage` if needed in future.

---

## 3. Unmeasured Metrics (Honest Disclosure)

Because no Android emulator or physical ~2 GB RAM device is available in this cloud build container (`KJ-VIS-001`), **cold startup time, runtime RAM/PSS footprint, frame-drop/jank rate, and battery consumption were NOT measured** and are intentionally not estimated or fabricated.
