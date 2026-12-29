# Kurt & Jambo Cashier — Production Security & Data Isolation Audit (Step 2)

**Date:** 2026-12-20  
**Qualification Stage:** Step 2 — Production Security, Backup, Manifest & Data Isolation Audit  
**Verdict:** **B. PASS WITH DOCUMENTED RESTRICTIONS**

---

## 1. Merged Manifest Security Inspection (Release vs Debug)

Source manifest: `app/src/main/AndroidManifest.xml` (28 lines).  
Merged release manifest inspected verbatim: `app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` (139 lines).

### Permissions (Merged Release Manifest)

| Permission | Declared In | Actually Used By App Source? | Risk / Finding |
| --- | --- | --- | --- |
| `android.permission.INTERNET` | Transitive (`firebase-*` / `recaptcha` / `okhttp`?) | **No** (0 network calls in app source) | Low while no network endpoints exist; unnecessarily expands attack surface until unused template deps are pruned (`KJ-DEP-001`). |
| `android.permission.ACCESS_NETWORK_STATE` | Transitive | **No** | Same as above. |
| `com.google.android.providers.gsf.permission.READ_GSERVICES` | Transitive (Google Play Services / Firebase) | **No** | Same as above. |
| `com.example.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (`signature`) | AndroidX Core | Yes (internal broadcast safety) | Standard modern AndroidX protection; safe. |
| Dangerous runtime permissions (Camera, Storage, Audio, Location, Contacts, SMS, BT) | **None** | **None** | **PASS — Least privilege honored.** |

### Exported Components (Merged Release Manifest)

| Component | Type | `exported` | Guard / Assessment |
| --- | --- | --- | --- |
| `com.example.MainActivity` | Activity | `true` | Required launcher (`MAIN` / `LAUNCHER`). Zero custom deep links or data URI schemes. |
| `androidx.profileinstaller.ProfileInstallReceiver` | Receiver | `true` | Protected by `android:permission="android.permission.DUMP"`. Standard AndroidX component. |
| `ComponentDiscoveryService` (`Firebase*`) | Service | `false` | **Finding (`KJ-DEP-001`):** Registers `com.google.firebase.appcheck.debug.FirebaseAppCheckDebugRegistrar`, `FirebaseAppCheckRecaptchaRegistrar`, and `FirebaseAIRegistrar` in the **release** manifest because `firebase-appcheck-debug` is in `implementation(...)` rather than `debugImplementation(...)`. |
| `GoogleApiActivity` | Activity | `false` | Transitive Play Services component (unused). |
| `FirebaseInitProvider` | Provider | `false` | **Startup overhead:** Runs at `initOrder="100"` on every cold launch despite zero Firebase calls. |
| `androidx.room.MultiInstanceInvalidationService` | Service | `false` | Required by Room. Safe. |
| `androidx.startup.InitializationProvider` | Provider | `false` | Standard AndroidX Startup. Safe. |
| `PlayCoreDialogWrapperActivity` | Activity | `false` | Transitive Play Core component (unused). |
| `PreviewActivity` / `androidx.activity.ComponentActivity` | Activity | Debug only | **Verified excluded** from merged release manifest. |

### Network Security & Cleartext Traffic

- Zero `http://` or `https://` URLs exist in `app/src/main/java/`, `debug/`, or `release/`.
- Zero `HttpURLConnection`, `java.net.URL`, `WebView`, `Retrofit`, or `OkHttp` usages exist in app source.
- No custom `android:networkSecurityConfig` or `android:usesCleartextTraffic` attribute is set (defaults to cleartext blocked on API 28+ via platform default).
- **Pre-launch note:** When Owner API integration (`KJ-BLK-001`) adds HTTPS endpoints, add an explicit `network_security_config.xml` disabling cleartext traffic across **all** API levels including API 24–27 (`minSdk = 24`).

---

## 2. Backup, Cloud Extraction & Keystore Audit

