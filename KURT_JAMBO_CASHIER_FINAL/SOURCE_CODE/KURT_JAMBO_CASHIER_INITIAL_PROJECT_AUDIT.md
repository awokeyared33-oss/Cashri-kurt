# Kurt & Jambo Cashier — Initial Project Audit (Batch 0)

**Date:** 2026-12-20  
**Scope:** Full inspection of the existing Android Cashier project, build configuration, dependencies, integration documentation, and approved visual design specification.  
**Status:** Batch 0 Complete — Ready to proceed to Batch 1 (Design System & App Foundation). No destructive rewrite performed.

---

## 1. Existing Project Profile & Technical Inventory

| Attribute | Current Value | Notes |
| --- | --- | --- |
| **Language** | Kotlin | AGP 9.1.1 built-in Kotlin support (`kotlin = "2.4.21"`) |
| **Android Gradle Plugin (AGP)** | `9.1.1` | Gradle wrapper `9.3.1-bin.zip` |
| **Compose** | Jetpack Compose BOM `2026.06.01` | Material 3, Material Icons Core & Extended enabled |
| **KSP** | `2.3.14` | Wired for Room & Moshi codegen |
| **SDK Levels** | `minSdk = 24` (Android 7.0), `compileSdk = 37`, `targetSdk = 37` | Exceeds Android 10 (API 29) target; Robolectric pinned to `sdk=36` |
| **Application ID** | `com.example` | Preserved per project protection rules |
| **Namespace** | `com.example` | Preserved per project protection rules |
| **Signing Configs** | `release` & `debugConfig` defined in `app/build.gradle.kts` | Preserved untouched |
| **Version** | `versionCode = 1`, `versionName = "1.0"` | Display version in login footer |
| **Build Features** | `compose = true`, `buildConfig = true` | Secrets plugin configured for `.env` / `.env.example` |
| **Existing Activities** | `com.example.MainActivity` only | Renders template `Greeting("Android")` composable |
| **Existing Theme** | `MyApplicationTheme` (`Color.kt`, `Theme.kt`, `Type.kt`) | Default purple/pink Material 3 template with dynamic color enabled |
| **Existing Navigation** | None | `androidx-navigation-compose` is in `libs.versions.toml` (`2.8.9`) but commented out in `app/build.gradle.kts` |
| **Existing Database** | None implemented | Room `2.7.0` (`room-runtime`, `room-ktx`, `room-compiler`) is already enabled |
| **Existing Authentication** | None | No cashier session, PIN verification, or Keystore logic |
| **Existing Networking** | None implemented | `retrofit 2.12.0`, `converter-moshi`, `okhttp 4.10.0`, `logging-interceptor`, `moshi-kotlin 1.15.2` already enabled |
| **Existing Printing** | None | No Bluetooth/USB/network printer code or permissions |
| **Existing Permissions** | None declared in `AndroidManifest.xml` | No `INTERNET`, `ACCESS_NETWORK_STATE`, or Bluetooth permissions yet |
| **Existing Assets** | Default green Android adaptive icon (`ic_launcher_*.xml/.webp`) | Approved reference poster saved at `/public/assets/aistudio/file_0000000094788210bddd22011e5dfcf6_37f3dfa0.png` (design reference only; not for runtime background use) |
| **Existing Tests** | `ExampleUnitTest.kt`, `ExampleRobolectricTest.kt`, `ExampleInstrumentedTest.kt` | Template smoke tests only |
| **App Metadata** | `metadata.json` (`name`/`description` empty) & `strings.xml` (`My Application`) | Updated in Batch 0 to `Kurt & Jambo Cashier` (preserving `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API`); `settings.gradle.kts` `rootProject.name` remains `"My Application"` for review in Batch 1 |

---

## 2. What Already Exists vs. What Can Be Reused

