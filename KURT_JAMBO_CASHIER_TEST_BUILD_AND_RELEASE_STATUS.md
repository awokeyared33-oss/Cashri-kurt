# KURT & JAMBO CASHIER — TEST, BUILD & RELEASE STATUS

**Audit Date:** 2026-12-24
**Environment:** `Linux 4.19.0-gvisor x86_64`, Temurin OpenJDK `21.0.13.1`, Gradle `9.3.1`, AGP `9.1.1`, Kotlin TOML `2.4.21`
**Physical Devices / Emulators:** **0** (`/dev/bus/usb=False`, `/dev/kvm=False`; `/opt/android/sdk/platform-tools/adb` binary exists but no target device is connected)

---

## 1. Freshly Executed Build & Verification Runs (Read-Only)

| Command | Result | Duration | Task Summary |
|---|---|---|---|
| `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac :app:processReleaseManifest :app:assembleDebug :app:minifyReleaseWithR8 :app:testDebugUnitTest --rerun` | **BUILD SUCCESSFUL (exit 0)** | `4m 5s` | 79 actionable tasks: 36 executed, 4 from cache, 39 up-to-date (`testDebugUnitTest --rerun` ran fresh) |
| `./gradlew :app:lintDebug :app:lintRelease` | **BUILD SUCCESSFUL (exit 0)** | `2m 54s` | 48 actionable tasks: 12 executed, 36 up-to-date |

*Note: Release APK/AAB packaging (`assembleRelease` / `bundleRelease`) cannot produce a signed commercial artifact because `${rootDir}/my-upload-key.jks` is missing (`KJ-CFG-004`).*

---

## 2. Automated Test Suite Results (`TEST-*.xml`, Fresh `--rerun`)

**Totals:** **16 test classes | 136 tests | 136 passed | 0 failed | 0 errors | 0 skipped | 39.288s cumulative runtime**

