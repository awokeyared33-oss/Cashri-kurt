# KURT & JAMBO CASHIER — PHASE A TEST & BUILD VERIFICATION REPORT

**Verification Date:** 2026-12-24
**Environment:** `Linux 4.19.0-gvisor x86_64`, JDK `21.0.13.1`, Gradle `9.3.1`, AGP `9.1.1`, Kotlin TOML `2.4.21`, KSP `2.3.14`
**Physical Devices:** 0 connected (`/dev/bus/usb=False`, `/dev/kvm=False`)

---

## 1. Exact Verification Commands & Exit Codes

| Command | Result | Duration |
|---|---|---|
| `./gradlew :app:kspDebugKotlin` *(v4 schema export baseline)* | **BUILD SUCCESSFUL (exit 0)** | `15s` |
| `./gradlew :app:assembleDebug :app:compileReleaseKotlin :app:minifyReleaseWithR8 :app:testDebugUnitTest --rerun :app:lintDebug :app:lintRelease` *(final pass after updating `KJBatch5`/`KJBatch8` migration tests to v5)* | **Compile, APK, R8, `lintDebug`, `lintRelease`: PASS** *(1 legacy `assertEquals(4, rawCheck.version)` caught & updated to `5`)* | `53s` |
| `./gradlew :app:testDebugUnitTest --rerun` *(final full test pass)* | **BUILD SUCCESSFUL (exit 0)** | `42s` |

---

## 2. Full Test Suite Results (`TEST-*.xml`, Final Run)

**Totals:** **17 classes | 146 tests | 146 passed | 0 failed | 0 errors | 0 skipped | 30.511s** *(+10 new Phase A tests vs 136 baseline)*

| Test Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| `ExampleRobolectricTest` | 1 | 0 | 0 | 0 | 0.029 |
| `ExampleUnitTest` | 1 | 0 | 0 | 0 | 0.001 |
| `KJBatch10FinalApplicationRegressionTest` | 7 | 0 | 0 | 0 | 1.017 |
| `KJBatch1NavigationTest` | 3 | 0 | 0 | 0 | 2.014 |
| `KJBatch2AuthAndLoginTest` | 8 | 0 | 0 | 0 | 2.052 |
| `KJBatch3SalesCatalogTest` | 12 | 0 | 0 | 0 | 2.186 |
| `KJBatch4CartAndUiTest` | 10 | 0 | 0 | 0 | 1.195 |
| `KJBatch4FinancialEngineTest` | 14 | 0 | 0 | 0 | 0.020 |
| `KJBatch5PaymentAndSaleTest` | 14 | 0 | 0 | 0 | 1.698 |
| `KJBatch6TransactionHistoryTest` | 12 | 0 | 0 | 0 | 1.351 |
| `KJBatch7OwnerSyncAndPairingTest` | 17 | 0 | 0 | 0 | 1.659 |
| `KJBatch8StaffAndShiftOperationsTest` | 12 | 0 | 0 | 0 | 15.090 |
| `KJBatch9ReportingAndAnalyticsTest` | 10 | 0 | 0 | 0 | 0.923 |
| `KJFin002FinancialEdgeCaseAuditTest` | 7 | 0 | 0 | 0 | 0.243 |
| `KJLoginPanelProportionTest` | 4 | 0 | 0 | 0 | 0.451 |
| `KJPhaseAHardeningTest` *(NEW)* | 10 | 0 | 0 | 0 | 0.547 |
| `KJStep2AProductionConfigTest` | 4 | 0 | 0 | 0 | 0.035 |

---

## 3. Android Lint Results

- **Debug Lint:** **0 errors, 81 warnings** (`AndroidGradlePluginVersion`: 2, `GradleDependency`: 23, `IconLauncherShape`: 5, `IconLocation`: 5, `NewerVersionAvailable`: 9, `PluralsCandidate`: 16, `RedundantLabel`: 1, `UnusedResources`: 16, `UseKtx`: 4).
- **Release Lint:** **0 errors, 72 warnings** (`AndroidGradlePluginVersion`: 2, `GradleDependency`: 23, `IconLauncherShape`: 5, `IconLocation`: 1, `NewerVersionAvailable`: 8, `PluralsCandidate`: 16, `RedundantLabel`: 1, `UnusedResources`: 12, `UseKtx`: 4).

---

## 4. Exact Artifact & Schema Hashes

| Artifact / Schema | Size (Bytes) | Exact SHA-256 | Baseline Delta |
|---|---:|---|---|
| `app/schemas/com.example.data.local.KurtJamboDatabase/4.json` | 41,003 | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` | NEW (authentic v4 export) |
| `app/schemas/com.example.data.local.KurtJamboDatabase/5.json` | 41,241 | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` | NEW (authentic v5 export) |
| `app/build/outputs/apk/debug/app-debug.apk` | 21,255,214 | `1d49e86740227a622fae8d859a146d7b1fd10bf4e7e5057facfe6e255e5a4e18` | +226,299 B vs 21,028,915 B |
| `app/build/intermediates/dex/release/minifyReleaseWithR8/classes.dex` | 3,051,116 | `e85ccb6d8c33c8c8d1cf5d5bff2ce457447ada7c0f2140dfa556b4bfe6cba04e` | **+9,020 B (+0.3%)** vs 3,042,096 B |
| `app/build/intermediates/shrunk_resources_proto_format/release/minifyReleaseWithR8/shrunk-resources-proto-format-release.ap_` | 678,628 | `3d7c1b8ceb9777c411bef99662c88d653a98b6b36f75aaa357358afe9abee398` | **0 B change** |
| `app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` | 3,450 | `aaac75d9baaeaf3bcd03a37415f193bd2c16bf28f7978d9374d4f47d1c4fb1ee` | **0 B change** (no new perms) |
| `app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt` | 42,555,832 | `4b7666337d3ea8352a67f38b37e893a8866c7bfff7363d159b83dd9ba4ac09bb` | Updated for Phase A |

**Signed release APK/AAB:** Not generated (`my-upload-key.jks` missing — `KJ-CFG-004`).
**Physical device qualification:** Not executed (`KJ-VIS-001` — no device/emulator).
