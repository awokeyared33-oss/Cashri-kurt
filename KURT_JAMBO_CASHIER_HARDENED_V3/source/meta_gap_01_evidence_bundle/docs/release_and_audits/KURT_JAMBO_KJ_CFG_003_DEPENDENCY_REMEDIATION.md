# Kurt & Jambo Cashier — KJ-CFG-003 Unused Dependency Remediation Report

**Date:** 2026-12-20  
**Stage:** Step 2A — Production Configuration Remediation (Phase 3)  
**Defect ID:** `KJ-CFG-003`  
**Final Status:** **CLOSED (All Proven-Unused Template Dependencies Commented Out & Verified)**

---

## 1. Dependency Usage Inventory & Actions

Every suspected unused dependency from Step 2 was audited across `app/src/main/`, `app/src/debug/`, `app/src/release/`, `app/src/test/`, `app/src/androidTest/`, `releaseRuntimeClasspath`, merged manifests, and generated APK contents:

| Dependency | Version | Source Imports / Annotations | Transitive / Manifest / Resource Impact | Action Taken |
| --- | --- | --- | --- | --- |
| `firebase-bom` (platform) | `35.1.0` | **0** | Version alignment for unused Firebase stack | **Commented out** |
| `firebase-ai` | `18.1.0` | **0** | 3.46 MB JAR + `ktor-client-okhttp:3.2.4` + `res/raw/videoplayback.mp4` (206 KB) + `res/raw/hello.wav` (27 KB) + `res/raw/firebase_common_keep.xml` + `FirebaseInitProvider` | **Commented out** |
| `firebase-appcheck-recaptcha` | `20.0.0` | **0** | `recaptcha:18.7.1` (1.49 MB JAR) + `FirebaseAppCheckRecaptchaRegistrar` + `PlayCoreDialogWrapperActivity` | **Commented out** |
| `firebase-appcheck-debug` | `20.0.0` | **0** | Leaked `FirebaseAppCheckDebugRegistrar` into release manifest (`KJ-DEP-001`) | **Commented out** |
| `retrofit` | `2.12.0` | **0** | 131 KB JAR + transitive `okhttp` | **Commented out** (re-enable when `KJ-BLK-001` Owner API arrives) |
| `converter-moshi` | `2.12.0` | **0** | 6 KB JAR + transitive `moshi` | **Commented out** |
| `okhttp` | `4.10.0 → 4.12.0` | **0** | 790 KB JAR | **Commented out** |
| `logging-interceptor` | `4.10.0` | **0** | 16 KB JAR | **Commented out** |
| `moshi-kotlin` | `1.15.2` | **0** | 20 KB JAR | **Commented out** |
| `ksp moshi-kotlin-codegen` | `1.15.2` | **0** (`@JsonClass` / `@Json`) | Build-time codegen overhead | **Commented out** |
| `androidx.compose.ui:ui-tooling-preview` | `1.11.4` | **0** (`@Preview` annotations) | Unused preview annotation artifact in release classpath | **Commented out** |
| `androidx.compose.material:material-icons-extended` | `1.7.8` | **Active (48 distinct icon imports in `main`)** | 87.55 MB runtime JAR when unshrunk; **shrunk by R8 in release** | **RETAINED** (required for current UI; R8 strips unused glyphs in release) |

All active runtime dependencies (`compose-bom`, `activity-compose`, `core-ktx`, `compose-ui`, `compose-ui-graphics`, `material3`, `material-icons-core`, `material-icons-extended`, `lifecycle-*`, `navigation-compose`, `room-runtime`, `room-ktx`, `ksp room-compiler`, `kotlinx-coroutines-*`) and isolated `debugImplementation` / `testImplementation` / `androidTestImplementation` dependencies were **preserved unchanged**.

*(No changes were made to `metadata.json`; `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API` remains preserved per platform rule.)*

---

## 2. Measured Resource, Manifest & APK Impact (Before R8 vs After Step 2A)

### Debug APK Comparison (Non-Incremental Fresh Package)

| Metric | Step 2 Baseline (`app-debug.apk`) | Step 2A (`app-debug.apk`) | Delta |
| --- | ---: | ---: | ---: |
| File size on disk | 27,277,938 B | **21,028,915 B** | **-6,249,023 B (-22.9%)** |
| Compressed ZIP payload | 26,565,451 B | **20,958,423 B** | **-5,607,028 B (-21.1%)** |
| Total ZIP entries | 260 | **177** | **-83 entries** |
| `classes*.dex` (compressed) | 24,650,545 B (19 files) | **19,513,562 B (18 files)** | **-5,136,983 B (-20.8%)** |
| `res/*` (compressed) | 972,572 B (108 entries) | **712,512 B (62 entries)** | **-260,060 B (-26.7%)** |
| `resources.arsc` | 794,308 B | **657,884 B** | **-136,424 B (-17.2%)** |
| `lib/*` | 60,292 B (8 entries) | **37,392 B (4 entries)** | **-22,900 B (-38.0%)** |
| `other` | 55,197 B (20 entries) | **13,205 B (9 entries)** | **-41,992 B (-76.1%)** |
| `META-INF/*` | 30,073 B (102 entries) | **22,044 B (82 entries)** | **-8,029 B (-26.7%)** |
| `AndroidManifest.xml` (binary compressed) | 2,464 B | **1,824 B** | **-640 B (-26.0%)** |
| `res/raw/videoplayback.mp4` (206,166 B) | Present | **REMOVED** | **-206,166 B** |
| `res/raw/hello.wav` (27,164 B) | Present | **REMOVED** | **-27,164 B** |
| `res/raw/firebase_common_keep.xml` (290 B) | Present | **REMOVED** | **-290 B** |

*(Note: After incremental `assembleDebug` packaging right after removing deps, ZIP free-block padding temporarily held `app-debug.apk` at 26,629,596 B; removing only `app/build/outputs/apk/debug/app-debug.apk` and re-running `:app:packageDebug` produced the true clean size of **21,028,915 bytes**.)*

### Lightweight & Cold-Start Impact

- Eliminates `FirebaseInitProvider` (`initOrder="100"`) cold-start execution completely.
- Removes `INTERNET`, `ACCESS_NETWORK_STATE`, and `READ_GSERVICES` permissions from both debug and release manifests until an Owner API contract exists.
- Preserves Android 7.0+ (`minSdk = 24`) compatibility and reduces RAM/disk installation footprint for ~2 GB RAM devices.