### Already Exists & Reusable
1. **Gradle & Version Catalog Foundation:** Clean Kotlin DSL build with Compose BOM, Material 3, Material Icons Extended, Lifecycle ViewModel/Runtime Compose, Kotlin Coroutines, Room + KSP, Retrofit/OkHttp/Moshi, JUnit, and Robolectric pre-configured.
2. **Edge-to-Edge Activity Host:** `MainActivity.kt` already enables `enableEdgeToEdge()` and hosts Compose inside `Scaffold`.
3. **Signing & Secrets Infrastructure:** `release`/`debugConfig` signing configs and Secrets Gradle Plugin are valid and untouched.
4. **Test Infrastructure:** Local JVM unit test (`junit`) and Robolectric (`4.16.1`, `sdk=36`) with `isIncludeAndroidResources = true` are ready for immediate unit, database, financial engine, and Compose UI testing.
5. **Approved Visual Reference:** Complete high-resolution mockup image covering brand identity, design system tokens, all 7 screens, and custom raised circular bottom navigation bar.

### Template Placeholders to Replace (in Batches 1–8)
- `Color.kt`, `Theme.kt`, `Type.kt` (currently purple/pink template with dynamic color overriding brand palette).
- `MainActivity.kt` (`Greeting("Android")` placeholder).
- `themes.xml` (`Theme.MyApplication`) and `colors.xml` (unused purple/teal defaults).
- Default green Android launcher icon (`ic_launcher_background.xml` / `ic_launcher_foreground.xml`).
- `backup_rules.xml` & `data_extraction_rules.xml` (should exclude sensitive local credentials/session data when security layer is added).

---

## 3. What Is Missing (Full Functional Scope)

1. **Brand Design System (Batch 1):** Official Kurt & Jambo color palette, custom Inter/Manrope typography (bundled locally), shape system, brand logo vector, reusable `KJ*` components, and custom adaptive launcher icon.
2. **Custom Raised Circular Bottom Navigation (Batch 1):** Floating white rounded tray with smooth curved notch contour and elevated `#173A8A` circular active badge across all 5 destinations (`Sales`, `Cart`, `Orders`, `Sync`, `Profile`).
3. **Login & Session Management (Batch 2):** Curved blue-and-white asymmetrical wave login screen, Cashier ID + PIN input with visibility toggle, validation, secure PIN hashing/verification, session expiry, connection status, and clear login error states.
4. **Sales / Home Screen (Batch 3):** Compact branded header, online/offline badge, cashier avatar, personalized greeting, date, blue `Today's Sales` summary card, real-time search & filter bar, horizontal category chips, 2-column compact product grid with real food photography and `+` quick-add buttons.
5. **Product Details & Cart (Batch 4):** Product hero photo with overlaid back/close buttons, price/stock/description, modifier support (when supplied by catalog), `- / +` quantity stepper, persistent cart with subtotal/discount/tax/total from integer-minor-unit financial engine, stock limits, empty/invalid states.
6. **Financial Engine (Batch 4–5):** Deterministic `Long` minor-unit (cent/birr-cent) money math—zero `Float`/`Double` usage—covering line totals, discounts, configurable tax rules, rounding, cash change, split payments, and duplicate submission guards.
7. **Payment & Checkout + Receipts (Batch 5):** Blue `Total Amount` banner, selectable payment method cards (`Cash`, `Card`, `Mobile Money`, `Bank Transfer`, optional authorized `Credit`), cash entry with quick amount buttons and live change calculation, split payment balancing, atomic Room persistence of sale/items/payment/receipt/outbox entry, receipt preview, and all payment result states.
8. **Sales History / Transactions (Batch 6):** Date filter pills (`Today`, `This Week`, `This Month`, custom range), search bar, paginated Room queries, distinct sync/local status badges, `Total Sales` summary bar, transaction details & receipt preview screen.
9. **Room Database & Offline-First Persistence (Batch 3–7):** Entities for `CashierSession`, `DeviceIdentity`, `LocalProductCategory`, `LocalProductCatalog`, `SaleTransaction`, `SaleItemSnapshot`, `PaymentRecord`, `ReceiptRecord`, `PendingSyncOperation`, `SyncMetadata`, and `PrinterConfiguration`, with atomic `@Transaction` commits, indexes, foreign keys, and immutable historical item snapshots.
10. **Owner Synchronization Layer (Batch 7 — Integration Contract Blocked):** Interface-driven `OwnerSyncRepository` and durable pending-sync queue ready to bind to the official Kurt & Jambo Owner protocol once handover docs are provided.
11. **Profile, Sync & Printer Management (Batch 8):** Cashier profile card with shift pill, Owner connection card + `Sync Now` action, printer status/settings/test-print interface, language selector (English/Amharic resource scaffolding), security/settings, logout confirmation, and error/recovery states.
12. **Product Photography & Brand Assets:** Optimized local food images (Burgers, Pizza, Pasta, Rice/Biryani, Juice, Water, Coffee, Chocolate Cake) and Kurt & Jambo logo vector.
13. **Comprehensive Tests & Project Documentation:** Unit, financial, Room, offline recovery, and Robolectric UI tests across all batches plus ongoing status/report documents.

