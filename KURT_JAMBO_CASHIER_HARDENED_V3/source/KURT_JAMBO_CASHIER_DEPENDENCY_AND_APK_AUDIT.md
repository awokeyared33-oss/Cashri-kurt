# Kurt & Jambo Cashier — Dependency and APK Audit (Step 2)

**Date:** 2026-12-20  
**Target Hardware Profile:** Legacy & entry-level Android 7.0+ devices (`minSdk = 24`, ~2 GB RAM, low-power CPU)  
**Policy:** Audit-only — **zero dependencies removed automatically** during this step.

---

## 1. Measured Debug APK Composition

**Artifact:** `app/build/outputs/apk/debug/app-debug.apk`  
**File Size:** **27,277,938 bytes** (~26.0 MB)  
**Compressed ZIP Payload:** **26,565,451 bytes**

| Category | Entries | Compressed Bytes | Share |
| --- | ---: | ---: | ---: |
| `classes*.dex` | 19 | 24,650,545 | **92.8%** |
| `res/*` | 108 | 972,572 | 3.7% |
| `resources.arsc` | 1 | 794,308 | 3.0% |
| `lib/*` | 8 | 60,292 | 0.2% |
| `other` | 20 | 55,197 | 0.2% |
| `META-INF/*` | 102 | 30,073 | 0.1% |
| `AndroidManifest.xml` | 1 | 2,464 | 0.0% |

### Top Largest Individual Entries Inside `app-debug.apk`

| Entry | Uncompressed Bytes | Compressed Bytes | Origin |
| --- | ---: | ---: | --- |
| `classes.dex` | 44,273,160 | 11,536,214 | Unminified DEX (dominated by `material-icons-extended` + unused libraries) |
| `classes17.dex` | 12,919,800 | 5,144,049 | Dependency DEX |
| `classes18.dex` | 10,281,692 | 3,890,580 | Dependency DEX |
| `classes19.dex` | 6,705,032 | 2,711,104 | Dependency DEX |
| `resources.arsc` | 794,308 | 794,308 | Compiled string/style/resource table |
| `classes8.dex` | 1,186,020 | 499,060 | Dependency DEX |
| `res/drawable/kj_launcher_icon_1797758161546.jpg` | 374,570 | 374,570 | App launcher icon foreground JPEG (`app/src/main/res/drawable/`) |
| `classes14.dex` | 614,360 | 221,148 | Dependency DEX |
| `res/raw/videoplayback.mp4` | 206,166 | 206,166 | **Transitive from `com.google.firebase:firebase-ai:18.1.0`** |
| `classes15.dex` | 424,120 | 188,930 | Dependency DEX |

*(Also pulled in from `firebase-ai:18.1.0`: `res/raw/hello.wav`, **27,164 bytes**; from `firebase-common:23.0.0`: `res/raw/firebase_common_keep.xml`, **290 bytes**.)*

### Project Resource Footprint (Measured on Disk)

- `app/src/main/res/`: **713 KB** total (`kj_launcher_icon_1797758161546.jpg` 366 KB, `inter.ttf` 66 KB, `manrope.ttf` 36 KB, `strings.xml` 33 KB, mipmap launcher PNGs ~210 KB).
- `app/src/debug/res/`: **64 KB** total (4 sample product JPEGs — **excluded from release**).

---

## 2. Complete Dependency Inventory (`app/build.gradle.kts`)

*(Runtime JAR sizes measured directly from `/opt/gradle/.gradle/caches` where single JARs resolve directly; BOM/transitive impacts noted.)*

### A. Active Production Dependencies (Required)

| Dependency | Scope | Resolved Version | Purpose | Used in `main`? | Safe to Remove? |
| --- | --- | --- | --- | --- | --- |
| `androidx.compose:compose-bom` | `implementation` (platform) | `2026.06.01` | Compose version alignment | Yes | No |
| `androidx.activity:activity-compose` | `implementation` | `1.10.1` | `ComponentActivity`, edge-to-edge, Compose host | Yes | No |
| `androidx.core:core-ktx` | `implementation` | `1.18.0` | Android core Kotlin extensions | Yes | No |
| `androidx.compose.ui:ui` | `implementation` | `1.11.4` | Core Compose UI | Yes | No |
| `androidx.compose.ui:ui-graphics` | `implementation` | `1.11.4` | Compose Canvas/graphics (bottom bar, charts) | Yes | No |
| `androidx.compose.material3:material3` | `implementation` | `1.4.0` (~9.95 MB runtime JAR) | Material 3 UI components | Yes | No |
| `androidx.compose.material:material-icons-core` | `implementation` | `1.7.8` (~2.01 MB runtime JAR) | Core Material icons | Yes | No |
| `androidx.compose.material:material-icons-extended` | `implementation` | `1.7.8` (**~87.55 MB** runtime JAR) | Extended icons (`Icons.Rounded.*` / `AutoMirrored.*`; 48 distinct usages in `main`) | Yes (subset) | **Not without replacing icons or enabling R8.** With R8 enabled, only the ~48 referenced vector glyphs remain. |
| `androidx.lifecycle:lifecycle-runtime-compose` | `implementation` | `2.8.7` → `2.9.4` | `collectAsStateWithLifecycle` | Yes | No |
| `androidx.lifecycle:lifecycle-runtime-ktx` | `implementation` | `2.8.7` → `2.9.4` | Lifecycle coroutines | Yes | No |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | `implementation` | `2.8.7` → `2.9.4` | ViewModel integration | Yes | No |
| `androidx.navigation:navigation-compose` | `implementation` | `2.8.9` (~416 KB JAR) | Navigation Compose | Yes | No |
| `androidx.room:room-runtime` + `room-ktx` + `ksp room-compiler` | `implementation` / `ksp` | `2.7.0` (~1.36 MB runtime JAR) | Offline-first SQLite database v4 (17 annotations) | Yes | No |
| `kotlinx-coroutines-android` + `kotlinx-coroutines-core` | `implementation` | `1.10.2` | Async I/O & `Flow` (145 references) | Yes | No |

