# KURT & JAMBO CASHIER — PHASE B3 OWNER HANDOVER PACKAGE

**Document ID:** `KURT_JAMBO_CASHIER_PHASE_B3_OWNER_HANDOVER_PACKAGE`  
**Phase:** B3 — Cashier Evidence Collection and Owner–Cashier Reconciliation Handover  
**Purpose:** Self-contained handover dossier enabling the separately maintained **Owner** application team to reconcile its Room v12 source and Phase B2 report against genuine, verified **Cashier** Room v5 evidence.  
**Authorization Notice:** This package does **NOT** authorize Phase C coding or live sync enablement.

---

## 1. Cashier Baseline Summary (Verified)

| Attribute | Verified Value |
|---|---|
| Room Database | `kurt_jambo_cashier.db`, **version 5**, `exportSchema = true` |
| Schema Identity Hash | `4a3a47cf7f63878e49884771f47ce6bd` |
| `4.json` SHA-256 (`41,003 B`) | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` |
| `5.json` SHA-256 (`41,241 B`) | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` |
| `app-debug.apk` (`21,028,915 B`) | `db01cd7421113be2aa386d497d9b4688c57fa77ecc0c846fc4691a0fd30c8e95` *(rebuilt in Turn 1 import check)* |
| Entities / DAOs | `11` entities (all `businessId`-scoped) / `5` DAOs |
| Money Type | 100% integer `Long` minor units (`BigInteger` intermediates; `0` `Float`/`Double`) |
| Active Defaults | `TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `UnspecifiedOwnerSessionPolicy`, `UnavailableOwnerSyncTransport`, `FailClosedOwnerPairingGateway`, `FailClosedOwnerAuthRepository` |
| Active Blocks | `FINANCIAL_CONFIG_INCOMPLETE`, `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`, `DEBUG_PREVIEW` upload block |
| Live Networking | **None** (`0` `INTERNET` perm, `0` HTTP/socket/TLS libs) |
| Legacy Floor | Android 7.0+ (`minSdk = 24`), ~2 GB RAM lightweight design, zero polling |

---

## 2. Exact Cashier Wire-Ready DTO Contracts (`OwnerSyncModels.kt`)

### 2.1 `SaleSyncPayload` (`lines 13-37` — 23 fields)

| Field | Kotlin Type | Nullability | Source / Notes |
|---|---|---|---|
| `outboxId` | `String` | Non-null | Local outbox row ID |
| `saleId` | `String` | Non-null | Immutable finalized sale ID |
| `idempotencyKey` | `String` | Non-null | Globally unique UUID v4 per sale |
| `businessId` | `String` | Non-null | Tenant ID (exact match enforced) |
| `localReference` | `String` | Non-null | Provisional `KJ-LOC-yyMMdd-XXXXXXXX` |
| `cashierId` | `String` | Non-null | `^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$` |
| `createdAtEpochMs` | `Long` | Non-null | UTC epoch milliseconds |
| `currencyCode` | `String` | Non-null | e.g., `"ETB"` |
| `currencyFractionDigits` | `Int` | Non-null | e.g., `2` (santim) |
| `subtotalMinor` | `Long` | Non-null | Integer minor units |
| `discountAmountMinor` | `Long` | Non-null | Integer minor units |
| `taxableBaseMinor` | `Long` | Non-null | Integer minor units |
| `taxAmountMinor` | `Long` | Non-null | Integer minor units |
| `taxMode` | `String?` | Nullable | `"EXCLUSIVE"` / `"INCLUSIVE"` / `null` |
| `taxRateBasisPoints` | `Int?` | Nullable | Basis points (`0..10_000`) / `null` |
| `grandTotalMinor` | `Long` | Non-null | Integer minor units |
| `roundingMode` | `String` | Non-null | `HALF_UP`/`HALF_EVEN`/`HALF_DOWN`/`DOWN`/`UP` |
| `paymentMethodCode` | `String` | Non-null | Currently `"CASH"` only |
| `paymentAmountDueMinor` | `Long` | Non-null | Integer minor units |
| `paymentAmountReceivedMinor` | `Long` | Non-null | Integer minor units |
| `paymentChangeDueMinor` | `Long` | Non-null | Integer minor units |
| `localPaymentReference` | `String` | Non-null | Unique local payment ref |
| `items` | `List<SaleSyncLineItemPayload>` | Non-null | Persisted line snapshots |

*Fields present locally on Cashier DB / domain but **omitted** from `SaleSyncPayload`:* `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`.  
*Fields absent on both DTO and `sales` table:* `shiftId` (`KJ-DB-005`), `ownerReference`, `customerId`, `refund*`.

### 2.2 `SaleSyncLineItemPayload` (`lines 84-98` — 13 fields)

| Field | Kotlin Type | Nullability |
|---|---|---|
| `saleItemId` | `String` | Non-null |
| `productId` | `String` | Non-null |
| `productNameSnapshot` | `String` | Non-null |
| `productCodeSnapshot` | `String?` | Nullable |
| `categoryNameSnapshot` | `String` | Non-null |
| `configurationSummary` | `String` | Non-null |
| `quantity` | `Int` | Non-null |
| `unitPriceSnapshotMinor` | `Long` | Non-null |
| `lineSubtotalMinor` | `Long` | Non-null |
| `discountAllocationMinor` | `Long` | Non-null |
| `taxAllocationMinor` | `Long` | Non-null |
| `finalLineTotalMinor` | `Long` | Non-null |
| `isTaxable` | `Boolean` | Non-null |

### 2.3 `SaleSyncAck` (`lines 103-127`)

| Variant | Fields | Cashier Outbox Behavior |
|---|---|---|
| `Accepted` | `ownerReference: String?`, `acceptedAtEpochMs: Long` | Transitions to `SYNCED` / `ACCEPTED_BY_OWNER` *(note: `ownerReference` not yet persisted in `sales`)* |
| `DuplicateAccepted` | `ownerReference: String?`, `acceptedAtEpochMs: Long` | Treated idempotently as `SYNCED` / `ACCEPTED_BY_OWNER` |
| `Rejected` | `reason: String` | Permanent failure — retained for operator review |
| `TransientFailure` | `reason: String` | Retryable up to `maxAttempts = 5` (`30s -> 15m` backoff) |
| `AuthFailed` | `reason: String` | Stops batch immediately; expires pairing |
| `BusinessMismatch` | `reason: String` | Stops batch immediately; fails closed |

### 2.4 `CatalogSyncPayload` (`lines 132-137` — 4 fields)

| Field | Kotlin Type | Notes |
|---|---|---|
| `businessId` | `String` | Exact match validated on envelope and every child item |
| `categories` | `List<CatalogCategory>` | Persisted atomically via `saveCatalogAtomically` |
| `products` | `List<CatalogProduct>` | Includes `isActive` & `isTaxable` locally; lacks persisted `discountEligible` / `modifierGroups` |
| `serverTimestampEpochMs` | `Long` | Cursor fallback; **`catalogVersion` is currently absent** |

---

## 3. Exact Evidence Requested from the Owner Workspace

To close `D-16` and advance any `C01–C13` contract to `VERIFIED`, the Owner team must provide:

1. **Owner Phase B2 Report** (missing from Cashier workspace) with exact file path and SHA-256 hash.
2. **Owner Room v12 Schema JSON** (`schemas/*.json`) with SHA-256 hash and entity list covering business/branch, catalog/category/modifier, transaction/item/payment, staff/role/shift, customer, refund, and device pairing/idempotency tables.
3. **`LanSecureChannel.kt` (full source or security excerpt)** detailing: HTTP framing parser limits, AEAD algorithm, key derivation, nonce generation, replay protection, and the exact 15-minute TTL logic.
4. **`CatalogSyncResponse` DTO source** confirming current field names/types (`unitPrice`, `isActive`, `isTaxable`, `catalogVersion`, `discountEligible`, `modifierGroups`, stock, images).
5. **Transaction Push / Offline DTO & Ingestion Handler source** confirming money type (`Double` vs `Long`), idempotency uniqueness constraint, discount/tax/refund/`customerId` fields, batching support, and ack format.
6. **Owner Auth, Pairing & Security Config** (`AndroidManifest.xml`, `network_security_config.xml`, PIN verification protocol, pairing/revocation endpoints, backup exclusion rules).
7. **Owner `ProtectedOperation` / Role Matrix** mapping Owner roles to the 9 Cashier fail-closed operations (`APPLY_DISCOUNT`, `CHANGE_ITEM_PRICE`, `CANCEL_ORDER`, `VOID_FINALIZED_SALE`, `PROCESS_REFUND`, `OPEN_CASH_DRAWER`, `CHANGE_BUSINESS_SETTINGS`, `MANAGE_STAFF`, `ACCESS_SENSITIVE_REPORTS`).
8. **Owner Business Metadata & Receipt Config** (legal name, address, phone, TIN/VAT, IANA timezone, receipt numbering sequence).

---

## 4. Joint Reconciliation Questions to Freeze Contract Spec `v1.0`

| # | Related IDs | Question Requiring Joint Answer |
|---|---|---|
| 1 | `C02` / `D-01` | Approve audited `LanSecureChannel` v2 raw `ServerSocket` HTTP+AEAD, or migrate both apps to TLS 1.2+ HTTPS with cert pinning / mTLS? |
| 2 | `C03` / `D-02`, `D-03` | Adopt 3-tier TTL (15-min channel, shift/idle cashier, long-lived pairing)? Online-only or local salted-hash offline PIN verify? Lockout threshold? |
| 3 | `C01` / `D-04` | Manual IP/port + one-time code, QR scan, or `NsdManager` mDNS? Single-use TTL & device limit? |
| 4 | `C04` / `D-05` | Single-store (`businessId` only) or multi-branch (`businessId` + `branchId`)? Canonical ID format? |
| 5 | `C05` / `D-07` | Lock `Long` integer minor units (santim) + rounding mode (`HALF_UP`/`HALF_EVEN`) + max cap? How will Owner migrate/convert existing `Double` ETB rows? |
| 6 | `C06` / `D-08`–`D-10` | Exact VAT/TOT rate(s), `INCLUSIVE`/`EXCLUSIVE`, pre- vs post-discount tax base, discount caps/eligibility, and mixed `FixedMinor` allocation rule? |
| 7 | `C07` / `D-11` | Monotonic `catalogVersion: Long` + `isActive` soft-delete + `isTaxable`? Include `modifierGroups`, `discountEligible`, stock, and images in v1.0? |
| 8 | `C08` / `D-12` | Final `SaleSyncPayload` v1.0 fields (`discountLabel`, `taxLabel`, `isProvisionalReference`, `shiftId`, `ownerReference`, multi-tender)? |
| 9 | `C09` / `D-06` | Single-item or batch (`max 20`) upload? `DuplicateAccepted` semantics? Align timeout with `120 s`? Post-`maxAttempts=5` escalation UX? |
| 10 | `C10` / `D-13` | Include append-only refunds/voids in v1.0 or defer to v1.1+? If included, define tax reversal, restock, offline policy, and override flow. |
| 11 | `C11` / `KJ-DB-005` | Add `sales.shiftId` FK and cash-drawer float/variance/Z-report sync in v1.0? |
| 12 | `C12` / `D-14` | Defer `customerId` to v1.1+, reserve nullable `customerId: String?`, or implement credit/B2B TIN in v1.0? |
| 13 | `C13` / `D-15` | Business legal header, TIN/VAT, IANA `businessTimeZoneId` (`KJ-TMP-001`), authoritative receipt numbering, `"COPY"` reprint rule, and ESC/POS printer spec? |

---

## 5. Non-Contract External Release Blockers (Tracked Separately)

| ID | Blocker | Current Cashier State | Owner / Authority |
|---|---|---|---|
| `KJ-BLK-002` | Physical ESC/POS printer model, interface (BT/USB/LAN), paper width (58/80mm), Ethiopic script support | `UnconfiguredReceiptPrinter` stub | Hardware / Business Owner |
| `KJ-REL-001` | Production reverse-domain `applicationId` | `"com.example"` (`app/build.gradle.kts:16`) | Business Owner |
| `KJ-CFG-004` | Release signing keystore (`my-upload-key.jks` + env secrets) | Absent in workspace | Release Engineer / Business Owner |
| `KJ-VIS-001` | Physical Android 7.0+ / ~2 GB RAM & Android 12+ device qualification + backup dry-run + release R8 size measurement | Unmeasured in headless container | QA / Hardware Owner |

---

## 6. Lightweight & Legacy Android Constraints (Mandatory for Joint Contract)

Any agreed Owner–Cashier wire protocol **MUST** remain viable on Android 7.0+ (API 24+) phones with ~2 GB RAM and low-power CPUs:
- **Zero continuous polling:** Prefer manual or foreground opportunistic sync triggers.
- **Bounded payload & batch size:** Enforce max HTTP/frame body size and keep FIFO batching bounded (e.g., `<= 20` sales per batch).
- **Minimal dependencies:** Favor native `org.json` / `java.net` or a single lightweight client only after APK-size/RAM review.
- **Pure integer arithmetic:** Avoid floating-point serialization and conversion overhead on money fields.
- **No `java.time` runtime requirement:** Keep wire timestamps as UTC `Long` epoch ms (desugaring-free on API 24+).
