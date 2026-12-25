# Kurt & Jambo — Cashier-Authored Owner–Cashier Integration Contract & DTO Specification (Harmonized Draft)

**Document ID:** `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_V1_0_DRAFT`  
**Revision:** `C3.2` (Reconciled with reported Owner O1–O5 updates & Cashier fail-closed payment hardening; preserves authoritative Phase B controlled totals)  
**Contract Version:** `1.0.0-draft`  
**Status:** **`DRAFT — PENDING OWNER ROOM v12 SOURCE AUDIT (D-16) & FORMAL STAKEHOLDER SIGN-OFF (D-01–D-15)`**  
**Phase C Authorization:** **NOT AUTHORIZED** — This draft does **NOT** authorize live pairing, networking, synchronization, transport selection, tax activation, schema migration, or commercial release.  
**Implementation Status:** **NOT WIRED** — Zero live networking, zero `INTERNET` permission, zero `network_security_config.xml` in `app/src/main/`, and all fail-closed defaults remain active (`FailClosedOwnerPairingGateway`, `FailClosedOwnerAuthRepository`, `UnspecifiedOwnerSessionPolicy`, `UnavailableOwnerSyncTransport`, `TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `DiscountAuthorizationPolicy.Unconfigured`, `FailClosedPermissionPolicy`, `FailClosedExternalPaymentGateway`, `UnconfiguredReceiptPrinter`).  
**Pre-C3.1 Document SHA-256:** `e6375d7195f37c43dafbac1d63b1687315bbf561a6cf282a48a1f911b81c1e35`

---

## 1. Evidence Boundary, Baseline Metrics (C1–C3) & Controlled Totals

### 1.1 Evidence Boundary

| Side | Workspace Status | Evidence Classification |
|---|---|---|
| **Kurt & Jambo Cashier** | Present — directly inspected | Verified against live Kotlin source, Gradle files, manifests, backup XMLs, KSP-exported Room schemas (`4.json`, `5.json`), and build/test outputs. |
| **Kurt & Jambo Owner** | **Absent — NOT in workspace** (`NO_OWNER_B2_REPORT_IN_WORKSPACE`) | **Every Owner-side fact in this document is `REPORTED — NOT DIRECTLY VERIFIED`.** Neither Owner source (`LanSecureChannel.kt`, `CatalogSyncResponse`, push/offline DTOs, `ServerSocket` framing, exact-money utility, transaction validator) nor Owner Room `v12` schema JSON (`12.json`) exists here. Owner O1–O5 updates (`cash`, `telebirr`, `cbe`, `credit`, `split` lowercase fail-closed payment IDs, exact-money utility, transaction validator, bounded server protections, improved device authorization/revocation, reported `86/86` regression tests) were supplied in the joint compatibility task brief only and remain unverified against Owner source until `D-16` is executed. |

### 1.2 Verified Cashier Baseline Metrics (Post-Batch C1–C3)

| Baseline Metric | Verified Value | Notes |
|---|---|---|
| **Room Schema Version** | `v5` (`4.json`, `5.json` unchanged) | `identityHash = 4a3a47cf7f63878e49884771f47ce6bd`; `minSdk = 24`, `targetSdk = 37`, `applicationId = com.example` |
| **Project / App Naming (C1)** | `rootProject.name = "Kurt & Jambo Cashier"` | Redundant `<activity .MainActivity android:label>` removed; `<application>` label preserved |
| **Launcher Resources (C1)** | Density-qualified WebP drawables (`20,010 B` total) | Original JPEG preserved in `evidence/launcher_backup/`; `UnusedResources = 0` in release |
| **Unit Tests (C2)** | **`150 / 150` passed** (`18` test classes) | `0` failures, `0` errors, `0` skipped; `0` Compose test deprecation warnings (migrated to `androidx.compose.ui.test.junit4.v2.createComposeRule`) |
| **Receipt TimeZone Hook (C2)** | **Implemented** (`ReceiptModels.kt`) | Injectable `timeZoneId: String? = null`, `resolvedTimeZone()`, `formatTimestamp(timeZone: TimeZone = resolvedTimeZone())`, optional `timeZone: TimeZone? = null` on `fromFinalizedSale` and `ReceiptFormatter.formatPlainText`; defaults to `TimeZone.getDefault()`, uses `java.util.TimeZone` + `SimpleDateFormat` (`Locale.US`), **zero `java.time`**. Policy decision (`D-15` / `businessTimeZoneId`) remains `PENDING` |
| **Release R8 `classes.dex` (C2)** | **`3,051,312` bytes raw** (`1,538,343` bytes compressed) | `DEBUG_PREVIEW`, `FirebaseAppCheckDebugRegistrar`, and `Ljava/time/` absent from release DEX |
| **Shrunk Release Resources (C2)** | **`344,625` bytes** | `.ap_` shrunk resource artifact |
| **Debug APK Size (C2)** | **`21,029,338` bytes** | Unchanged by docs-only C3/C3.1 |
| **Physical-Device Benchmarks** | **UNMEASURED** | Pending `KJ-VIS-001` (~2 GB RAM & API 24+/12+ hardware qualification) |

### 1.3 Authoritative `C01–C13` Controlled Status Totals

Source of truth: `KURT_JAMBO_JOINT_OWNER_CASHIER_C01_C13_MATRIX.md` (line 5), `KURT_JAMBO_JOINT_OWNER_CASHIER_CONTRACT_SPEC_V1.md` (lines 63–70), `KURT_JAMBO_JOINT_OWNER_CASHIER_PHASE_B_COMPLETION_REPORT.md` (lines 12–19), `KURT_JAMBO_CASHIER_PHASE_B3_C01_C13_RECONCILIATION.md` (lines 6–11), and `KURT_JAMBO_CASHIER_PHASE_B3_COMPLETION_REPORT.md` (line 26).

| Controlled Status | Authoritative Count | Contract IDs |
|---|---:|---|
| **`VERIFIED`** | **0 / 13** | *(None — Owner source absent and zero joint approvals signed)* |
| **`PROPOSED`** | **1 / 13** | `C09` |
| **`CONFLICT`** | **5 / 13** | `C03`, `C05`, `C06`, `C07`, `C08` |
| **`MISSING`** | **5 / 13** | `C01`, `C04`, `C10`, `C11`, `C13` |
| **`REQUIRES BUSINESS APPROVAL`** | **2 / 13** | `C02`, `C12` |
| **Total** | **13 / 13** | Complete inventory |

> **Recorded Governance Discrepancy Notice (Do Not Silently Override):** The Batch C3.1 request listed totals `VERIFIED: 0, PROPOSED: 4, CONFLICT: 6, MISSING: 1, REQUIRES BUSINESS APPROVAL: 2`. **Zero documents in this workspace contain those counts.** Every authoritative Phase B and Phase B3 governance record on disk records `VERIFIED: 0, PROPOSED: 1 (C09), CONFLICT: 5 (C03, C05, C06, C07, C08), MISSING: 5 (C01, C04, C10, C11, C13), REQUIRES BUSINESS APPROVAL: 2 (C02, C12)`. Pursuant to the no-fabrication rule, this document preserves the **repository-verified authoritative Phase B totals** until an updated joint/Owner reconciliation matrix explicitly justifies any reclassification.

---

## 2. Permanent Lightweight & Legacy Android Requirements (Mandatory for Future Phase C)

1. **Android 7.0+ (API 24+) Compatibility:** No `java.time` runtime dependency (without desugaring), no TLS 1.3-only assumption (TLS 1.2+ guaranteed on API 24+), no SQLite window functions, no `java.util.Base64`.
2. **Low-End Hardware (~2 GB RAM / Low-Power CPU):**
   - Bounded transport payload sizes (proposed cap: `1 MiB` per response page / `256 KiB` per sale upload — pending `D-01` / `D-06`).
   - Paginated catalog sync (proposed `<= 100` products per page).
   - Bounded FIFO upload batch: `SyncRetryPolicy.DEFAULT_BATCH_SIZE = 20` sales per run.
   - Zero continuous background polling; manual trigger or explicitly approved bounded foreground retry only (`D-06`).
   - Prefer zero-dependency `org.json` and platform APIs already present on device; measure APK/R8 DEX delta, cold start, and RSS RAM before adding any dependency.
   - Run all DB, crypto, JSON, and I/O off the main thread (`Dispatchers.IO`, `Mutex`-serialized).
3. **Integer Minor-Unit Money Only (Proposed Standard — `C05` / `D-07`):** Zero `Float`/`Double` in JSON or financial DTOs; signed 64-bit integer (`Long`) minor units (santim for `ETB`, `fractionDigits = 2`).
4. **Tenant Isolation (`C04` / `D-05`):** Every envelope, catalog row, sale, and ack must carry non-blank `businessId` matching both active session and verified pairing record; mismatch halts batch immediately and fails closed (`BusinessMismatch`).
5. **Debug Isolation:** `SessionSource.DEBUG_PREVIEW` sessions and `SyncOutboxStatus.BLOCKED_DEBUG_PREVIEW` records must never be transmitted or accepted.

---

## 3. Joint Envelope & Error Code Contract (`PROPOSED — NOT IMPLEMENTED`)

### 3.1 Proposed Shared JSON Envelope (NOT Verified on Owner Side)

> **Separation Notice:** This JSON structure is a **proposed wire contract**, not existing Kotlin code in Cashier `app/src/main/`. Database versions (`Room v5` vs `REPORTED Room v12`) are internal storage versions and **must never be coupled on the wire** — only `contractVersion` governs interoperability.

```json
{
  "contractVersion": "1.0.0",
  "requestId": "uuid-v4",
  "businessId": "string (non-blank)",
  "branchId": "string | null (optional, pending D-05)",
  "sentAtEpochMs": 1798151400000,
  "payload": {}
}
```

### 3.2 Canonical Error Codes (Proposed)

| Proposed Wire Code | Cashier Mapping | Retryable? | Required Behavior |
|---|---|---|---|
| `CONTRACT_VERSION_UNSUPPORTED` | `Rejected` / `Unavailable` | No | Halt sync; require compatible app update |
| `AUTH_REQUIRED` / `TOKEN_EXPIRED` | `AuthFailed` | No (re-auth) | Halt batch immediately; preserve unsynced sales |
| `BUSINESS_MISMATCH` | `BusinessMismatch` | No | Halt batch immediately; transition to `MISMATCH_FAILED` |
| `PAIRING_REVOKED` | `OwnerPairingResult.Rejected` | No | Clear local pairing status; keep offline sales intact |
| `VALIDATION_FAILED` | `Rejected` | No | Persist rejection reason; never auto-retry |
| `TAX_POLICY_MISMATCH` | `Rejected` | No | Block upload until financial policy reconciled |
| `DUPLICATE_IDEMPOTENCY_KEY` | `DuplicateAccepted` | No | Treat as durably accepted; persist `ownerReference` (if `MIGRATION_5_6` approved) |
| `RATE_LIMITED` / `SERVER_UNAVAILABLE` | `TransientFailure` | Yes (bounded) | Retain in `sync_outbox` with exponential backoff |
| `PAYLOAD_TOO_LARGE` | `Rejected` / `TransientFailure` | No | Split batch or investigate oversized payload |

---

## 4. Contract Specifications by Authoritative ID (`C01–C13`)

### 4.1 `C01` — Discovery, Pairing & Device Handshake (`MISSING` | Decision `D-04` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `OwnerPairingGateway` / `FailClosedOwnerPairingGateway`, `OwnerPairingRecord`, `OwnerPairingSnapshot` (`OwnerConnectionModels.kt:45-92,127-169`), `KeystoreOwnerPairingStorage` AES-256-GCM (`OwnerPairingStorage.kt:61-262`), `RoomOwnerSyncCoordinator.pairWithOwner` / `unpair` (`OwnerSyncEngine.kt:137-229`). Zero discovery, QR, or mDNS code. **`deviceId` is currently MISSING** across `OwnerPairingRecord`, `OwnerPairingRequest`, `OwnerPairingStorage`, `SaleSyncPayload`, and Room `v5`.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Frozen at Room `v12` with live pairing disabled; Owner O1–O5 brief reports improved device authorization and revocation, but no QR/mDNS/endpoint format or revocation wire payload has been supplied.
- **Proposed Wire DTO (Separate From Actual Kotlin):**
  - *Pairing Request (Cashier → Owner, proposed JSON):* `{ "contractVersion": "1.0.0", "pairingPayload": "string", "deviceId": "uuid-per-install", "deviceName": "string", "cashierId": "2..24 chars", "appVersionName": "string", "requestedAtEpochMs": 0 }`
  - *Pairing Response (Owner → Cashier, proposed JSON):* `{ "pairedBusinessId": "string", "branchId": "string|null", "pairedBusinessName": "string|null", "pairedOwnerId": "string", "pairedAtEpochMs": 0, "lastVerifiedEpochMs": 0, "expiresAtEpochMs": 0|null, "connectionToken": "REDACTED", "verificationStatus": "UNVERIFIED|VERIFIED|MISMATCH_FAILED" }`
- **Open Options (`D-04`, `PENDING`):** Manual IP/port + one-time code + fingerprint (**0 deps**), `NsdManager` mDNS + code (**0 deps**), or QR scan (adds camera/scanner size cost — CameraX currently commented out).

### 4.2 `C02` — Transport Framing, Encryption & LAN Security (`REQUIRES BUSINESS APPROVAL` | Decision `D-01` `PENDING`)
- **Actual Cashier Kotlin Implementation:** **Zero** networking code, zero `INTERNET` permission, zero `network_security_config.xml`, zero HTTP/TLS/socket libs (`OkHttp`, `Retrofit`, `Moshi` commented out in `app/build.gradle.kts:117,134-138`); `UnavailableOwnerSyncTransport` active (`OwnerSyncModels.kt:172-190`).
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD.
- **Transport Decision (`D-01`, `PENDING` — NO Option Selected or Approved):**
  - *Option A:* Owner raw `ServerSocket` HTTP + `LanSecureChannel` v2 AEAD *(requires full line-by-line cryptographic & HTTP-parser audit before approval)*.
  - *Option B:* Standard TLS 1.2+ HTTPS with pinned self-signed cert / mTLS *(listed in Phase B Transport Report as a technical candidate; **NOT approved** and requires Owner freeze exception + stakeholder sign-off)*.
  - *Option C:* Hybrid (TLS + signed envelope / AEAD; higher CPU/RAM cost on ~2 GB RAM devices).
- **Mandatory Guardrails Regardless of Approved Option:** Global `cleartextTrafficPermitted="false"` (**explicitly including API 24–27**), strict header/body byte caps, bounded connect/read timeouts, replay protection, zero trust-all `X509TrustManager`, and certificate/pin backup rotation plan.
- **Draft Reference XML (NOT Active — Do NOT place in `app/src/main/res/xml/` until `D-01` is signed off):**
```xml
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <certificates src="system" />
        </trust-anchors>
    </base-config>
</network-security-config>
```

### 4.3 `C03` — Authentication, Credential Exchange & Session Lifecycle / TTL (`CONFLICT` | Decisions `D-02`, `D-03` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `FailClosedOwnerAuthRepository`, `LoginInputValidator` (PIN 4–8 digits, ID `^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$`), `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`, `AuthModels.kt:37-44`), `SessionManager` (`SessionManager.kt:22-196`), `PinHashVerifier` PBKDF2-HMAC-SHA256 `120,000` iter with `CharArray` wipe (`PinHashVerifier.kt:13-94`), `KeystoreSessionStorage` (`SessionStorage.kt:46-161`).
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** `LanSecureChannel.kt` enforces a hardcoded **15-minute session TTL**; Owner O1–O5 brief reports improved device authorization and revocation, but login/refresh/revocation endpoint shapes and wire codes have not been supplied.
- **Conflict & Revocation Gap:** Applying a 15-minute transport TTL directly to `CashierSession.expiresAtEpochMs` would force mid-checkout logouts. Additionally, `BusinessIdentityVerifier` enforces `pairingRecord.isRevoked`, **but `SaleSyncAck` lacks a distinct `DeviceRevoked` / `PairingRevoked` variant** — `OwnerSyncEngine.kt` on `AuthFailed` currently sets `expiresAtEpochMs = clockMs()` instead of flipping `isRevoked = true` and clearing `connectionToken`. `D-02` evaluates single 15-min TTL vs decoupled 3-tier TTL (channel vs cashier idle/shift vs pairing) vs short access + refresh token. `D-03` resolves online-only PIN check vs Keystore-stored salted PBKDF2 verifier hash for offline sign-in + brute-force lockout/cooldown.

### 4.4 `C04` — Business Identity & Multi-Tenant Isolation (`MISSING` | Decision `D-05` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `businessId` column & index enforced on all 11 Room `v5` tables; `BusinessVerificationStatus` (`UNVERIFIED`, `VERIFIED`, `MISMATCH_FAILED`) and `BusinessIdentityVerifier` (`OwnerConnectionModels.kt:24-28,188-271`); enforced in `RoomOwnerSyncCoordinator` (`OwnerSyncEngine.kt:182-195,265-283,350-359,511-535`).
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** No `businessId` format, branch model, or tenant verification payload supplied.
- **Proposed Wire Fields (Restored From Authoritative Records):**
  - `businessId: String` (required, non-blank exact-match trimmed canonical ID)
  - `branchId: String?` (optional — **pending `D-05` single-store vs multi-branch scope decision**)
  - `businessDisplayName: String`
  - `verificationStatus: String` (`UNVERIFIED | VERIFIED | MISMATCH_FAILED`)
- **Invariant:** Changing `businessId` on a device requires explicit unpair + re-pair (never silent overwrite).

### 4.5 `C05` — Money Representation, Minor-Unit Conversion & Rounding (`CONFLICT` | Decision `D-07` `PENDING`)
- **Actual Cashier Kotlin Implementation:** **100% integer `Long` minor units** (`CurrencyConfig("ETB", 2)`), `BigInteger` intermediates, 5 `FinancialRoundingMode` values (`HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, `UP`); zero `Float`/`Double` in `FinancialEngine.kt` or `SaleFinalizerRepository.kt`.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Prior Phase B reports indicated Owner stored money as `Double` ETB; **Owner O1–O5 task brief reports a new exact-money utility**, but its exact representation, wire format, rounding mode, and overflow bounds are not in this workspace (`D-16` pending).
- **Proposed Wire Standard (`D-07`, `PENDING`):** Compare `Long` integer minor units (santim, `1 ETB = 100 santim`), exact decimal string, and `Double` (unsafe for accounting). If a transition adapter converts legacy `Double` → `Long`, it must use `BigDecimal.valueOf(value)` (reject `NaN`, `Infinity`, negative, `scale() > fractionDigits` unless rounding is approved with audit log), `movePointRight(fractionDigits).toBigIntegerExact()`, and cap `<= 9_999_999_999_999L`. **Never** use `(amount * 100).toLong()`.
- **Pending Approvals:** Wire unit, rounding mode (`HALF_UP` vs `HALF_EVEN`), currency scope (`ETB` only vs multi-currency), and max single-line/order cap.

