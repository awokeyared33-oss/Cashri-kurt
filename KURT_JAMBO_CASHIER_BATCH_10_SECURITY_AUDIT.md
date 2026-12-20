# Kurt & Jambo Cashier — Batch 10 Security Audit

**Date:** 2026-12-20  
**Scope:** Application-wide security review of authentication, session storage, Android Keystore usage, permissions, database queries, exports, logging, backup rules, and debug/release isolation.

---

## 1. Security Safeguards Verified

| Control | Status | Evidence |
| --- | --- | --- |
| No plaintext PINs / passwords / secrets | **PASS** | `PinHashVerifier` uses salted PBKDF2-HMAC-SHA256 (120,000 iterations), constant-time comparison (`MessageDigest.isEqual`), redacted `toString()`, and buffer zeroing. Zero hardcoded keys, tokens, or `http://`/`https://` endpoints found in `app/src/main/java/`. |
| No sensitive logs | **PASS** | Zero `Log.*`, `println`, or `printStackTrace` calls in `app/src/main/java/`. |
| Android Keystore AES-256-GCM storage | **PASS** | Both `KeystoreSessionStorage` and `KeystoreOwnerPairingStorage` encrypt data with 256-bit AES/GCM/NoPadding keys held in `AndroidKeyStore`. Corrupted ciphertext or invalid JSON triggers fail-closed clearing. |
| Plaintext buffer zeroing & null-decode cleanup (`KJ-SEC-003`) | **PASS (Fixed in Batch 10)** | `KeystoreSessionStorage` now zeroes `payload` / `plainBytes` in `finally` blocks and clears stored prefs if `decodeSession(...)` returns `null`. |
| Backup & device-transfer exclusions (`KJ-SEC-002`) | **PASS (Fixed in Batch 10)** | Both `backup_rules.xml` and `data_extraction_rules.xml` exclude `kj_secure_session_prefs.xml` and `kj_owner_pairing_prefs.xml`. |
| Fail-closed auth, pairing, sync, permissions | **PASS** | `FailClosedOwnerAuthRepository`, `FailClosedOwnerPairingGateway`, `UnavailableOwnerSyncTransport`, `FailClosedPermissionPolicy`, and `CashierAccessGuard` all deny/fail closed when contracts are absent or exceptions occur. |
| Parameterized Room queries & LIKE escaping | **PASS** | All Room DAO queries use bound parameters; transaction search escapes SQLite `LIKE` wildcards with `\`. |
| Cross-business & `DEBUG_PREVIEW` isolation | **PASS** | Verified in `SaleDao`, `ReportingDao`, `StaffShiftDao` (`KJ-STF-002` fixed), `RoomOwnerSyncCoordinator`, and `ReportsViewModel`. |
| Release/debug separation | **PASS** | `app/src/release/.../CatalogSeedProvider.kt` is a no-op with zero sample items or images. `SessionManager` and `RoomSaleRepository` reject `DEBUG_PREVIEW` sessions when `isDebugBuild = false`. |
| Minimal manifest permissions | **PASS** | Zero broad storage (`READ_MEDIA_*`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`), camera, location, or Bluetooth permissions declared. Exports use zero-permission Android SAF `CreateDocument` and native `Intent.ACTION_SEND`. |
| Export hygiene & formula safety | **PASS** | `ReportExportFormatter` exports zero PINs/hashes/tokens and `CsvEscaper` neutralizes spreadsheet formula injection on text cells while keeping numeric columns untouched. |

---

## 2. Residual Security Notes

- `android:allowBackup="true"` remains enabled for general app data (with sensitive Keystore-backed session & pairing XML prefs excluded). Confirm whether business policy requires `allowBackup="false"` completely (or excluding `kurt_jambo_cashier.db`) prior to Play Store launch.
- R8 minification/obfuscation (`isMinifyEnabled = false`) is still disabled in `app/build.gradle.kts` release build type; evaluate enabling R8 with keep rules before commercial distribution.
- Live Owner TLS pinning, OAuth/token rotation, and server-side RBAC remain pending `KJ-BLK-001`.
