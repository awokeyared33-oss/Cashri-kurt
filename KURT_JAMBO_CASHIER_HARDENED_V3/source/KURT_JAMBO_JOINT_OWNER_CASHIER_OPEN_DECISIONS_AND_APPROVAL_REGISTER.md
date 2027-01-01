# KURT & JAMBO — OPEN DECISIONS & APPROVAL REGISTER (PHASE B)

**Date:** 2026-12-24  
**Purpose:** Single actionable register tracking every unresolved technical, security, financial, operational, and legal/business-policy decision required before freezing Contract Spec `v1.0` and authorizing Phase C implementation.  
**Signature Integrity Notice:** **Zero approvals are fabricated.** Every approval slot below is intentionally marked **`PENDING`** until genuinely signed off by the responsible authority.

---

## 1. Master Open Decisions Register (`D-01` through `D-16`)

| ID | Contract(s) | Decision Topic | Category | Options Summary | Current Safe Default (Active Today) | Required Approver(s) | Status |
|---|---|---|---|---|---|---|---|
| `D-01` | `C02` | Transport Framing & Encryption | Technical / Security / Business Risk | **A:** Raw `ServerSocket` HTTP + `LanSecureChannel` v2 AEAD *(requires full crypto audit)* · **B:** TLS 1.2+ HTTPS w/ pinned cert/mTLS *(rec.)* · **C:** Hybrid | Zero networking (`UnavailableOwnerSyncTransport`, no `INTERNET` perm) | Security Lead, Principal Architect, **Business Owner** | **PENDING** |
| `D-02` | `C03` | Channel vs Cashier Session TTL | Security / Operational | **1:** Single 15-min hard TTL · **2:** Decoupled 3-tier TTL (15-min channel, shift/idle cashier, long-lived pairing) *(rec.)* · **3:** Short access + refresh token | `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`) | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-03` | `C03` | Offline Cashier Credential Verification & Brute-Force Lockout | Security / Operational | Online-only PIN check vs Keystore-stored salted PBKDF2 hash push; max attempts & lockout duration | `FailClosedOwnerAuthRepository` (login blocked) | Security Lead, Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-04` | `C01` | Device Discovery & Pairing Payload | Technical / UX / Security | **1:** QR code (adds camera/scanner dep cost) · **2:** Manual IP/port + 6–8 digit one-time code + fingerprint *(0 deps)* · **3:** `NsdManager` mDNS + code | `FailClosedOwnerPairingGateway` | Tech Leads (O/C), Security Lead, **Business Owner** | **PENDING** |
| `D-05` | `C04` | Single-Store vs Multi-Branch Tenant Model | Technical / Business Scope | `businessId` only vs `businessId` + `branchId`; tenant verification attestation payload | `businessId` enforced on all 11 Cashier tables | **Business Owner**, Tech Leads (O/C) | **PENDING** |
| `D-06` | `C09` | Sync Batching, Trigger, Clock Skew & Retry Exhaustion | Technical / Operational | Single vs batch (`max 20`); manual vs foreground opportunistic trigger; escalation after `maxAttempts=5`; clock skew rules; persist `ownerReference` | Manual trigger, batch 20, max 5 attempts, 30s→15m backoff, zero polling | Tech Leads (O/C), Operations Lead / **Business Owner** | **PENDING** |
| `D-07` | `C05` | Money Wire Format, Rounding Mode & Max Cap | **Financial** / Technical / Business | **A:** `Long` integer minor units (santim) *(rec.)* · **B:** Exact decimal string · **C:** `Double` *(unsafe)*; `HALF_UP` vs `HALF_EVEN`; `ETB`-only vs multi-currency; deterministic `Double->Long` migration rule | Cashier 100% `Long` minor units; zero silent `Double` conversion | **Business Owner / Finance Lead**, Tech Leads (O/C) | **PENDING** |
| `D-08` | `C06` | Tax Configuration (`ZeroTax` vs VAT/TOT, Inclusive/Exclusive, Order) | **Legal / Tax Compliance / Financial** | Applicable tax rate(s), `INCLUSIVE` vs `EXCLUSIVE`, `applyAfterDiscount`, single vs multi-tax, service charge | `TaxConfiguration.Unconfigured` (`FINANCIAL_CONFIG_INCOMPLETE` block) | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-09` | `C06` | Discount Types, Eligibility & Role Caps | **Financial / Business Policy** | `None` vs `%` vs fixed; per-product `discountEligible`; max discount % / amount by role; Owner DTO additions | `DiscountSpec.None`, `DiscountAuthorizationPolicy.Unconfigured`, `discountEligible = true` | **Business Owner**, Finance Lead | **PENDING** |
| `D-10` | `C06` | Mixed `FixedMinor` Discount Across Taxable & Exempt Lines | **Tax Compliance / Financial** | **1:** Proportional largest-remainder · **2:** Taxable-first · **3:** Exempt-first · **4:** Disallow mixed fixed vouchers | **Option 4 active** (`UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION`) | **Tax/Accounting Advisor + Business Owner** | **PENDING** |
| `D-11` | `C07` | Catalog Versioning, `isActive`, `isTaxable`, `modifierGroups` & Images | Technical / Product | Monotonic `catalogVersion`, soft-delete `isActive`, `isTaxable`, `discountEligible`, modifiers (v1 vs v1.1), image strategy (2 GB RAM budget) | `isActive` + `isTaxable` stored locally; no `catalogVersion` or persisted modifiers | Tech Leads (O/C), **Business Owner** | **PENDING** |
| `D-12` | `C08` | Transaction Push DTO Final Shape & Payment Methods | Technical / Financial | Finalize `discount*`, `tax*`, `discountLabel`, `taxLabel`, `shiftId` (`KJ-DB-005`), `ownerReference`, multi-tender `payments[]` vs single CASH | Cash only (`FailClosedExternalPaymentGateway`); `SaleSyncPayload` has 23 fields | Tech Leads (O/C), **Business Owner / Finance Lead** | **PENDING** |
| `D-13` | `C10` | Refunds & Voids v1 Scope & Policy | **Financial / Tax / Business Policy** | **A:** Defer to v1.1 *(immutable sales only)* · **B:** Include append-only full/partial refunds & voids with supervisor PIN, tax reversal, restock | Zero refund/void workflow (`calculateCappedLineRefundMinor` helper only) | **Business Owner + Tax/Accounting Advisor** | **PENDING** |
| `D-14` | `C12` | Customer Identity (`customerId`) & Credit Policy | **Business Scope / Legal / Privacy** | **A:** Defer to v1.1 · **B:** Optional nullable `customerId: String?` hook · **C:** Full customer/credit/B2B TIN | `0` occurrences of `customerId`; `CREDIT` disabled | **Business Owner + Legal/Privacy Advisor** | **PENDING** |
| `D-15` | `C13` | Receipt Legal Headers, Official Numbering, Timezone & Printer (`KJ-BLK-002`) | **Legal / Fiscal / Hardware / Operational** | Legal name/address/TIN/VAT; provisional `KJ-LOC-` vs fiscal device/contiguous seq; IANA `businessTimeZoneId` (`KJ-TMP-001`); ESC/POS model/width/Ethiopic | Provisional `KJ-LOC-` ref, device TZ, `UnconfiguredReceiptPrinter` | **Business Owner + Tax/Legal Advisor**, Hardware Lead | **PENDING** |
| `D-16` | All | Direct Owner Repository Source Audit & Owner Tracker Updates | Technical Governance | Inspect frozen Owner app (`LanSecureChannel.kt`, `CatalogSyncResponse`, push/offline DTOs, Room v12 schema) and append Phase B addenda to Owner trackers | Owner app **absent from this workspace** (facts externally supplied only) | Owner Repo Lead, Cashier Repo Lead | **PENDING** |

---

## 2. Non-Contract External Release Blockers (Tracked Separately)

| ID | Blocker | Authority | Status |
|---|---|---|---|
| `KJ-BLK-002` | Physical ESC/POS printer model, transport, width, script spec | Hardware / Business Owner | OPEN |
| `KJ-REL-001` | Production reverse-domain `applicationId` (currently `"com.example"`) | Business Owner | OPEN |
| `KJ-CFG-004` | Release signing keystore (`my-upload-key.jks` + secrets) | Release Engineer / Business Owner | OPEN |
| `KJ-VIS-001` | Physical ~2 GB RAM & modern Android 7.0+/12+ device qualification | QA / Hardware Owner | OPEN |

---

## 3. Formal Freeze Approval Sign-Off Block (INTENTIONALLY UNSIGNED)

> Phase B does **NOT** authorize Phase C coding or live sync until all required parties sign off **in writing** after reviewing the inspected Owner source alongside this specification.

| Role / Authority | Required Scope | Decision (`APPROVED` / `CHANGES REQUESTED` / `PENDING`) | Signatory Name & Date |
|---|---|---|---|
| **Business Owner** | `D-01`, `D-02`, `D-03`, `D-04`, `D-05`, `D-06`, `D-07`, `D-08`, `D-09`, `D-10`, `D-11`, `D-12`, `D-13`, `D-14`, `D-15`, `KJ-REL-001` | **PENDING** | *Unsigned* |
| **Tax / Accounting & Legal Advisor** | `D-07`, `D-08`, `D-10`, `D-13`, `D-14`, `D-15` | **PENDING** | *Unsigned* |
| **Security Lead / Principal Architect** | `D-01`, `D-02`, `D-03`, `D-04`, `D-05`, `D-16` | **PENDING** | *Unsigned* |
| **Owner App Technical Lead** | `D-01`–`D-09`, `D-11`–`D-13`, `D-16` *(plus Owner repo tracker updates)* | **PENDING** | *Unsigned* |
| **Cashier App Technical Lead** | `D-01`–`D-16` *(Room v5 baseline verification)* | **PENDING** | *Unsigned* |
| **Operations / Hardware Lead** | `D-02`, `D-04`, `D-06`, `D-15`, `KJ-BLK-002`, `KJ-VIS-001` | **PENDING** | *Unsigned* |
