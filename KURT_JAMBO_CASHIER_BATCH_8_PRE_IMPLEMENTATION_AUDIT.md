# Kurt & Jambo Cashier — Batch 8 Pre-Implementation Audit

**Batch:** Batch 8 — Staff Management, Cashier Access Control, Shift Operations & Operational Security
**Date:** 2026-12-20
**Status:** Pre-Implementation Inspection Complete (No Source Code Modified Yet)

---

## 1. Existing Architecture & Baseline Capabilities

The application is a single-module native Android app (Kotlin, Jetpack Compose, Material 3, Room v3, `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`, `versionName = "1.0"`, `versionCode = 1`). All 96 unit/Robolectric tests across Batches 0–7 currently pass.

| Area | Existing Files | Current Capability |
|---|---|---|
| **Auth & Session (Batch 2)** | `domain/auth/AuthModels.kt`, `data/auth/CashierAuthRepository.kt`, `data/auth/SessionManager.kt`, `data/security/SessionStorage.kt`, `data/security/PinHashVerifier.kt` | Fail-closed `FailClosedOwnerAuthRepository`; `SessionManager` with `restoreSession()`, `signIn()` (wipes `CharArray` PIN), `verifyActiveSession()`, `logout()`, and debug-gated `startDebugPreviewSession()`; Keystore AES-256-GCM encrypted `KeystoreSessionStorage`. |
| **Owner Pairing & Sync (Batch 7)** | `domain/sync/OwnerConnectionModels.kt`, `OwnerSyncModels.kt`, `data/security/OwnerPairingStorage.kt`, `data/sync/OwnerSyncEngine.kt` | Fail-closed pairing & sync gateways; 7 `OwnerConnectionStatus` states; `BusinessIdentityVerifier`; Keystore AES-256-GCM `KeystoreOwnerPairingStorage`; mutex-serialized Room v3 outbox coordinator. |
| **Database (Room v3)** | `data/local/KurtJamboDatabase.kt`, `CatalogEntities.kt`, `CartEntities.kt`, `SaleEntities.kt`, `SaleDao.kt` | Tables: `product_categories`, `products`, `local_sale_records`, `cart_headers`, `cart_items`, `sales`, `sale_items`, `payments`, `sync_outbox`. Explicit non-destructive `MIGRATION_1_2` and `MIGRATION_2_3`. |
| **Finalized Sales & Cashier Metadata (Batch 5)** | `data/payment/SaleFinalizerRepository.kt`, `domain/payment/PaymentAndSaleModels.kt` | Every `LocalSaleEntity` persists immutable `businessId`, `cashierId`, `cashierDisplayName`, `sessionSource`, `createdAtEpochMs`, integer minor-unit totals, and `syncStatus`. |
| **History & Reporting (Batch 6)** | `data/history/TransactionHistoryRepository.kt`, `data/local/SaleDao.kt` | Business-isolated paginated queries, grouped payment/item subqueries (zero double-counting), excludes drafts/failed persistence and isolates `BLOCKED_DEBUG_PREVIEW`. |
| **Profile Tab (Batch 1/2)** | `ui/screens/FoundationScreens.kt` (`ProfileFoundationScreen`) | Shows basic session card (displayName, role, cashierId), `KJBrandHeader` (`"CASHIER"` badge verified by `KJBatch1NavigationTest`), static printer placeholder, brand swatch card, logout confirmation dialog, and app version. |

---

## 2. Missing Requirements & External Blockers

No genuine Owner staff, permission, or shift-finance contracts exist in the repository:

1. **Owner Staff Directory & Roles Contract (`KJ-BLK-001`):** No staff list endpoint, role enum, active/inactive revocation feed, or staff account provisioning protocol exists.
2. **Owner Authorization / Permission Matrix (`KJ-BLK-001`):** No authoritative permission names, manager PIN override protocol, discount authorization thresholds, price-edit permissions, order-cancel/void/refund policies, cash-drawer control rules, or settings permissions exist.
3. **Shift Financial Policies (`KJ-BLK-001`):** No opening-cash float requirement, expected drawer balance formula, blind-count rules, cash-over/short adjustment rules, or shift reconciliation protocol exists.
4. **Thermal Printer Spec (`KJ-BLK-002`):** ESC/POS printer model, transport, and paper width remain unspecified (outside Batch 8 scope).

Per project rules, **none of these missing contracts will be invented, faked, or locally treated as Owner-authorized**.

---

