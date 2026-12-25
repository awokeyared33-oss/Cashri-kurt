# KURT & JAMBO CASHIER — PHASE B3 `D-01–D-16` DECISION RECONCILIATION

**Document ID:** `KURT_JAMBO_CASHIER_PHASE_B3_D01_D16_RECONCILIATION`  
**Phase:** B3 — Cashier Evidence Collection and Owner–Cashier Reconciliation Handover  
**Decisions Inspected:** **16 / 16 (`D-01` through `D-16`)**  
**Approval Integrity Statement:** **Zero approvals are fabricated.** All **16 / 16** decisions remain **`PENDING`**.  
**Owner B2 Report Availability Notice:** **No Owner Phase B2 report exists in this workspace** (`NO_OWNER_B2_REPORT_IN_WORKSPACE`). Therefore, differences from an Owner B2 report **cannot be verified here**; every Owner-side column cites only the externally supplied reference notes recorded in `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` (lines 5–11) and `KURT_JAMBO_JOINT_OWNER_CASHIER_OPEN_DECISIONS_AND_APPROVAL_REGISTER.md`.

---

## Reconciliation Table (`D-01` through `D-16`)

| ID | Contracts | Decision Topic | Cashier-Side Implementation (Verified) | Comparison vs Owner B2 Report / Supplied Notes | Required Changes (If Approved in Phase C) | Outstanding Approvals | Status |
|---|---|---|---|---|---|---|---|
| `D-01` | `C02` | Transport Framing & Encryption | Zero networking; no `INTERNET` perm; `UnavailableOwnerSyncTransport` (`OwnerSyncModels.kt:172-190`); HTTP/Moshi deps commented out (`app/build.gradle.kts:117,134-138`) | **Owner B2 report absent.** Supplied note: raw `ServerSocket` HTTP + `LanSecureChannel` v2 AEAD, unresolved | Add chosen transport module, `INTERNET` perm, `network_security_config.xml`, DoS frame-size limits, zero cleartext fallback | Security Lead, Principal Architect, **Business Owner** | **PENDING** |
| `D-02` | `C03` | Channel vs Cashier Session TTL | `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`, `AuthModels.kt:42-44`); `SessionManager` enforces `expiresAtEpochMs` fail-closed | **Owner B2 report absent.** Supplied note: `LanSecureChannel.kt` enforces 15-min TTL | Implement approved 3-tier TTL (channel vs cashier idle/shift vs pairing) & refresh/grace handling | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-03` | `C03` | Offline Cashier Credential Verification & Lockout | `FailClosedOwnerAuthRepository` (`CashierAuthRepository.kt:11-66`); `PinHashVerifier` PBKDF2-HMAC-SHA256 120k iter; `CharArray` wiped | **Owner B2 report absent.** Owner credential/lockout policy unknown | Implement approved online-only or salted-hash offline verify + lockout/backoff | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-04` | `C01` | Device Discovery & Pairing Payload | `FailClosedOwnerPairingGateway`, `KeystoreOwnerPairingStorage` AES-256-GCM; zero QR/mDNS code | **Owner B2 report absent.** Supplied note: live pairing disabled | Implement approved manual code / QR / mDNS pairing + revocation flow (evaluate APK/RAM impact if camera/QR added) | Tech Leads (O/C), Security Lead, **Business Owner** | **PENDING** |
| `D-05` | `C04` | Single-Store vs Multi-Branch Tenant Model | `businessId` enforced & indexed on all 11 Room v5 tables; `BusinessIdentityVerifier` exact-match guard | **Owner B2 report absent.** No Owner tenant/branch spec supplied | Confirm `businessId`-only vs adding `branchId` (Room v6 migration if added) & attestation payload | **Business Owner**, Tech Leads (O/C) | **PENDING** |
| `D-06` | `C09` | Sync Batching, Trigger, Clock Skew & Retry Exhaustion | `sync_outbox` (`UNIQUE idempotencyKey`), `Mutex` coordinator, manual trigger, batch `20`, max `5` attempts, `30s->15m` pure-integer backoff, `120s` stale recovery, zero polling. **Gap:** `ack.ownerReference` not persisted (`OwnerSyncEngine.kt:385-407`) | **Owner B2 report absent.** Supplied note: live sync disabled | Wire chosen single/batch endpoint, align server timeout with `120s`, persist `ownerReference` (Room v6), define retry-exhaustion escalation & clock-skew rule | Tech Leads (O/C), Operations Lead, **Business Owner** | **PENDING** |
| `D-07` | `C05` | Money Wire Format, Rounding Mode & Max Cap | 100% `Long` minor units, `BigInteger` intermediates, `CurrencyConfig(ETB, 2)`, 5 rounding modes, zero `Float`/`Double` | **Owner B2 report absent.** Supplied note: Owner stores **`Double` ETB** (`Long` santim proposed, unapproved) | Owner migration/adapter from `Double` to `Long` santim (or agreed format); enforce rounding mode & max transaction cap on both sides | **Business Owner / Finance Lead**, Tech Leads (O/C) | **PENDING** |
| `D-08` | `C06` | Tax Configuration (`ZeroTax` vs VAT/TOT, Inclusive/Exclusive, Order) | `TaxConfiguration.Unconfigured` active default; `FINANCIAL_CONFIG_INCOMPLETE` fail-closed block (`SaleFinalizerRepository.kt:224-229`); Room v5 `products.isTaxable` present | **Owner B2 report absent.** Tax rule unconfirmed | Supply signed tax policy snapshot (`ZeroTax` or VAT/TOT rate, `INCLUSIVE`/`EXCLUSIVE`, `applyAfterDiscount`, multi-tax/service charge) | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-09` | `C06` | Discount Types, Eligibility & Role Caps | `DiscountSpec.None`, `DiscountAuthorizationPolicy.Unconfigured`, `APPLY_DISCOUNT` denied; `FinancialLineInput.discountEligible` defaults to `true` (`FinancialEngine.kt:137`) | **Owner B2 report absent.** Supplied note: Owner push DTOs lack discount fields | Add `discountEligible` to `products` (Room v6) if needed; add discount fields to Owner DTOs; add `discountLabel`/`taxLabel` to `SaleSyncPayload`; enforce role caps | **Business Owner**, Finance Lead | **PENDING** |
| `D-10` | `C06` | Mixed `FixedMinor` Discount Across Taxable & Exempt Lines | `UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` actively enforced (`FinancialEngine.kt:356-371`) | **Owner B2 report absent.** No tax-advisor ruling supplied | Implement chosen rule (proportional / taxable-first / exempt-first) or keep Option 4 (forbid mixed fixed vouchers) | **Tax/Accounting Advisor + Business Owner** | **PENDING** |
| `D-11` | `C07` | Catalog Versioning, `isActive`, `isTaxable`, `modifierGroups` & Images | `isActive` & `isTaxable` stored in Room v5; `saveCatalogAtomically` transaction; lacks `catalogVersion`, persisted `modifierGroups`, `discountEligible` | **Owner B2 report absent.** Supplied note: `CatalogSyncResponse` lacks `catalogVersion` and `isActive` | Add `catalogVersion: Long` on both sides; add `isActive` on Owner; decide `modifierGroups`, stock sync, and compressed image budget (2 GB RAM) | Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-12` | `C08` | Transaction Push DTO Final Shape & Payment Methods | `SaleSyncPayload` (23 fields) + `SaleSyncLineItemPayload` (13 fields); `CASH` only (`FailClosedExternalPaymentGateway`); lacks `discountLabel`, `taxLabel`, `cashierDisplayName`, `isProvisionalReference`, `encodedSelectedOptions`, `shiftId` | **Owner B2 report absent.** Supplied note: Owner push DTOs lack `customerId`, discount, refund; use `Double` | Freeze `contractVersion: "1.0.0"` DTO; add `sales.shiftId` (`KJ-DB-005`) & `sales.ownerReference` (Room v6); decide single vs multi-tender `payments[]` | Tech Leads (O/C), **Business Owner / Finance Lead** | **PENDING** |
| `D-13` | `C10` | Refunds & Voids v1 Scope & Policy | Zero workflow/table/UI; `VOID_FINALIZED_SALE` & `PROCESS_REFUND` denied; pure helper `calculateCappedLineRefundMinor` (`FinancialEngine.kt:738-764`) | **Owner B2 report absent.** Supplied note: Owner push DTOs lack refund fields | Either document explicit v1.0 deferral (immutable sales) or design append-only adjustment entities, supervisor override, tax reversal & restock (Room v6) | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-14` | `C12` | Customer Identity (`customerId`) & Credit Policy | `0` occurrences of `customerId`; `PaymentMethod.CREDIT` disabled fail-closed | **Owner B2 report absent.** Supplied note: Owner push DTOs lack `customerId` | Either defer to v1.1+, add nullable `customerId: String? = null` (Room v6), or implement full customer/credit/B2B TIN workflow | **Business Owner + Legal/Privacy Advisor** | **PENDING** |
| `D-15` | `C13` | Receipt Legal Headers, Official Numbering, TZ & Printer (`KJ-BLK-002`) | `ReceiptModels.kt`: default name `"Kurt & Jambo Restaurant"`, nullable address/contact, provisional `KJ-LOC-` ref, implicit device TZ (`KJ-TMP-001`), `UnconfiguredReceiptPrinter` | **Owner B2 report absent.** No Owner receipt/fiscal/TZ/printer spec supplied | Add business legal/TIN/VAT metadata downlink, explicit IANA `businessTimeZoneId` (fixes `KJ-TMP-001`), authoritative receipt numbering, `"COPY"` reprint rule, ESC/POS driver (`KJ-BLK-002`) | **Business Owner + Tax/Legal Advisor**, Hardware Lead | **PENDING** |
| `D-16` | All | Direct Owner Repository Source Audit & Owner Tracker Updates | Cashier Room v5 inspected directly in this workspace (83 main + 17 test files) | **Owner B2 report absent.** Owner repo absent from this workspace | Execute joint read-only inspection of Owner Room v12, `LanSecureChannel.kt`, `CatalogSyncResponse`, and push/offline DTOs; append reconciliation addenda to Owner trackers | Owner Repo Lead, Cashier Repo Lead | **PENDING** |

---

## Potential Cashier Room v5 → v6 Migration Candidates (Contingent on Approvals)

*Zero schema changes were made in Phase B3.* If approved in writing before Phase C, the following candidates would be batched into a single explicit non-destructive `MIGRATION_5_6`:
1. `sales.shiftId TEXT NULL` (`D-12` / `C11` / `KJ-DB-005`)
2. `sales.ownerReference TEXT NULL` (`D-06` / `D-12` / `C08`)
3. `sales.customerId TEXT NULL` (`D-14` / `C12`, only if included in v1)
4. `products.discountEligible INTEGER NOT NULL DEFAULT 1` (`D-09` / `C06`, if per-product eligibility approved)
5. Optional `branchId` (`D-05`), `modifierGroups` (`D-11`), `catalogVersion` state metadata (`D-11`), or append-only refund/void tables (`D-13`).

---

## Formal Sign-Off Block (Intentionally Unsigned)

> **Phase B3 does NOT authorize Phase C.** No coding of live networking, pairing, sync, tax activation, or schema migration may begin until required stakeholders sign off after inspecting the Owner repository alongside this Cashier evidence.

| Authority | Required Scope | Decision | Signatory & Date |
|---|---|---|---|
| **Business Owner** | `D-01`–`D-15`, `KJ-REL-001` | **PENDING** | *Unsigned* |
| **Tax / Accounting & Legal Advisor** | `D-07`, `D-08`, `D-10`, `D-13`, `D-14`, `D-15` | **PENDING** | *Unsigned* |
| **Security Lead / Principal Architect** | `D-01`, `D-02`, `D-03`, `D-04`, `D-05`, `D-16` | **PENDING** | *Unsigned* |
| **Owner App Technical Lead** | `D-01`–`D-09`, `D-11`–`D-13`, `D-16` | **PENDING** | *Unsigned* |
| **Cashier App Technical Lead** | `D-01`–`D-16` | **PENDING** | *Unsigned* |
| **Operations / Hardware Lead** | `D-02`, `D-04`, `D-06`, `D-15`, `KJ-BLK-002`, `KJ-VIS-001` | **PENDING** | *Unsigned* |