| Test Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| `ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 9.393 |
| `ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001 |
| `KJBatch10FinalApplicationRegressionTest` | 7 | 0 | 0 | 0 | 3.384 |
| `KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 7.551 |
| `KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 3.102 |
| `KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 3.357 |
| `KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.900 |
| `KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.014 |
| `KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 2.083 |
| `KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 2.159 |
| `KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 2.411 |
| `KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 1.334 |
| `KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 1.393 |
| `KJFin002FinancialEdgeCaseAuditTest` | 7 | 0 | 0 | 0 | 0.425 |
| `KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.764 |
| `KJStep2AProductionConfigTest` | 4 | 0 | 0 | 0 | 0.017 |

**Compiler Warning (`KJ-TST-001`):** 10 Robolectric test files emit a deprecation warning for `createComposeRule()` recommending `v2.createComposeRule`.
**Instrumented Tests:** `app/src/androidTest/java/com/example/ExampleInstrumentedTest.kt` exists (template only) — **not executed** (no emulator/device).

---

## 3. Android Lint Results (Fresh XML Breakdown)

### Debug Lint (`app/build/reports/lint-results-debug.xml`)
- **0 Errors, 0 Fatals, 0 Hints, 78 Warnings**
- Breakdown: `GradleDependency` (20), `PluralsCandidate` (16), `UnusedResources` (16), `NewerVersionAvailable` (9), `IconLauncherShape` (5), `IconLocation` (5 — includes 4 debug sample images + launcher JPG), `UseKtx` (4), `AndroidGradlePluginVersion` (2), `RedundantLabel` (1).

### Release Lint (`app/build/reports/lint-results-release.xml`)
- **0 Errors, 0 Fatals, 0 Hints, 71 Warnings**
- Breakdown: `GradleDependency` (22), `PluralsCandidate` (16), `UnusedResources` (12 — 11 `R.color.kj_*` in `colors.xml` + `R.string.label_currency_etb`), `NewerVersionAvailable` (8), `IconLauncherShape` (5), `UseKtx` (4), `AndroidGradlePluginVersion` (2), `IconLocation` (1 — `res/drawable/kj_launcher_icon_1797758161546.jpg`), `RedundantLabel` (1 — `AndroidManifest.xml:17`).

---

## 4. Artifact Inventory, Size Analysis & Exact SHA-256 Hashes

| Artifact Path | Size (Bytes) | Exact SHA-256 | Notes |
|---|---:|---|---|
| `app/build/outputs/apk/debug/app-debug.apk` | 21,028,915 | `8b6e96e33d23da150e9b35d4363a4e2e32808204c61da4818b7e5c4fce147bd6` | 177 zip entries; 18 dex files (64,692,924 B uncomp / 19,513,562 B comp); `res/` comp 712,512 B; `raw = []` |
| `app/build/intermediates/dex/release/minifyReleaseWithR8/classes.dex` | 3,042,096 | `5a4f5de071c25bc01dd9aeead7105f83364a4c05597a135e7633dd54a546be93` | 1,534,155 B zlib-6 compressed (vs ~19.5 MB debug dex!) |
| `app/build/intermediates/shrunk_resources_proto_format/release/minifyReleaseWithR8/shrunk-resources-proto-format-release.ap_` | 678,628 | `3d7c1b8ceb9777c411bef99662c88d653a98b6b36f75aaa357358afe9abee398` | 22 entries; `raw = []` |
| `app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` | 3,450 | `aaac75d9baaeaf3bcd03a37415f193bd2c16bf28f7978d9374d4f47d1c4fb1ee` | 88 lines; zero Firebase; zero network/storage perms |
| `app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt` | 42,488,830 | `7ad66f1855f29fb5c6bb9de2f2cc18a32458e783f43a7548b670f40958bc8d85` | R8 deobfuscation mapping emitted under `intermediates/` |
| `app/build/outputs/mapping/release/resources.txt` | 73,153 | `9bb79e3c27efa138f6b7d7f90d9894d064dbb99fbfaeafe838e280a837f25f01` | R8 resource shrinking report |
| `app/build/outputs/mapping/release/seeds.txt` | 95,472 | `8163e091ac9dee3bfae82f95d028e0a129cee3f429ca43ceccbed24ce29e57ea` | R8 keep seeds |
| `app/build/outputs/mapping/release/usage.txt` | 4,601,681 | `f62ddfa711dbf4fc74f516bfccf15d9cabfbadf0e27b5ce90a3c1320963cb658` | Dead code removed by R8 |
| `app/build/outputs/mapping/release/mapping.prt` | 4,322,949 | `4a67ea7251630eee57aafef5f5d6411777e6e12031a6c1c3f1ff900f69e79704` | Compact R8 mapping proto |
| `debug.keystore` | 2,650 | `cf4ab5bc78f36aee943647711c00c6493b6adeab1468d08221efe9797a6920fe0` | Intact, unmodified |
| `debug.keystore.base64` | 3,536 | `c79c367d8a72ee8fa9fc804db5ecb9fde11f2e65de3cd624f974cb69d2085943` | Intact, unmodified |

**Missing Commercial Release Files:**
- `my-upload-key.jks` (`KJ-CFG-004` — release signing keystore missing)
- `app/build/outputs/apk/release/` (no signed release APK)
- `app/build/outputs/bundle/release/` (no signed release AAB)
- `google-services.json` / `app/google-services.json` (`KJ-CFG-001` — unused while Firebase deps are commented out)

---

## 5. R8 Release Bytecode Inspection (`classes.dex`, 3,042,096 B)

| String Pattern | Hit Count in Release `classes.dex` | Meaning |
|---|---:|---|
| `firebase` | **0** | Completely stripped/excluded |
| `FirebaseAppCheck` | **0** | Debug App Check leak eliminated (`KJ-DEP-001`) |
| `FirebaseInitProvider` | **0** | Eliminated |
| `Retrofit` / `okhttp` / `moshi` | **0 / 0 / 0** | Completely excluded (`KJ-CFG-003`) |
| `CatalogSeedProvider` | **0** | Release stub inlined/eliminated |
| `UnavailableOwnerSyncTransport` / `FailClosedOwnerPairingGateway` | **0 / 0** | Class names obfuscated by R8 (fail-closed behavior preserved) |
| `DEBUG-PREVIEW` / `debug-preview` | **1 / 1** | **New (`KJ-SEC-006`):** Literal survives inside `SessionManager.startDebugPreviewSession()`, runtime-guarded by `if (!isDebugBuild) return false` |

---

## 6. Commercial Release Verdict

**NOT READY FOR COMMERCIAL RELEASE.** Remaining hard release blockers:
1. Final production `applicationId` not approved (`com.example` currently — `KJ-REL-001`).
2. Release signing keystore (`my-upload-key.jks`) absent (`KJ-CFG-004`).
3. No signed release APK/AAB verified on physical Android 7.0+ and ~2 GB RAM hardware (`KJ-VIS-001`).
4. Owner integration contracts (`C01–C13`) and live transport unimplemented (`KJ-BLK-001`).
5. Printer hardware specification absent (`KJ-BLK-002`).
