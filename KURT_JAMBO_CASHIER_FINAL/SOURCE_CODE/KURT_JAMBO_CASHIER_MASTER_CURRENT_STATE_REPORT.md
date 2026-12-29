# KURT & JAMBO CASHIER — MASTER CURRENT-STATE REPORT

**Investigation Type:** Read-Only Deep Audit & Development Handover Recovery (No Implementation Changes)
**Audit Date:** 2026-12-24
**Project Root:** `/app/applet` (workspace root `/`)
**Repository Origin:** `awokeyared33-oss/Cashri-kurt`
**Overall Current Verdict:** **B — DEVELOPMENT COMPLETE FOR STANDALONE LOCAL POS WITH DOCUMENTED EXTERNAL RESTRICTIONS (NOT READY FOR COMMERCIAL RELEASE)**

---

## 1. Executive Repository Identity

| Property | Exact Current Value | Evidence Source |
|---|---|---|
| Project Name (`metadata.json`) | `Kurt & Jambo Cashier` | `/metadata.json:2` |
| Launcher Label (`strings.xml`) | `Kurt & Jambo Cashier` | `/app/src/main/res/values/strings.xml:2` |
| Gradle Root Project Name | `My Application` *(stale template name — `KJ-CFG-002`)* | `/settings.gradle.kts:25` |
| Android `applicationId` | `com.example` *(unresolved production ID — `KJ-REL-001`)* | `/app/build.gradle.kts:16` |
| Android `namespace` | `com.example` | `/app/build.gradle.kts:12` |
| `versionCode` / `versionName` | `1` / `"1.0"` | `/app/build.gradle.kts:19-20` |
| `minSdk` / `targetSdk` / `compileSdk` | `24` (Android 7.0) / `37` / `37` (`minorApiLevel = 0`) | `/app/build.gradle.kts:13-18` |
| Build Variants / Product Flavors | `debug`, `release` / **None** (0 product flavors, no `applicationIdSuffix`) | `/app/build.gradle.kts` |
| Java Source / Target | Java `11` (Daemon JVM: Temurin OpenJDK `21.0.13.1`) | `/app/build.gradle.kts`, `java -version` |
| Kotlin (TOML) | `2.4.21` (Gradle embedded Kotlin `2.2.21`) | `/gradle/libs.versions.toml`, `./gradlew --version` |
| Android Gradle Plugin (AGP) | `9.1.1` | `/gradle/libs.versions.toml` |
| Google DevTools KSP | `2.3.14` | `/gradle/libs.versions.toml` |
| Gradle Wrapper | `9.3.1` | `/gradle/wrapper/gradle-wrapper.properties`, `./gradlew --version` |
| Jetpack Compose BOM | `2026.06.01` | `/gradle/libs.versions.toml` |
| Activity Compose / Navigation Compose | `1.10.1` / `2.8.9` | `/gradle/libs.versions.toml` |
| Room / Lifecycle / Coroutines / Core KTX | `2.7.0` / `2.8.7` / `1.10.2` / `1.18.0` | `/gradle/libs.versions.toml` |
| Secrets Gradle Plugin / Google Services Plugin | `2.0.1` / `4.5.0` | `/gradle/libs.versions.toml` |
| Testing Dependencies | JUnit `4.13.2`, Robolectric `4.16.1` (`sdk=36`) | `/gradle/libs.versions.toml`, `/app/src/test/resources/robolectric.properties` |
| Room Database Name / Schema Version | `kurt_jambo_cashier.db` / **v4** (`exportSchema = false` — `KJ-DB-001`) | `/app/src/main/java/com/example/data/local/KurtJamboDatabase.kt:24-25,35` |
| Release Minification / Resource Shrinking | `isMinifyEnabled = true`, `isShrinkResources = true`, `isCrunchPngs = false` | `/app/build.gradle.kts` |
| Release Signing Config | `release` → `${rootDir}/my-upload-key.jks` (**FILE MISSING — `KJ-CFG-004`**) | `/app/build.gradle.kts` |
| Debug Signing Config | `debugConfig` → `debug.keystore` (**PRESENT**, 2,650 B) | `/app/build.gradle.kts`, `/debug.keystore` |
| `majorCapabilities` (`metadata.json`) | Preserves `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API` (unused in app code; platform metadata only) | `/metadata.json` |

