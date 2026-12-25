# KURT & JAMBO CASHIER — PHASE B3 `C01–C13` CONTRACT RECONCILIATION

**Document ID:** `KURT_JAMBO_CASHIER_PHASE_B3_C01_C13_RECONCILIATION`  
**Phase:** B3 — Cashier Evidence Collection and Owner–Cashier Reconciliation Handover  
**Controlled Status Vocabulary (Exact):** `VERIFIED` | `PROPOSED` | `CONFLICT` | `MISSING` | `REQUIRES BUSINESS APPROVAL`  
**Status Summary (13 / 13 Inspected):**
- `VERIFIED`: **0 / 13** *(Owner source repository and Owner B2 report are absent from this workspace; zero signed approvals exist.)*
- `PROPOSED`: **1 / 13** (`C09`)
- `CONFLICT`: **5 / 13** (`C03`, `C05`, `C06`, `C07`, `C08`)
- `MISSING`: **5 / 13** (`C01`, `C04`, `C10`, `C11`, `C13`)
- `REQUIRES BUSINESS APPROVAL`: **2 / 13** (`C02`, `C12`)

> **Important Evidence Caveat:** Neither the Owner application source (reported frozen at Room v12) nor any Owner Phase B2 report exists in this workspace. All Owner counterpart descriptions rely strictly on the externally supplied reference notes recorded in `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` (lines 5–11) and Phase B baseline documents. **No Owner-side verification is claimed.**

---

## Summary Matrix (`C01–C13`)

| ID | Contract Domain | Cashier Evidence Status | Owner Evidence Status | Reconciled Status | Key Blocker / Delta |
|---|---|---|---|---|---|
| `C01` | Discovery, Pairing & Device Handshake | Fail-closed stubs & encrypted local storage | Uninspected (live pairing disabled) | **`MISSING`** | No agreed discovery, QR/code payload, or revocation wire contract |
| `C02` | Transport Framing, Encryption & LAN Security | Zero network code/permissions; `UnavailableOwnerSyncTransport` | Uninspected (`ServerSocket` HTTP + `LanSecureChannel` v2 AEAD noted) | **`REQUIRES BUSINESS APPROVAL`** | Architecture & security decision (raw HTTP+AEAD vs TLS/HTTPS) unresolved |
| `C03` | Auth, Credential Exchange & Session TTL | `UnspecifiedOwnerSessionPolicy` (`null` TTL), PBKDF2 verifier, fail-closed repo | Uninspected (15-min TTL in `LanSecureChannel.kt` noted) | **`CONFLICT`** | TTL mismatch & undefined login/refresh/offline grace contract |
| `C04` | Business Identity & Multi-Tenant Isolation | `businessId` enforced on all 11 Room v5 tables + `BusinessIdentityVerifier` | Uninspected (not specified) | **`MISSING`** | No canonical `businessId`/branch format or attestation payload |
| `C05` | Money Representation & Rounding | 100% `Long` minor units + `CurrencyConfig` + 5 rounding modes | Uninspected (`Double` ETB noted; `Long` proposed) | **`CONFLICT`** | High-risk rounding drift (`Long` santim vs `Double` ETB) |
| `C06` | Tax, Discount & Line-Allocation Rules | Room v5 `products.isTaxable` present; fail-closed tax/discount defaults; largest-remainder allocations | Uninspected (push DTOs lack discount fields noted) | **`CONFLICT`** | Missing Owner discount fields; `SaleSyncPayload` omits labels; policy unapproved |
| `C07` | Catalog Sync Downlink & Versioning | `isActive` & `isTaxable` in Room v5; lacks `catalogVersion`, `discountEligible`, persisted `modifierGroups` | Uninspected (`CatalogSyncResponse` lacks `catalogVersion` & `isActive` noted) | **`CONFLICT`** | Both lack `catalogVersion`; Owner lacks `isActive` soft-delete flag |
| `C08` | Transaction Submission, DTO & Idempotency | `SaleSyncPayload` (23 fields) + `SaleSyncLineItemPayload` (13 fields) | Uninspected (lacks `customerId`, discount, refund; `Double` noted) | **`CONFLICT`** | Money type, discounts, labels, `shiftId`, `ownerReference`, `customerId`, refunds |
| `C09` | Offline Queue, Retry & Recovery | Complete local Room v5 `sync_outbox` + `RoomOwnerSyncCoordinator` | Uninspected (live sync disabled) | **`PROPOSED`** | Owner ack/dedup/batch/escalation wire agreement pending |
| `C10` | Refunds, Voids & Reversals | Pure helper `calculateCappedLineRefundMinor` only; zero workflow/UI/table | Uninspected (push DTOs lack refund fields noted) | **`MISSING`** | No end-to-end contract; v1 scope decision needed |
| `C11` | Staff, Roles, Permissions & Shift Sync | Room v5 `staff_profiles` & `cashier_shifts`; 9 fail-closed ops; lacks `sales.shiftId` | Uninspected (not specified) | **`MISSING`** | No Owner role/override/shift-closure wire contract; `KJ-DB-005` open |
| `C12` | Customer Identity (`customerId`) | `0` occurrences of `customerId`; `CREDIT` disabled | Uninspected (push DTOs lack `customerId` noted) | **`REQUIRES BUSINESS APPROVAL`** | Absent on both sides; requires v1 commercial & privacy decision |
| `C13` | Receipts, Fiscal Numbering, TZ & Metadata | `ReceiptModels.kt`; provisional `KJ-LOC-` ref; implicit device TZ (`KJ-TMP-001`) | Uninspected (not specified) | **`MISSING`** | Missing TIN/VAT/header, fiscal numbering, IANA TZ, ESC/POS spec (`KJ-BLK-002`) |