---

## 4. Build, Configuration & Dependency Analysis

| Item | Finding | Impact / Action |
| --- | --- | --- |
| **Missing `google-services.json`** | `google-services` plugin is applied with `MissingGoogleServicesStrategy.WARN` and `googleServices.missing.passthrough=true`. | Non-blocking warning; no Firebase usage is required unless explicitly requested later. |
| **Commented-out Dependencies** | `navigation-compose`, `coil-compose`, `datastore-preferences` are declared in `libs.versions.toml` but commented out in `app/build.gradle.kts`. | Uncomment `androidx.navigation.compose`, `coil.compose` (if needed beyond local drawables), and `androidx.datastore.preferences` in Batch 1. |
| **Unused Heavy Dependencies** | `firebase-ai`, `firebase-appcheck-recaptcha`, `firebase-appcheck-debug` are currently enabled even though this app does not require Gemini AI or Firebase. | Review before release build to keep APK lightweight for 2 GB RAM devices; do not remove blindly without verifying plugin constraints. |
| **`minSdk = 24` vs. Target Devices** | Prompt targets Android 10+ (API 29) and older low-end devices. | Keep `minSdk = 24` (already configured; preserves compatibility) and ensure API-guarded calls for Android Keystore / Bluetooth permissions (Android 12+ `BLUETOOTH_CONNECT`/`BLUETOOTH_SCAN`). |
| **Dynamic Color in `Theme.kt`** | `dynamicColor = true` currently overrides brand colors on Android 12+. | Must default to `false` in Batch 1 so Kurt & Jambo's exact `#173A8A` / `#FFFFFF` / `#F7F9FC` brand palette is never replaced by wallpaper colors. |
| **No `INTERNET` / `ACCESS_NETWORK_STATE` / Bluetooth Permissions** | `AndroidManifest.xml` has zero `<uses-permission>` entries. | Add `INTERNET` and `ACCESS_NETWORK_STATE` when network/sync layer is wired; add least-privilege Bluetooth permissions only when implementing Bluetooth thermal printing. |
| **`applicationId` / `package` Note** | Currently `com.example`. | Per strict rule *"Preserve existing application ID and package name unless an explicit requirement authorizes changing them"*, kept as `com.example` until explicitly authorized otherwise. |
| **Serialization for Type-Safe Navigation** | `kotlinx-serialization` plugin/library is not currently in `libs.versions.toml`. | Can either use string route constants (`const val ROUTE_...`) or add `kotlinx-serialization` cleanly in Batch 1 (note: avoid adding unnecessary libraries if standard Compose Navigation routes suffice). |
| **Build Status** | Not yet compiled in Batch 0 (inspection only; no Kotlin/Gradle code modified yet). | Baseline compilation will run after Batch 1 foundation setup. |

