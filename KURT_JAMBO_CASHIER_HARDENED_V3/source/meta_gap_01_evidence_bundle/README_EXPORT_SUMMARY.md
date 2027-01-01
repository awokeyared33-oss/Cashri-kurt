# KURT & JAMBO CASHIER — META-GAP-01 READ-ONLY EVIDENCE BUNDLE

**Export Date:** 2026-12-25  
**Mode:** Strictly read-only evidence collection (zero production source, test, Room schema, Gradle, manifest, or resource changes; zero networking or sync implementation)  
**Authorization Status:** **PHASE C NOT AUTHORIZED**  
**Lightweight Requirement:** Android 7.0+ (`minSdk = 24`) compatibility and ~2 GB RAM suitability preserved; zero dependencies or assets added.

---

## 1. Export Inventory & Counts

| Category | Bundle Path | Expected | Exported | Status |
|---|---|---|---|---|
| Production Kotlin source | `app/src/main/java/` | 83 `.kt` | **83 `.kt`** | EXACT MATCH |
| Test Kotlin source | `app/src/test/java/` | 17 `.kt` | **17 `.kt`** | EXACT MATCH |
| Room schemas | `app/schemas/com.example.data.local.KurtJamboDatabase/` | `4.json`, `5.json` (`1–3` if present) | **2 `.json`** (`4.json`, `5.json`) | `1.json–3.json` ABSENT (not invented) |
| Build & Android config | `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml` | 4 files | **4 files** | EXACT MATCH |
| Historical integration docs | `docs/historical_integration/` | Req. 2 + related Phase B | **7 `.md`** | COMPLETE |
| Cashier master trackers | `docs/master_trackers/` | All available | **4 `.md`** | COMPLETE |
| Phase B3 reports | `docs/phase_b3/` | All 5 Phase B3 | **5 `.md`** | COMPLETE |
| Release & audit reports | `docs/release_and_audits/` | Relevant release/audit | **30 `.md`** | COMPLETE |
| Export summary | `README_EXPORT_SUMMARY.md` | 1 | **1 `.md`** | INCLUDED |
| **Total Hashed Entries** | `SHA256SUMS.txt` | — | **153 files** | COVERED |

*(Note: `SHA256SUMS.txt` hashes all 153 files above and intentionally omits itself to avoid circular self-hashing.)*

---

## 2. Missing Files (Verified Absent — Not Fabricated)

- `app/schemas/com.example.data.local.KurtJamboDatabase/1.json` — **Does not exist** in repository
- `app/schemas/com.example.data.local.KurtJamboDatabase/2.json` — **Does not exist** in repository
- `app/schemas/com.example.data.local.KurtJamboDatabase/3.json` — **Does not exist** in repository
- `local.properties` — **Does not exist** in repository
- Release keystore (`my-upload-key.jks`) — **Does not exist** in repository (`KJ-CFG-004` open)
- Separate Owner app repository & Owner Phase B2 report — **Not present** in this workspace

---

## 3. Security Exclusions & Hygiene Verification

**Strictly excluded (never exported):**
- `./debug.keystore`
- `./debug.keystore.base64`
- `./.env`
- `./.env.example`

**Secret scan across all 152 collected source/schema/config/doc files:**
- Private keys (`BEGIN ... PRIVATE KEY`), cloud/API keys (`AIza...`, `AKIA...`, `ghp_...`, `sk-...`), release passwords (`STORE_PASSWORD=`, `KEY_PASSWORD=`, `MY_KEYSTORE`): **0 matches**.
- **Single disclosed match:** `app/build.gradle.kts` lines 37 and 39 contain the standard public Android `debugConfig` literal `"android"` (`storePassword = "android"`, `keyPassword = "android"`), while `release` reads `System.getenv("STORE_PASSWORD")` and `System.getenv("KEY_PASSWORD")` with zero hardcoded secrets.

---

## 4. Excluded Non-Requested Root Markdown Files (40 of 86)

The following older batch implementation logs, QA reports, and pre-final working audits remain unmodified in the repository root and were intentionally excluded from this focused bundle:
- `KURT_JAMBO_CASHIER_BATCH_1_IMPLEMENTATION_REPORT.md` through `BATCH_10_*` (25 files)
- `KURT_JAMBO_CASHIER_COMPLETED_DEVELOPMENT_HISTORY.md`
- `KURT_JAMBO_CASHIER_DATABASE_AND_QUERY_OPTIMIZATION_REPORT.md`
- `KURT_JAMBO_CASHIER_DEVICE_INVENTORY.md`
- `KURT_JAMBO_CASHIER_FINAL_DEVELOPMENT_ROADMAP.md`
- `KURT_JAMBO_CASHIER_FINANCIAL_ENGINE_DEEP_AUDIT.md`
- `KURT_JAMBO_CASHIER_FINANCIAL_ENGINE_DEFECT_REMEDIATION_REPORT.md`
- `KURT_JAMBO_CASHIER_FUNCTIONAL_MODULE_AUDIT.md`
- `KURT_JAMBO_CASHIER_HARDWARE_AND_PRINTER_READINESS.md`
- `KURT_JAMBO_CASHIER_IMPLEMENTATION_ROADMAP.md`
- `KURT_JAMBO_CASHIER_INITIAL_PROJECT_AUDIT.md`
- `KURT_JAMBO_CASHIER_LOW_END_PERFORMANCE_REPORT.md`
- `KURT_JAMBO_CASHIER_OFFLINE_AND_DATA_PERSISTENCE_QA.md`
- `KURT_JAMBO_CASHIER_PHYSICAL_UI_QA_REPORT.md`
- `KURT_JAMBO_CASHIER_SECURITY_AND_BACKUP_DEVICE_QA.md`
- `KURT_JAMBO_CASHIER_SECURITY_AND_PERFORMANCE_AUDIT.md`

---

## 5. Unresolved Discrepancies & Open Items

1. **Missing Room v1–v3 schemas:** Only `4.json` and `5.json` exist on disk; explicit SQL migrations `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`, and `MIGRATION_4_5` exist inside `KurtJamboDatabase.kt`.
2. **Historical doc drift:** `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` predates Phase A Room v5 (it listed `products.isTaxable` as missing under `KJ-DB-002` and referenced `staff_profiles`/`cashier_shifts` as Room v4). Live Room v5 source includes `products.isTaxable` (`CatalogEntities.kt:49-50`, `5.json`).
3. **Debug APK hash drift:** Historical Phase A/B docs cited `app-debug.apk` at `21,255,214 B`; current workspace `app-debug.apk` (rebuilt during Turn 1 import verification) is `21,028,915 B` (`db01cd7421113be2aa386d497d9b4688c57fa77ecc0c846fc4691a0fd30c8e95`). Release R8 `classes.dex` is absent/unmeasured.
4. **Unverified contracts & pending decisions:** `C01–C13` has `0 / 13` `VERIFIED` (`PROPOSED: 1`, `CONFLICT: 5`, `MISSING: 5`, `REQUIRES BUSINESS APPROVAL: 2`); `D-01–D-16` has `16 / 16` `PENDING`.
5. **External blockers:** `KJ-BLK-002` (printer hardware spec), `KJ-REL-001` (`applicationId = "com.example"`), `KJ-CFG-004` (release signing keystore), `KJ-VIS-001` (physical Android 7.0+ / ~2 GB RAM & OS backup QA).
6. **Separate Owner repo:** No Owner Room v12 source or Owner Phase B2 report exists in this workspace.