---

## Detailed Contract Reconciliation

### `C01` — Discovery, Pairing & Device Handshake
- **Actual Cashier Implementation:** Fail-closed pairing gateway and encrypted local pairing record/token storage; zero discovery, QR, or mDNS code.
- **Source File & Declaration Evidence:** `OwnerConnectionModels.kt:45-92` (`OwnerPairingRecord`, `OwnerPairingSnapshot`), `OwnerConnectionModels.kt:127-169` (`OwnerPairingGateway`, `FailClosedOwnerPairingGateway`), `OwnerPairingStorage.kt:61-262` (`KeystoreOwnerPairingStorage`), `OwnerSyncEngine.kt:137-229` (`pairWithOwner`, `unpair`), `MainActivity.kt:63`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner is frozen at Room v12 with live pairing disabled.
- **Matching Fields & Types:** None mutually verified. Cashier holds local `pairedBusinessId: String`, `pairedBusinessName: String?`, `pairedOwnerId: String`, `pairedAtEpochMs: Long`, `lastVerifiedEpochMs: Long`, `expiresAtEpochMs: Long?`, `verificationStatus: BusinessVerificationStatus`, `isRevoked: Boolean`, `connectionToken: String?`.
- **Conflicts & Missing Fields:** Missing QR/manual-code payload schema, discovery mechanism, device ID format, pairing-code TTL, single-use enforcement, `contractVersion`, and revocation wire endpoint.
- **Proposed Resolution:** Manual IP/port + short-lived single-use pairing code (zero extra dependencies, 2 GB RAM friendly) or approved QR flow (`D-04`), explicitly returning `businessId`, `ownerId`, `deviceToken`, and `contractVersion`.
- **Approval Requirements:** Owner + Cashier Technical Leads, Security Lead, Business Owner (onboarding/device limit).
- **Current Status:** **`MISSING`**

### `C02` — Transport Framing, Encryption & LAN Security
- **Actual Cashier Implementation:** Zero networking stack, zero `INTERNET` permission, zero `networkSecurityConfig`, zero HTTP/TLS/socket libraries (`OkHttp`, `Retrofit`, `Moshi` commented out).
- **Source File & Declaration Evidence:** `AndroidManifest.xml`, `app/build.gradle.kts:117,134-138`, `OwnerSyncModels.kt:172-190` (`UnavailableOwnerSyncTransport`), `MainActivity.kt:64`, grep `0` code hits for networking symbols.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner uses raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD; transport decision unresolved.
- **Matching Fields & Types:** None mutually verified. Wire framing, header, nonce, AAD, tag, and cipher suite unagreed.
- **Conflicts & Missing Fields:** Raw `ServerSocket` HTTP + app-layer AEAD vs TLS 1.2/1.3 HTTPS (pinned self-signed cert or mTLS). Missing replay-window, max-payload-size (DoS guard for 2 GB RAM), and `network_security_config.xml` specification.
- **Proposed Resolution:** Complete security audit of `LanSecureChannel.kt` and formally select Option A (audited AEAD), Option B (pinned TLS 1.2+ HTTPS, recommended in Phase B), or Option C (hybrid) under `D-01`.
- **Approval Requirements:** Security Lead / Principal Architect + **Business Owner** (commercial risk acceptance).
- **Current Status:** **`REQUIRES BUSINESS APPROVAL`**

