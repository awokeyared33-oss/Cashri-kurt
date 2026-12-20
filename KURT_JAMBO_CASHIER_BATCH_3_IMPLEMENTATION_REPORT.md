# Kurt & Jambo Cashier — Batch 3 Implementation Report

**Date:** 2026-12-20  
**Batch:** Batch 3 — Sales / Home Screen, Local Product Catalog & Product Photography  
**Status:** Complete (Build & Automated Tests Verified; Live Emulator Preview Pending)

---

## 1. Scope Implemented

### A. Approved Sales / Home Screen (`ui/screens/SalesScreen.kt`)
- **Compact Header (`KJCompactTopBar`):** Existing brand emblem, `Kurt & Jambo` / `Restaurant`, honest connectivity indicator (`Local Catalog` / `Not Connected` until Batch 7 sync), clickable cashier profile avatar (`48dp` target), and menu trigger navigating to Sync.
- **Greeting & Date Row:** Uses real `activeSession.displayName` (neutral `"Hello, Cashier"` fallback when unavailable; `"Preview"` for debug preview sessions) paired with the current formatted date.
- **Compact Blue Summary Card (`KJSummaryCard`):** Official `#173A8A` → `#3159B7` brand banner displaying **real locally recorded sales only** (`0 ETB` / `0 local sales recorded` until Batch 5 records transactions — zero fake totals).
- **Search & Filter Row (`KJSearchField`):** Live case-insensitive local search matching product name, code, barcode, or category name, one-tap clear `×` button when typed, and a filter sheet toggle (`Available items only`).
- **Dynamic Category Chips (`KJCategoryChip`):** `All` chip plus active business-scoped categories from Room.
- **Two-Column Product Grid (`LazyVerticalGrid`):** Compact rounded white cards (`KJProductCard`) with `4:3` photo container (`ic_product_placeholder` fallback), category subtitle, tabular minor-unit ETB price (`KJPriceText`), availability/stock badges (`Unavailable`, `Out of Stock`, low stock), and circular `#173A8A` `+` quick-add buttons (`48dp` touch target via `minimumInteractiveComponentSize()`).
- **Lightweight Product Preview Dialog (`KJProductPreviewDialog`):** Opens on card tap showing image, category, availability status, code, price, description, and `Add to Cart` action (modifiers & quantity steppers remain scoped to Batch 4).
- **Feedback & States A–J:** Full coverage for catalog ready, empty catalog, search results, no search results (with Clear Search action), empty category (with View All Items action), unavailable product (dimmed + disabled `+`), offline local browsing, loading indicator, error state with working Retry, and restrained snackbar confirmation (`Added <item> (<qty> in cart)`).

### B. Local Room Product Catalog Foundation (`data/local/`, `domain/catalog/`)
- **Entities (`CatalogEntities.kt`):** `product_categories`, `products`, and read-only `local_sale_records` summary table, indexed on `businessId`, `isActive`, `categoryId`, `name`, `code`, `barcode`, and `completedAtEpochMs`.
- **Minor-Unit Currency (`MoneyFormatter`):** Integer `Long` minor units (1 ETB = 100 minor units) — zero `Float`/`Double` currency arithmetic.
- **DAO & Database (`CatalogDao.kt`, `KurtJamboDatabase.kt`):** Parameterized `Flow` queries with case-insensitive filtering, business isolation, bounded `LIMIT 200`, and singleton Room database v1.
- **Repositories (`CatalogRepository.kt`):** `RoomCatalogRepository` and `RoomSalesSummaryRepository` execute strictly off the main thread (`Dispatchers.IO`). `OwnerCatalogGateway` remains honestly disconnected (`DisconnectedOwnerCatalogGateway`).

### C. Debug-Only Sample Data & Compressed Photography Isolation
- **4 Compressed Product Photos Generated & Isolated (`app/src/debug/res/drawable/`):**
  - `img_sample_burger.jpg` — `16 KB` (`320×240`, JPEG quality 78, stripped)
  - `img_sample_pizza.jpg` — `21 KB` (`320×240`, JPEG quality 78, stripped)
  - `img_sample_pasta.jpg` — `16 KB` (`320×240`, JPEG quality 78, stripped)
  - `img_sample_juice.jpg` — `11 KB` (`320×240`, JPEG quality 78, stripped)
  - **Total debug sample photography:** `64 KB`