### 4.6 `C06` — Tax, Discount & Line-Allocation Rules (`CONFLICT` | Decisions `D-08`, `D-09`, `D-10` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `TaxConfiguration` (`Unconfigured` active default → blocks checkout with `FINANCIAL_CONFIG_INCOMPLETE`, `ZeroTax`, `Configured`), `TaxMode` (`EXCLUSIVE`, `INCLUSIVE`), `DiscountSpec` (`None` active default, `FixedMinor`, `PercentageBps`), `DiscountAuthorizationPolicy.Unconfigured`, `ProtectedOperation.APPLY_DISCOUNT` denied fail-closed, `products.isTaxable` persisted in Room `v5` (`MIGRATION_4_5`), largest-remainder `BigInteger` line allocations persisted in `sale_items`, and fail-closed `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` for mixed taxable/exempt `FixedMinor` overlap (`applyAfterDiscount = true`). `CartLineItem.toFinancialLineInput()` still sets `discountEligible = true` (`CartModels.kt:93`).
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Transaction push/offline DTOs **lack discount fields**; tax/discount/order rules uninspected.
- **Proposed Financial Policy & Breakdown Fields (Restored From Authoritative Records — Separate From Actual Kotlin):**
  - `taxPolicyType`: `"ZERO_TAX"` | `"CONFIGURED"` *(explicitly distinguishes 0% tax from unconfigured; proposed under `C06` / `D-08`)*
  - `taxMode`: `"EXCLUSIVE"` | `"INCLUSIVE"` | `null`
  - `taxRateBasisPoints`: `Int?` (`0..10_000`)
  - `taxLabel`: `String?` *(exists in Cashier `LocalSaleEntity`, omitted from current `SaleSyncPayload`)*
  - `applyTaxAfterDiscount`: `Boolean`
  - `roundingMode`: `String` (`FinancialRoundingMode.name`)
  - `discountType`: `"NONE"` | `"FIXED_MINOR"` | `"PERCENTAGE_BPS"` *(proposed under `C06` / `D-09`)*
  - `discountRateBps`: `Int?` *(when `discountType == "PERCENTAGE_BPS"`, proposed under `C06` / `D-09`)*
  - `discountLabel`: `String?` *(exists in Cashier `LocalSaleEntity`, omitted from current `SaleSyncPayload`)*
  - `discountAuthorizedBy`: `String?` *(staff/supervisor ID authorizing discount, proposed under `C06` / `D-09`)*
  - `mixedFixedDiscountTaxRule`: `PENDING` (`D-10`: Option 1 proportional largest-remainder / Option 2 taxable-first / Option 3 exempt-first / **Option 4 active fail-closed reject**).

