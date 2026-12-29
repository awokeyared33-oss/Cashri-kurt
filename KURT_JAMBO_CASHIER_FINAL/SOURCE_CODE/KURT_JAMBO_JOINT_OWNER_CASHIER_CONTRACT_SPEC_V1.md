# KURT & JAMBO — JOINT OWNER–CASHIER CONTRACT SPECIFICATION v1.0 (DRAFT — UNAPPROVED)

**Document Version:** `1.0.0-draft` (Pre-Freeze Candidate — **NOT Approved for Implementation**)  
**Date:** 2026-12-24  
**Scope:** Joint integration contract specification covering `C01–C13` between **Kurt & Jambo Cashier** (Phase A hardened baseline, Room v5) and **Kurt & Jambo Owner** (reported frozen at Room v12).  
**Authorization Notice:** This document does **NOT** authorize live pairing, networking, synchronization, Owner repository edits, Cashier production edits, or commercial release.  
**Final Phase B Verdict:** **B — Specification complete, with explicitly documented pending approvals** *(see Section 7 and `KURT_JAMBO_JOINT_OWNER_CASHIER_PHASE_B_COMPLETION_REPORT.md`)*.

---

## 1. Evidence Boundary & Source Verification Notice

| Side | Workspace Availability | Evidence Basis |
|---|---|---|
| **Cashier App** | **Present — Directly Inspected** | Verified directly against live Kotlin source, Gradle files, manifests, backup XMLs, and authentic KSP-exported Room schemas (`4.json`, `5.json`) in this repository. |
| **Owner App** | **Absent — NOT in Workspace** | All Owner-side facts originate from externally supplied reference notes documented in `KURT_JAMBO_CASHIER_OWNER_INTEGRATION_CONTRACT_COMPARISON.md` (lines 5–11) and restated in the Phase B prompt. **No Owner source file, DTO class, Room v12 schema, or `LanSecureChannel.kt` implementation was directly inspected.** |

### 1.1 Confirmed Baseline Snapshots
- **Cashier Baseline (Verified Locally):**
  - Database: `kurt_jambo_cashier.db` **Room v5** (`11` entities, `5` DAOs, `exportSchema = true`, `identityHash = 4a3a47cf7f63878e49884771f47ce6bd`, `app/schemas/com.example.data.local.KurtJamboDatabase/5.json:4-5`).
  - SDK / Runtime: `minSdk = 24` (Android 7.0+), `targetSdk = 37`, `compileSdk = 37`, Java 11, Kotlin `2.4.21`, AGP `9.1.1`, Room `2.7.0`, Compose BOM `2026.06.01` (`app/build.gradle.kts:13-19,59-61`, `gradle/libs.versions.toml:2-17`).
  - Production Fail-Closed Defaults:
    - Auth: `FailClosedOwnerAuthRepository` (`MainActivity.kt:69`, `CashierAuthRepository.kt:55-66`).
    - Session policy: `UnspecifiedOwnerSessionPolicy` (`maxSessionDurationMs = null`, `AuthModels.kt:42-44`).
    - Pairing: `FailClosedOwnerPairingGateway` (`MainActivity.kt:63`, `OwnerConnectionModels.kt:149-169`).
    - Sync transport: `UnavailableOwnerSyncTransport` (`MainActivity.kt:64`, `OwnerSyncModels.kt:172-190`).
    - Tax / Discount: `TaxConfiguration.Unconfigured`, `DiscountSpec.None`, `CartLineItem.toFinancialLineInput()` sets `discountEligible = true`, checkout blocks with `SaleFinalizationFailureReason.FINANCIAL_CONFIG_INCOMPLETE` (`RoomCartRepository.kt:46,129,167,506`, `CartModels.kt:93,159-160`, `SaleFinalizerRepository.kt:224-229`).
    - Mixed Fixed Discount under Active Tax: rejected fail-closed with `FinancialError.UNSUPPORTED_MIXED_DISCOUNT_TAX_ALLOCATION` (`FinancialEngine.kt:356-371`).
    - Permissions: `FailClosedPermissionPolicy` denies all 9 `ProtectedOperation` entries (`StaffAndAccessModels.kt:29-69,102-140`).
    - External Payments: `FailClosedExternalPaymentGateway` disables `CARD`, `BANK_TRANSFER`, `MOBILE_MONEY`, `CREDIT` (`PaymentAndSaleModels.kt:41-85`).
    - Printing: `UnconfiguredReceiptPrinter` (`ReceiptModels.kt:220-227`).
    - Networking: **0** `INTERNET` permission, **0** `networkSecurityConfig`, **0** `OkHttp`/`Retrofit`/`ServerSocket`/`HttpURLConnection` in `app/src/main/` (`AndroidManifest.xml:1-28`; confirmed via `grep`).
  - Phase A Artifact Metrics (carried forward unchanged — zero code edits in Phase B): Debug APK `21,255,214 B`, R8 release `classes.dex` `3,051,116 B`, merged release `AndroidManifest.xml` `3,450 B`, `146/146` unit tests passing, `0` lint errors.
