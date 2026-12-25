# KURT & JAMBO — JOINT OWNER–CASHIER `C01–C13` CONTRACT MATRIX

**Date:** 2026-12-24  
**Status Vocabulary (Controlled):** `VERIFIED` | `PROPOSED` | `CONFLICT` | `MISSING` | `REQUIRES BUSINESS APPROVAL`  
**Counts:** `VERIFIED: 0` | `PROPOSED: 1` (`C09`) | `CONFLICT: 5` (`C03`, `C05`, `C06`, `C07`, `C08`) | `MISSING: 5` (`C01`, `C04`, `C10`, `C11`, `C13`) | `REQUIRES BUSINESS APPROVAL: 2` (`C02`, `C12`) | **Total: 13 / 13**  
**Owner Evidence Caveat:** Owner app source is **not present in this workspace**. Every Owner-side line cites the externally supplied reference facts documented in `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` (lines 5–11) and must be directly verified against Owner source code before any contract can move to `VERIFIED`.

---

## C01 — Discovery, Pairing & Device Handshake

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C01` — Discovery, Pairing & Device Handshake |
| 2 | **Purpose & Scope** | Discover Owner host on LAN (or supplied address), exchange pairing challenge/proof, bind a Cashier device to a single Owner `businessId`, store encrypted pairing metadata, and support revocation/unpair. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: Owner frozen at Room v12 with live pairing disabled (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:6,22`). No QR/mDNS/endpoint format supplied. |
| 4 | **Cashier Implementation & Evidence** | `OwnerPairingGateway` / `FailClosedOwnerPairingGateway` (`OwnerConnectionModels.kt:127-169`), `OwnerPairingRecord`, `OwnerPairingSnapshot` (`OwnerConnectionModels.kt:45-92`), `KeystoreOwnerPairingStorage` AES-256-GCM (`OwnerPairingStorage.kt:61-262`), `RoomOwnerSyncCoordinator.pairWithOwner` / `unpair` (`OwnerSyncEngine.kt:137-229`). Zero discovery/QR/mDNS code; `MainActivity.kt:63` binds fail-closed default. |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Cashier local model holds: `pairedBusinessId: String`, `pairedBusinessName: String?`, `pairedOwnerId: String`, `pairedAtEpochMs: Long`, `lastVerifiedEpochMs: Long`, `expiresAtEpochMs: Long?`, `verificationStatus: BusinessVerificationStatus`, `isRevoked: Boolean`, `connectionToken: String?`. |
| 6 | **Serialization & Nullability** | Local encrypted storage uses `org.json` (`OwnerPairingStorage.kt:143-178`). Wire format **unagreed** (proposed: UTF-8 JSON with one-time `pairingCode` / ephemeral nonce, `deviceId`, `deviceName`, `appVersion`, `contractVersion`). |
| 7 | **Versioning & Compatibility** | Unagreed. Proposed: require `contractVersion` in pairing request/response; reject incompatible major version fail-closed. |
| 8 | **Validation & Rejection** | Cashier rejects blank `sessionId`, `SessionSource.DEBUG_PREVIEW`, blank `businessId`, mismatched `pairedBusinessId`, and non-`VERIFIED` status (`OwnerSyncEngine.kt:141-195`). Rejects unconfigured gateway with `OwnerPairingResult.Unavailable`. |
| 9 | **Auth & Authorization** | Only Owner-approved admin action should generate short-lived single-use pairing credential; Cashier must authenticate pairing with `OWNER_AUTHENTICATED` session or initial bootstrap flow (open decision `D-03`). |
| 10 | **Failure, Retry, Idempotency & Recovery** | Unpair clears local pairing record & token while preserving sync telemetry (`OwnerPairingStorage.kt:110-119`, `OwnerSyncEngine.kt:216-229`). Network timeout maps to `Unavailable`; expired/invalid pairing code must be rejected without mutating existing valid pairing. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** owns device pairing registry and revocation authority. **Cashier** owns local encrypted copy (`kj_owner_pairing_prefs`). Revocation on Owner overrides Cashier immediately on next handshake/call. |
| 12 | **Status** | **`MISSING`** |
| 13 | **Evidence Needed to Close** | Owner pairing endpoint spec, QR/manual-code payload schema, pairing-code TTL & single-use rules, device ID format, revocation/unpair wire contract, and direct inspection of Owner pairing code. |
| 14 | **Approval Authority** | Technical Lead (Owner + Cashier) & Security Lead; Business Owner approves operational onboarding/device-limit policy. |

---

