# Kurt & Jambo Cashier — Master Defect Register

**Last Updated:** 2026-12-20

| ID | Severity | Area | Description | Status |
| --- | --- | --- | --- | --- |
| KJ-BLK-001 | Blocker (External) | Owner Integration | No Kurt & Jambo Owner API, pairing, key, auth, session TTL policy, catalog sync, or tax/rounding contracts exist in the project workspace. | Open (Blocked on handover docs) |
| KJ-BLK-002 | Blocker (External) | Thermal Printing | Target ESC/POS printer model, transport (BT/USB/LAN), and paper width (58mm/80mm) are unspecified. | Open (Blocked on hardware spec) |
| KJ-CFG-001 | Low | Build | `google-services.json` is absent; `google-services` plugin emits non-blocking warning (`MissingGoogleServicesStrategy.WARN`). | Open (Non-blocking) |
| KJ-CFG-002 | Low | Metadata / Gradle | `settings.gradle.kts` `rootProject.name` still reads `"My Application"`. | Open (Optional polish) |
| KJ-CFG-003 | Low | APK Size | Unused template dependencies (`firebase-ai`, `firebase-appcheck-*`) remain enabled in `app/build.gradle.kts`. Review before release build. | Open |
| KJ-TST-001 | Low | Tests | `createComposeRule()` in Batch 1–3 Robolectric tests logs a deprecation warning recommending `v2.createComposeRule`. | Open (Non-blocking) |
| KJ-UI-001 | Low | Icons | `SalesScreen.kt` uses deprecated `Icons.Rounded.TrendingUp`; switch to `Icons.AutoMirrored.Rounded.TrendingUp` in next polish pass. | Open (Non-blocking) |
| KJ-CAT-001 | Resolved | Catalog Hygiene | Sample menu seed & 4 compressed product photos (64 KB total) strictly isolated in `app/src/debug/` with no-op `app/src/release/` provider. | Closed (Batch 3) |
| KJ-SEC-001 | Resolved | API Compat | `java.util.Base64` (API 26+) in `PinHashVerifier` replaced with pure-Kotlin hex encoding for `minSdk 24` compatibility. | Closed (Batch 2) |
| KJ-BLD-001 | Resolved | Compilation | `UNINITIALIZED_ENUM_COMPANION` in `KJDestination.kt` fixed by using literal strings in enum entries. | Closed (Batch 1) |
| KJ-UX-001 | Resolved | Compact Screen | `LoginScreen` vertical padding tightened so inputs and CTA fit comfortably on compact screens and scroll cleanly with IME open. | Closed (Batch 2) |
| KJ-VIS-001 | Info | Verification | No emulator/ADB access exists in the cloud build container; live visual inspection must be performed via the streaming emulator preview. | Noted |