### B. Unused Template Dependencies in `implementation(...)` (Candidates for Pre-Launch Cleanup)

| Dependency | Resolved Version | Measured JAR / Resource Impact | Used in `main`/`debug`/`release`? | Safe to Remove? |
| --- | --- | --- | --- | --- |
| `com.google.firebase:firebase-bom` | `35.1.0` | Platform BOM (32 transitive Firebase refs in graph) | **0 imports** | Yes (if Firebase AI / App Check removed; note AI Studio template preserves `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API` in `metadata.json` — coordinate before removing). |
| `com.google.firebase:firebase-ai` | `18.1.0` | **3,460,441 bytes** runtime JAR + **`res/raw/videoplayback.mp4` (206,166 bytes)** + **`res/raw/hello.wav` (27,164 bytes)** + `FirebaseAIRegistrar` | **0 imports** | Yes functionally for offline POS (confirm platform metadata requirement first). |
| `com.google.firebase:firebase-appcheck-recaptcha` | `20.0.0` | `43,636` bytes JAR + transitive `recaptcha-18.7.1-runtime.jar` (**1,493,651 bytes**) + `FirebaseAppCheckRecaptchaRegistrar` | **0 imports** | Yes functionally for offline POS. |
| `com.google.firebase:firebase-appcheck-debug` | `20.0.0` | `23,347` bytes JAR + **leaks `FirebaseAppCheckDebugRegistrar` into RELEASE manifest!** | **0 imports** | **HIGH PRIORITY:** Should be removed or moved to `debugImplementation` before commercial release (`KJ-DEP-001`). |
| `com.squareup.retrofit2:retrofit` | `2.12.0` | `131,218` bytes JAR | **0 imports** | Yes now (or keep only when `KJ-BLK-001` Owner HTTP API contract arrives). |
| `com.squareup.retrofit2:converter-moshi` | `2.12.0` | `6,312` bytes JAR | **0 imports** | Yes now (re-add if Owner API uses Moshi). |
| `com.squareup.okhttp3:okhttp` | `4.10.0` → `4.12.0` | `789,531` bytes JAR | **0 imports** | Yes now (note version catalog mismatch: requests `4.10.0`, resolves `4.12.0`). |
| `com.squareup.okhttp3:logging-interceptor` | `4.10.0` | `15,768` bytes JAR | **0 imports** | Yes now (**never** attach `BODY`-level logging to release builds when Owner auth arrives). |
| `com.squareup.moshi:moshi-kotlin` + `ksp moshi-kotlin-codegen` | `1.15.2` | `19,519` + `162,258` bytes JARs | **0 imports, 0 `@JsonClass`/`@Json` usages** | Yes now (re-add only if Owner API uses Moshi). |
| `androidx.compose.ui:ui-tooling-preview` | `1.11.4` | Small annotation artifact | **0 `@Preview` annotations in `main`** | Yes (move to `debugImplementation` if previews are added later). |

### C. Debug & Test-Only Dependencies (Properly Isolated)

- `debugImplementation`: `androidx.compose.ui:ui-tooling`, `androidx.compose.ui:ui-test-manifest` — excluded from release merged manifest & runtime classpath.
- `testImplementation`: `junit:4.13.2`, `androidx.test:core:1.6.1`, `androidx.test.ext:junit:1.3.0`, `kotlinx-coroutines-test:1.10.2`, `robolectric:4.16.1`, `androidx.compose.ui:ui-test-junit4` — excluded from release.
- `androidTestImplementation`: `compose-bom`, `compose-ui-test-junit4`, `espresso-core:3.7.0`, `androidx.test.ext:junit:1.3.0`, `androidx.runner:1.6.2` — excluded from release.

*(Commented-out template deps in `app/build.gradle.kts`—CameraX, Coil, DataStore, Firebase Auth/Firestore, Accompanist, Play Services Location, Credentials, GoogleID—contribute 0 bytes.)*

---

## 3. Lightweight Performance Assessment (~2 GB RAM / Low-Power CPU)

- **Code-level strengths (verified):** Offline-first Room v4 queries off the main thread, bounded pagination/trend limits (`ReportingDao`), `LazyColumn` rendering, compressed fonts (`inter.ttf` 66 KB, `manrope.ttf` 36 KB), zero background polling services, zero heavy video/animation libraries in app source, and zero `Log.*` spam.
- **Unresolved size/startup drag for ~2 GB RAM devices:**
  1. `isMinifyEnabled = false` leaves `classes*.dex` at **24.65 MB compressed** (92.8% of the APK), primarily due to `material-icons-extended` (**87.55 MB** uncompressed runtime JAR).
  2. Unused `firebase-ai` (`3.46 MB` JAR + `233 KB` unused `hello.wav`/`videoplayback.mp4`) and `recaptcha:18.7.1` (`1.49 MB` JAR) bloat installation footprint and trigger `FirebaseInitProvider` on every cold start.
  3. Launcher foreground JPEG (`kj_launcher_icon_1797758161546.jpg`, 366 KB) can be downscaled/converted to WebP (~20–30 KB) before release.
- **Unmeasured metrics (honest disclosure):** Cold startup ms, peak PSS RAM, frame jank, and thermal/battery behavior on ~2 GB RAM hardware **cannot be measured in this container** (no emulator/ADB, `KJ-VIS-001`).