## 3. Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Privilege escalation / fake authorization | `CashierPermissionBoundary` with explicit `ProtectedOperation` enum (9 operations). Default `FailClosedPermissionPolicy` denies every privileged action with an honest reason explaining the missing Owner authorization contract. Any failed/unavailable check strictly resolves to **Denied**. |
| Unsafe cashier switching / stale session bleed | Add `SessionManager.switchCashier(...)` which explicitly clears previous session storage, verifies business identity and validity before establishing the next session, rejects `DEBUG_PREVIEW` in release builds, and ensures UI ViewModels remain keyed by `activeSession?.sessionId`. Wait: switching does **not** invent a fake local login if Owner auth is unconfigured. |
| Cross-business staff or shift contamination | Composite PK `(businessId, staffId)` on `staff_profiles`; strict `businessId` scoping on every `StaffShiftDao` query; `BusinessIdentityVerifier` enforced on shift start/end and reporting. |
| Fabricated staff profiles or Owner verification claims | `staff_profiles` records only real `OWNER_AUTHENTICATED` sessions observed by the app — never `DEBUG_PREVIEW`, never fake employees, never synthetic credentials or PINs. |
| Duplicate or orphaned shifts across restarts/process death | Explicit `OPEN`/`CLOSED` shift lifecycle in Room v4. `startShift` uses a `@Transaction` checking for an existing `OPEN` shift for the same `(businessId, cashierId)` (prevents duplicate open shifts). `endShift` checks `status == 'OPEN'` (prevents duplicate closes). Device restart/process death reloads the active `OPEN` shift straight from SQLite. |
| Mutating finalized sales or double-counting shift totals | Shift summaries query existing immutable `sales` + `payments` tables using `GROUP BY saleId` subqueries and integer `Long` minor-unit sums. No columns altered on `sales`, no `Float`/`Double` math, no unbounded history loaded into memory. |
| Debug preview contamination | `DEBUG_PREVIEW` shifts are tagged `sessionSource = 'DEBUG_PREVIEW'` and isolated from production shift summaries. Production shift reporting strictly excludes `BLOCKED_DEBUG_PREVIEW` sales. |
| Destructive Room schema migration | Explicit non-destructive `MIGRATION_3_4` adding only `staff_profiles` and `cashier_shifts` with appropriate indices. Existing catalog, cart, sales, sale_items, payments, and outbox rows are untouched. Tested directly from a v3 SQLite schema. |
| Existing navigation regression | Upgraded `ProfileScreen` preserves `Modifier.testTag("screen_profile")` and renders `KJBrandHeader(showCashierBadge = true)` so `KJBatch1NavigationTest` (`"CASHIER"`) stays green. |
| Lightweight 2 GB RAM / API 24+ target | Zero new dependencies, zero `java.time.*`, zero background polling services, bounded shift history query (`LIMIT 25`), off-main-thread IO via `Dispatchers.IO`. |

---

## 4. Exact Batch 8 Implementation Plan

1. **Domain layer (`domain/staff/`):**
   - `StaffAndAccessModels.kt`: `StaffProfile`, `ProtectedOperation` (all 9 protected operations), `PermissionCheckResult` (`Allowed` / `Denied`), `CashierPermissionPolicy` + `FailClosedPermissionPolicy` (default).
   - `ShiftModels.kt`: `ShiftStatus` (`OPEN`, `CLOSED`), `CashierShift`, `ShiftSummary` (integer minor-unit totals, counts), `ShiftActionResult`, `LocalShiftReference` (`KJ-SHF-yyMMdd-XXXXXXXX`, UTC date + `SecureRandom` hex, API 24+ safe).
2. **Room v3 -> v4 (`data/local/`):**
   - `StaffShiftEntities.kt`: `LocalStaffProfileEntity` (`staff_profiles`), `LocalShiftEntity` (`cashier_shifts`).
   - `StaffShiftDao.kt`: business-scoped queries for staff upserts/observations, atomic `startShiftAtomically` / `closeShiftAtomically`, active shift observation, bounded shift history (`LIMIT :limit`), and authoritative `observeShiftSalesSummary` (grouped `payments` subquery, excludes drafts/failed persistence and isolates debug preview).
   - `KurtJamboDatabase.kt`: bump `version = 3 -> 4`, register entities + `staffShiftDao()`, add explicit non-destructive `MIGRATION_3_4`.
3. **Session & Repository layer (`data/auth/SessionManager.kt`, `data/staff/StaffAndShiftRepository.kt`):**
   - Enhance `SessionManager` with `switchCashier()` / `prepareCashierSwitch()` enforcing explicit cleanup of previous session, stale-session check, business ID validation, and zero credential retention.
   - Implement `RoomStaffAndShiftRepository` (off-main-thread, `Mutex`-protected shift mutations, never fabricates staff or opening/closing cash policies).
4. **UI & Wiring (`ui/profile/ProfileViewModel.kt`, `ui/screens/ProfileScreen.kt`, `KJAppShell.kt`, `MainActivity.kt`, `strings.xml`):**
   - Replace `ProfileFoundationScreen` inside `KJDestination.ROUTE_PROFILE` with compact `ProfileScreen` showing: cashier identity, business identity & verification state, session status, Owner connection status, active shift status & live summary (`Start Shift` / `End Shift` with confirmation), recent shift history, read-only permissions status notice, app version (`BuildConfig.VERSION_NAME`), `Switch Cashier`, and `Logout`.
   - Keep `KJAppShell()` optional-parameter backwards compatibility and `testTag("screen_profile")` + `"CASHIER"` badge.
5. **Testing (`KJBatch8StaffAndShiftOperationsTest.kt`):**
   - Cover all 17 required scenarios including real SQLite **v3 -> v4 migration verification**, business isolation, missing staff identity, cashier switching, session expiry, logout cleanup, unauthorized privileged ops, shift start/end/duplicates, process-death/restart recovery, historical cashier immutability, shift summary accuracy, debug preview exclusion, existing sale/outbox preservation, and Profile UI assertions.
6. **Verification & Documentation:**
   - Full unit test suite (Batches 0–8), debug APK, release Kotlin/Java compile, lint, security grep scan, `compile_applet`.
   - Produce all 4 Batch 8 reports and update master status, defect register, and roadmap.