### 4.7 `C07` — Catalog Sync Downlink, Versioning, Activation & Taxability (`CONFLICT` | Decision `D-11` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `CatalogSyncPayload(businessId, categories, products, serverTimestampEpochMs)` (`OwnerSyncModels.kt:132-137`) lacks `catalogVersion`. `CatalogProduct` & `LocalProductEntity` **have `isActive: Boolean` and `isTaxable: Boolean = true`** (`CatalogModels.kt:141,144`, `CatalogEntities.kt:46,49-50`), persisted via `@Transaction saveCatalogAtomically` (`CatalogDao.kt:106-117`). `modifierGroups` exists in domain but is **not persisted** in `LocalProductEntity`; `discountEligible` is **absent** from `LocalProductEntity`.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** **`CatalogSyncResponse` lacks `catalogVersion` and `isActive`**; `isTaxable`, `discountEligible`, and `modifierGroups` unconfirmed.
- **Explicit Owner/Cashier `isActive` Compatibility Note:**
  - **Cashier** expects and persists `isActive: Boolean` on both `product_categories` and `products` so deactivated/archived items are hidden safely without breaking historical `sales`/`sale_items` references.
  - **Owner** `CatalogSyncResponse` is **`REPORTED — NOT DIRECTLY VERIFIED` to omit `isActive`**.
  - **Required Contract Rule (Proposed):** Owner **must** supply explicit `isActive: Boolean` (`false` for deactivated/archived items rather than silent omission), and both sides **must** add monotonic `catalogVersion: Long` per `businessId` (`D-11`).
