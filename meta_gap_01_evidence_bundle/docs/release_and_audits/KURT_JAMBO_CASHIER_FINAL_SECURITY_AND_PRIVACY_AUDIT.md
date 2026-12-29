# Kurt & Jambo Cashier — Final Security & Privacy Audit

**Date:** 2026-12-20  
**Scope:** Independent source, manifest, cryptographic storage, backup, logging, dependency, and R8 configuration review.

---

## 1. Security Control Verification Matrix

| Security Domain | Source Evidence | Status |
| --- | --- | --- |
| Keystore & AES-256-GCM Storage | `SessionStorage.kt`, `OwnerPairingStorage.kt`: `AndroidKeyStore`, `AES/GCM/NoPadding`, 256-bit key, 128-bit GCM tag, `MODE_PRIVATE`, plaintext `ByteArray` wiped in `finally`, fail-closed `clear()` on error/null decode. | **PASS (source)**; TEE/`StrongBox` hardware check in `KJ-VIS-001` |
| PIN Hashing & Memory Clearing | `PinHashVerifier.kt`: salted `PBKDF2WithHmacSHA256` (120,000 iterations, 16-byte `SecureRandom` salt, 256-bit key), API 24+ hex codec (`KJ-SEC-001`), constant-time `MessageDigest.isEqual`, `pin.fill('\u0000')`, `derived.fill(0)`, `spec.clearPassword()`, redacted `toString()`. `SessionManager.kt:80, 177` clears PIN buffers in `finally`. | **PASS** |
| Session Validation & Expiry | `SessionManager.kt`: rejects blank IDs, `DEBUG_PREVIEW` when `!isDebugBuild`, missing `businessId` on `OWNER_AUTHENTICATED`, and expired timestamps on restore/resume/sign-in/switch. `switchCashier` logs out first (fail-closed). | **PASS** |
| RBAC / Privileged Operations | `StaffAndAccessModels.kt`: all 9 `ProtectedOperation` entries denied by `FailClosedPermissionPolicy`; `CashierAccessGuard` catches exceptions and denies fail-closed. | **PASS** |
| Release Logging & Secrets | Fresh grep across `main`/`debug`/`release`: **0** `Log.*`, **0** `println(`, **0** `printStackTrace(`, **0** `System.out`/`System.err`, **0** hardcoded keys, **0** HTTP/HTTPS URLs (only XML namespaces). `.env.example` contains comments only. | **PASS** |
| Debug/Release Isolation | `release/CatalogSeedProvider.kt` no-op; debug sample JPEGs excluded from release; `BLOCKED_DEBUG_PREVIEW` blocked in `SaleFinalizerRepository`, `SaleDao`, `OwnerSyncEngine`, `StaffShiftDao`, and `ReportingDao`. | **PASS** |
| SQL Injection & Escaping | Parameterized Room queries everywhere; `sanitizeAndEscapeLike` escapes wildcard characters; `0` raw SQL string concatenations. | **PASS** |
| Backup & Device Transfer | `backup_rules.xml` & `data_extraction_rules.xml` exclude `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal`, `kj_secure_session_prefs.xml`, and `kj_owner_pairing_prefs.xml` across API 24–30 and API 31+ (`cloud-backup` & `device-transfer`). Both XMLs retained by R8. | **PASS (source/XML)**; OS dry-run in `KJ-VIS-001` |
| Merged Release Manifest | **88 lines / 3,450 B**: only `MainActivity` (`LAUNCHER`) and `ProfileInstallReceiver` (`android.permission.DUMP`) exported. Zero dangerous runtime permissions. Zero `INTERNET`/`ACCESS_NETWORK_STATE`/`READ_GSERVICES`. Zero Firebase/debug components. | **PASS** |
| Network Security | Zero network clients or endpoints active today. **Future note:** add explicit `network_security_config.xml` disabling cleartext on API 24–27 when Owner HTTPS APIs (`KJ-BLK-001`) are wired. | **PASS (offline)** |

---

## 2. Historical Security & Config Defect Recheck

| Defect ID | Current Verified Status | Evidence |
| --- | --- | --- |
| **`KJ-DEP-001`** | **CLOSED** | `firebase-appcheck-debug` commented out; `0` Firebase entries in release manifest, `releaseRuntimeClasspath`, and R8 outputs. |
| **`KJ-CFG-003`** | **CLOSED** | Unused Firebase/networking/tooling deps commented out; `res/raw/videoplayback.mp4` & `hello.wav` gone; clean debug APK **21,028,915 B**. |
| **`KJ-SEC-002`** | **CLOSED** | `kj_owner_pairing_prefs.xml` excluded across all backup/transfer rules. |
| **`KJ-SEC-003`** | **CLOSED** | `KeystoreSessionStorage` wipes plaintext buffers in `finally` and clears prefs on null JSON decode. |
| **`KJ-SEC-004`** | **CLOSED (OS dry-run pending `KJ-VIS-001`)** | `kurt_jambo_cashier.db`, `-wal`, `-shm`, `-journal` excluded in `backup_rules.xml` and `data_extraction_rules.xml`. |
| **`KJ-REL-001`** | **PARTIALLY RESOLVED / OPEN** | R8 & resource shrinking enabled and build-verified (`classes.dex`: 3,042,096 B uncomp / 1,534,155 B zlib-6 comp); `applicationId = "com.example"`, launcher JPEG compression, and minified runtime smoke test remain open before commercial release. |

*No `logcat`, TEE hardware-backing, or live OS backup/restore claims are made — all remain tracked under `KJ-VIS-001`.*