## C02 — Transport Framing, Encryption & LAN Security

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C02` — Transport Framing, Encryption & LAN Security |
| 2 | **Purpose & Scope** | Protect confidentiality, integrity, replay resistance, and peer authenticity of all Owner–Cashier LAN traffic on Android 7.0+ (API 24+). |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: Owner uses **raw `ServerSocket` HTTP framing under `LanSecureChannel` v2 AEAD**; transport/security decision unresolved (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:11,23`). |
| 4 | **Cashier Implementation & Evidence** | Zero networking code: `0` `INTERNET` permission, `0` `networkSecurityConfig`, `0` `OkHttp`/`Retrofit`/`ServerSocket`/`HttpURLConnection` (`AndroidManifest.xml:1-28`, `grep` verified `ZERO_HITS`); `UnavailableOwnerSyncTransport` (`OwnerSyncModels.kt:172-190`); networking deps commented out (`app/build.gradle.kts:117,134-138`). |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Transport envelope (AEAD frame header, nonce, AAD, tag vs TLS/HTTPS headers) is unagreed. |
| 6 | **Serialization & Nullability** | **Unagreed.** Must reconcile raw HTTP-over-`ServerSocket` + app-layer AEAD vs TLS 1.2/1.3 HTTPS (with pinned self-signed cert or mTLS). |
| 7 | **Versioning & Compatibility** | Owner references `LanSecureChannel` v2 (uninspected). Protocol version byte/header and cipher-suite negotiation rules unagreed. |
| 8 | **Validation & Rejection** | Must reject invalid AEAD tags / TLS pinning failures, nonce reuse, replayed frames, oversized payloads (DoS protection for 2 GB RAM devices), and cleartext fallback. |
| 9 | **Auth & Authorization** | Channel-level mutual peer authentication (cert pinning or paired-key AEAD) + session-level bearer/MAC authentication. Android `cleartextTrafficPermitted="false"` must remain enforced unless specifically exempted with documented risk acceptance. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Bounded connect/read timeouts, immediate session teardown on decrypt/tag failure, no plaintext retry fallback. |
| 11 | **Data Ownership & Conflict Resolution** | Security/transport protocol jointly owned; no unilateral changes allowed by either app. |
| 12 | **Status** | **`REQUIRES BUSINESS APPROVAL`** *(also Security Architecture Approval)* |
| 13 | **Evidence Needed to Close** | Full inspection of Owner `LanSecureChannel.kt` (AEAD algorithm, nonce construction, key derivation, replay window, HTTP framing parser limits), Android `network_security_config.xml` review, threat model comparison (Option A/B/C in Transport Decision Report), and signed risk decision. |
| 14 | **Approval Authority** | Security Lead / Principal Architect (technical recommendation) + **Business Owner** (commercial risk acceptance & offline/LAN deployment model). |

---

## C03 — Authentication, Credential Exchange & Session Lifecycle / TTL

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C03` — Authentication, Credential Exchange & Session Lifecycle / TTL |
| 2 | **Purpose & Scope** | Authenticate cashiers against Owner authority, issue/validate/expire/refresh/revoke sessions, and align idle/absolute TTL without blocking active restaurant checkout unexpectedly. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **`LanSecureChannel.kt` enforces a 15-minute session TTL** (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:7,24`). Login/refresh/revocation endpoint shapes not supplied. |
| 4 | **Cashier Implementation & Evidence** | `CashierAuthRepository` / `FailClosedOwnerAuthRepository` (`CashierAuthRepository.kt:11-66`), `LoginInputValidator` (PIN 4–8 digits, Cashier ID `^[A-Za-z0-9][A-Za-z0-9_-]{1,23}$`, `CashierAuthRepository.kt:25-46`), `SessionPolicy` / `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`, `AuthModels.kt:37-44`), `SessionManager` (`SessionManager.kt:22-196`), `PinHashVerifier` PBKDF2-HMAC-SHA256 120k iter (`PinHashVerifier.kt:13-94`), `KeystoreSessionStorage` (`SessionStorage.kt:46-161`), `OwnerConnectionModels.kt:51,55-56` (`expiresAtEpochMs: Long?`). |
| 5 | **Exact Agreed Fields & Types** | **Conflict / Unverified.** Cashier local `CashierSession` expects: `sessionId: String`, `cashierId: String`, `displayName: String`, `businessId: String?`, `role: String`, `source: SessionSource`, `authenticatedAtEpochMs: Long`, `expiresAtEpochMs: Long?`. Wire login request/response and refresh token DTOs are unagreed. |
| 6 | **Serialization & Nullability** | Local Keystore JSON (`SessionStorage.kt:117-150`). Note: Cashier `expiresAtEpochMs` is nullable; Owner uses hardcoded 15-minute TTL. |
| 7 | **Versioning & Compatibility** | Unagreed. |
| 8 | **Validation & Rejection** | Cashier rejects blank ID/PIN, non-numeric PIN, length outside 4..8, missing `businessId` for `OWNER_AUTHENTICATED`, expired timestamps (`clockMs() >= expiresAtEpochMs`), and `DEBUG_PREVIEW` in release (`SessionManager.kt:186-195`). PIN `CharArray` zeroed in `finally` blocks. On `SaleSyncAck.AuthFailed` / `CatalogSyncResult.AuthFailed`, Cashier stops batch immediately and expires pairing record (`OwnerSyncEngine.kt:435-446,463-477,549-561`). |
| 9 | **Auth & Authorization** | Distinction required between **transport/channel session TTL** (e.g., 15 min for `LanSecureChannel`) vs **human cashier login session TTL** (e.g., shift-bound / idle lock) vs **long-lived device pairing key**. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Must define `401`/expired-token error code, silent channel re-auth vs cashier PIN prompt, offline grace policy (never lock a cashier mid-sale with no network), brute-force lockout/backoff, and revocation propagation. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** is authoritative for cashier accounts, credentials, session issuance, and revocation. **Cashier** enforces received `expiresAtEpochMs` fail-closed. |
| 12 | **Status** | **`CONFLICT`** |
| 13 | **Evidence Needed to Close** | Inspection of Owner `LanSecureChannel.kt` TTL logic + Owner cashier auth/refresh/revoke endpoints; joint decision distinguishing channel TTL (15 min) vs cashier UI session TTL vs offline grace behavior; PIN hashing/verification protocol (never transmit plaintext PINs outside encrypted channel, clarify server-side verify vs local hash). |
| 14 | **Approval Authority** | Security Lead + Technical Leads (Owner/Cashier); **Business Owner** approves operational idle-lock / offline-checkout continuity policy. |

---

