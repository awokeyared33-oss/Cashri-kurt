# Kurt & Jambo Cashier — Step 3 Security, Backup & Minified Release Device QA

**Date:** 2026-12-20  
**Stage:** Step 3 — Physical Android Device Qualification  
**Device-Level Security & R8 Runtime Verdict:** **BLOCKED (`KJ-VIS-001` & `KJ-CFG-004`)**

---

## 1. Source/Artifact-Level Verification vs Physical-OS Testing

*Strictly distinguishing verified container checks from unverified physical Android OS behavior:*

| Control | Source / Build-Artifact Verification (Verified) | Physical Android OS / Device Test |
| --- | --- | --- |
| Encrypted preferences (`kj_secure_session_prefs.xml`, `kj_owner_pairing_prefs.xml`) | **PASS** — `AndroidKeyStore` AES-256-GCM (128-bit tag), `MODE_PRIVATE`, plaintext buffer wiping in `finally`, fail-closed clear on error/null decode | **BLOCKED (`KJ-VIS-001`)** — hardware TEE/`StrongBox` key storage & reboot persistence unverified |
| No plaintext PINs / secrets / logs | **PASS** — `0` `Log.*`, `println(`, `printStackTrace(`, `System.out`, `System.err`, hardcoded keys, or HTTP/HTTPS URLs across `main`/`debug`/`release` | **BLOCKED (`KJ-VIS-001`)** — runtime `logcat` inspection unavailable |
| Debug preview isolation in release | **PASS** — `3` `!isDebugBuild` enforcement gates; `release/CatalogSeedProvider.kt` no-op; `BLOCKED_DEBUG_PREVIEW` excluded from sync, shifts, and reports | **BLOCKED (`KJ-VIS-001`)** — live release install unavailable |
| Database & preference backup exclusions (`KJ-SEC-004`) | **PASS** — `backup_rules.xml` & `data_extraction_rules.xml` (`<cloud-backup>` and `<device-transfer>`) explicitly exclude `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal`, `kj_secure_session_prefs.xml`, and `kj_owner_pairing_prefs.xml`; R8 `resources.txt` confirms both XMLs kept; `KJStep2AProductionConfigTest` PASS | **BLOCKED (`KJ-VIS-001`)** — actual OS Auto Backup, cloud restore, and device-to-device transfer dry-runs **not** executed |
| Exported components & least-privilege manifest | **PASS** — Release manifest is **88 lines / 3,450 B**: only `MainActivity` (`LAUNCHER`) and `ProfileInstallReceiver` (`android.permission.DUMP`) exported; zero dangerous runtime permissions; zero `INTERNET`/`ACCESS_NETWORK_STATE`/`READ_GSERVICES` | **BLOCKED (`KJ-VIS-001`)** — live intent-spoofing / runtime package inspection unavailable |
| No debug Firebase App Check in release (`KJ-DEP-001`) | **PASS** — `0` `Firebase` entries in merged release manifest, merged debug manifest, `releaseRuntimeClasspath`, and R8 `seeds.txt`/`configuration.txt`/`usage.txt` | **N/A** (artifact absence definitively proven) |

---

## 2. Minified Release (R8) Runtime Testing

| Check | Status | Detail |
| --- | --- | --- |
| R8 compilation & shrinking (`:app:minifyReleaseWithR8`) | **PASS** (build-time only) | Single `classes.dex` (**3,042,096 B** uncomp / **1,534,155 B** zlib-6 comp); shrunk resources **678,628 B** |
| Signed/unsigned release APK artifact (`app/build/outputs/apk/release/`) | **ABSENT (`KJ-CFG-004`)** | `/app/applet/my-upload-key.jks` absent; signing config intentionally untouched; zero fake keystore created |
| Physical-device install & R8 runtime smoke test (all screens, Room CRUD/migration, Keystore encryption, enum serialization, sale persistence, receipt generation, crash check) | **BLOCKED (`KJ-VIS-001` & `KJ-CFG-004`)** | **R8 runtime verification is NOT claimed based on compilation alone.** |

**Required Next Action:** Supply genuine release upload keystore (`KJ-CFG-004`), assign official business-owned `applicationId` (`KJ-REL-001`), build signed minified release APK/AAB, and execute the full R8 smoke test and OS backup/restore cycle on physical hardware.