---

## 5. Owner Integration Blockers (Honest Documentation)

A full scan of the workspace (`/`, `/public`, `/app`) confirmed that **no Kurt & Jambo Owner handover documents, API specifications, OpenAPI schemas, pairing formats, cryptographic keys, authentication contracts, or tax/rounding rules are present in this project.**

**Blocked Items (will NOT be fabricated):**
1. **Owner Discovery & Pairing Protocol:** Endpoint URLs, LAN/hotspot port, mDNS/QR payload format, certificate pinning, and handshake sequence.
2. **Owner Authentication & Cryptographic Identity:** Signed token format, device certificate enrollment, replay-protection nonce/sequence rules, and business ID isolation claims.
3. **Authoritative Catalog & Pricing Sync Schema:** Exact JSON contract for products, categories, modifiers, stock limits, ETB tax rate configuration (reference shows 15% tax as a demonstration example only), and rounding policy.
4. **Transaction Submission & Acknowledgement Protocol:** Exact payload for uploading `SaleTransaction` records, idempotency key format, and Owner accept/reject response codes.
5. **Production Cashier Credentials & Roles:** Real Owner-issued cashier accounts, PIN hashing policy, shift open/close authority, and credit/refund authorization flags.
6. **Hardware Printer Spec:** Target ESC/POS thermal printer model(s), paper width (58mm vs. 80mm), and supported transport (Bluetooth SPP vs. USB vs. TCP LAN).

**Safe Unblocked Strategy:**
- Build cleanly behind well-defined repository interfaces (`AuthRepository`, `OwnerSyncGateway`, `ReceiptPrinterService`) with **explicit fail-closed defaults** (e.g., real `Disconnected` / `Not Paired` state — never a fake green `Connected` indicator in production).
- Keep any demonstration catalog and debug quick-login strictly isolated inside debug-only seed/dev helpers (`BuildConfig.DEBUG`) so no fake cashier, fake Owner sync, or hardcoded catalog leaks into production.
- Make all local POS workflows (Room database, cart, integer money engine, checkout, atomic local sale commit, pending-sync outbox, paginated history, receipt formatting/preview) 100% real, durable, and testable.

---

## 6. Approved Visual Design Analysis

Reference file inspected: `/public/assets/aistudio/file_0000000094788210bddd22011e5dfcf6_37f3dfa0.png`

### Brand Identity
- **Logo:** Chef hat icon outlined in `#173A8A` perched above crossed fork & spoon silhouette in `#173A8A`, framed by an open circular sweeping arc transitioning from `#173A8A` to warm amber `#E9A23B`.
- **Wordmark:** `Kurt & Jambo` (`#101D46` / `#173A8A`), subtitle `Restaurant`, pill badge `CASHIER` (`#FFFFFF` on `#173A8A`), italic tagline `Serve • Sell • Grow`.

### Official Color Palette
- Primary Blue: `#173A8A`
- Deep Navy: `#101D46`
- Secondary Blue: `#3159B7`
- Light Blue: `#EAF1FF`
- White: `#FFFFFF`
- Background: `#F7F9FC`
- Main Text: `#17213A`
- Secondary Text: `#7C8496`
- Border: `#E8ECF3`
- Success: `#1DAD78`
- Warning: `#E9A23B`
- Danger: `#E05252`

### Typography Scale (Inter / Manrope)
- Page titles: `21–24sp` Bold
- Section headings / Prices: `15–17sp` SemiBold / Bold
- Product names / Body: `13–15sp` Regular / Medium
- Supporting labels: `11–12sp` Medium
- Navigation & metadata: `10–11sp` Medium