## C04 — Business Identity & Multi-Tenant Isolation

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C04` — Business Identity & Multi-Tenant Isolation |
| 2 | **Purpose & Scope** | Guarantee a paired Cashier device only reads catalog data and submits sales for its verified Owner business/branch tenant, preventing cross-business data mixing. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* No `businessId` format, branch concept, or tenant verification payload supplied (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:25`). |
| 4 | **Cashier Implementation & Evidence** | `businessId` column & index enforced on all 11 Room tables (`KurtJamboDatabase.kt:41-291`, `CatalogEntities.kt`, `SaleEntities.kt`, `StaffShiftEntities.kt`); `BusinessVerificationStatus` (`UNVERIFIED`, `VERIFIED`, `MISMATCH_FAILED`) and `BusinessIdentityVerifier` (`OwnerConnectionModels.kt:24-28,188-271`); enforced in `RoomOwnerSyncCoordinator` (`OwnerSyncEngine.kt:182-195,265-283,350-359,511-535`). |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Proposed: `businessId: String` (immutable canonical ID), optional `branchId: String?` (if multi-branch required), `businessDisplayName: String`, `verificationStatus`. |
| 6 | **Serialization & Nullability** | `businessId` must be **non-null, non-blank, exact-match trimmed string** on every envelope, category, product, sale, and ack. |
| 7 | **Versioning & Compatibility** | Unagreed. Changing `businessId` on a device requires explicit unpair + re-pair (never silent overwrite). |
| 8 | **Validation & Rejection** | Any mismatch between session `businessId`, pairing `pairedBusinessId`, payload `businessId`, or catalog item `businessId` fails closed with `BUSINESS_VERIFICATION_FAILED` / `MISMATCH_FAILED` and halts sync (`OwnerSyncEngine.kt:479-493,521-535`). |
| 9 | **Auth & Authorization** | Server must bind device credential / token strictly to one `businessId` (and optionally `branchId`) and reject requests specifying a different ID. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Mismatch is non-retryable until operator re-verifies/re-pairs; queued offline sales stay preserved under their original `businessId`. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** is sole authority for generating and attesting `businessId` and branch membership. |
| 12 | **Status** | **`MISSING`** |
| 13 | **Evidence Needed to Close** | Owner `businessId` format/length rules, multi-branch decision (`branchId` needed in v1 or not), Owner verification attestation payload, and Owner-side tenant isolation audit evidence. |
| 14 | **Approval Authority** | Technical Lead (Owner + Cashier) & **Business Owner** (single-store vs multi-branch commercial scope). |

---

## C05 — Money Representation, Minor-Unit Conversion & Rounding

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C05` — Money Representation, Minor-Unit Conversion & Rounding |
| 2 | **Purpose & Scope** | Eliminate floating-point rounding drift across catalog prices, cart totals, discounts, taxes, payments, change, and reports by locking a single deterministic wire format and rounding standard. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **Owner stores money as `Double` ETB**; `Long` minor-unit santim proposed, unapproved (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:10,26`). |
| 4 | **Cashier Implementation & Evidence** | **100% integer `Long` minor units** across domain, Room v5, and sync DTOs (`FinancialEngine.kt:10-52,245-896`, `CatalogModels.kt:11-43`, `PaymentAndSaleModels.kt:178-364`, `OwnerSyncModels.kt:21-35,92-96`). Zero `Float`/`Double` arithmetic in `FinancialEngine.kt` or `SaleFinalizerRepository.kt`. Explicit `CurrencyConfig(code="ETB", fractionDigits=2)` and 5 `FinancialRoundingMode` values (`HALF_UP`, `HALF_EVEN`, `HALF_DOWN`, `DOWN`, `UP`). |
| 5 | **Exact Agreed Fields & Types** | **Conflict.** Cashier uses `Long` minor units (`*Minor`) + `currencyCode: String` + `currencyFractionDigits: Int` + `roundingMode: String`. Owner uses `Double` ETB. Proposed wire standard: **`Long` integer minor units (santim, `1 ETB = 100 santim`)**. |
| 6 | **Serialization & Nullability** | Proposed: JSON integer (`Long`, non-null for totals/prices, reject decimals/strings/floats/nulls/`NaN`/`Infinity` on `*Minor` fields). Range: `0 <= amountMinor <= 9_999_999_999_999L` (or agreed cap well below `Long.MAX_VALUE`). Full conversion spec in Financial Contract Decision Report §2. |
| 7 | **Versioning & Compatibility** | Switching from `Double` to `Long` is a breaking change — must lock inside Contract Spec `v1.0` before live sync starts. |
| 8 | **Validation & Rejection** | Reject negative prices, non-integer/fractional minor units, currency mismatch (`CURRENCY_MISMATCH`), `NaN`/`Infinity`, excess precision (`> fractionDigits`), and `Long` overflow (`ARITHMETIC_OVERFLOW`). Never silently clamp or truncate. |
| 9 | **Auth & Authorization** | Currency config and rounding mode changes require Owner admin authority (not Cashier-editable). |
| 10 | **Failure, Retry, Idempotency & Recovery** | If conversion detects > `fractionDigits` precision or overflow during Owner export/import, fail closed and quarantine record for manual reconciliation (never silently round away customer money). |
| 11 | **Data Ownership & Conflict Resolution** | Rounding policy jointly owned and business-approved; Cashier recalculates via `FinancialEngine` using authoritative `CurrencyConfig` and `FinancialRoundingMode` supplied by Owner. |
| 12 | **Status** | **`CONFLICT`** |
| 13 | **Evidence Needed to Close** | Approval of wire unit (`Long` santim vs decimal string), approved rounding mode (`HALF_UP` vs `HALF_EVEN`), currency support scope (`ETB` only vs multi-currency), approved max transaction amount cap, Owner Room migration plan (or deterministic adapter contract), and signed business/finance approval. |
| 14 | **Approval Authority** | **Business Owner / Finance Lead** (rounding & currency policy) + Technical Leads (Owner/Cashier). |

---