- **Owner Baseline (Externally Supplied — Unverified Against Source):**
  - Reported frozen at **Room v12**, 12 tasks completed, Verdict `B — Technically Qualified with Documented External Restrictions`, live pairing/sync disabled.
  - `LanSecureChannel.kt` reported using a **15-minute session TTL**.
  - `CatalogSyncResponse` reported lacking `catalogVersion` and `isActive`.
  - Transaction push/offline DTOs reported lacking `customerId`, discount, and refund fields.
  - Money reported stored as **`Double` ETB** (`Long` santim proposed, unapproved).
  - Transport reported using raw **`ServerSocket` HTTP framing** under `LanSecureChannel` v2 AEAD.

---

## 2. Permanent Lightweight & Legacy Android Architecture Constraint

All future Phase C implementations derived from this specification **MUST** preserve suitability for Android 7.0+ (API 24+) devices with ~2 GB RAM and low-power CPUs:

| Concern | Specification Mandate |
|---|---|
| **Serialization** | Prefer `org.json` (already zero-dependency in Android SDK and used in `OwnerPairingStorage.kt:11`, `SessionStorage.kt:9`) or a single lightweight parser (e.g., evaluate APK/DEX cost of Moshi vs `org.json` before re-enabling commented-out deps in `app/build.gradle.kts:117,135-138`). Do NOT add heavy reflection-only frameworks. |
| **Transport / Memory** | Bounded payload sizes (e.g., proposed max 20 sales per batch per `SyncRetryPolicy.DEFAULT_BATCH_SIZE = 20`, `OwnerSyncModels.kt:232`; max 1 MB JSON envelope pending confirmation), streaming/bounded buffers, zero unbounded in-memory queues, zero continuous polling loops. |
| **CPU / Crypto** | Use hardware-backed AES-256-GCM / Android Keystore / TLS 1.2–1.3 platform APIs (API 24+ compatible). Avoid repeating heavy PBKDF2 (`120_000` iterations, `PinHashVerifier.kt:15`) per network request — authenticate once per session on `Dispatchers.IO`. |
| **Background Activity** | User-triggered sync (`syncNow` / `retryFailed`) or bounded backoff retries (`30 s -> 15 min`, max `5` attempts, `OwnerSyncModels.kt:228-231`); avoid persistent foreground services or tight polling timers. |
| **APK & RAM Budgeting** | Measure actual APK/R8 DEX delta, cold start, and RSS RAM impact before merging any Phase C transport library. Note: physical ~2 GB RAM measurements remain **unmeasured** (`KJ-VIS-001`). |
| **API 24+ Safety** | Zero `java.time` assumptions without desugaring, zero SQLite window functions, zero `java.util.Base64` (`android.util.Base64` or pure-Kotlin hex used). |

---

## 3. Contract Status Summary (`C01–C13`)

Status vocabulary (strictly controlled): `VERIFIED`, `PROPOSED`, `CONFLICT`, `MISSING`, `REQUIRES BUSINESS APPROVAL`.