- **Release Cleanliness Guaranteed:**
  - `app/src/main/res/drawable/` contains **zero** sample food photos (only app icon assets + lightweight `404 B` `ic_product_placeholder.xml` vector).
  - `app/src/debug/java/com/example/data/catalog/CatalogSeedProvider.kt` provides explicit opt-in sample seeding (never silently auto-inserted; flagged with `"Debug sample catalog • Not production data"` banner and `"Clear Sample Menu"` action; includes empty `Specials` category for State E and unavailable `Grilled Salmon` for State F).
  - `app/src/release/java/com/example/data/catalog/CatalogSeedProvider.kt` is a strict no-op (`isDebugSeedSupported = false`, zero sample records).
  - Product drawables are resolved via a cached process-wide lookup so `src/main` has zero compile-time references to debug-only assets.

### D. Minimal Cart Foundation & Bottom Nav Badge Bridge
- **`CartFoundation.kt` / `InMemoryCartRepository.kt`:** Thread-safe `StateFlow` cart bridge validating `canAddToCart` and `activeBusinessId`, incrementing existing item quantity instead of duplicating rows.
- **`KJCustomBottomNavigation.kt`:** Minimal optional `cartBadgeCount: Int = 0` badge added on the `Cart` tab (and active raised circle when Cart is selected) plus TalkBack accessibility announcement (`"Cart, <count>"`), keeping the approved curved-notch tray intact.
- **`CartFoundationScreen`:** Displays real added draft items and a `Clear Items` action as an honest Batch 4 bridge (no tax/checkout engine yet).

---

## 2. Verification Results

Executed command:
`./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileReleaseKotlin --rerun --console=plain`

- **Build Status:** `BUILD SUCCESSFUL` (30s)
- **Debug Compilation:** Passed
- **Release Kotlin Compilation:** Passed (confirming zero dependency on debug sample assets/data)
- **Debug APK Size:** `27M` (`app/build/outputs/apk/debug/app-debug.apk` — unchanged from Batch 2)
- **Automated Tests:** **29 / 29 passed (0 failures, 0 errors, 0 skipped)**
  - `ExampleUnitTest`: 1/1 passed
  - `ExampleRobolectricTest`: 1/1 passed
  - `KJBatch1NavigationTest`: 3/3 passed
  - `KJBatch2AuthAndLoginTest`: 8/8 passed
  - `KJLoginPanelProportionTest`: 4/4 passed
  - `KJBatch3SalesCatalogTest`: 12/12 passed (minor-unit formatter, Room business isolation, case-insensitive/code/barcode search, category & All filtering, available-only filter, cart duplicate increment/unavailable/business-mismatch guards, empty catalog, empty search + clear, error + retry, unavailable card disabled button, failing stream handling, full `KJAppShell` add→badge→preview→Cart bridge flow)

### Honest Verification Caveats
- **No Emulator / ADB in Build Container:** Live visual screenshot inspection of the Sales screen, product photography framing, bottom nav badge placement, and runtime RAM/FPS profiling on 2 GB Android 7.0+ hardware could not be executed in this headless container. Please inspect visually in the streaming emulator preview.
- **Minor Non-Blocking Warnings:**
  - `Icons.Rounded.TrendingUp` deprecation warning in `SalesScreen.kt` (suggesting `Icons.AutoMirrored.Rounded.TrendingUp`).
  - `createComposeRule()` deprecation warning in Robolectric test files.
  - Pre-existing `google-services.json` absent warning (`MissingGoogleServicesStrategy.WARN`).

---

## 3. Scope Guardrails Respected
- Login screen design, authentication logic, and session storage untouched.
- Existing `com.example` package/application ID, signing configs, and Gradle/Kotlin/Compose/Room/SDK versions preserved.
- Zero invented Owner API endpoints, tax rates, discounts, stock counts, or fake sales totals.
- Full Cart financial engine (Batch 4), Payment/Checkout (Batch 5), Sales History (Batch 6), Owner Sync (Batch 7), and Printer/Settings (Batch 8) intentionally deferred.

**Ready for user review before starting Batch 4.**
