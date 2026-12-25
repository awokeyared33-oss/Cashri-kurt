# KURT & JAMBO CASHIER — OWNER INTEGRATION CONTRACT COMPARISON (`C01–C13`)

**Audit Date:** 2026-12-24
**Cashier Repository State:** Zero HTTP/socket/TLS transport code; zero `LanSecureChannel`, `CatalogSyncResponse`, `catalogVersion`, `customerId`, `processRefund`, or `voidSale` symbols in source. `UnavailableOwnerSyncTransport` and `FailClosedOwnerPairingGateway` remain fail-closed.
**Owner Reference Facts (Supplied Externally by User — Not Directly Inspected):**
- Separate Kurt & Jambo Owner app completed 12 tasks; Verdict `B — Technically Qualified with Documented External Restrictions`; frozen at Room v12; live pairing/sync disabled.
- `LanSecureChannel.kt` uses a 15-minute session TTL.
- `CatalogSyncResponse` lacks `catalogVersion` and `isActive`.
- Transaction push/offline DTOs lack `customerId`, discount, and refund fields.
- Owner stores money as `Double` ETB (`Long` minor-unit santim proposed, unapproved).
- Owner uses raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD (transport/security decision unresolved).

**Status Legend (Exact Controlled Vocabulary):**
`MUTUALLY VERIFIED` | `CASHIER IMPLEMENTED ONLY` | `OWNER IMPLEMENTED ONLY` | `PROPOSED` | `MISSING` | `CONFLICT` | `REQUIRES BUSINESS APPROVAL`

---

## 1. Contract-by-Contract Comparison Matrix (`C01–C13`)

| ID | Contract Domain | Cashier Evidence | Owner Fact (User-Supplied) | Reconciliation Status | Exact Gap / Conflict |
|---|---|---|---|---|---|
| `C01` | Discovery, Pairing & Handshake | `OwnerConnectionModels.kt` (fail-closed `FailClosedOwnerPairingGateway`; no QR/mDNS/endpoint format invented) | Frozen at Room v12; live pairing disabled | `MISSING` | No mutually approved discovery/pairing payload, QR format, or endpoint schema |
| `C02` | Transport Framing & Encryption | Zero socket/HTTP/TLS code; `UnavailableOwnerSyncTransport` | Raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD | `REQUIRES BUSINESS APPROVAL` | Transport & security architecture unresolved (raw `ServerSocket` HTTP + AEAD vs TLS/HTTPS) |
| `C03` | Auth & Session Lifecycle / TTL | `OwnerConnectionModels.kt` has nullable `expiresAtEpochMs: Long?` (no hardcoded 15-min TTL); `CashierAuthRepository` fail-closed | `LanSecureChannel.kt` uses 15-min session TTL | `CONFLICT` | Owner enforces 15-min TTL; Cashier has no agreed TTL, refresh, revocation, or credential exchange contract |
| `C04` | Business Identity & Tenant Isolation | `businessId` enforced across all Room tables & sync models; `BusinessVerificationStatus` enum | Not specified in supplied facts | `MISSING` | Needs formal `businessId` provisioning & verification handshake spec |
| `C05` | Money Representation & Rounding | **100% `Long` minor units** + `FinancialRoundingMode` + `currencyFractionDigits` | Stores money as **`Double` ETB** (`Long` santim proposed, unapproved) | `CONFLICT` | High-risk rounding drift conflict (`Double` vs `Long` minor units); formal approval required before coding |
| `C06` | Tax & Discount Rules | `TaxMode`, `taxRateBasisPoints`, `discountAmountMinor`, `discountLabel` in `SaleSyncPayload` (defaults fail-closed); `KJ-FIN-002` latent | Transaction push/offline DTOs **lack discount fields** | `CONFLICT` | Owner DTOs lack discount fields; Cashier `LocalProductEntity` lacks `isTaxable` (`KJ-DB-002`) |
| `C07` | Catalog Sync Downlink | `CatalogSyncPayload` lacks `catalogVersion`; `CatalogProduct` & `LocalProductEntity` **have `isActive`**; lacks `isTaxable` & `modifierGroups` persistence | `CatalogSyncResponse` **lacks `catalogVersion` and `isActive`** | `CONFLICT` | Missing `catalogVersion` on both sides; Owner lacks `isActive` (soft-delete/deactivation mismatch) |
| `C08` | Transaction Push & Idempotency | `SaleSyncPayload` uses `Long` minor units, `idempotencyKey`, `businessId`, `localReference`, `taxMode`, `taxRateBasisPoints`, `discountAmountMinor` | Transaction push/offline DTOs lack `customerId`, discount, refund fields | `CONFLICT` | Schema mismatch on money type, discounts, refunds, `customerId`, and `shiftId` |
| `C09` | Offline Queue, Retry & Conflict Resolution | Durable `sync_outbox` with `UNIQUE idempotencyKey`, `attemptCount`, `IN_PROGRESS` recovery | Frozen Room v12; live sync disabled | `CASHIER IMPLEMENTED ONLY` | Server ack/dedup/partial-batch/retry-backoff wire protocol unagreed |
| `C10` | Refunds, Voids & Adjustments | **Not implemented** (`0` `processRefund`/`voidSale` methods); sales immutable | Transaction push/offline DTOs **lack refund fields** | `MISSING` | End-to-end refund/void/reversal contract and financial ledger rules absent on both sides |
| `C11` | Staff, Roles & Shift Sync | Local `staff_profiles` & `cashier_shifts` (Room v4); Owner permissions fail-closed; `sales` lacks `shiftId` | Not specified in supplied facts | `CASHIER IMPLEMENTED ONLY` | Needs Owner role/PIN/permission/shift-closure payload spec & shift-ID decision |
| `C12` | Customer Identity (`customerId`) | **0 occurrences** of `customerId` in Cashier source | Transaction push/offline DTOs **lack `customerId`** | `MISSING` | Not present in either app's sync DTOs; decide whether v1 commercial scope requires it |
| `C13` | Receipts, Printing & Business Metadata | In-app formatted receipt (`ReceiptModels.kt`); implicit device TZ (`KJ-TMP-001`); printer stub | Not specified in supplied facts | `MISSING` | Business header fields, TIN/VAT format, receipt numbering authority, timezone, and ESC/POS model unagreed |