---

## 2. Dependency Inventory

### 2.1 Active Production Dependencies
- `androidx.compose:compose-bom` (`2026.06.01`)
- `androidx.activity:activity-compose` (`1.10.1`)
- `androidx.compose.material:material-icons-core`
- `androidx.compose.material:material-icons-extended` *(major debug APK size contributor; R8 strips unused icons in release)*
- `androidx.compose.material3:material3`
- `androidx.compose.ui:ui`, `ui-graphics`
- `androidx.core:core-ktx` (`1.18.0`)
- `androidx.lifecycle:lifecycle-runtime-compose`, `lifecycle-runtime-ktx`, `lifecycle-viewmodel-compose` (`2.8.7`)
- `androidx.navigation:navigation-compose` (`2.8.9`)
- `androidx.room:room-ktx`, `room-runtime` (`2.7.0`) + KSP `androidx.room:room-compiler`
- `org.jetbrains.kotlinx:kotlinx-coroutines-android`, `kotlinx-coroutines-core` (`1.10.2`)

### 2.2 Commented-Out (Disabled) Template Dependencies
Disabled in Step 2A (`KJ-CFG-003` remediation): `firebase-bom`, `firebase-ai`, `firebase-firestore`, `firebase-auth`, `firebase-appcheck-recaptcha`, `firebase-appcheck-debug`, `accompanist-permissions`, `camera-camera2`, `camera-core`, `camera-lifecycle`, `camera-view`, `ui-tooling-preview`, `datastore-preferences`, `coil-compose`, `converter-moshi`, `logging-interceptor`, `moshi-kotlin`, `ksp moshi-kotlin-codegen`, `okhttp`, `play-services-location`, `retrofit`, `credentials`, `credentials-play-services`, `googleid`.

**Verification:** Zero `firebase`, `FirebaseAppCheck`, `FirebaseInitProvider`, `Retrofit`, `okhttp`, or `moshi` strings appear in the R8-minified release `classes.dex` (`3,042,096 B` uncompressed). Zero `res/raw/` entries remain in debug APK or release shrunk resources.

### 2.3 Active Test & Debug-Only Dependencies
- `testImplementation`: `compose-ui-test-junit4`, `androidx.test:core`, `androidx.test.ext:junit`, `junit:junit`, `kotlinx-coroutines-test`, `org.robolectric:robolectric`
- `androidTestImplementation`: `compose-bom`, `compose-ui-test-junit4`, `espresso-core`, `ext:junit`, `runner`
- `debugImplementation`: `compose-ui-test-manifest`, `compose-ui-tooling`

---

## 3. Exact Source Code & File Inventory

| Source Set | File Count | Languages | Notes |
|---|---:|---|---|
| `app/src/main/java` | **83** | Kotlin (`.kt`), 0 Java | Production application source |
| `app/src/debug/java` | **1** | Kotlin (`.kt`) | `data/catalog/CatalogSeedProvider.kt` (debug sample catalog) |
| `app/src/release/java` | **1** | Kotlin (`.kt`) | `data/catalog/CatalogSeedProvider.kt` (empty release stub) |
| `app/src/test/java` | **16** | Kotlin (`.kt`) | Local JVM + Robolectric (`sdk=36`) unit/UI/DB tests |
| `app/src/androidTest/java` | **1** | Kotlin (`.kt`) | Template `ExampleInstrumentedTest.kt` (not runnable without device/emulator) |
| Root Files (prior to this audit) | **67** | **58** `.md` + 9 config/build/keystore files | Non-`.md`: `.env.example`, `.gitignore`, `build.gradle.kts`, `debug.keystore`, `debug.keystore.base64`, `gradle.properties`, `gradlew`, `metadata.json`, `settings.gradle.kts` |