## C06 — Tax, Discount & Line-Allocation Rules

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C06` — Tax, Discount & Line-Allocation Rules |
| 2 | **Purpose & Scope** | Align tax rate, inclusive/exclusive mode, pre- vs post-discount tax base, product taxability, discount types/eligibility/authorization, and deterministic line-level allocation (including mixed taxable/exempt fixed discounts). |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: Owner transaction push/offline DTOs **lack discount fields**; tax/discount/refund contract differences unresolved (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:9,27`). |
| 4 | **Cashier Implementation & Evidence** | `TaxConfiguration` (`Unconfigured` default, `ZeroTax`, `Configured(rateBasisPoints, mode, applyAfterDiscount, roundingMode, label)`), `TaxMode` (`EXCLUSIVE`, `INCLUSIVE`), `DiscountSpec` (`None`, `FixedMinor`, `PercentageBps`), `DiscountAuthorizationPolicy.Unconfigured` (`FinancialEngine.kt:57-126`). Phase A added `taxableAndDiscountEligibleSubtotalMinor`, largest-remainder `BigInteger` allocations persisted to `sale_items`, full `validateExpectedBreakdown`, and **fail-closed `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`** for mixed `FixedMinor` overlap (`FinancialEngine.kt:143-187,354-480,685-730`, `SaleFinalizerRepository.kt:231-242,334-336`). `CartLineItem.toFinancialLineInput()` still sets `discountEligible = true` (`CartModels.kt:93`). |
| 5 | **Exact Agreed Fields & Types** | **Conflict.** Cashier `SaleSyncPayload` has `discountAmountMinor: Long`, `taxableBaseMinor: Long`, `taxAmountMinor: Long`, `taxMode: String?`, `taxRateBasisPoints: Int?`, `roundingMode: String`, line `discountAllocationMinor: Long`, `taxAllocationMinor: Long`, `finalLineTotalMinor: Long`, `isTaxable: Boolean` (`OwnerSyncModels.kt:23-30,74-77`). Note: `discountLabel` and `taxLabel` exist on `LocalSaleEntity` (`SaleEntities.kt:34,39`) but are **omitted** from `SaleSyncPayload`! |
| 6 | **Serialization & Nullability** | `taxMode` / `taxRateBasisPoints` nullable when zero/unconfigured; proposed: require explicit `taxPolicyType` (`ZERO_TAX` vs `CONFIGURED`) to distinguish 0% from unconfigured. `discountLabel`, `discountType`, `discountAuthorizedBy` pending approval. |
| 7 | **Versioning & Compatibility** | Changes to tax calculation order or mixed-discount allocation policy require major/minor contract versioning and immutable historical snapshots (past finalized sales must never be retroactively recalculated). |
| 8 | **Validation & Rejection** | Reject checkout while `TaxConfiguration.Unconfigured` (`FINANCIAL_CONFIG_INCOMPLETE`, `SaleFinalizerRepository.kt:224-229`). Reject mixed `FixedMinor` discounts across taxable+exempt eligible lines when `applyAfterDiscount = true` (`UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`). Reject negative/excess discounts and invalid bps (`0..10_000`). |
| 9 | **Auth & Authorization** | `ProtectedOperation.APPLY_DISCOUNT` denied fail-closed (`StaffAndAccessModels.kt:33-36`); Owner must define who can apply discounts and maximum percentage/fixed caps. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Policy mismatch between Cashier breakdown and Owner recomputation must trigger explicit permanent rejection (`SaleSyncAck.Rejected`) with structured mismatch code, never silent overwrite of finalized totals. |
| 11 | **Data Ownership & Conflict Resolution** | **Business Owner / Tax Authority** defines tax/discount rules; **Owner app** distributes active policy snapshot; **Cashier** snapshots policy values immutably onto each sale at finalization. |
| 12 | **Status** | **`CONFLICT`** *(also requires tax/business-policy approval)* |
| 13 | **Evidence Needed to Close** | Ethiopian/jurisdiction VAT/TOT rule confirmation (`EXCLUSIVE` vs `INCLUSIVE`, rates, exempt goods), discount-before-tax vs after-tax ruling, mixed `FixedMinor` allocation ruling (proportional vs taxable-first vs exempt-first vs forbid), discount authorization caps/roles, and Owner DTO update to carry discount/tax breakdown fields. |
| 14 | **Approval Authority** | **Business Owner & Tax/Accounting Advisor** (tax & discount rules) + Technical Leads (Owner/Cashier). |

---