- **Proposed `CatalogSync` JSON Fields (Separate From Actual Kotlin):**
  - *Request:* `businessId`, `branchId?`, `sinceEpochMs?`, `sinceCatalogVersion?`, `pageToken?` (`<= 100` products/page).
  - *Response:* `businessId`, `branchId?`, `serverTimestampEpochMs`, `catalogVersion` *(missing on both)*, `isFullSnapshot` *(proposed)*, `nextPageToken?` *(proposed)*, `categories[]`, `products[]` (`id`, `businessId`, `categoryId`, `categoryName`, `name`, `code?`, `barcode?`, `description?`, `unitPriceMinor`, `currencyCode`, `isAvailable`, `isActive` **[Owner gap]**, `trackStock`, `stockQuantity?`, `isTaxable` **[Cashier v5; Owner unconfirmed]**, `discountEligible` **[proposed; not persisted on Cashier]**, `modifierGroups[]` **[proposed; not persisted on Cashier]**, `updatedAtEpochMs`).

### 4.8 `C08` — Transaction Submission, DTO Schema & Idempotency (`CONFLICT` | Decision `D-12` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `SaleSyncPayload` (`23` fields) + `SaleSyncLineItemPayload` (`13` fields) (`OwnerSyncModels.kt:13-98`):
  - *Header (23 fields present in Kotlin):* `outboxId`, `saleId`, `idempotencyKey`, `businessId`, `localReference`, `cashierId`, `createdAtEpochMs`, `currencyCode`, `currencyFractionDigits`, `subtotalMinor`, `discountAmountMinor`, `taxableBaseMinor`, `taxAmountMinor`, `taxMode`, `taxRateBasisPoints`, `grandTotalMinor`, `roundingMode`, `paymentMethodCode`, `paymentAmountDueMinor`, `paymentAmountReceivedMinor`, `paymentChangeDueMinor`, `localPaymentReference`, `items[]`.
  - *Line Item (13 fields present in Kotlin):* `saleItemId`, `productId`, `productNameSnapshot`, `productCodeSnapshot?` (**note:** currently hardcoded `null` in `SaleFinalizerRepository.kt:327` because `CartLineItem` omits `productCode`), `categoryNameSnapshot`, `configurationSummary`, `quantity`, `unitPriceSnapshotMinor`, `lineSubtotalMinor`, `discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `isTaxable`.
  - *Payment Identifiers & Fail-Closed Hardening (C3.2):* Persisted Cashier `PaymentMethod` codes remain uppercase (`CASH`, `CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`, `CREDIT`). `PaymentMethod.fromCodeOrNull(...)` now enforces exact fail-closed parsing in `SaleFinalizerRepository` and `TransactionHistoryRepository` (removing prior silent coercion to `CASH`). An isolated `OwnerPaymentMethodCodec` (`OwnerPaymentMethodCodec.kt`) models Owner's 5 lowercase wire codes without altering `SaleSyncPayload.paymentMethodCode`: only `CASH ↔ cash` and `CREDIT ↔ credit` map 1:1; `CARD`, `MOBILE_MONEY`, `BANK_TRANSFER`, `telebirr`, `cbe`, and `split` fail closed pending approval.
  - *SQL Hardcoding & Split-Payment Hazard:* `SaleDao.kt:285`, `ReportingDao.kt:149,181,270,313`, and `StaffShiftDao.kt:181,216,267` hardcode `p.method = 'CASH'` and aggregate with `MIN(method)` per `saleId`. Enabling multi-row `split` payments without updating those queries would misclassify `cashSalesMinor`.
  - *Present in Room `v5` but omitted from current `SaleSyncPayload`:* `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`.
  - *Absent in Room `v5` `sales`:* `shiftId` (`KJ-DB-005`), `deviceId`, `ownerReference` persistence (returned in `SaleSyncAck` but dropped in `OwnerSyncEngine.kt:385-407`), `customerId` (`0` hits), `refund*`.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Owner O1–O5 brief reports explicit lowercase payment identifiers **`cash`, `telebirr`, `cbe`, `credit`, `split`** (unknown values fail closed), a new **transaction validator**, and **bounded server protections**. Exact wire DTO shapes (including `customerId`, discount, refund, split breakdown, and `Double` vs exact-money serialization) remain uninspected in source (`D-16`).
- **Proposed Wire Additions (Separate From Actual Kotlin — Pending `D-12` / `D-09` / `D-05` / `D-14`):** `contractVersion`, `branchId?`, `deviceId?`, `isProvisionalReference`, `cashierDisplayName`, `shiftId?`, `taxPolicyType`, `taxLabel?`, `discountType`, `discountRateBps?`, `discountLabel?`, `discountAuthorizedBy?`, `encodedSelectedOptions?`, optional `customerId?` (`C12` / `D-14`), and explicit decision on Owner lowercase payment wire codes + single vs multi-tender `payments[]` (`split`).
- **Required Server-Side Invariants:** Non-empty `items` with `quantity > 0`; exact line sums equal `subtotalMinor`, `discountAmountMinor`, `taxAmountMinor`, and `grandTotalMinor`; `paymentAmountDueMinor == grandTotalMinor`; `paymentAmountReceivedMinor - paymentAmountDueMinor == paymentChangeDueMinor >= 0`; strict payment identifier validation failing closed on unknown values; strict deduplication on **`UNIQUE(businessId, idempotencyKey)`** returning `DuplicateAccepted` with original `ownerReference`. (Note: Cashier Room `v5` enforces global `UNIQUE(idempotencyKey)`, which is stricter than composite.)

### 4.9 `C09` — Offline Queue, Retry, Recovery & Conflict Resolution (`PROPOSED` | Decision `D-06` `PENDING`)
- **Actual Cashier Kotlin Implementation (Complete Local Engine):** `sync_outbox` (`UNIQUE idempotencyKey`), `Mutex`-serialized `RoomOwnerSyncCoordinator`, crash recovery (`staleInProgressMs = 120_000L`), FIFO batch (`batchSize = 20`), pure-integer exponential backoff (`maxAttempts = 5`, `baseBackoffMs = 30_000L`, `30s → 60s → 120s → 240s → 480s`, cap `maxBackoffMs = 900_000L`), immediate batch halt on `AuthFailed`/`BusinessMismatch`, zero background polling. `LocalSyncOutboxEntity.payloadSummary` is summary-only; payloads are rebuilt at upload time from immutable `sales`/`sale_items`/`payments`.
- **Allowed Outbox Transitions (`SyncStateTransitionGuard`):** `PENDING → IN_PROGRESS | FAILED`; `IN_PROGRESS → SYNCED | FAILED | PENDING` (crash recovery); `FAILED → PENDING | IN_PROGRESS`; `SYNCED` & `BLOCKED_DEBUG_PREVIEW` are terminal.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Frozen at Room `v12`, live sync disabled; Owner O1–O5 brief reports bounded server protections, but batch/ack/dedup/revocation endpoints remain uninspected.
- **Proposed `SaleSyncAck`:** `Accepted(ownerReference?, acceptedAtEpochMs)`, `DuplicateAccepted(ownerReference?, acceptedAtEpochMs)`, `Rejected(reason)`, `TransientFailure(reason)`, `AuthFailed(reason)`, `BusinessMismatch(reason)`, plus proposed **`DeviceRevoked(reason)`** *(missing today — needed to flip `isRevoked = true` and wipe `connectionToken`)*.
- **Open Operational Items (`D-06`, `PENDING`):** Single vs batch (`max 20`), manual vs opportunistic foreground trigger, timeout alignment (`120 s`), clock-skew handling (never drop legitimate offline sales for clock drift), escalation after `maxAttempts = 5`, persisting `ack.ownerReference`, and handling `DeviceRevoked`.

### 4.10 `C10` — Refunds, Voids & Reversals (`MISSING` | Decision `D-13` `PENDING`)
- **Actual Cashier Kotlin Implementation:** **Not implemented** (`0` `processRefund`/`voidSale` methods); sales strictly immutable; `PROCESS_REFUND` & `VOID_FINALIZED_SALE` denied fail-closed. Only pure read-only helper `FinancialEngine.calculateCappedLineRefundMinor(...)` exists (`FinancialEngine.kt:738-764`).
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Push/offline DTOs lack refund fields.
- **Decision Needed (`D-13`, `PENDING`):** Defer to `v1.1+` (immutable sales only in `v1.0`) vs append-only adjustment DTOs linked by `originalSaleId` with tax reversal, supervisor override (`C11`), and restock rules.

### 4.11 `C11` — Staff, Roles, Permissions & Shift Sync (`MISSING` | Cross-Ref `D-12` `PENDING`)
- **Actual Cashier Kotlin Implementation:** Local Room `v5` tables `staff_profiles` (composite PK `(businessId, staffId)`, zero PINs/passwords) and `cashier_shifts` (`KJ-SHF-yyMMdd-XXXXXXXX`, isolated by `sessionSource`), `RoomStaffAndShiftRepository`, 9 fail-closed `ProtectedOperation` entries (`FailClosedPermissionPolicy`). Known gap `KJ-DB-005`: `sales` table lacks `shiftId` FK.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** No staff directory, RBAC, override, or shift-reconciliation contract supplied.
- **Open Needs:** Role/permission mapping to all 9 `ProtectedOperation` values, supervisor PIN override token, decision on `sales.shiftId` (`MIGRATION_5_6`), and cash-drawer opening float / variance / Z-report scope.

### 4.12 `C12` — Customer Identity (`customerId`) (`REQUIRES BUSINESS APPROVAL` | Decision `D-14` `PENDING`)
- **Actual Cashier Kotlin Implementation:** **`0` occurrences** of `customerId` in `app/src/main/`; `PaymentMethod.CREDIT` disabled fail-closed.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** Push/offline DTOs lack `customerId`.
- **Decision Needed (`D-14`, `PENDING`):** Defer to `v1.1+`, reserve optional nullable `customerId: String? = null` hook, or full customer/credit/B2B TIN scope (requires legal/privacy review).

### 4.13 `C13` — Receipts, Fiscal Numbering, Timezone & Business Metadata (`MISSING` | Decision `D-15` `PENDING`)
- **Actual Cashier Kotlin Implementation:** `ReceiptDocument` & `ReceiptFormatter` (`DEFAULT_BRAND_NAME = "Kurt & Jambo Restaurant"`, nullable address/contact), provisional `KJ-LOC-yyMMdd-XXXXXXXX` ref (`isProvisionalReference = true`, UTC date, 32-bit random entropy `KJ-FIN-005`), **Batch C2 injectable `TimeZone` hook** (defaults to `TimeZone.getDefault()`, zero `java.time`), `UnconfiguredReceiptPrinter` stub, native `ACTION_SEND` text share.
- **Owner Implementation:** **`REPORTED — NOT DIRECTLY VERIFIED`:** No business header, TIN/VAT, receipt numbering, timezone, or printer contract supplied.
- **Proposed Business Metadata Downlink JSON (Restored From Authoritative Records — Separate From Actual Kotlin):**
  - `businessLegalName: String` *(legal entity name on receipt)*
  - `branchName: String?` *(optional, linked to `C04` / `D-05`)*
  - `addressLine: String?`
  - `contactPhone: String?`
  - `tinNumber: String?` *(taxpayer identification number)*
  - `vatRegistrationNumber: String?` *(VAT registration number, if applicable)*
  - `receiptFooter: String?` *(approved receipt footer disclaimer)*
  - `businessTimeZoneId: String` *(IANA ID, e.g., `"Africa/Addis_Ababa"` — feeds Batch C2 `TimeZone` hook; confirm with business owner)*
  - `receiptNumberingMode: "PROVISIONAL_ONLY" | "SERVER_SEQUENTIAL" | "FISCAL_DEVICE"`
- **Hardware Dependency (`KJ-BLK-002`):** ESC/POS printer model, BT/USB/LAN interface, 58mm vs 80mm width, Ethiopic script raster/font mode, drawer kick-out policy.

---

## 5. Room `v5 → v6` Readiness Blueprint (`NOT APPLIED — PENDING PHASE C APPROVAL`)

Room `v5` (`4.json`, `5.json`) remains frozen and untouched. **Only if approved after `D-16` and signed `D-01–D-15`**, a single non-destructive `MIGRATION_5_6` should bundle confirmed additions:

```sql
-- PROPOSED ONLY (NOT applied in Room v5):
-- 1. KJ-DB-005 (if C11 / D-12 approves direct shift linkage):
ALTER TABLE `sales` ADD COLUMN `shiftId` TEXT DEFAULT NULL;
CREATE INDEX IF NOT EXISTS `index_sales_businessId_shiftId` ON `sales` (`businessId`, `shiftId`);

