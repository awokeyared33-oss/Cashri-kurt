# Kurt & Jambo Cashier — Release Configuration Remediation Report (Step 2)

**Date:** 2026-12-20  
**Qualification Stage:** Step 2 — Release Configuration Remediation Decision  
**Production Code / Config Files Modified During Step 2:** **0**

---

## 1. Why Zero Automatic Modifications Were Applied

Step 2 is an audit-first qualification check with strict preservation constraints:

- **`applicationId` / `namespace` (`"com.example"`):** Must not be changed automatically without a genuine Kurt & Jambo business-owned identifier.
- **Signing configurations (`app/build.gradle.kts:27–57`):** Protected platform configuration; upload keystore `/app/applet/my-upload-key.jks` is absent (`KJ-CFG-004`). No fake keystore created.
- **Dependencies (`app/build.gradle.kts:85–144`):** Unused template dependencies (`firebase-*`, `retrofit`, `okhttp`, `moshi`) must be identified without automatic removal; removing `firebase-ai` also interacts with platform metadata (`MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API`).
- **`allowBackup="true"` & Room DB backup policy (`KJ-SEC-004`):** Both sensitive Keystore-encrypted prefs (`kj_secure_session_prefs.xml` and `kj_owner_pairing_prefs.xml`) are already excluded. Whether `kurt_jambo_cashier.db` should be excluded or backed up requires an explicit business data-recovery policy decision.
- **`FinancialEngine.kt`, Room v4 schema/migrations, approved UI, and warnings:** Untouched. Zero lint warnings suppressed.

---

## 2. Prioritized Pre-Launch Remediation Backlog (Actionable, Evidence-Based)

| Priority | ID | Item | Recommended Action (Before Commercial / Play Store Release) |
| --- | --- | --- | --- |
| **P0 (Blocker)** | `KJ-BLK-001` | Owner Integration & Fiscal Policy | Supply authentic Owner API, pairing, auth, RBAC, catalog, tax/rounding, and discount policies; resolve `KJ-FIN-002` + `SaleFinalizerRepository.kt:329–331` before enabling live taxes/discounts. |
| **P0 (Blocker)** | `KJ-CFG-004` | Production Signing Keystore | Provision genuine upload keystore via `KEYSTORE_PATH` / `STORE_PASSWORD` / `KEY_PASSWORD` (or `/app/applet/my-upload-key.jks`) outside source control and verify signed `:app:packageRelease` + `:app:bundleRelease`. |
| **P1 (High)** | `KJ-REL-001` | Production `applicationId` | Replace `applicationId = "com.example"` with the official business-owned reverse-domain ID (keep `namespace = "com.example"` unless doing a planned package rename). Optionally add `applicationIdSuffix = ".debug"` on `debug`. |
| **P1 (High)** | `KJ-DEP-001` | `firebase-appcheck-debug` in Release Manifest | Remove `firebase-appcheck-debug` (or scope to `debugImplementation`) so `FirebaseAppCheckDebugRegistrar` does **not** merge into release builds. |
| **P1 (High)** | `KJ-REL-001` | Enable R8 Minification & Resource Shrinking | Enable `isMinifyEnabled = true` and `isShrinkResources = true` in `release`, add verified ProGuard/R8 rules in `app/proguard-rules.pro`, and test shrunk release APK end-to-end on real hardware (major size win on `material-icons-extended`). |
| **P1 (High)** | `KJ-SEC-004` | Room DB Backup Policy | Confirm whether `kurt_jambo_cashier.db` should be excluded from Auto Backup / cloud backup / device transfer (`allowBackup="false"` or `<exclude domain="database" path="kurt_jambo_cashier.db" />` plus `-wal`/`-shm`). |
| **P2 (Medium)** | `KJ-CFG-003` | Prune Unused Template Dependencies | After confirming platform/Owner API requirements, remove unused `firebase-ai` (eliminates 3.46 MB JAR + `videoplayback.mp4` 206 KB + `hello.wav` 27 KB + `FirebaseInitProvider` startup cost), `firebase-appcheck-recaptcha` (1.49 MB `recaptcha`), `retrofit`/`okhttp`/`moshi`/`logging-interceptor` (if unused), and move `ui-tooling-preview` out of `implementation`. |
| **P2 (Medium)** | `KJ-BLK-002` | Thermal Printer Integration | Obtain printer model, transport, paper width, and protocol; implement and test on real hardware. |
| **P2 (Medium)** | `KJ-VIS-001` | Physical-Device & 2 GB RAM QA | Validate visual polish, TalkBack, font scaling, Keystore encryption, SAF/Sharesheet export, cold startup time, and memory usage on real Android 7.0+ / ~2 GB RAM hardware. |
| **P3 (Low)** | `KJ-REL-001` / `KJ-CFG-002` / `KJ-CFG-001` | Polish Items | Convert/compress `kj_launcher_icon_1797758161546.jpg` (366 KB → WebP in proper density/adaptive resource), update `rootProject.name = "My Application"`, remove redundant `android:label` on `MainActivity`, and decide on `google-services.json`. Add explicit `network_security_config.xml` disabling cleartext on API 24–27 once Owner HTTPS APIs are added. |