### `C03` — Authentication, Credential Exchange & Session Lifecycle / TTL
- **Actual Cashier Implementation:** Fail-closed Owner auth repo, strict input validator, PBKDF2-HMAC-SHA256 (`120_000` iter) verifier, Keystore-encrypted session storage, `SessionManager` with `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`), and immediate batch stop on `AuthFailed`.
- **Source File & Declaration Evidence:** `CashierAuthRepository.kt:11-66` (`FailClosedOwnerAuthRepository`, `LoginInputValidator`), `AuthModels.kt:37-44` (`UnspecifiedOwnerSessionPolicy`), `SessionManager.kt:22-196`, `PinHashVerifier.kt:13-94`, `SessionStorage.kt:46-161`, `OwnerSyncEngine.kt:435-446,549-561`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states `LanSecureChannel.kt` enforces a hardcoded **15-minute session TTL**.
- **Matching Fields & Types:** Local `CashierSession` expects `sessionId`, `cashierId`, `displayName`, `businessId?`, `role`, `source`, `authenticatedAtEpochMs`, `expiresAtEpochMs?`. Wire auth/refresh/revoke DTOs unagreed.
- **Conflicts & Missing Fields:** Direct **TTL conflict** (Owner 15-min TTL vs Cashier nullable/unspecified TTL). Missing login request/response shape, refresh mechanism, brute-force lockout, revocation sync, and offline checkout grace policy.
- **Proposed Resolution:** Decoupled 3-tier TTL (`D-02`): 15-min channel token, shift/idle cashier session, long-lived device pairing key; plus explicit credential/offline policy (`D-03`).
- **Approval Requirements:** Security Lead, Owner + Cashier Technical Leads, Business Owner (idle-lock & offline continuity).
- **Current Status:** **`CONFLICT`**

### `C04` — Business Identity & Multi-Tenant Isolation
- **Actual Cashier Implementation:** Non-null `businessId` column and index on all 11 Room v5 tables; pure fail-closed `BusinessIdentityVerifier` rejecting missing, unverified, or mismatched `businessId` across session, pairing, sales, and catalog items.
- **Source File & Declaration Evidence:** `KurtJamboDatabase.kt:41-291`, `CatalogEntities.kt`, `SaleEntities.kt`, `StaffShiftEntities.kt`, `OwnerConnectionModels.kt:24-28,188-271`, `OwnerSyncEngine.kt:182-195,265-283,350-359,511-535`.
- **Expected Owner Counterpart:** *Uninspected.* No `businessId` format, branch model, or attestation payload supplied.
- **Matching Fields & Types:** Cashier consistently uses `businessId: String` (trimmed non-blank exact match). Owner counterpart unverified.
- **Conflicts & Missing Fields:** Missing canonical `businessId` format/length rules, single-store vs multi-branch (`branchId?`) decision, and server-side attestation proof.
- **Proposed Resolution:** Lock `businessId: String` format and decide optional `branchId: String?` under `D-05`; changing `businessId` requires explicit unpair + re-pair.
- **Approval Requirements:** Owner + Cashier Technical Leads, **Business Owner**.
- **Current Status:** **`MISSING`**

### `C05` — Money Representation, Minor-Unit Conversion & Rounding
- **Actual Cashier Implementation:** 100% integer `Long` minor units across domain, Room v5, and sync DTOs; intermediate `BigInteger` math; `CurrencyConfig(code="ETB", fractionDigits=2)`; 5 explicit `FinancialRoundingMode` values; zero `Float`/`Double` in `domain/finance/` and `data/payment/`.
- **Source File & Declaration Evidence:** `FinancialEngine.kt:10-52,245-896`, `CatalogModels.kt:11-43`, `PaymentAndSaleModels.kt:178-364`, `OwnerSyncModels.kt:21-35,92-96`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner stores money as **`Double` ETB** (`Long` santim proposed, unapproved).
- **Matching Fields & Types:** **Direct type conflict:** Cashier `Long` `*Minor` vs Owner `Double` ETB.
- **Conflicts & Missing Fields:** Floating-point precision/rounding drift risk, unapproved rounding mode (`HALF_UP` vs `HALF_EVEN`), currency scope (`ETB`-only vs multi-currency), max transaction cap, and deterministic `Double -> Long` migration/quarantine rules.
- **Proposed Resolution:** Adopt `Long` integer minor units (santim, `1 ETB = 100 santim`) on wire and in both databases, rejecting floats/decimals/`NaN`/`Infinity`/excess precision (`D-07`).
- **Approval Requirements:** **Business Owner / Finance Lead** + Owner + Cashier Technical Leads.
- **Current Status:** **`CONFLICT`**

