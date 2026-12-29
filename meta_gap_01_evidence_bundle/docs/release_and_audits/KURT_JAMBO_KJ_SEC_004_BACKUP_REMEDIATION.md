# Kurt & Jambo Cashier — KJ-SEC-004 Backup Security Remediation Report

**Date:** 2026-12-20  
**Stage:** Step 2A — Production Configuration Remediation (Phase 1)  
**Defect ID:** `KJ-SEC-004`  
**Final Status:** **CLOSED (Source, XML, Manifest & Unit-Test Verified; Real-OS Backup/Restore Cycle Pending Hardware QA `KJ-VIS-001`)**

---

## 1. Scope & Sensitive Data Inventory

All persistent storage paths in `app/src/main/` were inspected via source search (`getSharedPreferences`, `Room.databaseBuilder`, `openFileOutput`, `filesDir`, `cacheDir`, `createTempFile`, `KeyStore`):

| Asset | Exact Storage Location / Filename | Sensitivity & Protection | Previous Backup Status | Remediated Status |
| --- | --- | --- | --- | --- |
| Room Database (main) | `domain="database"`, `kurt_jambo_cashier.db` (`KurtJamboDatabase.DATABASE_NAME`) | Operational sales, payments, shifts, staff profiles, carts, catalog, sync outbox | **Exposed** (`allowBackup="true"`, not excluded) | **EXCLUDED** (API 24–30 Auto Backup + API 31+ cloud backup & device transfer) |
| SQLite Write-Ahead Log | `domain="database"`, `kurt_jambo_cashier.db-wal` | Uncheckpointed operational transactions | **Exposed** | **EXCLUDED** (all 3 rule sections) |
| SQLite Shared-Memory Index | `domain="database"`, `kurt_jambo_cashier.db-shm` | WAL shared-memory companion file | **Exposed** | **EXCLUDED** (all 3 rule sections) |
| SQLite Rollback Journal | `domain="database"`, `kurt_jambo_cashier.db-journal` | Rollback journal companion file | **Exposed** | **EXCLUDED** (all 3 rule sections) |
| Cashier Session Prefs | `domain="sharedpref"`, `kj_secure_session_prefs.xml` (`KeystoreSessionStorage.PREFS_NAME`) | AES-256-GCM encrypted session metadata (`MODE_PRIVATE`, no PINs) | Excluded (`KJ-SEC-002`) | **EXCLUDED (Preserved)** |
| Owner Pairing Prefs | `domain="sharedpref"`, `kj_owner_pairing_prefs.xml` (`KeystoreOwnerPairingStorage.PREFS_NAME`) | AES-256-GCM encrypted pairing & connection token (`MODE_PRIVATE`, no PINs) | Excluded (`KJ-SEC-002`) | **EXCLUDED (Preserved)** |
| Encryption Keys | `AndroidKeyStore` (`kj_cashier_session_key_v1`, `kj_owner_pairing_key_v1`) | Hardware/system-managed keystore aliases; never stored in app sandbox files | Not backed up by Android OS | **Not backed up by OS** |

No other `SharedPreferences`, SQLite databases, internal files, or cache files are created by production source code.

---

## 2. Changes Applied

1. **`app/src/main/res/xml/backup_rules.xml`** (Android 7.0–11 / API 24–30 Auto Backup & `adb backup`):
   - Added explicit `<exclude domain="database" ... />` entries for `kurt_jambo_cashier.db`, `kurt_jambo_cashier.db-wal`, `kurt_jambo_cashier.db-shm`, and `kurt_jambo_cashier.db-journal`.
   - Preserved existing `<exclude domain="sharedpref" ... />` entries for `kj_secure_session_prefs.xml` and `kj_owner_pairing_prefs.xml`.
2. **`app/src/main/res/xml/data_extraction_rules.xml`** (Android 12+ / API 31+):
   - Added the same 4 explicit `domain="database"` exclusions to **both** `<cloud-backup>` and `<device-transfer>`.
   - Preserved both `domain="sharedpref"` exclusions in **both** `<cloud-backup>` and `<device-transfer>`.
3. **`app/src/main/AndroidManifest.xml`**:
   - Retained `android:allowBackup="true"` intentionally so unrelated non-sensitive app preferences (if introduced later) are not silently disabled, while both `android:fullBackupContent="@xml/backup_rules"` and `android:dataExtractionRules="@xml/data_extraction_rules"` remain explicitly wired. (Note: on Android 12+, `allowBackup="false"` alone does not disable `<device-transfer>`, so explicit `<device-transfer>` exclusions in `data_extraction_rules.xml` are mandatory regardless.)

---

## 3. Verification Evidence

- **Merged release manifest (`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`):**
  - `android:allowBackup="true"`
  - `android:dataExtractionRules="@xml/data_extraction_rules"`
  - `android:fullBackupContent="@xml/backup_rules"`
- **Merged debug manifest (`app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml`):**
  - Identical backup rule references confirmed.
- **R8 resource shrinker (`app/build/outputs/mapping/release/resources.txt`):**
  - `xml:backup_rules:2131558400 reachable from AndroidManifest.xml`
  - `xml:data_extraction_rules:2131558401 reachable from AndroidManifest.xml`
- **Automated validation (`app/src/test/java/com/example/KJStep2AProductionConfigTest.kt`):**
  - `backupRulesXml_excludesRoomDatabaseAndSensitiveSharedPrefs` — **PASS**
  - `dataExtractionRulesXml_excludesSensitiveFilesInCloudBackupAndDeviceTransfer` — **PASS**
  - `mainManifest_wiresBothBackupAndDataExtractionRules` — **PASS**
  - Enforces exact runtime parity against `KurtJamboDatabase.DATABASE_NAME`, `KeystoreSessionStorage.PREFS_NAME`, and `KeystoreOwnerPairingStorage.PREFS_NAME`.
- **Lint (`:app:lintDebug` and `:app:lintRelease`):** 0 backup or data-extraction warnings/errors.
- **Pending physical-device check (`KJ-VIS-001`):** Actual OS Auto Backup / cloud-backup / device-to-device transfer dry-run must still be performed on physical Android 7.0–11 and Android 12+ hardware (no emulator/ADB in this container).