---

## 2. Explicit Summary Assessment

- **`MUTUALLY VERIFIED`:** **0 / 13**
- **`CONFLICT`:** **5 / 13** (`C03`, `C05`, `C06`, `C07`, `C08` — auth TTL, money type, tax/discount, catalog `isActive`, transaction DTO shape)
- **`CASHIER IMPLEMENTED ONLY`:** **2 / 13** (`C09`, `C11` — local persistence only, no wire protocol)
- **`MISSING`:** **5 / 13** (`C01`, `C04`, `C10`, `C12`, `C13`)
- **`REQUIRES BUSINESS APPROVAL`:** **1 / 13** (`C02` — transport/security framing decision)

*(Note: Zero contract identifiers `C01–C13` appear in Cashier Kotlin source code — this mapping reconciles functional domains against the externally supplied Owner facts without inventing any specification.)*

---

## 3. Mandatory Gate Before Writing Any Live Sync Code

No live networking/pairing/sync code should be written until a joint signed **Owner–Cashier Contract Specification (`v1.0`)** locks:
1. `C05` Money wire unit (`Long` santim recommended — requires Owner approval).
2. `C02` Transport framing (`LanSecureChannel` v2 over raw `ServerSocket` vs TLS/HTTPS).
3. `C03` Auth credential/PIN exchange and session TTL + refresh flow.
4. `C07` Catalog schema (`catalogVersion`, `isActive`, `isTaxable`, modifier groups).
5. `C08`/`C06` Transaction push DTO (discount, tax breakdown, `shiftId`, `isProvisionalReference` → authoritative server receipt number).
6. `C10`/`C12` Explicit v1 scope decision on refunds/voids and `customerId`.
