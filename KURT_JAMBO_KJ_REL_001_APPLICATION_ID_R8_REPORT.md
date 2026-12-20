# Kurt & Jambo Cashier — KJ-REL-001 Application Identity & R8 Report

**Date:** 2026-12-20  
**Stage:** Step 2A — Production Configuration Remediation (Phases 4 & 5)  
**Defect ID:** `KJ-REL-001`  
**Final Status:** **PARTIALLY RESOLVED / OPEN (R8 & Resource Shrinking Enabled & Verified; Business `applicationId`, Launcher JPEG Optimization & On-Device Smoke Test Still Open)**

---

## 1. Phase 4 — Application Identity Review (`applicationId = "com.example"`)

Per strict remediation rules, **`applicationId` and `namespace` were NOT changed automatically** and no domain or company identifier was invented.

| Attribute | Current Value | Location | Status |
| --- | --- | --- | --- |
| `applicationId` | `"com.example"` | `app/build.gradle.kts:16` | **Unchanged — Blocked on business-owned ID** |
| `namespace` | `"com.example"` | `app/build.gradle.kts:12` | **Unchanged — Keep separate from `applicationId`** |
| `minSdk` / `targetSdk` / `compileSdk` | `24` / `37` / `37` | `app/build.gradle.kts:13, 17–18` | Unchanged (Android 7.0+ preserved) |
| `debug` `applicationIdSuffix` | None | `app/build.gradle.kts:53–57` | Optional improvement once final ID is set |

### Production Consequences of Retaining `com.example`
- **Play Store rejection:** Google Play rejects placeholder `com.example` package names.
- **Collision risk:** Cannot guarantee uniqueness on customer/shared devices.
- **External registration mismatch:** Cannot safely bind future Owner API allowlists, Firebase/OAuth configs, or MDM profiles to a placeholder ID.

### Consequences of Changing `applicationId`
- **New application identity:** Android and Google Play treat a changed `applicationId` as a completely separate app; existing `com.example` installs **cannot update in place**.
- **Local data discontinuity:** Room database `kurt_jambo_cashier.db`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`, and `AndroidKeyStore` aliases are sandboxed per `applicationId`. Switching IDs requires a fresh sign-in/pairing and starts with an empty local database (must happen **before** pilot rollout).
- **Relationship to `namespace`:** `namespace = "com.example"` controls only the generated `R`/`BuildConfig` classes and Kotlin source directories (`1,219` occurrences across `app/src/`). Changing **only `applicationId`** avoids refactoring risk while establishing the permanent Play Store identity.
- **Required business input:** Official Kurt & Jambo reverse-domain identifier owned by the business (e.g., matching their registered corporate domain). Optionally pair with `applicationIdSuffix = ".debug"` on the `debug` buildType for side-by-side debug/release installs.

---

## 2. Phase 5 — R8 Minification & Resource Shrinking

### Reflection, Serialization & Library Audit
- **Room (`2.7.0`):** Uses consumer ProGuard rules shipped inside Room AARs to retain `KurtJamboDatabase` and `KurtJamboDatabase_Impl`.
- **Moshi / Retrofit / OkHttp / Firebase:** All commented out in Step 2A; zero rules needed.
- **Compose / Material 3 / Navigation Compose / Lifecycle / Coroutines:** Ship their own consumer ProGuard rules; `ViewModelProvider.Factory` constructs ViewModels directly (no reflection).
- **Android Keystore & `org.json.JSONObject`:** Framework SDK classes; never obfuscated.
- **Persisted/exported enums (`.name` / `valueOf` / `entries`):** Targeted `-keepclassmembers,allowoptimization enum` rules added in `app/proguard-rules.pro` for the 10 enums stored by name in SQLite, encrypted `SharedPreferences`, or CSV exports (`SessionSource`, `BusinessVerificationStatus`, `ShiftStatus`, `PaymentMethod`, `SaleStatus`, `SyncOutboxStatus`, `PaymentStatus`, `FinancialRoundingMode`, `TaxMode`, `TrendGranularity`).
- **Crash diagnostics:** `-keepattributes SourceFile,LineNumberTable` and `-renamesourcefileattribute SourceFile` added (hides source filenames while preserving mapped stack-trace line numbers via `mapping.prt`).
- **No broad keep-all rules** (`-keep class com.example.** { *; }` is **NOT** used).

### Configuration Change Applied (`app/build.gradle.kts`)
- `buildTypes.release.isMinifyEnabled = true`
- `buildTypes.release.isShrinkResources = true`
- `signingConfig` assignments in both `release` and `debug` were **NOT modified**.

### Measured Build & Size Verification

| Artifact | Step 2 Baseline | Step 2A (Post-Pruning + R8) | Delta |
| --- | ---: | ---: | ---: |
| Debug APK (`app-debug.apk`, unminified) | 27,277,938 B | **21,028,915 B** | **-6,249,023 B (-22.9%)** |
| Debug `classes*.dex` (compressed) | 24,650,545 B (19 files) | **19,513,562 B (18 files)** | **-5,136,983 B (-20.8%)** |
| Release R8 `classes.dex` (`minifyReleaseWithR8`) | N/A (R8 disabled) | **1 file: 3,042,096 B uncompressed / 1,534,155 B zlib-6 compressed** | **-93.8% compressed DEX vs 24.65 MB baseline** |
| Release shrunk resources (`shrunk-resources-proto-format-release.ap_`) | N/A (shrinking disabled) | **678,628 B (22 entries; 0 `res/raw/*`; `res/*` comp: 614,198 B; `resources.pb` comp: 587,290 B)** | Verified compact |
| Signed release APK / AAB (`:app:packageRelease`) | Blocked (`KJ-CFG-004`) | **Blocked (`my-upload-key.jks` absent)** | **Not invented** |

*(R8 artifacts verified: `app/build/outputs/mapping/release/seeds.txt` confirms `MainActivity`, `KurtJamboDatabase`, `KurtJamboDatabase_Impl`, and all 10 persisted enums are retained; `0` Firebase entries appear in `seeds.txt`, `configuration.txt`, or `usage.txt`; `resources.txt` confirms `backup_rules.xml`, `data_extraction_rules.xml`, and `kj_launcher_icon_1797758161546.jpg` are retained.)*

---

## 3. Remaining Open Items Under `KJ-REL-001`

1. **Business-owned `applicationId`** (replace `"com.example"` before pilot/Play Store launch; keep `namespace = "com.example"`).
2. **Launcher foreground JPEG optimization** (`kj_launcher_icon_1797758161546.jpg`, 374,570 bytes uncompressed in densityless `res/drawable/` — candidate for WebP compression).
3. **Physical-device minified release smoke test** (`KJ-VIS-001`) + **genuine upload keystore signing** (`KJ-CFG-004`): launch, login, Room DB migration/CRUD, encrypted prefs save/restore, cart/checkout, reports, and CSV/TXT export **must** be smoke-tested on real Android 7.0+ / ~2 GB RAM hardware after signing with the genuine release keystore.
