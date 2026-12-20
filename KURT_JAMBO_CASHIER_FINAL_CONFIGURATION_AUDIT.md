# Kurt & Jambo Cashier — Final Source and Production Configuration Audit (Step 2)

**Date:** 2026-12-20  
**Qualification Stage:** Step 2 — Final Source and Production Configuration Audit  
**Prior Stage:** Batch 0–10 complete; `KJ-FIN-002` Verdict **B (`PASS WITH DOCUMENTED RESTRICTION`)**  
**Step 2 Verdict:** **B. PASS WITH DOCUMENTED RESTRICTIONS**

---

## 1. Application Identity Audit

| Attribute | Current Value | Source | Production Suitability |
| --- | --- | --- | --- |
| `applicationId` | `"com.example"` | `app/build.gradle.kts:16` | **Not suitable for public Play Store release.** Placeholder template ID. Intentionally **not** changed automatically. |
| `namespace` | `"com.example"` | `app/build.gradle.kts:12` | Template namespace referenced across **856 occurrences** in `app/src/main/`, `app/src/debug/`, `app/src/release/`. |
| `rootProject.name` | `"My Application"` | `settings.gradle.kts:25` | Cosmetic template name; does not affect runtime or APK ID. |
| `app_name` | `"Kurt & Jambo Cashier"` | `app/src/main/res/values/strings.xml:2` | Matches `metadata.json` (`"Kurt & Jambo Cashier"`). 20 chars (≤ 30-char Play Store limit, no emojis, no ALL CAPS). |
| `android:theme` | `@style/Theme.MyApplication` | `AndroidManifest.xml:13, 18` & `themes.xml:3` | Cosmetic template style name; functional. |
| `versionCode` | `1` | `app/build.gradle.kts:19` | Valid initial release code. |
| `versionName` | `"1.0"` | `app/build.gradle.kts:20` | Valid initial release name; surfaced via `BuildConfig.VERSION_NAME`. |
| `minSdk` / `targetSdk` / `compileSdk` | `24` / `37` / `37` | `app/build.gradle.kts:13, 17–18` | Android 7.0+ preserved; matches project baseline. |
| Launcher Icon | `@mipmap/ic_launcher` & `@mipmap/ic_launcher_round` | `AndroidManifest.xml:9, 11`, `mipmap-anydpi-v26/ic_launcher.xml` | Custom adaptive icon present. Underlying `res/drawable/kj_launcher_icon_1797758161546.jpg` is **366 KB** in densityless `drawable/` (`IconLocation` lint warning). |
| Debug vs Release `applicationId` | Identical (`"com.example"`) | `app/build.gradle.kts:43–57` | No `applicationIdSuffix ".debug"` configured. Installing debug and release on the same device collides and forces uninstall or signature mismatch error. |
| `BuildConfig` (Release) | `DEBUG = false`, `APPLICATION_ID = "com.example"`, `BUILD_TYPE = "release"`, `VERSION_CODE = 1`, `VERSION_NAME = "1.0"` | `app/build/generated/source/buildConfig/release/com/example/BuildConfig.java` | Clean; zero embedded API keys or secrets. |

### Consequences of Changing `applicationId`

Changing `applicationId` from `"com.example"` to a business-owned identifier (e.g., an official reverse-domain ID supplied by Kurt & Jambo) has the following concrete impacts:

