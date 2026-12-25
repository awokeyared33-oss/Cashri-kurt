# Kurt & Jambo Cashier — Master Defect Register

**Last Updated:** 2026-12-20

| ID | Severity | Area | Description | Status |
| --- | --- | --- | --- | --- |
| KJ-BLK-001 | Blocker (External) | Owner Integration | No Kurt & Jambo Owner API, pairing, key, auth, session TTL policy, catalog sync, modifier schema, discount authorization policy, or tax/rounding contracts exist in the project workspace. | Open (Blocked on handover docs) |
| KJ-BLK-002 | Blocker (External) | Thermal Printing | Target ESC/POS printer model, transport (BT/USB/LAN), and paper width (58mm/80mm) are unspecified. | Open (Blocked on hardware spec) |
| KJ-CFG-001 | Low | Build | `google-services.json` is absent; `google-services` plugin emits non-blocking warning (`MissingGoogleServicesStrategy.WARN`). | Open (Non-blocking) |
| KJ-CFG-002 | Low | Metadata / Gradle | `settings.gradle.kts` `rootProject.name` still reads `"My Application"`. | Open (Optional polish) |
| KJ-CFG-003 | Resolved | APK Size / Deps | All proven-unused template deps (`firebase-bom`, `firebase-ai`, `firebase-appcheck-recaptcha`, `firebase-appcheck-debug`, `retrofit`, `converter-moshi`, `okhttp`, `logging-interceptor`, `moshi-kotlin`, `ksp moshi-kotlin-codegen`, `ui-tooling-preview`) commented out in `app/build.gradle.kts`. Eliminates `res/raw/videoplayback.mp4` (206 KB), `res/raw/hello.wav` (27 KB), `res/raw/firebase_common_keep.xml`, `FirebaseInitProvider`, and unused network permissions. Clean debug APK dropped **27,277,938 → 21,028,915 B (-22.9%)**. `material-icons-extended` retained safely (48 icons used; shrunk by R8 in release). See `KURT_JAMBO_KJ_CFG_003_DEPENDENCY_REMEDIATION.md`. | Closed (Step 2A) |
| KJ-DEP-001 | Resolved | Release Manifest | `firebase-appcheck-debug:20.0.0` removed from `implementation(...)`. Merged release manifest dropped **139 lines / 6,396 B → 88 lines / 3,450 B** with 0 Firebase/debug registrars, 0 `FirebaseInitProvider`, and 0 unused permissions. Verified by `releaseRuntimeClasspath`, R8 outputs (`0` Firebase hits), and `KJStep2AProductionConfigTest`. See `KURT_JAMBO_KJ_DEP_001_FIREBASE_ISOLATION_REPORT.md`. | Closed (Step 2A) |
| KJ-SEC-004 | Resolved | Backup Rules | Explicit `domain="database"` exclusions for `kurt_jambo_cashier.db`, `-wal`, `-shm`, and `-journal` added to `backup_rules.xml` (API 24–30) and both `<cloud-backup>` and `<device-transfer>` in `data_extraction_rules.xml` (API 31+), preserving existing `kj_secure_session_prefs.xml` & `kj_owner_pairing_prefs.xml` exclusions. Verified by merged manifest, R8 `resources.txt`, and `KJStep2AProductionConfigTest` (real OS dry-run pending `KJ-VIS-001`). See `KURT_JAMBO_KJ_SEC_004_BACKUP_REMEDIATION.md`. | Closed (Step 2A — HW dry-run under `KJ-VIS-001`) |
| KJ-TST-001 | Low | Tests | `createComposeRule()` in Batch 1–9 Robolectric tests logs a deprecation warning recommending `v2.createComposeRule`. | Open (Non-blocking) |
| KJ-LNT-001 | Resolved | Lint | All 8 pre-existing lint errors (`CartScreen.kt` 4x, `SalesScreen.kt` 3x `LocalContextGetResourceValueCall`, `KJAppShell.kt` unused `Scaffold` padding), 1 `LocalContextResourcesRead` warning (`KJProductCard.kt`), and 4 `AutoboxingStateCreation` hints (`ReportsDialogs.kt`, `TransactionHistoryScreen.kt`) fixed cleanly via `LocalResources.current`, `innerPadding`, and `mutableLongStateOf` (zero suppressions). `:app:lintDebug` passes with 0 errors, 0 hints, 81 warnings. | Closed (Batch 10) |
| KJ-STF-001 | Info | Staff & Shifts | Local staff identity (`staff_profiles`), offline-first shifts (`cashier_shifts`), fail-closed `ProtectedOperation` boundary (all 9 ops denied), safe cashier switching, and upgraded `ProfileScreen` are complete; live Owner staff directory, role/permission matrix, PIN overrides, and shift cash reconciliation remain disabled pending `KJ-BLK-001`. | Open (Guarded by design) |
| KJ-SYNC-001 | Info | Sync Groundwork | Local fail-closed pairing/sync interfaces, Keystore AES-256-GCM storage, Room v3 outbox engine, mutex/recovery/backoff, and Sync tab UI are complete; live network transport remains disabled behind `UnavailableOwnerSyncTransport` until `KJ-BLK-001` is resolved. | Open (Guarded by design) |
| KJ-CFG-004 | Info | Release Packaging | `:app:packageRelease` cannot sign in this container because `/app/applet/my-upload-key.jks` is not present (`compileReleaseKotlin` and `compileReleaseJavaWithJavac` pass). | Open (External signing key) |
| KJ-STF-002 | Resolved | Shift Isolation | `StaffShiftDao.observeShiftSalesSummary` and `getShiftSalesSummary` lacked `AND s.sessionSource = :sessionSource`, allowing a `DEBUG_PREVIEW` shift sharing `(businessId, cashierId)` to pull in `OWNER_AUTHENTICATED` sales. Fixed in `StaffShiftDao.kt` and `StaffAndShiftRepository.kt`; regression-tested in Batch 10. | Closed (Batch 9 / Verified Batch 10) |
| KJ-SEC-002 | Resolved | Backup Rules | `backup_rules.xml` and `data_extraction_rules.xml` excluded `kj_secure_session_prefs.xml` but omitted `kj_owner_pairing_prefs.xml`. Added exclusion in Auto Backup, cloud backup, and device transfer rules. | Closed (Batch 10) |
| KJ-SEC-003 | Resolved | Session Hardening | `KeystoreSessionStorage` did not wipe temporary plaintext `ByteArray` buffers in `finally` blocks or clear stored prefs on `null` JSON decode. Hardened to match `KeystoreOwnerPairingStorage`. | Closed (Batch 10) |
| KJ-FIN-002 | Low (Inactive / Restricted) | Financial Engine | Verified real in `FinancialEngine.computeTaxableBase` (`FinancialEngine.kt:256–299, 432–456`): missing `taxableAndDiscountEligibleSubtotalMinor` intersection and invalid `taxableSubtotalMinor == discountEligibleSubtotalMinor` shortcut cause misallocation when `applyAfterDiscount = true` on disjoint/partially overlapping subsets (reproduced deterministically in `KJFin002FinancialEdgeCaseAuditTest.kt`). **Unreachable in production** behind 4 fail-closed gates (`TaxConfiguration.Unconfigured` default, `DiscountSpec.None`, hardcoded `discountEligible = true`, and `FINANCIAL_CONFIG_INCOMPLETE` block). Also noted: `SaleFinalizerRepository.kt:329–331` persists `discountAllocationMinor = 0L` / `taxAllocationMinor = 0L`. **Qualification Verdict: B. PASS WITH DOCUMENTED RESTRICTION.** | Open (Restricted — fix with Owner contract `KJ-BLK-001` before enabling live tax/discounts) |
| KJ-REL-001 | High (Partial) | Release Config | **Step 2A R8 complete:** `isMinifyEnabled = true`, `isShrinkResources = true`, and targeted `proguard-rules.pro` enabled & R8-verified (single `classes.dex`: **3,042,096 B uncomp / 1,534,155 B zlib-6 comp**, `-93.8%` vs 24.65 MB baseline; shrunk resources 678,628 B). **Still open:** `applicationId` & `namespace` remain `"com.example"` (awaiting genuine business-owned ID; no `applicationIdSuffix ".debug"` yet), `kj_launcher_icon_1797758161546.jpg` is 374,570 B uncompressed JPEG in densityless `res/drawable/`, and minified release runtime smoke test awaits `KJ-CFG-004` + `KJ-VIS-001`. See `KURT_JAMBO_KJ_REL_001_APPLICATION_ID_R8_REPORT.md`. | Open (Partially resolved in Step 2A) |
| KJ-SUM-001 | Resolved | Sales Summary | `RoomSalesSummaryRepository` updated with optional `saleDao` parameter (wired in `MainActivity.kt`) to query authoritative finalized sales excluding drafts, failed persistence, and `BLOCKED_DEBUG_PREVIEW` records. | Closed (Batch 6) |
| KJ-UI-001 | Resolved | Icons | `SalesScreen.kt` updated from deprecated `Icons.Rounded.TrendingUp` to `Icons.AutoMirrored.Rounded.TrendingUp`. | Closed (Batch 4) |
| KJ-UI-002 | Resolved | Icons | `CheckoutScreen.kt` and `SaleSuccessScreen.kt` updated from deprecated `Icons.Rounded.ReceiptLong` to `Icons.AutoMirrored.Rounded.ReceiptLong`. | Closed (Batch 5) |
| KJ-PAY-001 | Info | Payments | Card, Bank Transfer, Mobile Money, and Credit remain honestly disabled behind `FailClosedExternalPaymentGateway` until verified provider/Owner contracts exist. | Open (Guarded by design) |
| KJ-FIN-001 | Info | Financial Config | Final sale commitment intentionally remains blocked while `TaxConfiguration.Unconfigured` is active until Owner tax/rounding contracts are supplied. | Open (Guarded by design) |
| KJ-CAT-001 | Resolved | Catalog Hygiene | Sample menu seed & 4 compressed product photos (64 KB total) strictly isolated in `app/src/debug/` with no-op `app/src/release/` provider. | Closed (Batch 3) |
| KJ-SEC-001 | Resolved | API Compat | `java.util.Base64` (API 26+) in `PinHashVerifier` replaced with pure-Kotlin hex encoding for `minSdk 24` compatibility. | Closed (Batch 2) |
| KJ-BLD-001 | Resolved | Compilation | `UNINITIALIZED_ENUM_COMPANION` in `KJDestination.kt` fixed by using literal strings in enum entries. | Closed (Batch 1) |
| KJ-UX-001 | Resolved | Compact Screen | `LoginScreen` vertical padding tightened so inputs and CTA fit comfortably on compact screens and scroll cleanly with IME open. | Closed (Batch 2) |
| KJ-VIS-001 | Blocker (External) | Verification | **Step 3 Verdict: D. BLOCKED.** Cloud build container (`Linux 4.19.0-gvisor x86_64`) has no `/dev/bus/usb`, no `/dev/kvm`, no emulator, and no ADB access — 0 physical Android devices available. Visual layout, TalkBack, font scaling, live offline sale/restart, hardware Keystore (TEE/`StrongBox`), OS backup/restore dry-runs, minified R8 runtime smoke test, and ~2 GB RAM profiling remain unexecuted. See `KURT_JAMBO_CASHIER_STEP_3_FINAL_DEVICE_QUALIFICATION.md`. | Open — Blocked (Step 3) |
| KJ-DB-001 | Info | Database | `exportSchema = false` in `KurtJamboDatabase.kt:25`; Room JSON schemas are not exported to version control (migrations `MIGRATION_1_2`–`3_4` remain verified via SQLite tests). | Open (Optional enhancement for future v5+ schema) |