| Asset / Storage | Storage Mechanism | Protection | Cloud Backup / Device Transfer Status |
| --- | --- | --- | --- |
| Cashier Session (`kj_secure_session_prefs.xml`) | `KeystoreSessionStorage` (`SessionStorage.kt:46–161`) | `AndroidKeyStore` AES-256-GCM (128-bit tag), `MODE_PRIVATE`, plaintext `ByteArray` wiped in `finally`, fail-closed `clear()` on error/null decode. Never stores PINs. | **EXCLUDED** in `backup_rules.xml` (`domain="sharedpref"`), `data_extraction_rules.xml` `<cloud-backup>`, and `<device-transfer>`. |
| Owner Pairing & Token (`kj_owner_pairing_prefs.xml`) | `KeystoreOwnerPairingStorage` (`OwnerPairingStorage.kt:61–262`) | `AndroidKeyStore` AES-256-GCM (128-bit tag), `MODE_PRIVATE`, plaintext `ByteArray` wiped in `finally`, fail-closed `clearAll()` on error/null decode. Never stores PINs. | **EXCLUDED** in `backup_rules.xml` (`domain="sharedpref"`), `data_extraction_rules.xml` `<cloud-backup>`, and `<device-transfer>`. |
| Room Database (`kurt_jambo_cashier.db`, `-wal`, `-shm`) | `KurtJamboDatabase` (`KurtJamboDatabase.kt:35, 298`) | App-private SQLite file inside app sandbox. | **NOT EXCLUDED (`KJ-SEC-004`).** Because `android:allowBackup="true"` (`AndroidManifest.xml:6`), local sales history, shifts, staff profiles, catalog, and sync outbox rows can be included in Android Auto Backup / device-to-device transfer. **Requires business-policy decision before launch** (either disable `allowBackup="false"` or exclude `domain="database"`). |
| External Intents | `ReceiptModels.kt:243`, `ReportExportModels.kt:513` | `Intent(Intent.ACTION_SEND)` shares text/CSV explicitly requested by the cashier. No `FileProvider` or broad storage permissions. | User-initiated only; zero PINs/tokens exported. |

---

## 3. Production Data & Debug Isolation Audit

| Isolation Check | Mechanism & Verified Evidence | Status |
| --- | --- | --- |
| Debug quick-access login hidden in release | `LoginScreen.kt:92` & `KJAppShell.kt:277` default `showDebugQuickAccess = BuildConfig.DEBUG`; release `BuildConfig.DEBUG == false`. | **PASS** |
| `DEBUG_PREVIEW` sessions rejected in release | `SessionManager.kt:26, 107, 188` rejects both creation and restoration of `DEBUG_PREVIEW` sessions when `!isDebugBuild`. | **PASS** |
| Preview sales rejected in release finalizer | `SaleFinalizerRepository.kt:66, 135` blocks `isDevelopmentSession && !isDebugBuild`; `MainActivity.kt:71` passes `BuildConfig.DEBUG`. | **PASS** |
| Preview sales blocked from Owner sync | `SaleFinalizerRepository.kt:262`, `SaleDao.kt:335, 433, 452, 526, 561, 605`, and `OwnerSyncEngine.kt:309` permanently exclude `BLOCKED_DEBUG_PREVIEW`. | **PASS** |
| Preview sales excluded from production reports | `ReportingDao.kt:130, 164, 193, 224, 260, 284, 323, 388` strictly enforce `s.syncStatus != 'BLOCKED_DEBUG_PREVIEW'`. | **PASS** |
| Shift isolation between preview and production | `StaffShiftDao.kt:104, 175, 210` enforce `sessionSource` and `BLOCKED_DEBUG_PREVIEW` isolation (`KJ-STF-002` verified closed). | **PASS** |
| Sample catalog & photos excluded from release | `app/src/release/java/.../CatalogSeedProvider.kt` is a complete no-op (`DEBUG_PREVIEW_BUSINESS_ID = ""`, `isDebugSeedSupported = false`). 4 debug JPEGs (`64 KB`) reside strictly in `app/src/debug/res/drawable/`. | **PASS** |
| Release logging hygiene | Zero `Log.*`, `println(`, `printStackTrace(`, `System.out`, or `System.err` calls across all source sets. | **PASS** |
| Secrets / API keys hygiene | Zero hardcoded keys; `.env` absent; `.env.example` contains comments only; release `BuildConfig.java` contains zero secrets. | **PASS** |

**Note on Physical-Device Checks:** Android Keystore hardware-backing behavior (`StrongBox`/TEE), real OS backup/restore cycles, and SAF/Sharesheet intent handling must be confirmed on physical target hardware (`KJ-VIS-001`).