1. **New app identity on Android / Play Store:** Android treats a different `applicationId` as a completely separate application. Existing installations using `"com.example"` **cannot update in place**.
2. **Local data discontinuity:** Room database `kurt_jambo_cashier.db`, `kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`, and `AndroidKeyStore` keys are sandboxed per `applicationId`. Switching IDs starts devices with an empty database and requires fresh sign-in / pairing.
3. **Manifest authorities & permissions:** `com.example.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, `com.example.firebaseinitprovider`, and `com.example.androidx-startup` automatically follow `${applicationId}` during manifest merge (clean).
4. **Google / Firebase / External configs:** Any future `google-services.json`, OAuth client, or Owner pairing registry must match the final chosen `applicationId`.
5. **`namespace` independence:** Keeping `namespace = "com.example"` preserves all 856 Kotlin/R-class references and source directory paths without refactoring risk, while only `applicationId` needs to change once the business provides its official domain identifier.

**Recommendation:** Keep `applicationId = "com.example"` unchanged during this audit. **Before Play Store publication or external pilot rollout**, assign the real Kurt & Jambo-owned `applicationId` (and optionally add `applicationIdSuffix = ".debug"` on the `debug` buildType if side-by-side debug/release installs are desired).

---

## 2. Release Build Configuration Audit

| Setting | Current State | Assessment |
| --- | --- | --- |
| `release.signingConfig` | `signingConfigs.getByName("release")`, reading `KEYSTORE_PATH` env var or `${rootDir}/my-upload-key.jks` (`STORE_PASSWORD`, `KEY_PASSWORD`, `keyAlias = "upload"`) | Properly externalized to env vars; **blocked in this container** because `/app/applet/my-upload-key.jks` is absent (`KJ-CFG-004`). |
| `debug.signingConfig` | `signingConfigs.getByName("debugConfig")` (`debug.keystore`, standard `"android"` dev password) | Debug-only; standard Android debug signing. |
| `release.isMinifyEnabled` | `false` | **Pre-launch gap.** R8 shrinking/obfuscation is disabled, leaving all unused library classes (including ~87.5 MB `material-icons-extended` JAR) unshrunk in DEX. |
| `release.isShrinkResources` | Not set (defaults to `false`) | Cannot be enabled while `isMinifyEnabled = false`. |
| `release.isCrunchPngs` | `false` | Slightly increases PNG resource size; mipmap PNGs total ~210 KB. |
| `proguard-rules.pro` | Default commented template only (`app/proguard-rules.pro`) | Before enabling `isMinifyEnabled = true`, add verified keep rules (e.g., Room/Kotlin/Compose verification and test a shrunk release APK on hardware). |
| `dependenciesInfo` | `includeInApk = false`, `includeInBundle = true` | Good Play Store baseline (keeps dependency metadata out of standalone APK while retaining Play Console info in AAB). |
| `googleServices` | `MissingGoogleServicesStrategy.WARN` | Non-blocking warning; `google-services.json` absent (`KJ-CFG-001`). |
| `secrets` plugin | Reads `.env` / `.env.example` (`.env` absent; `.env.example` contains comments only) | Clean; zero secrets hardcoded or committed. |
| Test dependencies | `junit`, `robolectric`, `espresso`, `compose-ui-test-*` strictly in `testImplementation` / `androidTestImplementation` / `debugImplementation` | **Verified excluded** from release classpath (`releaseRuntimeClasspath`). |
| Debug sample data loaders | `app/src/debug/java/.../CatalogSeedProvider.kt` vs no-op `app/src/release/java/.../CatalogSeedProvider.kt` | **Verified isolated.** `app/src/debug/res/drawable/img_sample_*.jpg` (64 KB) excluded from release (`lintRelease` confirms 4 fewer `UnusedResources` and 4 fewer `IconLocation` warnings). |
| Debug-only manifest activities | `PreviewActivity` & test `ComponentActivity` (in debug merged manifest) | **Verified excluded** from merged release manifest (`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`). |
| Release logging | **0** `Log.*`, `println(`, `printStackTrace(`, `System.out`, or `System.err` calls in `app/src/main/`, `debug/`, or `release/` | **Clean.** |
| Unused `implementation` dependencies | `firebase-ai`, `firebase-appcheck-recaptcha`, `firebase-appcheck-debug`, `retrofit`, `converter-moshi`, `okhttp`, `logging-interceptor`, `moshi-kotlin`, `ui-tooling-preview` | **High-priority pre-launch cleanup** (see `KURT_JAMBO_CASHIER_DEPENDENCY_AND_APK_AUDIT.md`). **Not removed automatically** per audit scope rules. |

---

## 3. Build, Lint & Test Verification Matrix

| Check | Command / Source | Result |
| --- | --- | --- |
| Debug compilation | `:app:compileDebugKotlin` | **PASS** |
| Release Kotlin & Java compilation | `:app:compileReleaseKotlin :app:compileReleaseJavaWithJavac` | **PASS** |
| Release manifest merge | `:app:processReleaseManifest` | **PASS** (139 lines inspected verbatim) |
| Release packaging (`:app:packageRelease`) | Dry-run checked; `/app/applet/my-upload-key.jks` absent | **BLOCKED (`KJ-CFG-004`)** — no fake keystore created |
| Debug Lint | `:app:lintDebug` | **PASS — 0 Errors, 0 Hints, 81 Warnings** (`GradleDependency`: 23, `PluralsCandidate`: 16, `UnusedResources`: 16, `NewerVersionAvailable`: 9, `IconLauncherShape`: 5, `IconLocation`: 5, `UseKtx`: 4, `AndroidGradlePluginVersion`: 2, `RedundantLabel`: 1) |
| Release Lint | `:app:lintRelease` | **PASS — 0 Errors, 0 Hints, 73 Warnings** (`GradleDependency`: 23, `PluralsCandidate`: 16, `UnusedResources`: 12, `NewerVersionAvailable`: 9, `IconLauncherShape`: 5, `UseKtx`: 4, `AndroidGradlePluginVersion`: 2, `RedundantLabel`: 1, `IconLocation`: 1) |
| Unit & Robolectric Tests | Verified latest XML suite (`testDebugUnitTest`, zero `app/src/` changes since run) | **PASS — 132 / 132 passed** across 15 classes (0 failures, 0 errors, 0 skipped) |
| Debug APK size | `app/build/outputs/apk/debug/app-debug.apk` | **27,277,938 bytes** (26,565,451 compressed payload bytes) |
| Physical-device / Emulator QA | No emulator or ADB in container | **BLOCKED (`KJ-VIS-001`)** |