-- 2. Owner reference persistence (C08 / C09 / D-06 / D-12 ack.ownerReference):
ALTER TABLE `sales` ADD COLUMN `ownerReference` TEXT DEFAULT NULL;

-- 3. Device identity (C01 / C08 / D-04 / D-12 — if approved for per-install auditing/revocation):
-- ALTER TABLE `sales` ADD COLUMN `deviceId` TEXT DEFAULT NULL;

-- 4. Multi-branch scoping (ONLY if C04 / D-05 selects multi-branch):
-- ALTER TABLE `sales` ADD COLUMN `branchId` TEXT DEFAULT NULL;

-- 5. Explicit tax policy snapshot (ONLY if C06 / D-08 requires distinguishing ZERO_TAX vs CONFIGURED on sales):
-- ALTER TABLE `sales` ADD COLUMN `taxPolicyType` TEXT DEFAULT NULL;

-- 6. Catalog sync enhancements (ONLY if C06 / C07 / D-09 / D-11 approve):
ALTER TABLE `products` ADD COLUMN `discountEligible` INTEGER NOT NULL DEFAULT 1;
-- Optional separate table: catalog_sync_metadata (businessId, catalogVersion, lastFullSyncEpochMs)
-- Optional cart_items.productCode snapshot to populate sale_items.productCodeSnapshot.
-- Optional modifierGroups storage if Owner catalog supplies modifiers.

