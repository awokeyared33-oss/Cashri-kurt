# KURT & JAMBO CASHIER — SECURITY & PERFORMANCE AUDIT

**Audit Date:** 2026-12-24
**Scope:** Static source scan (`app/src/main`, 83 Kotlin files), merged release manifest, backup rules, R8 release output, resource sizing, and code maintainability review.

---

## 1. Security Posture Summary

| Check Area | Verified Live Evidence | Status |
|---|---|---|
| Hardcoded Secrets / API Keys | Static scan for API keys, private keys, tokens returned **0 hits**; `.env.example` is comment-only; `.gitignore` ignores `.env` & `debug.keystore` | **PASS** |
| Network / Cleartext Exposure | **0** `http://` URLs; **0** `OkHttp`/`Retrofit`/`Socket`/`ServerSocket` calls; **0** `INTERNET` permission in merged release manifest | **PASS** (offline-only) |
| Logging / Sensitive Data Leakage | **0** `Log.*`, `println(`, `printStackTrace(`, `System.out`/`err` hits in `app/src/main` | **PASS** |
| Component Export Surface | `MainActivity` (launcher, `exported="true"`), `ProfileInstallReceiver` (`exported="true"`, guarded by `android.permission.DUMP`), `InitializationProvider` (`exported="false"`), `MultiInstanceInvalidationService` (`exported="false"`). Zero Firebase providers. | **PASS** |
| Backup & Transfer Exclusions | `allowBackup="true"` with `@xml/backup_rules` (API < 31) and `@xml/data_extraction_rules` (API 31+) explicitly excluding `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml` | **PASS** *(on-device backup restore QA still blocked by `KJ-VIS-001`)* |
| SQL Safety | **0** `rawQuery()` SQL calls, **0** `SimpleSQLiteQuery`; all Room queries parameterized; `SaleDao` escapes LIKE wildcards (`CatalogDao` gap noted below as `KJ-DB-004`) | **PASS (minor Low gap)** |
| Auth & Debug Session Isolation | `SessionManager.startDebugPreviewSession()` runtime-gated by `if (!isDebugBuild) return false`; debug sales stamped `BLOCKED_DEBUG_PREVIEW` | **PASS (Info: literal in DEX — `KJ-SEC-006`)** |
| Runtime Permissions | **0** dangerous permissions declared or requested (only `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`) | **PASS** |
| Financial Immutability | **0** `DELETE FROM sales`; only 1 `UPDATE sales` (`saleStatus`/`syncStatus` only) | **PASS** |
| Owner Channel Security | Zero transport exists yet; Owner's raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD requires formal security review before implementation (`C02`) | **OPEN / EXTERNAL** |
| Keystore & Signing | `debug.keystore` intact; production upload keystore (`my-upload-key.jks`) absent (`KJ-CFG-004`) | **BLOCKED (external)** |

---

## 2. Static Scan Exact Counts (`app/src/main`, 83 Kotlin Files)

- `Log.*`: `0` | `println(`: `0` | `printStackTrace(`: `0` | `System.out/err`: `0`
- `http://`: `0` | `secrets_like`: `0`
- `fallbackToDestructiveMigration`: `0` | `allowMainThreadQueries`: `0` | `SimpleSQLiteQuery`: `0`
- `execSQL`: `28` (all in `KurtJamboDatabase.kt` explicit migrations)
- `DELETE FROM sales`: `0` | `UPDATE sales`: `1` (`SaleDao.kt:498`, sync status columns only)
- `Dispatchers.IO`: `10` hits across 8 files (repositories keep DB work off main thread)
- `WorkManager`: `0` | `Service(`: `0` | `Timer(`: `0` | `while (true)`: `0` | `Thread.sleep`: `0`
- `ServerSocket/Socket`: `0` | `OkHttp/Retrofit`: `0`
- `BuildConfig.DEBUG`: `5` hits across 4 files (`MainActivity.kt`, `SessionManager.kt`, `LoginScreen.kt`, `KJAppShell.kt`)
- `LazyColumn/Row/Grid`: `4` hits across 4 screens (`CartScreen.kt`, `SalesScreen.kt`, `ReportsScreen.kt`, `TransactionHistoryScreen.kt`)
- `contentDescription`: `90` hits across 25 files | `testTag`: `211` hits across 22 files
- `enableEdgeToEdge`: `2` hits (`MainActivity.kt`) | `BackHandler`: `12` hits across 6 files

---

## 3. Low-End (~2 GB RAM) Performance & Resource Analysis

> **Honesty Statement:** No physical 2 GB RAM phone, emulator, or profiling tool (Systrace/Perfetto/Memory Profiler) was available in this cloud gVisor container. All observations below are **static/artifact-based only** — runtime frame time, GC pressure, cold start, and RSS memory on 2 GB RAM hardware remain **UNVERIFIED (`KJ-VIS-001`)**.

### Favorable Static Indicators
- R8 release `classes.dex` shrinks to **3.04 MB uncompressed (~1.53 MB compressed)** vs 64.69 MB uncompressed (~19.51 MB compressed) across 18 debug dex files.
- Zero background `WorkManager` jobs, zero foreground/background `Service` subclasses, zero polling `Timer`/`while (true)` loops, zero `Thread.sleep`.
- Heavy lists (`SalesScreen`, `CartScreen`, `TransactionHistoryScreen`, `ReportsScreen`) use `Lazy*` containers.
- Reporting queries (`ReportingDao.getShiftPerformancePage`) push aggregation to SQLite JOINs instead of loading full sale histories into RAM.
- Local fonts (`inter.ttf` 66.6 KB, `manrope.ttf` 36.4 KB) avoid network font fetches.

### Performance & Bloat Findings
1. **`KJ-PRF-001` (Medium — New):** `RoomStaffAndShiftRepository.observeRecentShiftSummaries` (`StaffAndShiftRepository.kt:137-155`) executes an **N+1 query** (`getShiftSalesSummary` once per shift, up to 50 rows). Should be refactored into a single SQL JOIN before high-volume shifts accumulate.
2. **Oversized Densityless Bitmap (`IconLocation`):** `res/drawable/kj_launcher_icon_1797758161546.jpg` is **374,570 B** (more than half of the 678,628 B shrunk release resource archive!). Moving/downscaling into proper mipmap/vector or WebP would noticeably reduce release APK footprint and decoded bitmap RAM.
3. **File Size & Maintainability (`KJ-MOD-001`, Info):** **20** Kotlin files exceed 500 lines (`TransactionHistoryScreen.kt` 918L, `ReportsScreen.kt` 882L, `CartScreen.kt` 850L, `RoomCartRepository.kt` 804L, `KJAppShell.kt` 776L, `CheckoutScreen.kt` 759L, `ProfileScreen.kt` 758L, `SyncScreen.kt` 708L, `SaleDao.kt` 659L, `FoundationScreens.kt` 657L, `OwnerSyncEngine.kt` 646L, `ReportsViewModel.kt` 609L, `TransactionDetailsScreen.kt` 609L, `ProductDetailsScreen.kt` 570L, `LoginScreen.kt` 553L, `PaymentAndSaleModels.kt` 537L, `FinancialEngine.kt` 534L, `ReportExportModels.kt` 531L, `SaleFinalizerRepository.kt` 529L, `SalesScreen.kt` 524L).
4. **Release Lint Warning Hygiene:** 11 unused color entries in `colors.xml` and 1 unused string (`label_currency_etb`) remain in `res/values/`.