## C07 — Catalog Sync Downlink, Versioning, Activation & Taxability

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C07` — Catalog Sync Downlink, Versioning, Activation & Taxability |
| 2 | **Purpose & Scope** | Pull authoritative categories, products, prices, active/deactivated status, stock flags, taxability, and optional modifiers from Owner to Cashier without mutating historical finalized sales. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **`CatalogSyncResponse` lacks `catalogVersion` and `isActive`** (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:8,28`). |
| 4 | **Cashier Implementation & Evidence** | `CatalogSyncPayload(businessId, categories, products, serverTimestampEpochMs)` lacks `catalogVersion` (`OwnerSyncModels.kt:132-137`). `CatalogProduct` & `LocalProductEntity` **have `isActive: Boolean` and Phase A `isTaxable: Boolean = true`** (`CatalogModels.kt:141,144`, `CatalogEntities.kt:46,49-50`), persisted atomically via `@Transaction saveCatalogAtomically` (`CatalogDao.kt:106-117`, `CatalogRepository.kt:103-106`). `modifierGroups` exists in domain (`CatalogModels.kt:145`) but is **not persisted** in `LocalProductEntity` (`CatalogEntities.kt:32-52`). |
| 5 | **Exact Agreed Fields & Types** | **Conflict.** Unagreed: `catalogVersion: Long` (monotonic) or cursor/ETag, `isActive: Boolean` (soft-delete/deactivation), `isTaxable: Boolean`, `discountEligible: Boolean` (currently absent on `LocalProductEntity`), `modifierGroups` schema, `imageUrl`/hash vs local path, `unitPriceMinor: Long` (vs Owner `Double`). |
| 6 | **Serialization & Nullability** | Proposed: UTF-8 JSON; delta sync (`sinceCatalogVersion` / `sinceEpochMs`) returning `Updated` or `NoChanges` (`CatalogSyncResult`, `OwnerSyncModels.kt:139-146`). Must explicitly represent deactivated products via `isActive = false` (not silent omission) so Cashier hides them safely. |
| 7 | **Versioning & Compatibility** | **Both sides currently lack `catalogVersion`.** Proposed: monotonic `catalogVersion: Long` per `businessId` + `serverTimestampEpochMs: Long` fallback for full snapshot resyncs. |
| 8 | **Validation & Rejection** | Cashier validates envelope `businessId` AND every category/product `businessId` before calling `saveCatalog` (`OwnerSyncEngine.kt:511-535`). Reject negative prices, blank IDs, or currency mismatch. Never modify `sales`/`sale_items` on catalog sync. |
| 9 | **Auth & Authorization** | Requires active verified pairing + valid session/channel token. Read-only downlink for Cashier (Cashier never overwrites Owner catalog). |
| 10 | **Failure, Retry, Idempotency & Recovery** | Transactional upsert (`saveCatalogAtomically`) guarantees rollback on error — no partial catalog state (`KJ-DB-003` resolved in Phase A). Cursor (`lastCatalogSyncEpochMs` / future `lastCatalogVersion`) advances only after successful commit. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** is sole source of truth for catalog items, prices, activation, and taxability. **Cashier** snapshots item name/price/taxability at sale time into `sale_items`. |
| 12 | **Status** | **`CONFLICT`** |
| 13 | **Evidence Needed to Close** | Inspection of Owner `CatalogSyncResponse` & Room v12 product/category schema; decision on `catalogVersion`, `isActive` soft-delete semantics, `isTaxable`, `discountEligible`, `modifierGroups` (v1 vs deferred), stock-tracking sync, and product photo strategy (lightweight compressed assets vs text-only). |
| 14 | **Approval Authority** | Technical Lead (Owner + Cashier) & **Business Owner** (modifier/stock/image v1 scope & taxability tagging). |

---

## C08 — Transaction Submission, DTO Schema & Idempotency

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C08` — Transaction Submission, DTO Schema & Idempotency |
| 2 | **Purpose & Scope** | Upload finalized non-debug sales and line/payment details from Cashier to Owner with exact duplicate prevention and authoritative acceptance/rejection acknowledgments. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **Transaction push/offline DTOs lack `customerId`, discount, and refund fields** and use **`Double` ETB** (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:9-10,29`). |
| 4 | **Cashier Implementation & Evidence** | `SaleSyncPayload` (23 fields) + `SaleSyncLineItemPayload` (13 fields) (`OwnerSyncModels.kt:13-98`): `outboxId`, `saleId`, `idempotencyKey`, `businessId`, `localReference`, `cashierId`, `createdAtEpochMs`, `currencyCode`, `currencyFractionDigits`, `subtotalMinor`, `discountAmountMinor`, `taxableBaseMinor`, `taxAmountMinor`, `taxMode`, `taxRateBasisPoints`, `grandTotalMinor`, `roundingMode`, `paymentMethodCode`, `paymentAmountDueMinor`, `paymentAmountReceivedMinor`, `paymentChangeDueMinor`, `localPaymentReference`, `items[]` (with Phase A `discountAllocationMinor`, `taxAllocationMinor`, `finalLineTotalMinor`, `isTaxable`). **Gaps on Cashier DTO:** omits `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`, `shiftId` (`KJ-DB-005`), `customerId`, `refund*`. |
| 5 | **Exact Agreed Fields & Types** | **Conflict.** Reconcile money unit (`C05`), discounts/tax breakdown (`C06`), `discountLabel`/`taxLabel`, `shiftId`, `isProvisionalReference` → `ownerReference`, multi-tender payments array vs single payment, `customerId` (`C12`), and refund linkage (`C10`). |
| 6 | **Serialization & Nullability** | Proposed: UTF-8 JSON; `idempotencyKey` (UUID v4, non-null, globally unique per sale) required. Line-item allocations must satisfy `sum(discount) == discountAmountMinor`, `sum(tax) == taxAmountMinor`, `sum(finalLineTotal) == grandTotalMinor` (`FinancialEngine.kt:565-574`). |
| 7 | **Versioning & Compatibility** | Proposed: `contractVersion: "1.0.0"`; breaking changes to field types/totals require major version bump. |
| 8 | **Validation & Rejection** | Cashier blocks `DEBUG_PREVIEW` / `BLOCKED_DEBUG_PREVIEW` / non-`PENDING_OWNER_SYNC` sales from upload (`OwnerSyncEngine.kt:350-359`, `SaleDao.kt:427-436`). Owner must validate business match, idempotency key, totals consistency, currency, and return typed `SaleSyncAck` (`Accepted`, `DuplicateAccepted`, `Rejected`, `TransientFailure`, `AuthFailed`, `BusinessMismatch`, `OwnerSyncModels.kt:103-127`). |
| 9 | **Auth & Authorization** | Requires active verified pairing, valid channel/session auth, and `businessId` match. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Owner MUST persist `UNIQUE(businessId, idempotencyKey)` and return `DuplicateAccepted` (NOT an error or second ledger row) on duplicate upload. Cashier transitions `SYNCED` + `ACCEPTED_BY_OWNER` on both `Accepted` and `DuplicateAccepted` (`OwnerSyncEngine.kt:385-407`). Note: Cashier `ownerReference` returned in `SaleSyncAck.Accepted` is currently **not persisted** in `sales` table (`SaleEntities.kt:21-46`). |
| 11 | **Data Ownership & Conflict Resolution** | **Cashier** originates immutable finalized offline sales; **Owner** acknowledges (`ownerReference`) or permanently rejects with reason. Historical sale monetary snapshots are never silently edited by sync. |
| 12 | **Status** | **`CONFLICT`** |
| 13 | **Evidence Needed to Close** | Inspection of Owner transaction push/offline DTOs & ingestion endpoint; agreement on exact v1 field list (including `discount*`, `tax*`, `shiftId`, `ownerReference` persistence, `customerId`, and multi-tender support); structured rejection reason codes. |
| 14 | **Approval Authority** | Technical Leads (Owner + Cashier) + **Business Owner / Finance Lead** (official receipt numbering & rejection reconciliation workflow). |