### 3.1 Production Package Structure (`app/src/main/java/com/example/`)
- Root: `MainActivity.kt` (1 file)
- `data/auth/` (2): `CashierAuthRepository.kt`, `SessionManager.kt`
- `data/cart/` (2): `RoomCartRepository.kt` (804L), plus codec/helper
- `data/history/` (1): `TransactionHistoryRepository.kt`
- `data/local/` (11): `KurtJamboDatabase.kt`, `CatalogEntities.kt`, `CartEntities.kt`, `SaleEntities.kt`, `StaffShiftEntities.kt`, `CatalogDao.kt`, `CartDao.kt`, `SaleDao.kt` (659L), `ReportingDao.kt`, `StaffShiftDao.kt`, `CatalogRepository.kt`
- `data/payment/` (1): `SaleFinalizerRepository.kt` (529L)
- `data/reporting/` (1): `ReportingRepository.kt`
- `data/security/` (3): `PinHashVerifier.kt`, `SessionStorage.kt`, `OwnerPairingStorage.kt`
- `data/staff/` (1): `StaffAndShiftRepository.kt`
- `data/sync/` (1): `OwnerSyncEngine.kt` (646L)
- `domain/auth/` (1), `domain/cart/` (3), `domain/catalog/` (1), `domain/finance/` (1: `FinancialEngine.kt` 534L), `domain/history/` (1), `domain/payment/` (1: `PaymentAndSaleModels.kt` 537L), `domain/receipt/` (1), `domain/reporting/` (2: `ReportExportModels.kt` 531L), `domain/staff/` (2), `domain/sync/` (2)
- `ui/auth/` (1), `ui/cart/` (1), `ui/checkout/` (1), `ui/components/` (14), `ui/history/` (2), `ui/navigation/` (2: `KJAppShell.kt` 776L, `KJDestination.kt`), `ui/profile/` (1), `ui/reporting/` (1: `ReportsViewModel.kt` 609L), `ui/sales/` (1), `ui/screens/` (14), `ui/sync/` (1), `ui/theme/` (5)

### 3.2 Resource & Asset Inventory
- `res/drawable/kj_launcher_icon_1797758161546.jpg` — **374,570 B** (densityless folder — flagged by Release Lint `IconLocation`)
- `res/font/inter.ttf` — 66,592 B; `res/font/manrope.ttf` — 36,440 B (local bundled fonts)
- `res/values/strings.xml` — 33,789 B (482 lines)
- `res/xml/backup_rules.xml` & `res/xml/data_extraction_rules.xml` — explicit DB & sensitive prefs exclusions
- `app/src/debug/res/drawable/` — 4 debug-only sample photos totaling **63,786 B** (`img_sample_burger.jpg` 16,017 B, `juice` 10,497 B, `pasta` 15,915 B, `pizza` 21,357 B)
- `res/mipmap-*/` — adaptive launcher PNGs across mdpi–xxxhdpi (10 KB–38 KB each)
- `res/raw/` — **empty / absent** (verified in both debug APK and release shrunk resources)

---

## 4. Manifest, Backup, ProGuard & Secrets Configuration

