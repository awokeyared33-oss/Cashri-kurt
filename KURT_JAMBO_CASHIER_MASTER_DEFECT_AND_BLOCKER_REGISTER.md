# KURT & JAMBO CASHIER — MASTER DEFECT & BLOCKER REGISTER

**Audit Date:** 2026-12-24
**Scope:** Consolidated register uniting all prior defects (`KJ-BLK-*`, `KJ-REL-*`, `KJ-CFG-*`, `KJ-DEP-*`, `KJ-SEC-*`, `KJ-FIN-*`, `KJ-DB-*`, `KJ-VIS-*`, `KJ-TST-*`) with **8 newly surfaced internal audit findings** (`KJ-DB-002..006`, `KJ-PRF-001`, `KJ-FIN-003..005`, `KJ-SEC-006`, `KJ-MOD-001`, `KJ-TMP-001`).
*(Historical defect register `/KURT_JAMBO_CASHIER_MASTER_DEFECT_REGISTER.md` is preserved intact; this report is the unified handover view.)*

---

## 1. External Release Blockers (Require Decisions / Hardware / Keys / Cross-App Specs)

| ID | Severity | Status | Domain | Summary & Evidence |
|---|---|---|---|---|
| `KJ-BLK-001` | **Blocker (External)** | OPEN | Owner Integration | Live pairing, auth, catalog sync, transaction push, and shift/policy contracts (`C01–C13`) not locked; 0/13 mutually verified; 5 active conflicts (`C03`, `C05`, `C06`, `C07`, `C08`). |
| `KJ-BLK-002` | **Blocker (External)** | OPEN | Hardware / Printing | No ESC/POS printer model, transport (BT/USB/LAN), paper width, Ethiopic script mode, or cash drawer spec. Only fail-closed stub exists (`ReceiptModels.kt:218`). |
| `KJ-VIS-001` | **Blocker (External)** | OPEN (`Step 3: D. BLOCKED`) | Device QA | Cloud container lacks USB/KVM/emulator/physical devices (`Linux 4.19.0-gvisor x86_64`). No runtime UI, rotation, TalkBack, 2 GB RAM, or backup-restore hardware verification performed. |
| `KJ-CFG-004` | **Blocker (Release)** | OPEN | Signing | `${rootDir}/my-upload-key.jks` absent; no signed release APK/AAB can be generated. |
| `KJ-REL-001` | **High (Release)** | PARTIAL | Identity / R8 | R8 minification & resource shrinking **enabled & verified** (`classes.dex` = 3,042,096 B). **Remaining blocker:** `applicationId` is still `"com.example"` (`app/build.gradle.kts:16`). |

---

## 2. Prior Defects — Current Verified Status

| ID | Severity | Status | Evidence |
|---|---|---|---|
| `KJ-DEP-001` | High | **RESOLVED (Step 2A)** | Zero Firebase providers/registrars in merged release manifest & zero hits in R8 release `classes.dex`. |
| `KJ-CFG-003` | Medium | **RESOLVED (Step 2A)** | Firebase/AI/Camera/Network template deps commented out; zero `res/raw/` entries in debug APK or release resources. |
| `KJ-SEC-004` | High | **RESOLVED (Step 2A, pending device QA)** | `backup_rules.xml` & `data_extraction_rules.xml` exclude `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`. |
| `KJ-FIN-002` | Medium | **OPEN — MITIGATED (Verdict B)** | Live unreachable shortcut in `FinancialEngine.kt:258-259, 432-456` gated by 4 fail-closed barriers (`Unconfigured`, `DiscountSpec.None`, `discountEligible=true`, `FINANCIAL_CONFIG_INCOMPLETE`). Must fix before enabling selective discounts + mixed taxability. |
| `KJ-DB-001` | Medium | **OPEN** | `KurtJamboDatabase.kt:25` sets `exportSchema = false`; no exported Room schema JSONs exist for automated migration history testing. |
| `KJ-CFG-001` | Info | **OPEN (Non-blocking while offline)** | `google-services.json` absent; `googleServices.missing.passthrough=true` allows clean builds while Firebase is disabled. |
| `KJ-CFG-002` | Low | **OPEN** | `settings.gradle.kts:25` still sets `rootProject.name = "My Application"`. |
| `KJ-TST-001` | Info | **OPEN** | 10 Robolectric test files emit deprecation warning for `createComposeRule()` recommending `v2.createComposeRule`. |

---

## 3. Newly Surfaced Findings From This Deep Read-Only Audit