---

## C09 — Offline Queue, Retry, Recovery & Conflict Resolution

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C09` — Offline Queue, Retry, Recovery & Conflict Resolution |
| 2 | **Purpose & Scope** | Ensure offline finalized sales upload reliably in bounded FIFO batches with crash recovery, backoff, idempotent dedup, and zero continuous polling (battery/RAM friendly for 2 GB RAM devices). |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: Owner frozen at Room v12; live sync disabled (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:6,30`). Server batch/ack/dedup protocol not supplied. |
| 4 | **Cashier Implementation & Evidence** | Complete local engine: `sync_outbox` table with `UNIQUE idempotencyKey` (`SaleEntities.kt:124-143`, `KurtJamboDatabase.kt:214-235`); `Mutex`-serialized `RoomOwnerSyncCoordinator` (`OwnerSyncEngine.kt:85,241-243`); stale `IN_PROGRESS` crash recovery (`recoverStaleInProgressEntries`, `SaleDao.kt:516-543`, `staleInProgressMs = 120_000L`); bounded FIFO batch (`batchSize = 20`); pure-integer exponential backoff (`maxAttempts = 5`, `baseBackoffMs = 30_000L`, `maxBackoffMs = 900_000L`, `OwnerSyncModels.kt:196-234`); atomic claim & outcome update (`SaleDao.kt:550-625`). Zero background polling. |
| 5 | **Exact Agreed Fields & Types** | **Proposed (unverified on Owner side):** Single-item upload vs batch array (`max 20`); ack fields `{ idempotencyKey, status: ACCEPTED|DUPLICATE_ACCEPTED|REJECTED|TRANSIENT_FAILURE|AUTH_FAILED|BUSINESS_MISMATCH, ownerReference?, reasonCode?, reasonMessage?, acceptedAtEpochMs }`. |
| 6 | **Serialization & Nullability** | Proposed UTF-8 JSON; partial-batch success MUST return per-item acks so accepted items transition to `SYNCED` while transient failures remain retryable. |
| 7 | **Versioning & Compatibility** | Proposed: `contractVersion: "1.0.0"`. |
| 8 | **Validation & Rejection** | Unknown ack status treated conservatively as `TransientFailure` (never falsely marked `SYNCED`). Permanent `Rejected` requires operator review — never silently deleted or infinitely retried. |
| 9 | **Auth & Authorization** | `AuthFailed` or `BusinessMismatch` stops the batch immediately (`break`, `OwnerSyncEngine.kt:445,458`) without burning retry attempts on remaining items. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Proposed: align Owner server-side request timeout with Cashier `staleInProgressMs` (`120 s`), support manual re-queue after resolving transient/permanent issues (currently Cashier stops automatic retry after `maxAttempts = 5`; operational escalation policy for stuck `FAILED`/`REJECTED_BY_OWNER` items is needed!). |
| 11 | **Data Ownership & Conflict Resolution** | **Cashier** owns local outbox state machine; **Owner** owns authoritative acceptance ledger. No "last-write-wins" mutation on financial sales — append-only + immutable acks. |
| 12 | **Status** | **`PROPOSED`** *(Cashier local engine complete; Owner wire ack/dedup/batch agreement pending)* |
| 13 | **Evidence Needed to Close** | Owner ingestion idempotency table/constraint evidence, single-vs-batch endpoint choice, timeout alignment confirmation, retry exhaustion/escalation UX decision, and Owner acceptance of `SaleSyncAck` semantics. |
| 14 | **Approval Authority** | Technical Leads (Owner + Cashier) + Operations Lead / Business Owner (escalation policy for rejected/stuck sales). |

---