### Screen-by-Screen Composition Notes
1. **Login:** Clean white upper brand area + large `#173A8A` central wave panel (smooth asymmetrical flowing curves at top and bottom with subtle utensil watermark) + `Welcome Back!` + rounded white `Cashier ID` and `PIN` (eye toggle) inputs + rounded `#3159B7` `Login →` button + connection dot + white footer (`v1.0.0 | Kurt & Jambo Restaurant`). *Note:* The visual reference depicts smooth organic wave curves rather than sharp zigzag teeth; Batch 2 will faithfully reproduce the reference wave silhouette as a custom Compose `Path`/`Shape`.
2. **Sales / Home:** Compact top bar (menu icon, brand title/subtitle, green `• Online` / offline dot, avatar), greeting + right-aligned date, compact `#173A8A`/`#3159B7` `Today's Sales` banner card (bag icon, ETB figure, trend indicator), rounded search input with filter button, pill category chips (`All` active primary blue, inactive `#EAF1FF`), 2-column compact product cards (rounded photo, name, price, circular `#173A8A` `+` button), raised circular bottom navigation (`Sales` active).
3. **Product Details:** Prominent rounded hero photo with overlaid back arrow (`<`) and close (`×`), title, category subtitle, bold blue price, rating/stock row (stock pill green when available), description, centered circular `- qty +` stepper, full-width `#173A8A` `Add to Cart` button with cart icon.
4. **Cart:** `< Your Cart (N)` header + red `Clear` action, compact horizontal item rows (rounded thumbnail, title, unit price, `- qty +` stepper, line total, small red remove icon), clean totals breakdown (`Subtotal`, `Discount`/`Tax`, bold blue `Total`), side-by-side `Continue Shopping` (outlined) and `Checkout` (filled `#173A8A`) buttons.
5. **Checkout:** `< Checkout` header, prominent `#173A8A` `Total Amount` banner with wallet icon, 4-column compact `Payment Method` cards (`Cash` fills `#1DAD78` when selected; `Card`, `Mobile Money`, `Bank Transfer` outlined/white), `Cash Payment` block with `Amount Received` field + `Clear` pill + quick amount chips (`1,000`, `1,500`, `2,000`) + green `Change` display, full-width `#173A8A` `Complete Sale` button, red-outlined `Cancel` button.
6. **Sales History / Orders:** `< Sales History` header with calendar & filter icons, pill date filter row (`Today`, `This Week`, `This Month`), transaction search bar, compact rows (green icon badge, `#KJ-XXXX` ref + timestamp left, bold ETB amount + status pill right), green-tinted bottom `Total Sales` bar with chart icon and trend/count, raised bottom nav (`Orders` active).
7. **Profile & Sync:** `< Profile & Sync` header with settings gear, cashier profile card (avatar, name, role, `ID:` chip, green `On Shift` pill), `Owner Connection` card + full-width `#173A8A` `Sync Now` button, `Printer` card (`Thermal Printer`, connection status, `Test Print` button), clean rows for `Language` (`English >`), `Settings`, and red `Logout`, raised bottom nav (`Profile` active).
8. **Raised Circular Bottom Navigation:** Floating white rounded tray with subtle shadow, 5 evenly spaced slots (`Sales`, `Cart`, `Orders`, `Sync`, `Profile`), custom smooth concave notch curve framing an elevated circular `#173A8A` active badge with white icon, dynamically repositioning to whichever tab is active.

---

## 7. Proposed Reusable Design Component Structure