| Metric | Count | Contract IDs |
|---|---:|---|
| **`VERIFIED`** | **0 / 13** | *(None — Owner source is absent and zero joint approvals are signed)* |
| **`PROPOSED`** | **1 / 13** | `C09` *(Cashier local engine complete; proposed wire protocol awaiting Owner verification)* |
| **`CONFLICT`** | **5 / 13** | `C03`, `C05`, `C06`, `C07`, `C08` |
| **`MISSING`** | **5 / 13** | `C01`, `C04`, `C10`, `C11`, `C13` |
| **`REQUIRES BUSINESS APPROVAL`** | **2 / 13** | `C02`, `C12` |
| **Total** | **13 / 13** | Complete inventory |

*(Note: Multiple `CONFLICT` and `MISSING` contracts — especially `C05`, `C06`, `C10`, `C13` — also carry explicit business/legal/tax-policy approvals detailed in `KURT_JAMBO_JOINT_OWNER_CASHIER_OPEN_DECISIONS_AND_APPROVAL_REGISTER.md`.)*

---

## 4. Joint Envelope, Versioning & Compatibility Specification (Proposed — Unapproved)

Until both apps inspect and approve a joint schema, this envelope structure is **`PROPOSED`** only:

- **Wire Format:** UTF-8 JSON (`application/json; charset=utf-8`), strict unknown-field tolerance for forward-compatible optional fields, strict fail-closed rejection on unknown major `contractVersion` or missing required fields.
- **Proposed Envelope Fields (NOT verified on Owner side):**
  - `contractVersion`: `String` (SemVer, candidate `"1.0.0"`)
  - `requestId`: `String` (UUID v4 for log correlation — no PII/secrets)
  - `businessId`: `String` (required tenant identifier, non-blank)
  - `sentAtEpochMs`: `Long` (UTC epoch ms, advisory; receiver validates clock skew bounds)
  - `payload`: `Object` (contract-specific body)
- **Compatibility Rules (Proposed):**
  - **Major version bump (`1.x -> 2.x`):** Breaking change (field removed, type changed, rounding semantics changed). Receiver **MUST** reject with `UNSUPPORTED_CONTRACT_VERSION` and keep local queue intact.
  - **Minor version bump (`1.0 -> 1.1`):** Additive optional nullable fields only. Old receivers safely ignore unknown optional fields.
  - **Patch version bump (`1.0.0 -> 1.0.1`):** Documentation/clarification only; zero wire change.
- **Cashier Schema Reference:** Room v5 (`KurtJamboDatabase.kt:24`, `5.json:4-5`). **Owner Schema Reference:** Reported Room v12 (uninspected). Database versions are independent internal storage versions and **MUST NOT** be coupled on the wire; only `contractVersion` governs interoperability.

---

## 5. Business Isolation, Auditability & Data Protection Boundaries

### 5.1 Tenant / Business Isolation (`C04`)
- Cashier enforces `businessId` scoping on every Room table (`product_categories`, `products`, `local_sale_records`, `cart_headers`, `cart_items`, `sales`, `sale_items`, `payments`, `sync_outbox`, `staff_profiles`, `cashier_shifts`) and in `BusinessIdentityVerifier.verifyForSync` / `verifyRecordBelongsToBusiness` (`OwnerConnectionModels.kt:190-270`).
- Debug preview sessions (`SessionSource.DEBUG_PREVIEW`) and `BLOCKED_DEBUG_PREVIEW` sales are strictly forbidden from pairing or syncing (`OwnerSyncEngine.kt:146-150,252-256`, `SaleDao.kt:433,452,561`).
- **Rule for v1.0:** Any envelope, catalog row, or ack whose `businessId` differs from the active paired session **MUST** abort the batch immediately, flag `BusinessVerificationStatus.MISMATCH_FAILED`, and retain queued sales safely (`OwnerSyncEngine.kt:448-459,479-493,511-535`).

