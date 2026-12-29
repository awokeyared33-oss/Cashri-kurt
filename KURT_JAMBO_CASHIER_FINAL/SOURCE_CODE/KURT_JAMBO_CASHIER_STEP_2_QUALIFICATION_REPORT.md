# Kurt & Jambo Cashier — Step 2 Qualification Report

**Date:** 2026-12-20  
**Qualification Stage:** Step 2 — Final Source and Production Configuration Audit  
**Prior Stages:** Batches 0–10 complete; `KJ-FIN-002` Verdict **B (`PASS WITH DOCUMENTED RESTRICTION`)**  
**Step 2 Final Verdict:** **B. PASS WITH DOCUMENTED RESTRICTIONS**

---

## 1. Verdict Selection

| Option | Verdict | Applies? |
| --- | --- | --- |
| A | `PASS — Production configuration is ready for physical-device qualification.` | No — `firebase-appcheck-debug` merges `FirebaseAppCheckDebugRegistrar` into the release manifest, `allowBackup="true"` does not exclude `kurt_jambo_cashier.db`, `isMinifyEnabled = false`, and `applicationId = "com.example"`. |
| **B** | **`PASS WITH DOCUMENTED RESTRICTIONS`** | **YES** — Source code, offline architecture, release/debug data isolation, sensitive preference encryption & backup exclusions, release compilation, lint (0 errors), and unit/Robolectric tests (132/132) are all **verified safe and passing**. Known configuration limitations are documented and isolated before physical-device testing and public commercial launch. |
| C | `FAIL — One or more production configuration/security defects remain.` | No — no reachable runtime security leak, credential exposure, or debug-data contamination exists in release builds today. |
| D | `BLOCKED — Required source, configuration, or build environment is unavailable.` | No — complete source, manifest merge, dependency graph, release Kotlin/Java compile, debug/release lint, and 132/132 tests were all directly verified in this container (only signed APK packaging and real-device QA are externally blocked). |

---

## 2. Source-Level Verified Findings vs Externally Blocked Checks

### Verified Directly in Container (PASS)

- **Debug vs release data & feature isolation:** `BuildConfig.DEBUG == false` in release; `release/CatalogSeedProvider.kt` is a no-op; 4 debug sample JPEGs (64 KB) excluded from release; `SessionManager` & `SaleFinalizerRepository` reject `DEBUG_PREVIEW` sessions in release; `ReportingDao`, `SaleDao`, `StaffShiftDao`, and `OwnerSyncEngine` block `BLOCKED_DEBUG_PREVIEW`.
- **Sensitive preference protection:** `kj_secure_session_prefs.xml` and `kj_owner_pairing_prefs.xml` use AES-256-GCM via `AndroidKeyStore`, wipe plaintext buffers in `finally`, fail closed on error/null decode, and are excluded from `backup_rules.xml` and `data_extraction_rules.xml` (`cloud-backup` & `device-transfer`).
- **Secrets, logging & permissions:** Zero hardcoded keys, zero `.env` file, zero `Log.*`/`println`/`printStackTrace`, zero `http://`/`https://` URLs, zero dangerous runtime permissions, zero unexpected exported components or deep links.
- **Compilation, lint & tests:**
  - `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:compileReleaseJavaWithJavac`, `:app:processReleaseManifest` — **PASS**.
  - `:app:lintDebug` — **PASS (0 Errors, 0 Hints, 81 Warnings)**.
  - `:app:lintRelease` — **PASS (0 Errors, 0 Hints, 73 Warnings)**.
  - Unit & Robolectric test suite (`testDebugUnitTest`) — **PASS (132 / 132 across 15 classes; 0 failures, 0 errors, 0 skipped)**.
  - Debug APK — **27,277,938 bytes** (`classes*.dex`: 92.8%).

### Documented Restrictions (Pre-Launch Remediation Required)

1. **`KJ-DEP-001`:** `firebase-appcheck-debug` is in `implementation(...)`, leaking `FirebaseAppCheckDebugRegistrar` into the release manifest.
2. **`KJ-CFG-003`:** Unused template deps (`firebase-ai` bringing 3.46 MB JAR + `videoplayback.mp4` 206 KB + `hello.wav` 27 KB + `FirebaseInitProvider`, `firebase-appcheck-recaptcha` + 1.49 MB `recaptcha`, `retrofit`, `okhttp`, `moshi`, `logging-interceptor`, `ui-tooling-preview`).
3. **`KJ-SEC-004`:** `allowBackup="true"` excludes both Keystore-encrypted prefs but does **not** exclude Room DB `kurt_jambo_cashier.db`.
4. **`KJ-REL-001`:** `applicationId = "com.example"`, `isMinifyEnabled = false`, `isShrinkResources` unset, `kj_launcher_icon_1797758161546.jpg` is 366 KB uncompressed JPEG in densityless `drawable/`.
5. **`KJ-FIN-002`:** Disjoint/partially overlapping tax & discount subset bug (Verdict B — unreachable behind 4 fail-closed gates).
6. **`KJ-CFG-001` / `KJ-CFG-002`:** Absent `google-services.json` (non-blocking warning); `rootProject.name = "My Application"`; redundant `android:label` on `MainActivity`.

### Blocked on External Environment / Contracts (Not Verifiable Here)

- **`KJ-CFG-004`:** Production release signing keystore (`/app/applet/my-upload-key.jks`) absent — no signed release APK built.
- **`KJ-VIS-001`:** No emulator, physical device, or ADB — visual layout, TalkBack, font scaling, Keystore hardware backing, backup/restore behavior, cold startup time, and ~2 GB RAM performance remain **unverified**.
- **`KJ-BLK-001`:** Owner API, pairing, auth, RBAC, catalog, tax/rounding, and discount policy contracts absent.
- **`KJ-BLK-002`:** Thermal printer model, transport, paper width, and protocol unspecified.

---

## 3. Related Step 2 Reports

1. `KURT_JAMBO_CASHIER_FINAL_CONFIGURATION_AUDIT.md`
2. `KURT_JAMBO_CASHIER_PRODUCTION_SECURITY_AUDIT.md`
3. `KURT_JAMBO_CASHIER_DEPENDENCY_AND_APK_AUDIT.md`
4. `KURT_JAMBO_CASHIER_RELEASE_CONFIGURATION_REMEDIATION_REPORT.md`
5. `KURT_JAMBO_CASHIER_STEP_2_QUALIFICATION_REPORT.md` *(this file)*

**Commercial Release Status:** **NOT APPROVED for public commercial release yet.** Safe to proceed to pre-launch configuration cleanup (`applicationId`, `firebase-appcheck-debug`, R8, backup decision) and physical-device qualification once external blockers are supplied. Batch 11 has **not** been started.
