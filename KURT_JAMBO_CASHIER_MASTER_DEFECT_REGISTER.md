# Kurt & Jambo Cashier — Master Defect Register

**Last Updated:** 2026-12-20

| ID | Severity | Area | Description | Status |
| --- | --- | --- | --- | --- |
| KJ-BLK-001 | Blocker (External) | Owner Integration | No Kurt & Jambo Owner API, pairing, key, auth, session TTL policy, catalog sync, modifier schema, discount authorization policy, or tax/rounding contracts exist in the project workspace. | Open (Blocked on handover docs) |
| KJ-BLK-002 | Blocker (External) | Thermal Printing | Target ESC/POS printer model, transport (BT/USB/LAN), and paper width (58mm/80mm) are unspecified. | Open (Blocked on hardware spec) |
| KJ-CFG-001 | Low | Build | `google-services.json` is absent; `google-services` plugin emits non-blocking warning (`MissingGoogleServicesStrategy.WARN`). | Open (Non-blocking) |
| KJ-CFG-002 | Low | Metadata / Gradle | `settings.gradle.kts` `rootProject.name` still reads `"My Application"`. | Open (Optional polish) |
| KJ-CFG-003 | Low | APK Size | Unused template dependencies (`firebase-ai`, `firebase-appcheck-*`) remain enabled in `app/build.gradle.kts`. Review before release build. | Open |
| KJ-TST-001 | Low | Tests | `createComposeRule()` in Batch 1–5 Robolectric tests logs a deprecation warning recommending `v2.createComposeRule`. | Open (Non-blocking) |
| KJ-UI-001 | Resolved | Icons | `SalesScreen.kt` updated from deprecated `Icons.Rounded.TrendingUp` to `Icons.AutoMirrored.Rounded.TrendingUp`. | Closed (Batch 4) |
| KJ-UI-002 | Resolved | Icons | `CheckoutScreen.kt` and `SaleSuccessScreen.kt` updated from deprecated `Icons.Rounded.ReceiptLong` to `Icons.AutoMirrored.Rounded.ReceiptLong`. | Closed (Batch 5) |
| KJ-PAY-001 | Info | Payments | Card, Bank Transfer, Mobile Money, and Credit remain honestly disabled behind `FailClosedExternalPaymentGateway` until verified provider/Owner contracts exist. | Open (Guarded by design) |
| KJ-FIN-001 | Info | Financial Config | Final sale commitment intentionally remains blocked while `TaxConfiguration.Unconfigured` is active until Owner tax/rounding contracts are supplied. | Open (Guarded by design) |
| KJ-CAT-001 | Resolved | Catalog Hygiene | Sample menu seed & 4 compressed product photos (64 KB total) strictly isolated in `app/src/debug/` with no-op `app/src/release/` provider. | Closed (Batch 3) |
| KJ-SEC-001 | Resolved | API Compat | `java.util.Base64` (API 26+) in `PinHashVerifier` replaced with pure-Kotlin hex encoding for `minSdk 24` compatibility. | Closed (Batch 2) |
| KJ-BLD-001 | Resolved | Compilation | `UNINITIALIZED_ENUM_COMPANION` in `KJDestination.kt` fixed by using literal strings in enum entries. | Closed (Batch 1) |
| KJ-UX-001 | Resolved | Compact Screen | `LoginScreen` vertical padding tightened so inputs and CTA fit comfortably on compact screens and scroll cleanly with IME open. | Closed (Batch 2) |
| KJ-VIS-001 | Info | Verification | No emulator/ADB access exists in the cloud build container; live visual inspection must be performed via the streaming emulator preview. | Noted |