### `C06` — Tax, Discount & Line-Allocation Rules
- **Actual Cashier Implementation:** Room v5 now persists `products.isTaxable` (`MIGRATION_4_5`). `FinancialEngine` supports `TaxConfiguration` (`Unconfigured` active default, `ZeroTax`, `Configured`), `DiscountSpec` (`None` active default, `FixedMinor`, `PercentageBps`), `DiscountAuthorizationPolicy.Unconfigured`, largest-remainder `BigInteger` line allocations persisted to `sale_items`, `FINANCIAL_CONFIG_INCOMPLETE` block, and `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` block. Note: `FinancialLineInput.discountEligible` defaults to `true` (`FinancialEngine.kt:137`; `CartModels.kt:93-99`).
- **Source File & Declaration Evidence:** `CatalogEntities.kt:49-50`, `KurtJamboDatabase.kt:298-304`, `FinancialEngine.kt:57-126,137,274-275,356-371,512-678`, `SaleFinalizerRepository.kt:224-242`, `OwnerSyncModels.kt:23-30,74-77`, `SaleEntities.kt:34,39`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner transaction push/offline DTOs **lack discount fields**.
- **Matching Fields & Types:** Cashier `SaleSyncPayload` carries `discountAmountMinor`, `taxableBaseMinor`, `taxAmountMinor`, `taxMode?`, `taxRateBasisPoints?`, `roundingMode`, and per-line `discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `isTaxable`.
- **Conflicts & Missing Fields:** Owner DTOs lack discount fields; Cashier `SaleSyncPayload` omits `discountLabel` and `taxLabel` despite persisting them on `LocalSaleEntity` (`SaleEntities.kt:34,39`); `LocalProductEntity` lacks `discountEligible`; tax mode/rate/order, discount caps, and mixed `FixedMinor` allocation remain unapproved.
- **Proposed Resolution:** Keep fail-closed safeguards active until `D-08` (tax), `D-09` (discounts/eligibility/caps), and `D-10` (mixed `FixedMinor` rule) are signed off; extend both sides' DTOs to carry `discountLabel`, `taxLabel`, and explicit `taxPolicyType`.
- **Approval Requirements:** **Business Owner + Tax/Accounting Advisor** + Owner + Cashier Technical Leads.
- **Current Status:** **`CONFLICT`**

### `C07` — Catalog Sync Downlink, Versioning, Activation & Taxability
- **Actual Cashier Implementation:** Room v5 `LocalProductEntity` carries both `isActive` and `isTaxable`; atomic catalog replacement via `@Transaction saveCatalogAtomically`; envelope & per-item `businessId` verification before save. `CatalogSyncPayload` lacks `catalogVersion`; `LocalProductEntity` lacks `discountEligible` and persisted `modifierGroups`.
- **Source File & Declaration Evidence:** `OwnerSyncModels.kt:132-146` (`CatalogSyncPayload`, `CatalogSyncResult`), `CatalogEntities.kt:32-52`, `CatalogModels.kt:141,144-145`, `CatalogDao.kt:106-117`, `CatalogRepository.kt:103-106`, `OwnerSyncEngine.kt:511-535`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states `CatalogSyncResponse` **lacks `catalogVersion` and `isActive`**.
- **Matching Fields & Types:** Cashier expects `businessId`, `categories`, `products`, `serverTimestampEpochMs`. Owner counterpart schema uninspected.
- **Conflicts & Missing Fields:** Both sides lack `catalogVersion`; Owner lacks `isActive` (soft-delete mismatch); Cashier DB lacks `discountEligible` and `modifierGroups` persistence; image strategy (lightweight compressed vs text-only) and stock sync unagreed.
- **Proposed Resolution:** Add monotonic `catalogVersion: Long`, explicit `isActive: Boolean` soft-delete, `isTaxable: Boolean`, and decide `discountEligible`/`modifierGroups`/image scope under `D-11`.
- **Approval Requirements:** Owner + Cashier Technical Leads, **Business Owner**.
- **Current Status:** **`CONFLICT`**

### `C08` — Transaction Submission, DTO Schema & Idempotency
- **Actual Cashier Implementation:** `SaleSyncPayload` (23 fields) + `SaleSyncLineItemPayload` (13 fields) built strictly from immutable finalized `PENDING_OWNER_SYNC` sales with UUID v4 `idempotencyKey`, zero secrets, integer minor units, and persisted line allocations. `DEBUG_PREVIEW` records are strictly blocked.
- **Source File & Declaration Evidence:** `OwnerSyncModels.kt:13-98,103-127`, `SaleEntities.kt:21-46`, `SaleDao.kt:427-436`, `OwnerSyncEngine.kt:350-359,385-407`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner push/offline DTOs lack `customerId`, discount, and refund fields, and store money as `Double` ETB.
- **Matching Fields & Types:** See exact field-by-field table in `KURT_JAMBO_CASHIER_PHASE_B3_OWNER_HANDOVER_PACKAGE.md`.
- **Conflicts & Missing Fields:** Money unit (`C05`), discounts (`C06`), refunds (`C10`), `customerId` (`C12`). Cashier `SaleSyncPayload` omits `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`, `shiftId` (`KJ-DB-005`). Cashier also **does not persist `ack.ownerReference`** on the `sales` table (`OwnerSyncEngine.kt:385-407`).
- **Proposed Resolution:** Freeze `contractVersion: "1.0.0"` payload with `UNIQUE(businessId, idempotencyKey)` deduplication, add `discountLabel`/`taxLabel`/`isProvisionalReference`/`ownerReference` persistence (and `shiftId` if approved) in Phase C (`D-12`).
- **Approval Requirements:** Owner + Cashier Technical Leads + **Business Owner / Finance Lead**.
- **Current Status:** **`CONFLICT`**

### `C09` — Offline Queue, Retry, Recovery & Conflict Resolution
- **Actual Cashier Implementation:** Complete local durable queue: `sync_outbox` with `UNIQUE idempotencyKey`, `Mutex`-serialized `RoomOwnerSyncCoordinator`, crash recovery (`recoverStaleInProgressEntries`, `staleInProgressMs = 120_000L`), bounded FIFO batch (`batchSize = 20`), pure-integer exponential backoff (`maxAttempts = 5`, `30s -> 15m`), immediate batch halt on `AuthFailed`/`BusinessMismatch`, zero background polling.
- **Source File & Declaration Evidence:** `SaleEntities.kt:124-143`, `KurtJamboDatabase.kt:214-235`, `OwnerSyncModels.kt:196-234,294-319`, `SaleDao.kt:516-625`, `OwnerSyncEngine.kt:85,241-243,435-458`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner is frozen at Room v12 with live sync disabled.
- **Matching Fields & Types:** Cashier proposes `SaleSyncAck` (`Accepted`, `DuplicateAccepted`, `Rejected`, `TransientFailure`, `AuthFailed`, `BusinessMismatch`). No Owner wire confirmation yet.
- **Conflicts & Missing Fields:** Single-item vs batch endpoint, per-item partial-batch ack format, server timeout alignment with `120 s` stale lock, clock-skew policy, and operational escalation after `maxAttempts = 5`.
- **Proposed Resolution:** Retain Cashier local engine design (2 GB RAM / battery safe) and adopt `SaleSyncAck` semantics + `DuplicateAccepted` idempotency on Owner side (`D-06`).
- **Approval Requirements:** Owner + Cashier Technical Leads, Operations Lead / Business Owner.
- **Current Status:** **`PROPOSED`** *(Cashier local engine complete; Owner wire protocol unverified)*

### `C10` — Refunds, Voids & Reversals
- **Actual Cashier Implementation:** Not implemented (`0` `processRefund` / `voidSale` symbols); sales are strictly immutable; `VOID_FINALIZED_SALE` and `PROCESS_REFUND` denied fail-closed. Only a pure read-only helper `FinancialEngine.calculateCappedLineRefundMinor(...)` exists.
- **Source File & Declaration Evidence:** `StaffAndAccessModels.kt:45-52`, `FinancialEngine.kt:738-764`, grep `0` hits for `processRefund|voidSale`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner push/offline DTOs lack refund fields.
- **Matching Fields & Types:** None mutually verified.
- **Conflicts & Missing Fields:** Absent on both sides — no reversal entity, reason codes, tax-credit/fiscal rule, supervisor override flow, offline permission, or restock rule.
- **Proposed Resolution:** Explicit Business Owner decision (`D-13`) to either defer to v1.1+ (immutable sales only for v1.0) or specify append-only adjustment DTOs linked by `originalSaleId`.
- **Approval Requirements:** **Business Owner + Tax/Accounting Advisor** + Owner + Cashier Technical Leads.
- **Current Status:** **`MISSING`**

### `C11` — Staff, Roles, Permissions & Shift Sync
- **Actual Cashier Implementation:** Room v5 tables `staff_profiles` (composite PK `(businessId, staffId)`, zero PINs) and `cashier_shifts` (unique `localReference`, no opening float/drawer fields); `RoomStaffAndShiftRepository`; 9 fail-closed `ProtectedOperation` entries. Known gap `KJ-DB-005`: `sales` lacks `shiftId` FK.
- **Source File & Declaration Evidence:** `StaffShiftEntities.kt:12-54`, `StaffAndAccessModels.kt:29-69,145-185`, `StaffAndShiftRepository.kt:52-346`, `StaffShiftDao.kt:252-302`.
- **Expected Owner Counterpart:** *Uninspected.* No staff directory, RBAC, override, or shift-reconciliation contract supplied.
- **Matching Fields & Types:** None mutually verified.
- **Conflicts & Missing Fields:** Missing role/permission mapping to the 9 `ProtectedOperation` values, supervisor PIN override token, `sales.shiftId` (`KJ-DB-005`), and cash drawer float/variance/Z-report scope.
- **Proposed Resolution:** Define Owner role/permission matrix & shift-close sync DTO; if approved, add `sales.shiftId` in a future Room v5→v6 migration during Phase C.
- **Approval Requirements:** **Business Owner / Operations Manager** + Owner + Cashier Technical Leads.
- **Current Status:** **`MISSING`**

### `C12` — Customer Identity (`customerId`)
- **Actual Cashier Implementation:** `0` occurrences of `customerId` anywhere in `app/src/main/`. `PaymentMethod.CREDIT` disabled fail-closed.
- **Source File & Declaration Evidence:** Grep `0` hits for `customerId`, `PaymentAndSaleModels.kt:59-64`.
- **Expected Owner Counterpart:** *Uninspected.* Supplied note states Owner push/offline DTOs lack `customerId`.
- **Matching Fields & Types:** None mutually verified.
- **Conflicts & Missing Fields:** Absent on both sides. No privacy/retention policy, credit limit rules, or B2B buyer TIN receipt rule decided.
- **Proposed Resolution:** Explicit Business Owner + Legal/Privacy decision (`D-14`): defer to v1.1+, add nullable `customerId: String? = null` hook, or implement full customer/credit scope.
- **Approval Requirements:** **Business Owner + Legal/Privacy Advisor**.
- **Current Status:** **`REQUIRES BUSINESS APPROVAL`**

### `C13` — Receipts, Fiscal Numbering, Timezone & Business Metadata
- **Actual Cashier Implementation:** `ReceiptDocument` & `ReceiptFormatter` (`DEFAULT_BRAND_NAME = "Kurt & Jambo Restaurant"`, nullable address/contact), provisional `KJ-LOC-yyMMdd-XXXXXXXX` ref (`isProvisionalReference = true`), implicit device timezone (`KJ-TMP-001`), `UnconfiguredReceiptPrinter` stub, native `ACTION_SEND` text sharing.
- **Source File & Declaration Evidence:** `ReceiptModels.kt:31-261` (implicit TZ at `lines 90-94`, provisional label at `line 163`), `PaymentAndSaleModels.kt:371-390`.
- **Expected Owner Counterpart:** *Uninspected.* No business header, TIN/VAT, receipt numbering, timezone, or printer contract supplied.
- **Matching Fields & Types:** None mutually verified.
- **Conflicts & Missing Fields:** Missing legal name/address/TIN/VAT downlink, `businessTimeZoneId` (IANA, resolving `KJ-TMP-001`), authoritative/fiscal numbering sequence, reprint `"COPY"` policy, Ethiopic script mode, and ESC/POS printer hardware spec (`KJ-BLK-002`).
- **Proposed Resolution:** Lock business metadata downlink + explicit `businessTimeZoneId` + receipt numbering authority (`D-15`) and obtain physical printer spec (`KJ-BLK-002`).
- **Approval Requirements:** **Business Owner + Legal/Tax Advisor** + Hardware/Technical Lead.
- **Current Status:** **`MISSING`**
