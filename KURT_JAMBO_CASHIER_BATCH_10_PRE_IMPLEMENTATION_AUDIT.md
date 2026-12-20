# Kurt & Jambo Cashier — Batch 10 Pre-Implementation Audit

**Date:** 2026-12-20  
**Batch:** Batch 10 (Final Development Batch) — Final Application Audit, Defect Remediation, Security Verification, Performance Optimization & Release Readiness  
**Baseline:** Batch 9 complete (118/118 tests passing, debug APK 27,277,938 bytes, Room v4, release compilation passing, 8 pre-existing lint errors in earlier batches).

---

## 1. Current Application Architecture

- **UI / Presentation:** Single-activity (`MainActivity`) Jetpack Compose app with Material 3, edge-to-edge system bars, Inter/Manrope local fonts, locked 5-tab curved raised circular navigation bar (`Sales`, `Cart`, `Orders`, `Sync`, `Profile`), plus full-screen overlay destinations (`ProductDetails`, `CheckoutEntry`, `Checkout`, `SaleSuccess`, `TransactionDetails`, `Reports`).
- **State Management:** Unidirectional `ViewModel` + `StateFlow` + `collectAsStateWithLifecycle` across Login, Sales, Cart, Checkout, Transaction History, Transaction Details, Sync, Profile, and Reports.
- **Persistence:** Single Room v4 SQLite database (`kurt_jambo_cashier.db`) with explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`) and 11 entities across catalog, cart, sales/payments/outbox, staff profiles, and shifts.
- **Security:** `PinHashVerifier` (PBKDF2-HMAC-SHA256, 120,000 iterations, constant-time compare, char/byte zeroing), `KeystoreSessionStorage` (AES-256-GCM), `KeystoreOwnerPairingStorage` (AES-256-GCM), fail-closed auth/pairing/sync/permission boundaries, and debug-only sample catalog isolation (`app/src/debug/` vs no-op `app/src/release/`).
- **Financial Engine:** Centralized integer minor-unit `FinancialEngine` (`Long` + exact `BigInteger` intermediate multiply/divide, zero `Float`/`Double`), 5 deterministic rounding modes, explicit `TaxConfiguration` (`Unconfigured`, `ZeroTax`, `Configured`).
- **Reporting & Exports:** Centralized Room v4 `ReportingDao` (API 24+ / SQLite 3.9+ safe, zero window functions), DST-safe `Calendar` boundaries, plain Compose `Box` bar chart, bounded pagination, RFC 4180 CSV + formula neutralization + UTF-8 BOM + SAF `CreateDocument` & Sharesheet.

---

## 2. Implemented & Verified Features (Batches 0–9)

| Batch | Module | Status |
| --- | --- | --- |
| 0 | Project Inspection & Audit | Complete |
| 1 | Design System, Fonts, Icon, Raised Nav, App Shell | Complete (Verified) |
| 2 | Curved Login, Auth Boundary & Session Management | Complete + Refined (Verified) |
| 3 | Sales Home, Product Catalog & Debug-Only Photos | Complete (Verified) |
| 4 | Product Details, FinancialEngine & Room v2 Cart | Complete (Verified) |
| 5 | Cash Checkout, Atomic Sale Finalization & Receipts (Room v3) | Complete (Verified) |
| 6 | Transaction History, Filters, Pagination & Details | Complete (Verified) |
| 7 | Owner Pairing Groundwork, Keystore Storage & Sync Outbox | Groundwork Complete / Live Sync Blocked (`KJ-BLK-001`) |
| 8 | Staff Profiles, Protected Operations, Shifts (Room v4) & Profile | Local Groundwork Complete / Live Policies Blocked (`KJ-BLK-001`) |
| 9 | Advanced Reporting, Analytics, Product/Cashier/Shift Reports & Exports | Complete (Offline-First Verified) |

---

## 3. Defects Discovered & Confirmed for Batch 10 Remediation

1. **`KJ-LNT-001` (8 pre-existing Lint Errors — CONFIRMED):**
   - `CartScreen.kt:116–119`: 4× `LocalContextGetResourceValueCall` (`context.getString(...)` inside `LaunchedEffect`).
   - `SalesScreen.kt:120, 125, 129`: 3× `LocalContextGetResourceValueCall` (`context.getString(...)` inside `LaunchedEffect`).
   - `KJAppShell.kt:451`: 1× `UnusedMaterial3ScaffoldPaddingParameter` (`Scaffold { _ ->` ignoring inner padding).
   - Also 1 related warning in `KJProductCard.kt:70` (`LocalContextResourcesRead`) and 4 minor `AutoboxingStateCreation` Hints (`ReportsDialogs.kt:210, 213`; `TransactionHistoryScreen.kt:766, 769`).
2. **`KJ-SEC-002` (Backup Exclusion Gap — NEW, Batch 10):**
   - `app/src/main/res/xml/backup_rules.xml` and `data_extraction_rules.xml` exclude `kj_secure_session_prefs.xml` but **do not exclude `kj_owner_pairing_prefs.xml`**, which holds AES-256-GCM encrypted Owner pairing metadata and optional connection token.
3. **`KJ-SEC-003` (Session Buffer Wiping & Null-Decode Wipe — NEW, Batch 10):**
   - `KeystoreSessionStorage.kt` does not wipe `payload`/`plainBytes` byte arrays in `finally` blocks and does not call `clear()` when `decodeSession(...)` returns `null` (unlike `KeystoreOwnerPairingStorage.kt`).
4. **`KJ-STF-002` (Shift `sessionSource` Isolation — VERIFIED FIXED in Batch 9):**
   - Confirm via dedicated Batch 10 cross-batch regression test that `DEBUG_PREVIEW` shifts sharing `(businessId, cashierId)` cannot pull `OWNER_AUTHENTICATED` sales and vice versa.

---

## 4. Documented Latent Risks & External Blockers (Do NOT Fabricate Fixes)

- **`KJ-BLK-001` (External Blocker):** No genuine Owner API, pairing, authentication, session TTL, staff directory, permission matrix, fiscal/tax, rounding, discount authorization, or cash reconciliation contracts exist.
- **`KJ-BLK-002` (External Blocker):** Target ESC/POS thermal printer model, transport, paper width, and protocol are unspecified.
- **`KJ-CFG-004` (External Blocker):** `/app/applet/my-upload-key.jks` is absent in this container; signed release APK cannot be built here.
- **`KJ-VIS-001` (Environment Limitation):** No Android emulator or physical device / ADB exists in this container; visual layout, TalkBack, and ~2 GB RAM real-device benchmarks cannot be executed here.
- **`KJ-FIN-002` (Latent Edge Case — Documented, Not Modified):** In `FinancialEngine.computeTaxableBase` (lines 445–454), if taxable and discount-eligible line subsets are disjoint, scaling `discountAmountMinor` by `taxableSubtotalMinor / discountEligibleSubtotalMinor` can reduce the taxable base of a non-discount-eligible line. Live tax and discount controls remain blocked behind `TaxConfiguration.Unconfigured` / `DiscountAuthorizationPolicy.Unconfigured` pending `KJ-BLK-001`.
- **`KJ-CFG-001` / `KJ-CFG-002` / `KJ-CFG-003` / `KJ-REL-001`:** Absent `google-services.json` (non-blocking WARN), template `rootProject.name = "My Application"`, unused template deps (`firebase-ai`, `firebase-appcheck-*`, `retrofit`, `okhttp`, `moshi` — zero imports in `app/src/main/java/`), template `applicationId = "com.example"`, and `isMinifyEnabled = false` in release build type.
- **`KJ-PRF-001` (Asset/Query Notes):** `kj_launcher_icon_1797758161546.jpg` is 366 KB (larger than ideal for a 66dp launcher foreground; left untouched to avoid visual alteration without device preview). `StaffAndShiftRepository.observeRecentShiftSummaries` executes one summary query per shift (bounded default `limit = 10`, max `50`).

---

## 5. Exact Batch 10 Remediation Plan

1. Fix all 8 `KJ-LNT-001` errors cleanly in `CartScreen.kt`, `SalesScreen.kt`, and `KJAppShell.kt` (no lint suppressions).
2. Fix `LocalContextResourcesRead` warning in `KJProductCard.kt` if safe and idiomatic, and fix the 4 `AutoboxingStateCreation` Hints (`mutableLongStateOf`) in `ReportsDialogs.kt` and `TransactionHistoryScreen.kt`.
3. Fix `KJ-SEC-002`: exclude `kj_owner_pairing_prefs.xml` in `backup_rules.xml` and `data_extraction_rules.xml`.
4. Fix `KJ-SEC-003`: wipe `payload`/`plainBytes` byte arrays in `finally` blocks and call `clear()` on null decode in `KeystoreSessionStorage.kt`.
5. Add `app/src/test/java/com/example/KJBatch10FinalApplicationRegressionTest.kt` covering cross-batch integrations, migrations from actual v1/v2/v3 SQLite schemas to v4, security boundaries, backup-rule/session hardening, and `KJ-STF-002` / `KJ-FIN-002` regression checks.
6. Run full test suite, `compile_applet`, release compile, and `:app:lintDebug`; inspect exact outputs and APK byte size.
7. Publish all 8 Batch 10 audit & final release readiness reports and update master trackers.