## C10 — Refunds, Voids & Reversals

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C10` — Refunds, Voids & Reversals |
| 2 | **Purpose & Scope** | Govern full/partial refunds, voided finalized sales, stock restoration, tax/discount reversal, manager authorization, and immutable ledger adjustments without mutating original sales. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **Transaction push/offline DTOs lack refund fields** (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:9,31`). |
| 4 | **Cashier Implementation & Evidence** | **Not implemented** (`0` `processRefund` / `voidSale` symbols in `app/src/main/`; sales are strictly immutable). `ProtectedOperation.VOID_FINALIZED_SALE` and `PROCESS_REFUND` are denied fail-closed (`StaffAndAccessModels.kt:45-52`). Phase A added **pure read-only helper** `FinancialEngine.calculateCappedLineRefundMinor(...)` (`FinancialEngine.kt:738-764`) using persisted `finalLineTotalMinor` — no workflow, table, or UI exists. |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Proposed (only if included in v1): append-only adjustment record (`adjustmentId`, `originalSaleId`, `originalLocalReference`, `type: VOID|PARTIAL_REFUND|FULL_REFUND`, `reasonCode`, `authorizedBy`, `cashierId`, `items[]`, `refundSubtotalMinor`, `refundDiscountMinor`, `refundTaxMinor`, `refundTotalMinor`, `refundMethod`, `idempotencyKey`, `createdAtEpochMs`). |
| 6 | **Serialization & Nullability** | Unagreed. Original `sales` row MUST remain immutable; reversals must be separate append-only records linked by `originalSaleId`. |
| 7 | **Versioning & Compatibility** | Unagreed. If deferred past v1.0, explicitly mark `C10` out-of-scope for v1.0 (requires Business Owner sign-off) and reserve `v1.1`/`v2.0` minor/major extension. |
| 8 | **Validation & Rejection** | Cumulative partial refunds MUST never exceed original line `finalLineTotalMinor` or `originalQuantity` (formula proven in `calculateCappedLineRefundMinor`). Voiding already-synced sales must require Owner confirmation or offline conflict rule. |
| 9 | **Auth & Authorization** | Requires Owner role/supervisor PIN override contract (`C11`) before any refund/void control can be enabled. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Separate `idempotencyKey` per refund/void record; outbox operation type `CREATE_REFUND` / `VOID_SALE`. |
| 11 | **Data Ownership & Conflict Resolution** | **Business Owner / Accounting** defines whether refunds/voids are allowed offline, same-day-only, cash-back-only, and tax-reversal rules. **Owner** is final ledger authority. |
| 12 | **Status** | **`MISSING`** *(requires v1 scope & financial-policy decision)* |
| 13 | **Evidence Needed to Close** | Explicit Business Owner decision: **Include in v1.0 OR Defer to v1.1+**; if included: Owner refund/void DTOs, tax-credit/fiscal receipt rules, supervisor approval flow, offline refund permission, and inventory restock rules. |
| 14 | **Approval Authority** | **Business Owner / Finance & Tax Advisor** + Technical Leads (Owner/Cashier). |

---

## C11 — Staff, Roles, Permissions & Shift Sync

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C11` — Staff, Roles, Permissions & Shift Sync |
| 2 | **Purpose & Scope** | Sync authorized staff directory, role/permission matrix, supervisor PIN override rules, shift open/close records, and optional cash-drawer float/reconciliation totals between Owner and Cashier. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* No staff directory, RBAC, override, or shift-reconciliation contract supplied (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:32`). |
| 4 | **Cashier Implementation & Evidence** | Local Room v4/v5 tables: `staff_profiles` (composite PK `(businessId, staffId)`, no PINs/passwords) and `cashier_shifts` (open/close timestamps, `sessionSource` isolated) (`StaffShiftEntities.kt:12-54`); `RoomStaffAndShiftRepository` with `Mutex` and single-query shift summaries (`StaffAndShiftRepository.kt:52-346`, `StaffShiftDao.kt:252-302`); 9 fail-closed `ProtectedOperation` entries (`StaffAndAccessModels.kt:29-69`). **Known gap (`KJ-DB-005`):** `sales` table lacks a `shiftId` foreign key (shifts attribute sales by timestamp/cashier/source window, `KurtJamboDatabase.kt:109-136`). |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Unagreed: role enums, permission keys mapping to `ProtectedOperation`, supervisor override token, `shiftId` on `SaleSyncPayload`, opening float (`openingFloatMinor`), counted cash (`countedCashMinor`), expected cash, variance/over-short reason. |
| 6 | **Serialization & Nullability** | Unagreed. Zero raw PINs or passwords may ever be persisted in `staff_profiles`. |
| 7 | **Versioning & Compatibility** | Adding `sales.shiftId` on Cashier requires Room **v5→v6** migration (`MIGRATION_5_6`) if selected in Phase C (not modified during Phase B). |
| 8 | **Validation & Rejection** | Unknown permission keys default to `Denied` (fail-closed, `CashierAccessGuard`, `StaffAndAccessModels.kt:145-185`). `DEBUG_PREVIEW` shifts strictly isolated from production shifts and sales. |
| 9 | **Auth & Authorization** | Owner is sole authority for granting/revoking staff active status and elevated permissions (`APPLY_DISCOUNT`, `CHANGE_ITEM_PRICE`, `CANCEL_ORDER`, `VOID_FINALIZED_SALE`, `PROCESS_REFUND`, `OPEN_CASH_DRAWER`, `CHANGE_BUSINESS_SETTINGS`, `MANAGE_STAFF`, `ACCESS_SENSITIVE_REPORTS`). |
| 10 | **Failure, Retry, Idempotency & Recovery** | Shift open/close sync must be idempotent by `shiftId`; stale staff directory on offline device must respect deactivation policy once reconnected. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** owns staff directory & permissions. **Cashier** originates local shift open/close events; drawer variance reconciliation owned by Owner/Manager. |
| 12 | **Status** | **`MISSING`** |
| 13 | **Evidence Needed to Close** | Owner staff/role/permission matrix mapped to all 9 `ProtectedOperation`s, PIN override spec, decision on `sales.shiftId` (`KJ-DB-005`), and decision on cash float / Z-report / expected-drawer reconciliation in v1. |
| 14 | **Approval Authority** | **Business Owner / Operations Manager** (roles, overrides, drawer policy) + Technical Leads (Owner/Cashier). |

---