| ID | Severity | Status | Location | Exact Defect / Observation |
|---|---|---|---|---|
| `KJ-DB-002` | **Medium** | OPEN | `CatalogEntities.kt:31-49`, `CatalogRepository.kt:184-201` | `LocalProductEntity` lacks `isTaxable` column (and `modifierGroups`); `toDomain()` silently defaults every persisted product to `isTaxable = true`. |
| `KJ-PRF-001` | **Medium** | OPEN | `StaffAndShiftRepository.kt:137-155` | `observeRecentShiftSummaries` has an **N+1 query pattern** (`dao.getShiftSalesSummary` once per shift, up to 50 shifts). |
| `KJ-DB-003` | **Low** | OPEN | `CatalogRepository.kt:97-108` | `RoomCatalogRepository.saveCatalog` runs `upsertCategories` and `upsertProducts` sequentially without a Room `@Transaction`. |
| `KJ-DB-004` | **Low** | OPEN | `CatalogDao.kt:35-38` | `CatalogDao.observeProducts` does not escape `%`/`_` SQLite LIKE wildcards (`ESCAPE '\'` missing). |
| `KJ-DB-005` | **Low** | OPEN | `KurtJamboDatabase.kt:109-136` | `sales` table lacks a `shiftId` foreign key; shifts attribute sales via `(businessId, cashierId, sessionSource, createdAtEpochMs)` range matching. |
| `KJ-FIN-003` | **Low** | OPEN | `SaleFinalizerRepository.kt:230-237` | `expectedBreakdown` check validates only `grandTotalMinor` (does not re-verify `subtotalMinor`, `taxAmountMinor`, `discountAmountMinor`). |
| `KJ-FIN-004` | **Low** | OPEN | `SaleFinalizerRepository.kt:329-331` | `sale_items` persists `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, `finalLineTotalMinor = lineSubtotalMinor` (line-level allocations not populated). |
| `KJ-FIN-005` | **Info** | OPEN | `PaymentAndSaleModels.kt:375-390` | `LocalTransactionReference.generate` uses 4 random bytes (32-bit entropy/day) with UTC prefix `KJ-LOC-yyMMdd-XXXXXXXX` (DB UNIQUE index guards collisions). |
| `KJ-DB-006` | **Info** | OPEN | `CatalogEntities.kt:55-67` | Legacy `local_sale_records` table remains in schema (`RoomSalesSummaryRepository` prefers `saleDao`). |
| `KJ-SEC-006` | **Info** | OPEN | `SessionManager.kt:106-122` | `"DEBUG-PREVIEW"` / `"debug-preview-"` string literals survive in R8 release `classes.dex` (1 hit each) inside `if (!isDebugBuild) return false`. Unreachable in release. |
| `KJ-TMP-001` | **Info** | OPEN | `ReceiptModels.kt:92` | `ReceiptDocument.formattedTimestamp` uses `SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)` with implicit device timezone. |
| `KJ-MOD-001` | **Info** | OPEN | 20 files in `app/src/main/java` | 20 production Kotlin files exceed 500 lines (largest: `TransactionHistoryScreen.kt` 918L, `ReportsScreen.kt` 882L, `CartScreen.kt` 850L, `RoomCartRepository.kt` 804L). |
| `KJ-RES-001` | **Low** | OPEN | `res/drawable/kj_launcher_icon_1797758161546.jpg` | 374,570 B bitmap in densityless `res/drawable/` (>55% of release shrunk resource archive; flagged by Release Lint `IconLocation`). |

---

## 4. Defect Summary Counts (Open Items)

- **Critical / Release Blockers (External):** `4` (`KJ-BLK-001`, `KJ-BLK-002`, `KJ-VIS-001`, `KJ-CFG-004`) + `1` Partial High (`KJ-REL-001` `applicationId`)
- **Medium (Internal Code):** `4` (`KJ-FIN-002`, `KJ-DB-001`, `KJ-DB-002`, `KJ-PRF-001`)
- **Low (Internal Code/Config):** `7` (`KJ-CFG-002`, `KJ-DB-003`, `KJ-DB-004`, `KJ-DB-005`, `KJ-FIN-003`, `KJ-FIN-004`, `KJ-RES-001`)
- **Info / Hygiene:** `7` (`KJ-CFG-001`, `KJ-TST-001`, `KJ-FIN-005`, `KJ-DB-006`, `KJ-SEC-006`, `KJ-TMP-001`, `KJ-MOD-001`)
- **Resolved Prior High/Medium Defects:** `3` (`KJ-DEP-001`, `KJ-CFG-003`, `KJ-SEC-004`)
