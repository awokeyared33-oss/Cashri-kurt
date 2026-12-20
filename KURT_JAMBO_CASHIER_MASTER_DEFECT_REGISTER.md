# Kurt & Jambo Cashier — Master Defect Register

**Last Updated:** 2026-12-20

| ID | Severity | Area | Description | Status |
| --- | --- | --- | --- | --- |
| KJ-BLK-001 | Blocker (External) | Owner Integration | No Kurt & Jambo Owner API, pairing, key, auth, session TTL policy, catalog sync, modifier schema, discount authorization policy, or tax/rounding contracts exist in the project workspace. | Open (Blocked on handover docs) |
| KJ-BLK-002 | Blocker (External) | Thermal Printing | Target ESC/POS printer model, transport (BT/USB/LAN), and paper width (58mm/80mm) are unspecified. | Open (Blocked on hardware spec) |
| KJ-CFG-001 | Low | Build | `google-services.json` is absent; `google-services` plugin emits non-blocking warning (`MissingGoogleServicesStrategy.WARN`). | Open (Non-blocking) |
| KJ-CFG-002 | Low | Metadata / Gradle | `settings.gradle.kts` `rootProject.name` still reads `"My Application"`. | Open (Optional polish) |
| KJ-CFG-003 | Low | APK Size | Unused template dependencies (`firebase-ai`, `firebase-appcheck-*`) remain enabled in `app/build.gradle.kts`. Review before release build. | Open |
| KJ-TST-001 | Low | Tests | `createComposeRule()` in Batch 1–8 Robolectric tests logs a deprecation warning recommending `v2.createComposeRule`. | Open (Non-blocking) |
| KJ-LNT-001 | Low | Lint | `:app:lintDebug` reports 8 pre-existing errors in earlier batches (`CartScreen.kt` 4x, `SalesScreen.kt` 3x `LocalContextGetResourceValueCall`, `KJAppShell.kt` unused `Scaffold` padding), 79 warnings, 2 hints. Zero errors and zero warnings in Batch 8 files (`NO_BATCH8_LINT_FINDINGS`). | Open (Batch 9 polish) |
| KJ-STF-001 | Info | Staff & Shifts | Local staff identity (`staff_profiles`), offline-first shifts (`cashier_shifts`), fail-closed `ProtectedOperation` boundary (all 9 ops denied), safe cashier switching, and upgraded `ProfileScreen` are complete; live Owner staff directory, role/permission matrix, PIN overrides, and shift cash reconciliation remain disabled pending `KJ-BLK-001`. | Open (Guarded by design) |
| KJ-SYNC-001 | Info | Sync Groundwork | Local fail-closed pairing/sync interfaces, Keystore AES-256-GCM storage, Room v3 outbox engine, mutex/recovery/backoff, and Sync tab UI are complete; live network transport remains disabled behind `UnavailableOwnerSyncTransport` until `KJ-BLK-001` is resolved. | Open (Guarded by design) |
| KJ-CFG-004 | Info | Release Packaging | `:app:packageRelease` cannot sign in this container because `/app/applet/my-upload-key.jks` is not present (`compileReleaseKotlin`, `compileReleaseJavaWithJavac`, dexing, and `lintVitalRelease` pass). | Open (External signing key) |
| KJ-SUM-001 | Resolved | Sales Summary | `RoomSalesSummaryRepository` updated with optional `saleDao` parameter (wired in `MainActivity.kt`) to query authoritative finalized sales excluding drafts, failed persistence, and `BLOCKED_DEBUG_PREVIEW` records. | Closed (Batch 6) |
| KJ-UI-001 | Resolved | Icons | `SalesScreen.kt` updated from deprecated `Icons.Rounded.TrendingUp` to `Icons.AutoMirrored.Rounded.TrendingUp`. | Closed (Batch 4) |
| KJ-UI-002 | Resolved | Icons | `CheckoutScreen.kt` and `SaleSuccessScreen.kt` updated from deprecated `Icons.Rounded.ReceiptLong` to `Icons.AutoMirrored.Rounded.ReceiptLong`. | Closed (Batch 5) |
| KJ-PAY-001 | Info | Payments | Card, Bank Transfer, Mobile Money, and Credit remain honestly disabled behind `FailClosedExternalPaymentGateway` until verified provider/Owner contracts exist. | Open (Guarded by design) |
| KJ-FIN-001 | Info | Financial Config | Final sale commitment intentionally remains blocked while `TaxConfiguration.Unconfigured` is active until Owner tax/rounding contracts are supplied. | Open (Guarded by design) |
| KJ-CAT-001 | Resolved | Catalog Hygiene | Sample menu seed & 4 compressed product photos (64 KB total) strictly isolated in `app/src/debug/` with no-op `app/src/release/` provider. | Closed (Batch 3) |
| KJ-SEC-001 | Resolved | API Compat | `java.util.Base64` (API 26+) in `PinHashVerifier` replaced with pure-Kotlin hex encoding for `minSdk 24` compatibility. | Closed (Batch 2) |
| KJ-BLD-001 | Resolved | Compilation | `UNINITIALIZED_ENUM_COMPANION` in `KJDestination.kt` fixed by using literal strings in enum entries. | Closed (Batch 1) |
| KJ-UX-001 | Resolved | Compact Screen | `LoginScreen` vertical padding tightened so inputs and CTA fit comfortably on compact screens and scroll cleanly with IME open. | Closed (Batch 2) |
| KJ-VIS-001 | Info | Verification | No emulator/ADB access exists in the cloud build container; live visual inspection must be performed via the streaming emulator preview. | Noted |