## C12 — Customer Identity (`customerId`)

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C12` — Customer Identity (`customerId`) |
| 2 | **Purpose & Scope** | Determine whether v1 commercial scope attaches optional or required customer identity (`customerId`) to sales for credit accounts, loyalty, corporate invoicing, or VAT/TIN buyer receipts. |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* Supplied fact: **Transaction push/offline DTOs lack `customerId`** (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:9,33`). |
| 4 | **Cashier Implementation & Evidence** | **0 occurrences** of `customerId` anywhere in `app/src/main/` (`grep` verified `ZERO_HITS`). `PaymentMethod.CREDIT` is disabled fail-closed with `"Customer credit requires Owner authorization policy."` (`PaymentAndSaleModels.kt:59-64`). |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Proposed (if v1 includes optional customer link): nullable `customerId: String? = null` (opaque reference ID only — minimize PII on Cashier device). |
| 6 | **Serialization & Nullability** | If deferred: omit in v1.0 (or accept optional nullable `customerId: String? = null` reserved for v1.1). Never store unnecessary phone/address/tax PII unless legally required. |
| 7 | **Versioning & Compatibility** | Adding optional nullable `customerId: String? = null` is a backwards-compatible minor change (`1.1`) if reserved cleanly; making it required would be breaking. |
| 8 | **Validation & Rejection** | If included, validate non-blank length bounds and `businessId` ownership of customer reference. |
| 9 | **Auth & Authorization** | Privacy & access control required before storing/exposing customer PII on shared POS devices (`android:allowBackup="true"` already excludes DB, `backup_rules.xml:4-7`). |
| 10 | **Failure, Retry, Idempotency & Recovery** | Offline customer lookup/creation rules undefined; reject credit sales offline unless explicitly approved with credit-limit rules. |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** owns customer directory/credit balances; **Business Owner / Legal** governs privacy & retention obligations. |
| 12 | **Status** | **`REQUIRES BUSINESS APPROVAL`** *(currently absent on both sides; requires v1 scope & privacy decision)* |
| 13 | **Evidence Needed to Close** | Explicit Business Owner decision: **Defer to v1.1+** vs **Add optional `customerId: String?`** vs **Full customer/credit workflow in v1.0**; legal/tax check on whether buyer TIN/name is required on receipts for B2B sales. |
| 14 | **Approval Authority** | **Business Owner** (product scope & credit policy) + **Legal/Privacy Advisor** (PII retention/receipt rules). |

---

## C13 — Receipts, Fiscal Numbering, Timezone & Business Metadata

| # | Attribute | Specification / Evidence |
|---|---|---|
| 1 | **ID & Title** | `C13` — Receipts, Fiscal Numbering, Timezone & Business Metadata |
| 2 | **Purpose & Scope** | Standardize business header metadata (legal name, address, phone, TIN/VAT reg #), authoritative fiscal/sequential receipt numbering, canonical business timezone, localization/script (e.g., Ethiopic), and physical printer contract (`KJ-BLK-002`). |
| 3 | **Owner Implementation & Evidence** | *Uninspected in workspace.* No business header, TIN/VAT, receipt numbering, timezone, or printer metadata contract supplied (`KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md:34`). |
| 4 | **Cashier Implementation & Evidence** | `ReceiptDocument` & `ReceiptFormatter` (`ReceiptModels.kt:31-200`); default name `"Kurt & Jambo Restaurant"`, nullable `businessAddress`/`businessContact` (omitted when null); provisional ref `KJ-LOC-yyMMdd-XXXXXXXX` (`isProvisionalReference = true`, UTC date, 32-bit random entropy `KJ-FIN-005`, `PaymentAndSaleModels.kt:371-390`); **implicit device timezone** in `formattedTimestamp` (`KJ-TMP-001`, `ReceiptModels.kt:90-94`); `UnconfiguredReceiptPrinter` stub (`ReceiptModels.kt:220-227`). Share via native `ACTION_SEND` text (`ReceiptShareHelper`, `ReceiptModels.kt:237-261`). |
| 5 | **Exact Agreed Fields & Types** | **None verified.** Proposed business metadata downlink: `businessLegalName: String`, `branchName: String?`, `addressLine: String?`, `contactPhone: String?`, `tinNumber: String?`, `vatRegistrationNumber: String?`, `receiptFooter: String?`, `businessTimeZoneId: String` (IANA, e.g., `"Africa/Addis_Ababa"`), `receiptNumberingMode: PROVISIONAL_ONLY|SERVER_SEQUENTIAL|FISCAL_DEVICE`. |
| 6 | **Serialization & Nullability** | Proposed UTF-8 JSON; optional header fields nullable and omitted on receipt if null (no fabricated placeholders). Epoch timestamps on wire remain **UTC `Long` epoch ms**; display uses explicit `businessTimeZoneId` (never implicit device TZ). |
| 7 | **Versioning & Compatibility** | Unagreed. Authoritative `ownerReference` / fiscal number should map cleanly alongside `localReference` without overwriting provisional audit ID. |
| 8 | **Validation & Rejection** | Reject invalid IANA timezone IDs (fall back safely with warning or require valid ID). Printing failure MUST **never** reverse or invalidate a committed sale (`ReceiptModels.kt:204`). |
| 9 | **Auth & Authorization** | Business metadata and numbering rules editable only by Owner admin. |
| 10 | **Failure, Retry, Idempotency & Recovery** | Must define receipt label before sync (`"Local Ref (Provisional)"` — already implemented at `ReceiptModels.kt:163`) vs after sync (`ownerReference`). Define reprint/duplicate watermark policy (`"COPY"`). |
| 11 | **Data Ownership & Conflict Resolution** | **Owner** owns business metadata and authoritative receipt sequence; **Tax Authority / Legal** dictates mandatory fiscal receipt elements and retention; **Hardware Spec (`KJ-BLK-002`)** governs ESC/POS formatting (58mm/80mm, BT/USB/LAN, Ethiopic raster/font mode). |
| 12 | **Status** | **`MISSING`** |
| 13 | **Evidence Needed to Close** | Business legal header/TIN/VAT fields, canonical timezone decision, receipt numbering authority & reprint rules, Ethiopian/local fiscal compliance review (if applicable), and ESC/POS printer hardware spec (`KJ-BLK-002`). |
| 14 | **Approval Authority** | **Business Owner / Legal & Tax Advisor** (header/TIN/fiscal numbering/timezone) + Hardware/Technical Lead (`KJ-BLK-002`). |