-- 7. Payment identifiers & multi-tender/split strategy (C08 / D-12):
-- Update hardcoded p.method = 'CASH' and MIN(method) queries in SaleDao, ReportingDao, StaffShiftDao
-- before enabling 'split' or changing stored wire codes.

-- 8. Optional customerId (ONLY if C12 / D-14 selects Option B or C):
-- ALTER TABLE `sales` ADD COLUMN `customerId` TEXT DEFAULT NULL;

-- 9. Optional refund/void tables (ONLY if C10 / D-13 selects Option B in v1.0).
```

---

## 6. Numbering Crosswalk (`Old C3 Draft Reference → Authoritative Phase B Reference`)

| Old C3 Draft Section / Text | Old C3 Draft Citation | Authoritative Phase B Reference | Correction Made in C3.1 |
|---|---|---|---|
| `§3` Pairing & Authentication | `C01`, `C02`, `C03` / `D-05`, `D-06`, `D-13` | `C01` (`D-04`), `C03` (`D-02`, `D-03`) | Split pairing (`C01`/`D-04`) and auth/session TTL (`C03`/`D-02`,`D-03`); removed erroneous `C02`/`D-05`/`D-06`/`D-13` citations |
| `§3.2` `businessTimeZoneId` | Placed only under Pairing (`C01`) | `C13` (`D-15`) | Moved canonical receipt timezone & fiscal metadata to `§4.13` (`C13`/`D-15`) |
| `§4` Catalog Downlink | `C04`, `C06` / `D-01..D-04`, `D-10` | `C07` (`D-11`) *(catalog)*; `C06` (`D-08`–`D-10`) *(tax/discount policy)* | Re-mapped catalog downlink to `C07`/`D-11`, separated tax/discount rules into `C06`/`D-08`–`D-10`, restored explicit `isActive` conflict note |
| `§5` Sale Upload & `ownerReference` | `C05`, `C07`, `C08` / `D-09`, `D-12` | `C08` (`D-12`) *(tx DTO)*; `C05` (`D-07`) *(money)*; `C09` (`D-06`) *(outbox/`ownerReference`)* | Re-mapped sale DTO to `C08`/`D-12`, money precision to `C05`/`D-07`, `ownerReference` persistence & queue to `C09`/`D-06` |
| `§6` Reserved Extensions | `C10`, `C11`, `C12` *(no D-refs)* | `C10` (`D-13`), `C11` *(cross-ref `D-12`)*, `C12` (`D-14`) | Added explicit authoritative `D-` mappings and controlled statuses |
| `§7` Retry Policy & Outbox | *(Unnumbered)* | `C09` (`D-06`) | Explicitly tied to `C09` (`PROPOSED`) and `D-06` (`PENDING`) |
| `§8` Transport Security & Draft XML | `C13` | `C02` (`D-01`) | Moved transport framing & draft `network_security_config.xml` to `§4.2` (`C02`/`D-01`); kept Options A/B/C neutral (`PENDING`) |
| Tenant Isolation | Inline rule only *(no section)* | `C04` (`D-05`) | Added dedicated `§4.4` (`C04`/`D-05`) and restored optional `branchId` |
| `§9` Room `v5→v6` comments | `C05` (`ownerReference`), `C04`/`C06` (`discountEligible`) | `C08`/`C09`/`D-06`/`D-12` (`ownerReference`), `C06`/`C07`/`D-09`/`D-11` (`discountEligible`), `C04`/`D-05` (`branchId`), `C12`/`D-14` (`customerId`) | Updated all SQL comments to authoritative IDs |

---

## 7. Open Decisions Register (`D-01–D-16` — ALL `PENDING` & UNSIGNED) & External Blockers

### 7.1 `D-01` Through `D-16` (Zero Approvals Fabricated)

| ID | Contract(s) | Topic | Required Approver(s) | Status |
|---|---|---|---|---|
| `D-01` | `C02` | Transport framing & encryption (Option A vs B vs C) | Security Lead, Principal Architect, **Business Owner** | **PENDING** |
| `D-02` | `C03` | Channel vs cashier session TTL (15-min vs 3-tier vs refresh) | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-03` | `C03` | Offline cashier credential verification & brute-force lockout | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-04` | `C01` | Device discovery & pairing payload (manual code vs `NsdManager` vs QR) | Tech Leads (O/C), Security Lead, **Business Owner** | **PENDING** |
| `D-05` | `C04` | Single-store vs multi-branch tenant model (`branchId`) | **Business Owner**, Tech Leads (O/C) | **PENDING** |
| `D-06` | `C09` | Sync batching, trigger, clock skew, retry exhaustion, `ownerReference` | Tech Leads (O/C), Operations Lead, **Business Owner** | **PENDING** |
| `D-07` | `C05` | Money wire format (`Long` santim vs decimal string), rounding, max cap | **Business Owner / Finance Lead**, Tech Leads (O/C) | **PENDING** |
| `D-08` | `C06` | Tax policy (`ZeroTax` vs VAT/TOT, inclusive/exclusive, order, service charge) | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-09` | `C06` | Discount types, eligibility (`discountEligible`), role caps & authorization | **Business Owner**, Finance Lead | **PENDING** |
| `D-10` | `C06` | Mixed `FixedMinor` discount across taxable & exempt lines | **Tax/Accounting Advisor + Business Owner** | **PENDING** |
| `D-11` | `C07` | Catalog versioning, `isActive`, `isTaxable`, `modifierGroups` & images | Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-12` | `C08`, `C11` | Transaction push DTO final shape, `shiftId` (`KJ-DB-005`), multi-tender | Tech Leads (O/C), **Business Owner / Finance Lead** | **PENDING** |
| `D-13` | `C10` | Refunds & voids `v1.0` scope & policy | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-14` | `C12` | Customer identity (`customerId`) & credit policy | **Business Owner + Legal/Privacy Advisor** | **PENDING** |
| `D-15` | `C13` | Legal headers, TIN/VAT, receipt numbering, IANA TZ, printer (`KJ-BLK-002`) | **Business Owner + Tax/Legal Advisor**, Hardware Lead | **PENDING** |
| `D-16` | All | Direct Owner repository source & Room `v12` audit + Owner tracker updates | Owner Repo Lead, Cashier Repo Lead | **PENDING** |