---

## Addendum — Newly Surfaced Findings From Deep Read-Only Audit (2026-12-24)

*(Prior rows preserved intact. Full consolidated view in `KURT_JAMBO_CASHIER_MASTER_DEFECT_AND_BLOCKER_REGISTER.md`.)*

| ID | Severity | Domain | Status | Evidence / Summary |
|---|---|---|---|---|
| KJ-DB-002 | Medium | Database / Tax | OPEN | `LocalProductEntity` (`CatalogEntities.kt:31-49`) omits `isTaxable`; `toDomain()` (`CatalogRepository.kt:184-201`) defaults every persisted product to `isTaxable = true` (and `modifierGroups = emptyList()`). |
| KJ-PRF-001 | Medium | Performance | OPEN | `RoomStaffAndShiftRepository.observeRecentShiftSummaries` (`StaffAndShiftRepository.kt:137-155`) executes an N+1 query loop (`getShiftSalesSummary` once per shift, up to 50 rows). |
| KJ-DB-003 | Low | Database | OPEN | `RoomCatalogRepository.saveCatalog` (`CatalogRepository.kt:97-108`) runs `upsertCategories` and `upsertProducts` sequentially without a Room `@Transaction`. |
| KJ-DB-004 | Low | Database / Search | OPEN | `CatalogDao.observeProducts` (`CatalogDao.kt:35-38`) does not escape `%`/`_` SQLite LIKE wildcards (`ESCAPE '\'` missing). |
| KJ-DB-005 | Low | Database / Shifts | OPEN | `sales` table (`KurtJamboDatabase.kt:109-136`) lacks a `shiftId` foreign key; shifts attribute sales by timestamp window. |
| KJ-FIN-003 | Low | Finance | OPEN | `SaleFinalizerRepository.kt:230-237` compares only `grandTotalMinor` against `request.expectedBreakdown`. |
| KJ-FIN-004 | Low | Finance | OPEN | `SaleFinalizerRepository.kt:329-331` persists `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, `finalLineTotalMinor = lineBreakdown.lineSubtotalMinor`. |
| KJ-FIN-005 | Info | Finance | OPEN | `LocalTransactionReference.generate` (`PaymentAndSaleModels.kt:375-390`) uses 4 random bytes (32-bit entropy/day) with UTC prefix (guarded by DB UNIQUE index). |
| KJ-DB-006 | Info | Database | OPEN | Legacy `local_sale_records` table remains in schema (`CatalogEntities.kt:55-67`). |
| KJ-SEC-006 | Info | Security / R8 | OPEN | `"DEBUG-PREVIEW"` / `"debug-preview-"` string literals survive in R8 release `classes.dex` (1 hit each) inside `if (!isDebugBuild) return false` (`SessionManager.kt:106-122`); unreachable in release. |
| KJ-RES-001 | Low | Resources / Size | OPEN | `res/drawable/kj_launcher_icon_1797758161546.jpg` is 374,570 B in densityless `res/drawable/` (flagged by Release Lint `IconLocation`). |
| KJ-TMP-001 | Info | Receipts / TZ | OPEN | `ReceiptDocument.formattedTimestamp` (`ReceiptModels.kt:92`) uses `SimpleDateFormat` with implicit device timezone. |
| KJ-MOD-001 | Info | Maintainability | OPEN | 20 production Kotlin files exceed 500 lines (largest: `TransactionHistoryScreen.kt` 918L, `ReportsScreen.kt` 882L, `CartScreen.kt` 850L, `RoomCartRepository.kt` 804L). |


---

## Addendum — Phase A Defect Resolution Status (2026-12-24)

*(All prior rows preserved intact.)*

| ID | Previous Status | New Status (Phase A) | Resolution Summary |
|---|---|---|---|
| `KJ-DB-001` | OPEN | **RESOLVED (Phase A — A1)** | `exportSchema = true` enabled; KSP `room.schemaLocation` configured; real `4.json` and `5.json` exported. (Historical v1–v3 schemas not fabricated.) |
| `KJ-DB-002` | OPEN | **RESOLVED (Phase A — A2)** | `products.isTaxable` added with `@ColumnInfo(defaultValue = "1")`, `MIGRATION_4_5` registered & tested, `CatalogRepository` round-trips `isTaxable`. |
| `KJ-PRF-001` | OPEN | **RESOLVED (Phase A — A3)** | `RoomStaffAndShiftRepository.observeRecentShiftSummaries` refactored to single bounded SQLite aggregate query (`1` query instead of `1 + N`). |
| `KJ-DB-003` | OPEN | **RESOLVED (Phase A — A4)** | `CatalogDao.saveCatalogAtomically` wrapped in `@Transaction`; forced trigger rollback verified. |
| `KJ-DB-004` | OPEN | **RESOLVED (Phase A — A5)** | `CatalogDao.observeProducts` escapes `%`, `_`, `\` via `SqlSearchEscaper.sanitizeAndEscapeLike` with explicit `ESCAPE '\'`. |
| `KJ-FIN-003` | OPEN | **RESOLVED (Phase A — A6)** | `FinancialEngine.validateExpectedBreakdown` checks internal consistency + all breakdown fields (even when `grandTotalMinor` matches); wired into `SaleFinalizerRepository`. |
| `KJ-FIN-004` | OPEN | **RESOLVED (Phase A — A7)** | Deterministic largest-remainder `BigInteger` line allocations persisted to `sale_items` + pure capped partial-refund helper verified. |
| `KJ-FIN-002` | OPEN (Mitigated) | **RESOLVED (Math Fixed / Policy Gate Preserved — A8)** | Exact `taxableAndDiscountEligibleSubtotalMinor` tracking fixes disjoint & `PercentageBps` cases; mixed `FixedMinor` overlap fails closed with `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` pending owner tax-policy approval. |

