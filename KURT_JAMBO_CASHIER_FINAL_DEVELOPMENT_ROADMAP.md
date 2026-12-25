# KURT & JAMBO CASHIER — FINAL DEVELOPMENT ROADMAP

**Audit Date:** 2026-12-24
**Guiding Principle:** Do NOT restart Batches 0–10. Do NOT write live Owner sync, printer drivers, or invent `applicationId`/signing keys before external specifications are formally approved.

---

## Phase A — Small Standalone Pre-Integration Remediation (Can Be Executed Next Without External Specs)

**Recommended Immediate Next Task (Standalone, Low Risk, Unblocked):**
Clean, focused internal hardening batch addressing the newly uncovered database, performance, and financial-check gaps while keeping all fail-closed barriers intact:
1. **`KJ-DB-001`:** Enable `exportSchema = true` on `KurtJamboDatabase` and configure Room schema export directory so v4+ schemas are tracked in git.
2. **`KJ-DB-002` (+ optional `KJ-DB-005`):** Draft and test non-destructive `MIGRATION_4_5` adding `products.isTaxable INTEGER NOT NULL DEFAULT 1` (plus nullable `sales.shiftId` only if approved internally) and wire `isTaxable` through `CatalogRepository.toDomain()` / `toEntity()`.
3. **`KJ-PRF-001`:** Replace the N+1 loop in `RoomStaffAndShiftRepository.observeRecentShiftSummaries` with a single SQL JOIN/aggregate query matching `ReportingDao`.
4. **`KJ-DB-003` & `KJ-DB-004`:** Wrap `RoomCatalogRepository.saveCatalog` in `database.withTransaction` and escape `%`/`_` wildcards in `CatalogDao.observeProducts`.
5. **`KJ-FIN-003`:** Extend `SaleFinalizerRepository.kt:230-237` `expectedBreakdown` verification to assert `subtotalMinor`, `taxAmountMinor`, and `discountAmountMinor` in addition to `grandTotalMinor`.
6. **`KJ-FIN-002` (Preventive Fix):** Add `taxableAndDiscountEligibleSubtotalMinor` intersection math in `FinancialEngine.kt` with unit tests covering mixed tax-exempt + selective-discount carts (keeping production default `Unconfigured` fail-closed!).
7. **Small Hygiene:** Update `settings.gradle.kts:25` `rootProject.name` (`KJ-CFG-002`), downscale/relocate `kj_launcher_icon_1797758161546.jpg` (`KJ-RES-001`), remove unused colors/string warnings, migrate deprecated `createComposeRule()` in tests (`KJ-TST-001`), and move `DEBUG-PREVIEW` string into debug-only source set (`KJ-SEC-006`).

---

## Phase B — Joint Owner–Cashier Contract Freeze (`KJ-BLK-001` Gate)

Requires **joint business & engineering sign-off** across both separate apps (Owner at Room v12, Cashier at Room v4):
1. Lock **`C05`**: Money wire representation (`Long` santim recommended over Owner's current `Double` ETB).
2. Lock **`C02`**: Transport & encryption architecture (raw `ServerSocket` HTTP + `LanSecureChannel` v2 AEAD vs standard TLS/HTTPS + mTLS/cert pinning).
3. Lock **`C03`**: Auth/PIN exchange, 15-min session TTL vs refresh/revocation rules.
4. Lock **`C07`**: Catalog downlink DTO (`catalogVersion`, `isActive`, `isTaxable`, modifier groups).
5. Lock **`C06`/`C08`**: Transaction push DTO (discount fields, tax breakdown, `shiftId`, idempotency ack/dedup, authoritative server receipt numbering).
6. Decide v1 scope for **`C10`** (refunds/voids) and **`C12`** (`customerId`).
7. Lock **`C01`/`C04`/`C09`/`C11`/`C13`** (pairing QR/endpoint, `businessId` onboarding, retry/backoff, staff/shift sync, business receipt metadata & timezone).

---

## Phase C — Live Owner Integration Implementation (After Phase B Sign-Off)

1. Implement real transport adapter replacing `UnavailableOwnerSyncTransport` and `FailClosedOwnerPairingGateway`.
2. Add strictly required manifest permissions (`INTERNET` / local network discovery / `CAMERA` if QR pairing is approved) with runtime permission flows.
3. Add `KJ-FIN-004` line-level discount/tax allocations if required by Owner reporting/refunds.
4. Run end-to-end two-device integration tests: pairing, catalog sync (including tax-exempt & deactivated items), offline sale queueing, reconnect push, duplicate idempotency rejection, session expiry/re-auth, and shift closure sync.

---

## Phase D — Hardware, Printer & Receipt Finalization (`KJ-BLK-002` Gate)

1. Obtain exact ESC/POS printer model, transport (BT/USB/LAN), paper width (58/80 mm), Ethiopic rendering strategy, and receipt TIN/VAT layout.
2. Implement real printer adapter replacing `ReceiptModels.kt:218` stub + explicit business timezone (`KJ-TMP-001`).
3. Verify print, reprint `"COPY"`, paper-out, disconnect/reconnect, and cash drawer kick on actual hardware.

---

## Phase E — Commercial Release Prep & Physical Device Qualification (`KJ-REL-001`, `KJ-CFG-004`, `KJ-VIS-001`)

1. Apply approved production `applicationId` (do NOT invent one) and keep `namespace = "com.example"` unchanged (or coordinate migration intentionally).
2. Provision production release upload keystore (`my-upload-key.jks`) outside source control and generate signed release APK/AAB.
3. Execute full Step 3 physical qualification on:
   - ~2 GB RAM low-end Android device (Android 7.0–10 priority).
   - Modern Android 12–15+ device (edge-to-edge, TalkBack, backup/device-transfer exclusion verification, upgrade migration test).
4. Complete commercial sign-off and archival of R8 `mapping.txt` (`app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt`).