- **Merged Release Manifest** (`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`, 3,450 B, 88 lines, SHA-256 `aaac75d9baaeaf3bcd03a37415f193bd2c16bf28f7978d9374d4f47d1c4fb1ee`):
  - Permissions: **Only** `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. **Zero** `INTERNET`, network, camera, Bluetooth, USB, or storage permissions.
  - `allowBackup="true"` with `@xml/backup_rules` (API < 31) and `@xml/data_extraction_rules` (API 31+) explicitly excluding `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`.
  - Components: `MainActivity` (`exported="true"` launcher), `InitializationProvider` (`exported="false"`), `MultiInstanceInvalidationService` (`exported="false"`, `directBootAware="true"`), `ProfileInstallReceiver` (`exported="true"`, `permission="android.permission.DUMP"`).
  - **Zero** Firebase providers or debug App Check registrars.
- **ProGuard/R8 (`app/proguard-rules.pro`, 59 lines):** Preserves `SourceFile,LineNumberTable` (renamed to `SourceFile`) and applies `-keepclassmembers,allowoptimization enum` for 10 persisted/exported enums (`SessionSource`, `BusinessVerificationStatus`, `ShiftStatus`, `PaymentMethod`, `SaleStatus`, `SyncOutboxStatus`, `PaymentStatus`, `FinancialRoundingMode`, `TaxMode`, `TrendGranularity`).
- **Secrets & `.gitignore`:** `.env.example` is comment-only (no hardcoded secrets; static scan returned `0` secret-like strings). `.gitignore` excludes `.env`, `debug.keystore`, `local.properties`, `/build`, `.gradle`, `.kotlin`, `.android-preview/`. `google-services.json` is absent (`gradle.properties` sets `googleServices.missing.passthrough=true`).
- **Gradle Runtime Settings (`gradle.properties`):** `-Xmx4g`, parallel execution, `nonTransitiveRClass`, build cache, configuration cache, workers=4, in-process Kotlin.

---

## 5. Fresh Verification Snapshot & Artifact SHA-256 Hashes

All checks executed read-only on `2026-12-24` with **0 source changes**:

- **Build & Test Command:** `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac :app:processReleaseManifest :app:assembleDebug :app:minifyReleaseWithR8 :app:testDebugUnitTest --rerun` → **BUILD SUCCESSFUL (4m 5s, exit 0, 79 actionable tasks: 36 executed, 4 from cache, 39 up-to-date)**.
- **Lint Command:** `./gradlew :app:lintDebug :app:lintRelease` → **BUILD SUCCESSFUL (2m 54s, exit 0, 48 actionable tasks: 12 executed, 36 up-to-date)**.
- **Automated Tests:** **16 classes, 136 tests, 136 passed, 0 failed, 0 errors, 0 skipped (39.288s total)**.
- **Lint Results:** Debug: **0 errors, 78 warnings**. Release: **0 errors, 71 warnings**.

| Artifact | Size (Bytes) | Exact SHA-256 |
|---|---:|---|
| `app/build/outputs/apk/debug/app-debug.apk` | 21,028,915 | `8b6e96e33d23da150e9b35d4363a4e2e32808204c61da4818b7e5c4fce147bd6` |
| `app/build/intermediates/dex/release/minifyReleaseWithR8/classes.dex` | 3,042,096 | `5a4f5de071c25bc01dd9aeead7105f83364a4c05597a135e7633dd54a546be93` |
| `app/build/intermediates/shrunk_resources_proto_format/release/minifyReleaseWithR8/shrunk-resources-proto-format-release.ap_` | 678,628 | `3d7c1b8ceb9777c411bef99662c88d653a98b6b36f75aaa357358afe9abee398` |
| `app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` | 3,450 | `aaac75d9baaeaf3bcd03a37415f193bd2c16bf28f7978d9374d4f47d1c4fb1ee` |
| `app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt` | 42,488,830 | `7ad66f1855f29fb5c6bb9de2f2cc18a32458e783f43a7548b670f40958bc8d85` |
| `app/build/outputs/mapping/release/resources.txt` | 73,153 | `9bb79e3c27efa138f6b7d7f90d9894d064dbb99fbfaeafe838e280a837f25f01` |
| `app/build/outputs/mapping/release/seeds.txt` | 95,472 | `8163e091ac9dee3bfae82f95d028e0a129cee3f429ca43ceccbed24ce29e57ea` |
| `app/build/outputs/mapping/release/usage.txt` | 4,601,681 | `f62ddfa711dbf4fc74f516bfccf15d9cabfbadf0e27b5ce90a3c1320963cb658` |
| `app/build/outputs/mapping/release/mapping.prt` | 4,322,949 | `4a67ea7251630eee57aafef5f5d6411777e6e12031a6c1c3f1ff900f69e79704` |
| `debug.keystore` | 2,650 | `cf4ab5bc78f36aee943647711c00c6493b6adeab1468d08221efe9797a6920fe0` |
| `debug.keystore.base64` | 3,536 | `c79c367d8a72ee8fa9fc804db5ecb9fde11f2e65de3cd624f974cb69d2085943` |

Missing expected commercial artifacts: `my-upload-key.jks`, `app/build/outputs/apk/release/`, `app/build/outputs/bundle/release/`, `google-services.json`, `app/google-services.json`.

---

## 6. Key Findings Newly Surfaced During This Deep Audit

1. **`KJ-DB-002` (Medium):** `LocalProductEntity` (`CatalogEntities.kt:31-49`) omits an `isTaxable` column; `LocalProductEntity.toDomain()` (`CatalogRepository.kt:184-201`) defaults every persisted product to `isTaxable = true` (and `modifierGroups = emptyList()`). Owner-synced tax-exempt items would lose taxability on persistence until fixed.
2. **`KJ-PRF-001` (Medium):** `RoomStaffAndShiftRepository.observeRecentShiftSummaries` (`StaffAndShiftRepository.kt:137-155`) executes an N+1 query (`dao.getShiftSalesSummary(...)` once per shift, up to 50 shifts), unlike `ReportingDao.getShiftPerformancePage` which uses a single SQL JOIN.
3. **`KJ-DB-003` (Low):** `RoomCatalogRepository.saveCatalog` (`CatalogRepository.kt:97-108`) invokes `upsertCategories` and `upsertProducts` sequentially without a Room `@Transaction` wrapper.
4. **`KJ-DB-004` (Low):** `CatalogDao.observeProducts` (`CatalogDao.kt:35-38`) uses `LIKE '%' || LOWER(:query) || '%'` without escaping `%`/`_` wildcards (unlike `SaleDao` which uses `sanitizeAndEscapeLike`).
5. **`KJ-DB-005` (Low/Architectural):** `sales` table (`KurtJamboDatabase.kt:109-136`) lacks a `shiftId` foreign key; shifts correlate sales by `(businessId, cashierId, sessionSource, createdAtEpochMs BETWEEN startedAtEpochMs AND endedAtEpochMs)`.
6. **`KJ-FIN-003` (Low):** `SaleFinalizerRepository.kt:230-237` compares only `grandTotalMinor` against `request.expectedBreakdown` (does not re-verify `subtotalMinor`, `taxAmountMinor`, `discountAmountMinor`).
7. **`KJ-FIN-004` (Low/Informational):** `SaleFinalizerRepository.kt:329-331` persists `discountAllocationMinor = 0L`, `taxAllocationMinor = 0L`, `finalLineTotalMinor = lineBreakdown.lineSubtotalMinor` (line-level allocations not yet implemented).
8. **`KJ-SEC-006` (Info):** `SessionManager.startDebugPreviewSession()` (`SessionManager.kt:106-122`) is runtime-gated by `if (!isDebugBuild) return false`, so `"DEBUG-PREVIEW"` / `"debug-preview-"` string literals still survive in R8 release `classes.dex` (1 hit each), though unreachable in release builds.
9. **`KJ-MOD-001` (Info):** **20** production Kotlin files exceed 500 lines (largest: `TransactionHistoryScreen.kt` 918L, `ReportsScreen.kt` 882L, `CartScreen.kt` 850L, `RoomCartRepository.kt` 804L).
10. **`KJ-TMP-001` (Info):** `ReceiptDocument.formattedTimestamp` uses `SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)` with implicit device timezone.