### 7.2 External Release Blockers (Tracked Separately)

| ID | Blocker | Authority | Status |
|---|---|---|---|
| `KJ-BLK-002` | Physical ESC/POS printer model, transport, width, Ethiopic script spec | Hardware / Business Owner | **OPEN** |
| `KJ-REL-001` | Production reverse-domain `applicationId` (currently `"com.example"`) | Business Owner | **OPEN** |
| `KJ-CFG-004` | Release signing keystore (`my-upload-key.jks` + secrets) | Release Engineer / Business Owner | **OPEN** |
| `KJ-VIS-001` | Physical ~2 GB RAM & Android 7.0+/12+ device qualification + backup dry-run | QA / Hardware Owner | **OPEN** |

### 7.3 Formal Sign-Off Block (Intentionally Unsigned)

| Role / Authority | Scope | Decision | Signatory & Date |
|---|---|---|---|
| **Business Owner** | `D-01`–`D-15`, `KJ-REL-001` | **PENDING** | *Unsigned* |
| **Tax / Accounting & Legal Advisor** | `D-07`, `D-08`, `D-10`, `D-13`, `D-14`, `D-15` | **PENDING** | *Unsigned* |
| **Security Lead / Principal Architect** | `D-01`–`D-05`, `D-16` | **PENDING** | *Unsigned* |
| **Owner App Technical Lead** | `D-01`–`D-09`, `D-11`–`D-13`, `D-16` | **PENDING** | *Unsigned* |
| **Cashier App Technical Lead** | `D-01`–`D-16` *(Room `v5` baseline)* | **PENDING** | *Unsigned* |
| **Operations / Hardware Lead** | `D-02`, `D-04`, `D-06`, `D-15`, `KJ-BLK-002`, `KJ-VIS-001` | **PENDING** | *Unsigned* |