### 5.2 Sensitive Data & Auditability Rules
- **Prohibited on Wire & Logs:** Raw PINs, PBKDF2 hashes/salts, plaintext pairing secrets, raw session tokens in error summaries, PAN/CVV card numbers.
- **Cashier Existing Safeguards:** `OwnerPairingRecord.toString()` masks `pairedBusinessId.take(4)***` (`OwnerConnectionModels.kt:65-66`); `OwnerPairingSnapshot.toString()` omits `connectionToken` (`OwnerConnectionModels.kt:90-91`); `CashierAuthRepository.authenticate` and `SessionManager` wipe `CharArray` PIN buffers in `finally` (`CashierAuthRepository.kt:62-64`, `SessionManager.kt:79-81,176-178`); Keystore AES-256-GCM storage wipes plaintext `ByteArray` buffers (`OwnerPairingStorage.kt:83,106`, `SessionStorage.kt:68,91`).
- **Backup Protection:** `backup_rules.xml` and `data_extraction_rules.xml` exclude `kurt_jambo_cashier.db` (+ `-wal`, `-shm`, `-journal`), `kj_secure_session_prefs.xml`, and `kj_owner_pairing_prefs.xml` (`backup_rules.xml:4-10`, `data_extraction_rules.xml:5-22`). Physical OS dry-run pending `KJ-VIS-001`.
- **Proposed Joint Audit Fields:** Every mutating operation (`CREATE_SALE`, future `REFUND`, `VOID`, `PAIR`, `UNPAIR`, `CATALOG_SYNC`) should record immutable `eventId`, `businessId`, `actorId` (`cashierId`/`ownerId`), `deviceId`, `occurredAtEpochMs` (UTC), and `idempotencyKey`.

---

## 6. Cross-Reference to Companion Phase B Deliverables

1. `KURT_JAMBO_JOINT_OWNER_CASHIER_C01_C13_MATRIX.md` — Detailed 14-point specification for each contract `C01–C13`.
2. `KURT_JAMBO_JOINT_OWNER_CASHIER_TRANSPORT_AND_SECURITY_DECISION_REPORT.md` — `C01`, `C02`, `C03`, `C04`, `C09` transport, AEAD vs TLS, Android LAN security, and session TTL option analysis.
3. `KURT_JAMBO_JOINT_OWNER_CASHIER_FINANCIAL_CONTRACT_DECISION_REPORT.md` — `C05`, `C06`, `C07`, `C08`, `C10`, `C13` money (`Double` -> `Long`), tax, discount, mixed-fixed-discount, rounding, and refund analysis.
4. `KURT_JAMBO_JOINT_OWNER_CASHIER_OPEN_DECISIONS_AND_APPROVAL_REGISTER.md` — All unresolved technical, financial, operational, and legal/business decisions with responsible authorities and blank sign-off blocks.
5. `KURT_JAMBO_JOINT_OWNER_CASHIER_PHASE_B_COMPLETION_REPORT.md` — Acceptance-criteria verification, read-only integrity check, SHA-256 manifest, and final Verdict **B**.

---

## 7. Freeze Gate Conditions (Must Be Satisfied Before Phase C)

1. Direct side-by-side inspection of the **Owner repository** source files (`LanSecureChannel.kt`, `CatalogSyncResponse`, transaction push/offline DTOs, Room v12 schema, auth/session & security configs).
2. Written sign-off on all critical open decisions (`D-01` through `D-16` in the Open Decisions Register), specifically:
   - `C02` Transport architecture (TLS/HTTPS vs `LanSecureChannel` v2 AEAD over raw `ServerSocket` vs hybrid).
   - `C03` Auth credential flow & session TTL (15-min vs shift-bound vs refresh token).
   - `C05` Money wire unit (`Long` minor units santim vs decimal string; deterministic `Double -> Long` migration rules).
   - `C06` Tax rates, inclusive/exclusive mode, rounding mode, discount eligibility, and mixed `FixedMinor` allocation policy.
   - `C07` Catalog schema (`catalogVersion`, `isActive`, `isTaxable`, `modifierGroups`).
   - `C08` Transaction push DTO (including `shiftId`, line allocations, authoritative receipt numbering).
   - `C10` & `C12` Explicit v1 scope decisions for refunds/voids and `customerId`.
3. Separate explicit approval task authorizing Phase C implementation (Phase B never authorizes production networking or sync code).