Package layout under `com.example`:
- `ui/theme/` — `Color.kt`, `Type.kt`, `Shape.kt`, `Theme.kt`
- `ui/components/`
  - `KJBrandHeader.kt` (logo mark vector + wordmark + pill badge)
  - `KJLoginBackgroundShape.kt` (custom asymmetrical curved wave `Canvas`/`Path`)
  - `KJButtons.kt` (`KJPrimaryButton`, `KJSecondaryButton`, `KJDangerOutlineButton`)
  - `KJInputs.kt` (`KJTextField`, `KJSearchField`)
  - `KJCategoryChip.kt`
  - `KJProductCard.kt`
  - `KJPriceText.kt` (formats integer minor units to `ETB`)
  - `KJStockIndicator.kt` & `KJStatusIndicator.kt`
  - `KJQuantitySelector.kt`
  - `KJSummaryCard.kt` (Today's Sales / Checkout Total / History Total)
  - `KJTransactionRow.kt`
  - `KJPaymentMethodCard.kt`
  - `KJCustomBottomNavigation.kt` & `KJRaisedNavigationItem.kt` (custom curved-notch floating tray)
  - `KJSyncStatusCard.kt` & `KJPrinterStatusCard.kt`
  - `KJDialogs.kt` (`KJConfirmationDialog`)
  - `KJStateViews.kt` (`KJLoadingIndicator`, `KJEmptyState`, `KJErrorState`)
- `domain/` — `model/`, `money/Money.kt` (integer minor-unit arithmetic), `cart/`, `usecase/`
- `data/` — `local/` (Room DB, DAOs, entities), `preferences/` (DataStore), `repository/`, `sync/` (Owner contract interfaces + fail-closed stub), `security/` (PIN hashing + Android Keystore helpers)
- `printing/` — `ReceiptFormatter.kt`, `PrinterService.kt` (interface + disconnected default / ESC-POS foundation)
- `ui/screens/` — `login/`, `sales/`, `product/`, `cart/`, `checkout/`, `history/`, `sync/`, `profile/`

---

## 8. Exact Implementation Sequence (Controlled Batches)

1. **Batch 0 (Complete):** Initial project inspection, metadata naming sync, design study, and this audit document.
2. **Batch 1 — Design System & App Foundation:** Uncomment needed dependencies (`navigation-compose`, `datastore-preferences`), bundle Inter/Manrope fonts, generate adaptive Kurt & Jambo launcher icon, implement `Color`/`Type`/`Shape`/`Theme` (disabling dynamic color), create logo vector + reusable `KJ*` components + `KJCustomBottomNavigation`, set up Navigation host and clean package architecture.
3. **Batch 2 — Login & Session Management:** Curved blue-and-white login screen, validation, secure PIN handling, debug-only dev login gate, session expiry/error states.
4. **Batch 3 — Sales / Home & Product Catalog:** Room schema + DAO layer, product photography drawables, Sales Home screen, live search, category chips, 2-column compact product grid, quick add-to-cart.
5. **Batch 4 — Product Details & Cart:** Product Details screen, modifier support, stock validation, persistent Cart screen, integer-minor-unit financial engine (`Money`), cart validation & empty/limit states.
6. **Batch 5 — Payment, Checkout & Receipts:** Checkout screen, Cash/Card/Mobile Money/Bank Transfer selection, real cash change & quick-amount keypad, split payments, atomic Room sale commit + pending-sync outbox entry, receipt preview & payment result states.
7. **Batch 6 — Sales History & Transaction Details:** Paginated Room queries, date range filters, search, status badges, `Total Sales` summary bar, receipt details view.
8. **Batch 7 — Owner Synchronization Layer:** Sync status screen, `OwnerSyncGateway` contract, durable pending-sync queue with idempotency & retry tracking, honest disconnected/blocked UI when Owner contract is absent.
9. **Batch 8 — Profile, Printer & Localization:** Profile & Sync screen, shift card, printer settings/test-print flow (isolated from sale persistence), English/Amharic string scaffolding, logout confirmation.
10. **Batch 9 — Integration & Visual Polish:** End-to-end wiring, inset/gesture-nav checks, low-end RAM performance tuning, all 30 application states verified.
11. **Batch 10 — Final Verification & Documentation:** Full Gradle compile, unit & Robolectric tests, lint check, final status/defect/financial/security/verification reports.

---

*Next Action:* Proceed to **Batch 1 — Design System & App Foundation** upon confirmation or next command.