---

## 8. Unchanged Baseline Integrity Manifest (SHA-256)

| Artifact | SHA-256 Digest |
|---|---|
| `KURT_JAMBO_JOINT_OWNER_CASHIER_C01_C13_MATRIX.md` | `240ab380c3b4770f6a24d86e487bd10da7d6dff8c45f6f4c1a6a027d0efee84b` |
| `KURT_JAMBO_JOINT_OWNER_CASHIER_OPEN_DECISIONS_AND_APPROVAL_REGISTER.md` | `46f09031c00eff0c53a3540021ed82c5e0846cf410bd1483d0fa2b4701f6907c` |
| `KURT_JAMBO_JOINT_OWNER_CASHIER_CONTRACT_SPEC_V1.md` | `884ad8df021fc837c1004d06353cfd1743cecf143c575884d96d831512e941ce` |
| `KURT_JAMBO_JOINT_OWNER_CASHIER_PHASE_B_COMPLETION_REPORT.md` | `672af9e057e3e4773215f1e05b7c4d25f120abc5ed172a5567878c2dcedc437b` |
| `app/schemas/com.example.data.local.KurtJamboDatabase/4.json` | `32fe7fb9da0d3f36f747f51a1c777b59451c38faad030ded3f865207b178fdc0` |
| `app/schemas/com.example.data.local.KurtJamboDatabase/5.json` | `81b8ae9cd2aa2fcf6799f06068d621a036e6e9b4569717541f0f0a9f07c24986` |
| `app/src/main/java/com/example/domain/receipt/ReceiptModels.kt` | `411936ff0110269f5e0a389380951ce0c66aabb534470a0d7c44f10286a4e307` |
| `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_V1_0_DRAFT.md` *(this file)* | *Reported externally after write to avoid circular self-hashing* |