**Remaining Open External / Deferred Items:** `KJ-BLK-001` (Owner contracts `C01–C13`), `KJ-BLK-002` (printer spec), `KJ-VIS-001` (physical device QA), `KJ-CFG-004` (release keystore `my-upload-key.jks`), `KJ-REL-001` (final `applicationId`), `KJ-CFG-001` (`google-services.json`), `KJ-CFG-002` (`rootProject.name`), `KJ-DB-005` (`sales.shiftId`), `KJ-DB-006` (`local_sale_records`), `KJ-FIN-005` (local ref entropy), `KJ-RES-001` (launcher JPG sizing), `KJ-SEC-006` (unreachable `DEBUG-PREVIEW` literal), `KJ-TMP-001` (receipt TZ), `KJ-MOD-001` (20 files >500L), `KJ-TST-001` (`createComposeRule` deprecation).


---

## Addendum — Phase B Contract Specification Audit Findings (2026-12-24)

*(All prior rows preserved intact. Zero defects closed by Phase B because Phase B was read-only specification only.)*

- **`KJ-BLK-001` Status:** **Still OPEN (Specification Drafted — Verdict B)** — `0/13` verified, `1` proposed (`C09`), `5` conflicts (`C03`, `C05`, `C06`, `C07`, `C08`), `5` missing (`C01`, `C04`, `C10`, `C11`, `C13`), `2` requiring business approval (`C02`, `C12`). Requires direct Owner repo inspection (`D-16`) and signed approvals on `D-01..D-16`.
- **Newly Documented Wire/Schema Gaps (Non-Code, Tracked for Phase C After Approval):**
  - `SaleSyncPayload` omits locally persisted `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`, `shiftId` (`KJ-DB-005`), and `ownerReference` is not stored in `sales`.
  - `LocalProductEntity` lacks `discountEligible` (hardcoded `true` in `CartModels.kt:93`) and `modifierGroups` persistence.
  - `Owner` master trackers are absent from this workspace and could not be updated here (`D-16`).
- **Safety Posture Unchanged:** `TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `FINANCIAL_CONFIG_INCOMPLETE`, `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`, `FailClosedOwnerAuthRepository`, `FailClosedOwnerPairingGateway`, `UnavailableOwnerSyncTransport`, and zero `INTERNET` permission all remain active.

